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
import com.opdcode.engine.provider.ModelFilter
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.provider.ModelPage
import com.opdcode.engine.provider.Target
import com.opdcode.engine.provider.effort
import java.util.TreeMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Request

/**
 * OpenAI Responses. Nothing is stored on the server (`store: false`), so every earlier output item,
 * encrypted reasoning included, goes back with the next request.
 */
object ResponsesProtocol : ChatProtocol {
    override fun chat(target: Target, request: ChatRequest): Request {
        val body = buildJsonObject {
            put("model", request.model.id)
            put("stream", true)
            put("store", false)
            if (request.system.isNotBlank()) put("instructions", request.system)
            target.effort(request.model, request.effort)?.let { putJsonObject("reasoning") { put("effort", it) } }
            if (request.tools.isNotEmpty()) {
                putJsonArray("tools") {
                    request.tools.forEach { tool ->
                        addJsonObject {
                            put("type", "function")
                            put("name", tool.name)
                            put("description", tool.description)
                            put("parameters", tool.schema)
                            put("strict", false)
                        }
                    }
                }
            }
            putJsonArray("input") { request.messages.forEach { items(it) } }
        }
        return Request.Builder().url(target.url("responses")).bearer(target.secret).json(body).build()
    }

    private fun JsonArrayBuilder.items(message: Message) {
        when (message) {
            is Message.User -> addJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    message.images.forEach { image ->
                        addJsonObject {
                            put("type", "input_image")
                            put("image_url", "data:${image.mediaType};base64,${image.base64}")
                        }
                    }
                    addJsonObject {
                        put("type", "input_text")
                        put("text", message.text)
                    }
                }
            }

            is Message.Assistant -> {
                val items = message.raw.arr.orEmpty().filter(::replayable)
                if (items.isNotEmpty()) {
                    items.forEach { add(it) }
                } else {
                    addJsonObject {
                        put("role", "assistant")
                        put("content", message.text.ifBlank { "(no text)" })
                    }
                }
            }

            is Message.ToolResults -> message.results.forEach { result ->
                addJsonObject {
                    put("type", "function_call_output")
                    put("call_id", result.callId)
                    put("output", if (result.failed) "Error: ${result.text}" else result.text)
                }
            }
        }
    }

    /** Reasoning without its encrypted form only points at server storage, which is switched off. */
    private fun replayable(item: JsonElement): Boolean =
        item.at("type").text != "reasoning" || item.at("encrypted_content").text != null

    override fun models(target: Target, page: String?): Request =
        Request.Builder().url(target.url("models")).bearer(target.secret).build()

    override fun readModels(target: Target, body: JsonElement): ModelPage = ModelPage(
        body.at("data").arr.orEmpty().mapNotNull { item ->
            val id = item.at("id").text ?: return@mapNotNull null
            ModelInfo(id = id, created = item.at("created").long).takeIf { ModelFilter.canChat(id, target.preset.id) }
        },
    )

    override fun reader(target: Target): StreamReader = Reader(target)

    private class Reader(private val target: Target) : StreamReader {
        private val items = TreeMap<Int, JsonObject>()
        private var ended = false

        override fun read(event: SseEvent): List<ChatEvent> {
            val data = parseJson(event.data).obj ?: return emptyList()
            val index = data["output_index"].long?.toInt() ?: 0
            return when (data["type"].text ?: event.name) {
                "response.output_text.delta", "response.refusal.delta" ->
                    listOf(ChatEvent.Text(data["delta"].text.orEmpty()))
                "response.reasoning_summary_text.delta", "response.reasoning_text.delta" ->
                    listOf(ChatEvent.Reasoning(data["delta"].text.orEmpty()))
                "response.function_call_arguments.delta" ->
                    listOf(ChatEvent.CallArguments(index, data["delta"].text.orEmpty()))
                "response.output_item.added" -> data["item"].obj?.takeIf { it["type"].text == "function_call" }
                    ?.let { listOf(ChatEvent.CallStarted(index, it["call_id"].text.orEmpty(), it["name"].text.orEmpty())) }
                    .orEmpty()
                "response.output_item.done" -> done(index, data["item"].obj ?: return emptyList())
                "response.completed" -> finish(data["response"], null)
                "response.incomplete" -> finish(data["response"], data.at("response", "incomplete_details", "reason").text.orEmpty())
                "response.failed" -> fail(data.at("response", "error"))
                "error" -> fail(data["error"].obj ?: data)
                else -> emptyList()
            }
        }

        private fun done(index: Int, item: JsonObject): List<ChatEvent> {
            items[index] = item
            if (item["type"].text != "function_call") return emptyList()
            val call = ToolCall(item["call_id"].text.orEmpty(), item["name"].text.orEmpty(), item["arguments"].text.orEmpty())
            // The API parses replayed arguments, so a broken string must not go back.
            if (call.argumentsObject() == null) items[index] = JsonObject(item + ("arguments" to JsonPrimitive("{}")))
            return listOf(ChatEvent.CallFinished(index, call))
        }

        private fun finish(response: JsonElement?, incomplete: String?): List<ChatEvent> {
            ended = true
            val usage = response.at("usage").obj?.let {
                ChatEvent.Usage(
                    TokenUsage(
                        input = it["input_tokens"].long ?: 0,
                        output = it["output_tokens"].long ?: 0,
                        cached = it.at("input_tokens_details", "cached_tokens").long ?: 0,
                        cost = target.reportedCost(it),
                    ),
                )
            }
            val raw = JsonArray(items.values.toList())
            val refused = raw.any { item -> item.at("content").arr.orEmpty().any { it.at("type").text == "refusal" } }
            val stop = when {
                incomplete == "max_output_tokens" -> StopReason.LENGTH
                incomplete == "content_filter" || refused -> StopReason.REFUSED
                incomplete != null -> StopReason.OTHER
                raw.any { it.at("type").text == "function_call" } -> StopReason.TOOL_USE
                else -> StopReason.END
            }
            return listOfNotNull(usage, ChatEvent.Finished(stop, raw))
        }

        private fun fail(error: JsonElement?): List<ChatEvent> {
            ended = true
            return listOf(ChatEvent.Failed(errorFromStream(error, target.secret)))
        }

        override fun close(): List<ChatEvent> =
            if (ended) emptyList() else listOf(ChatEvent.Failed(ApiError(ErrorKind.BROKEN_STREAM)))
    }
}
