package com.opdcode.engine.protocol

import com.opdcode.engine.net.ApiError
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.SseEvent
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.long
import com.opdcode.engine.net.obj
import com.opdcode.engine.net.parseJson
import com.opdcode.engine.net.text
import com.opdcode.engine.provider.ReasoningEcho
import com.opdcode.engine.provider.Target
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Reads a Chat Completions stream, or the single JSON body of a server that ignored `stream`. */
internal class CompletionsReader(private val target: Target) : StreamReader {
    private val echo = target.preset.quirks.echo
    private val secret = target.secret

    private class Call(val index: Int) {
        var id = ""
        var name = ""
        val arguments = StringBuilder()
        var announced = false
        fun done() = ToolCall(id, name, arguments.toString())
    }

    /** Mistral sends reasoning and text as typed chunks and wants the same chunks back. */
    private class Chunk(val thinking: Boolean) {
        val text = StringBuilder()
    }

    private val calls = mutableListOf<Call>()
    private val byIndex = mutableMapOf<Long, Call>()
    private val content = StringBuilder()
    private val reasoning = StringBuilder()
    private val details = mutableListOf<JsonElement>()
    private val chunks = mutableListOf<Chunk>()
    private var chunked = false
    private val tags = ThinkTags()
    private var finish: String? = null
    private var sawDone = false
    private var failed = false

    override fun read(event: SseEvent): List<ChatEvent> {
        if (failed) return emptyList()
        if (event.data.trim() == "[DONE]") {
            sawDone = true
            return emptyList()
        }
        val data = parseJson(event.data).obj ?: return emptyList()
        val error = data["error"]
        if (error != null && error !is JsonNull) {
            failed = true
            return listOf(ChatEvent.Failed(errorFromStream(error, secret)))
        }
        val out = mutableListOf<ChatEvent>()
        val choice = data["choices"].arr?.firstOrNull().obj
        (choice?.get("delta").obj ?: choice?.get("message").obj)?.let { delta(it, out) }
        choice?.get("finish_reason").text?.let { finish = it }
        // Groq reports usage in its own field while streaming.
        (data["usage"].obj ?: data.at("x_groq", "usage").obj)?.let { out += ChatEvent.Usage(usage(it)) }
        return out
    }

    private fun usage(counts: JsonObject) = TokenUsage(
        input = counts["prompt_tokens"].long ?: 0,
        output = counts["completion_tokens"].long ?: 0,
        cached = counts.at("prompt_tokens_details", "cached_tokens").long ?: counts["prompt_cache_hit_tokens"].long ?: 0,
        cost = target.reportedCost(counts),
    )

    private fun delta(delta: JsonObject, out: MutableList<ChatEvent>) {
        val thought = delta["reasoning_content"].text ?: delta["reasoning"].text
        if (!thought.isNullOrEmpty()) {
            reasoning.append(thought)
            out += ChatEvent.Reasoning(thought)
        }
        delta["reasoning_details"].arr?.let { list ->
            details.addAll(list)
            if (thought.isNullOrEmpty()) {
                list.mapNotNull { it.at("text").text ?: it.at("summary").text }.filter { it.isNotEmpty() }
                    .forEach { out += ChatEvent.Reasoning(it) }
            }
        }
        delta["content"].arr?.forEach { chunk(it, out) } ?: delta["content"].text?.takeIf { it.isNotEmpty() }?.let { text(it, out) }
        delta["tool_calls"].arr?.forEach { call(it.obj ?: return@forEach, out) }
    }

    private fun text(delta: String, out: MutableList<ChatEvent>) {
        val events = tags.feed(delta)
        events.forEach { if (it is ChatEvent.Text) content.append(it.delta) }
        out += events
    }

    private fun chunk(chunk: JsonElement, out: MutableList<ChatEvent>) {
        chunked = true
        val thinking = chunk.at("type").text == "thinking"
        val text = if (thinking) {
            chunk.at("thinking").arr?.joinToString("") { it.at("text").text.orEmpty() } ?: chunk.at("thinking").text.orEmpty()
        } else {
            chunk.at("text").text.orEmpty()
        }
        if (text.isEmpty()) return
        if (chunks.lastOrNull()?.thinking != thinking) chunks += Chunk(thinking)
        chunks.last().text.append(text)
        if (!thinking) content.append(text)
        out += if (thinking) ChatEvent.Reasoning(text) else ChatEvent.Text(text)
    }

    private fun call(delta: JsonObject, out: MutableList<ChatEvent>) {
        val id = delta["id"].text.orEmpty()
        val index = delta["index"].long
        // Without an index, a new id means a new call and no id continues the last one.
        val call = when {
            index != null -> byIndex.getOrPut(index) { newCall() }
            id.isNotEmpty() -> calls.firstOrNull { it.id == id } ?: newCall()
            else -> calls.lastOrNull() ?: newCall()
        }
        if (id.isNotEmpty() && call.id.isEmpty()) call.id = id
        val function = delta["function"].obj
        if (call.name.isEmpty()) call.name = function?.get("name").text.orEmpty()
        if (!call.announced && call.name.isNotEmpty()) {
            if (call.id.isEmpty()) call.id = "call%05d".format(call.index)
            call.announced = true
            out += ChatEvent.CallStarted(call.index, call.id, call.name)
        }
        // Some servers send the arguments as an object instead of the text of one.
        val arguments = function?.get("arguments").let { it.obj?.toString() ?: it.text }.orEmpty()
        if (arguments.isNotEmpty()) {
            call.arguments.append(arguments)
            out += ChatEvent.CallArguments(call.index, arguments)
        }
    }

    private fun newCall() = Call(calls.size).also { calls += it }

    override fun close(): List<ChatEvent> {
        if (failed) return emptyList()
        failed = true
        val out = tags.flush().onEach { if (it is ChatEvent.Text) content.append(it.delta) }.toMutableList()
        val ready = calls.filter { it.announced }
        val stop = when (finish) {
            null -> if (sawDone && (content.isNotEmpty() || ready.isNotEmpty())) endOrTools(ready) else null
            // Servers disagree on whether a turn with calls ends with "stop" or "tool_calls".
            "stop", "tool_calls", "function_call", "eos", "end_turn" -> endOrTools(ready)
            "length", "model_length", "model_context_window_exceeded" -> StopReason.LENGTH
            "content_filter", "sensitive", "refusal" -> StopReason.REFUSED
            "error", "network_error" -> null
            else -> StopReason.OTHER
        }
        if (stop == null) return out + ChatEvent.Failed(ApiError(ErrorKind.BROKEN_STREAM))
        if (stop == StopReason.TOOL_USE) ready.forEach { out += ChatEvent.CallFinished(it.index, it.done()) }
        out += ChatEvent.Finished(stop, raw(ready))
        return out
    }

    private fun endOrTools(ready: List<Call>) = if (ready.isEmpty()) StopReason.END else StopReason.TOOL_USE

    private fun raw(ready: List<Call>): JsonObject = buildJsonObject {
        put("role", "assistant")
        if (chunked) put("content", chunkArray()) else put("content", content.toString())
        if (ready.isNotEmpty()) {
            putJsonArray("tool_calls") {
                ready.forEach { call ->
                    addJsonObject {
                        put("id", call.id)
                        put("type", "function")
                        putJsonObject("function") {
                            put("name", call.name)
                            // Servers parse this again on the next request, so it must be an object.
                            put("arguments", if (call.done().argumentsObject() == null) "{}" else call.arguments.toString().ifBlank { "{}" })
                        }
                    }
                }
            }
        }
        if (echo == ReasoningEcho.CONTENT && reasoning.isNotEmpty()) put("reasoning_content", reasoning.toString())
        if (echo == ReasoningEcho.DETAILS && details.isNotEmpty()) put("reasoning_details", JsonArray(details))
    }

    private fun chunkArray(): JsonArray = buildJsonArray {
        chunks.forEach { chunk ->
            addJsonObject {
                if (chunk.thinking) {
                    put("type", "thinking")
                    putJsonArray("thinking") {
                        addJsonObject {
                            put("type", "text")
                            put("text", chunk.text.toString())
                        }
                    }
                } else {
                    put("type", "text")
                    put("text", chunk.text.toString())
                }
            }
        }
    }
}
