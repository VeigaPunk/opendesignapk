package com.opdcode.engine.protocol

import com.opdcode.engine.net.ApiError
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.SseEvent
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.flag
import com.opdcode.engine.net.long
import com.opdcode.engine.net.obj
import com.opdcode.engine.net.parseJson
import com.opdcode.engine.net.text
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
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Request

/** Anthropic Messages. Sampling parameters are never sent: the current API version refuses them. */
object AnthropicProtocol : ChatProtocol {
    private const val VERSION = "2026-10-21"

    // Compatible servers were written against the long-lived version; the request is the same for both.
    private const val COMPATIBLE_VERSION = "2023-06-01"
    private const val DEFAULT_OUTPUT = 16_000L
    private const val LARGEST_OUTPUT = 64_000L
    private val REASONING = setOf("thinking", "redacted_thinking")

    override fun chat(target: Target, request: ChatRequest): Request {
        val body = buildJsonObject {
            put("model", request.model.id)
            put("max_tokens", minOf(request.model.maxOutputTokens ?: DEFAULT_OUTPUT, LARGEST_OUTPUT))
            put("stream", true)
            val marks = target.preset.quirks.cacheMarks
            if (request.system.isNotBlank()) {
                if (marks) putJsonArray("system") { add(marked(buildJsonObject {
                    put("type", "text")
                    put("text", request.system)
                })) } else put("system", request.system)
            }
            if (target.anthropic) putJsonObject("cache_control") { put("type", "ephemeral") }
            if (request.model.adaptiveThinking) {
                putJsonObject("thinking") {
                    put("type", "adaptive")
                    put("display", "summarized")
                }
            }
            target.effort(request.model, request.effort)?.let { putJsonObject("output_config") { put("effort", it) } }
            if (request.tools.isNotEmpty()) {
                putJsonArray("tools") {
                    request.tools.forEach { tool ->
                        addJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("input_schema", tool.schema)
                            // Without it a whole file arrives in one burst. The loop checks the JSON itself.
                            if (target.anthropic) put("eager_input_streaming", true)
                        }
                    }
                }
            }
            val messages = buildJsonArray { request.messages.forEach { message(it) } }
            put("messages", if (marks) markLast(messages) else messages)
        }
        return Request.Builder().url(target.endpoint("messages")).auth(target).json(body).build()
    }

    /** Anthropic's own service, whose newest version and extras the compatible ones do not have. */
    private val Target.anthropic: Boolean get() = official && preset.id == "anthropic"

    private fun marked(block: JsonObject) = JsonObject(block + ("cache_control" to buildJsonObject { put("type", "ephemeral") }))

    /** The end of the conversation is where the next request goes on, so that is what is worth caching. */
    private fun markLast(messages: JsonArray): JsonArray {
        val last = messages.lastOrNull().obj ?: return messages
        val content = last["content"].arr ?: return messages
        val block = content.lastOrNull().obj ?: return messages
        val changed = JsonObject(last + ("content" to JsonArray(content.dropLast(1) + marked(block))))
        return JsonArray(messages.dropLast(1) + changed)
    }

    private fun JsonArrayBuilder.message(message: Message) {
        when (message) {
            is Message.User -> addJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    message.images.forEach { image ->
                        addJsonObject {
                            put("type", "image")
                            putJsonObject("source") {
                                put("type", "base64")
                                put("media_type", image.mediaType)
                                put("data", image.base64)
                            }
                        }
                    }
                    text(message.text)
                }
            }

            is Message.Assistant -> {
                val kept = message.raw.arr.orEmpty().filter { message.keepReasoning || it.at("type").text !in REASONING }
                val content = if (kept.isEmpty()) buildJsonArray { text(message.text) } else JsonArray(kept)
                addJsonObject {
                    put("role", "assistant")
                    put("content", content)
                }
            }

            is Message.ToolResults -> addJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    message.results.forEach { result ->
                        addJsonObject {
                            put("type", "tool_result")
                            put("tool_use_id", result.callId)
                            put("content", result.text.ifEmpty { "Done." })
                            if (result.failed) put("is_error", true)
                        }
                    }
                }
            }
        }
    }

    private fun JsonArrayBuilder.text(text: String) = addJsonObject {
        put("type", "text")
        put("text", text.ifBlank { "Continue." })
    }

    private fun Target.endpoint(path: String) =
        if (Regex("/v\\d+$").containsMatchIn(baseUrl.trimEnd('/'))) url(path) else url("v1/$path")

    private fun Request.Builder.auth(target: Target): Request.Builder {
        header("anthropic-version", if (target.anthropic) VERSION else COMPATIBLE_VERSION)
        // The gateways document the Bearer form for every format they speak.
        return if (target.preset.quirks.cacheMarks) bearer(target.secret) else if (target.secret.isEmpty()) this else header("x-api-key", target.secret)
    }

    override fun models(target: Target, page: String?): Request = Request.Builder()
        .url(
            target.endpoint("models").newBuilder().addQueryParameter("limit", "1000")
                .apply { page?.let { addQueryParameter("after_id", it) } }.build(),
        )
        .auth(target).build()

    override fun readModels(target: Target, body: JsonElement): ModelPage {
        val models = body.at("data").arr.orEmpty().mapNotNull { item ->
            val id = item.at("id").text ?: return@mapNotNull null
            val abilities = item.at("capabilities")
            val effort = abilities.at("effort").obj
            ModelInfo(
                id = id,
                name = item.at("display_name").text ?: id,
                contextTokens = item.at("max_input_tokens").long,
                maxOutputTokens = item.at("max_tokens").long,
                tools = true,
                vision = abilities.at("image_input", "supported").flag,
                reasoning = abilities.at("thinking", "supported").flag,
                adaptiveThinking = abilities.at("thinking", "types", "adaptive", "supported").flag == true,
                efforts = effort?.filterValues { it.at("supported").flag == true }?.keys?.toList(),
            )
        }
        val more = body.at("has_more").flag == true
        return ModelPage(models, body.at("last_id").text.takeIf { more })
    }

    override fun reader(target: Target): StreamReader = Reader(target)

    private class Reader(private val target: Target) : StreamReader {
        /** A content block while it streams. [start] is the block as announced, kept for unknown types. */
        private class Block(val type: String, val start: JsonObject) {
            val text = StringBuilder(start["text"].text ?: start["thinking"].text.orEmpty())
            var signature = start["signature"].text.orEmpty()
            val input = StringBuilder()

            fun call() = ToolCall(start["id"].text.orEmpty(), start["name"].text.orEmpty(), input.toString())

            fun raw(): JsonElement = when (type) {
                "text" -> with("text", text.toString())
                "thinking" -> JsonObject(
                    start + mapOf("thinking" to JsonPrimitive(text.toString()), "signature" to JsonPrimitive(signature)),
                )
                "tool_use" -> JsonObject(start + ("input" to (call().argumentsObject() ?: JsonObject(emptyMap()))))
                else -> start
            }

            private fun with(key: String, value: String) = JsonObject(start + (key to JsonPrimitive(value)))
        }

        private val blocks = TreeMap<Int, Block>()
        private var usage = JsonObject(emptyMap())
        private var stop: String? = null
        private var ended = false

        override fun read(event: SseEvent): List<ChatEvent> {
            val data = parseJson(event.data).obj ?: return emptyList()
            val index = data["index"].long?.toInt() ?: 0
            return when (data["type"].text ?: event.name) {
                "message_start" -> usage(data.at("message", "usage"))
                "content_block_start" -> {
                    val start = data["content_block"].obj ?: return emptyList()
                    val block = Block(start["type"].text.orEmpty(), start)
                    blocks[index] = block
                    when {
                        block.type == "tool_use" -> listOf(ChatEvent.CallStarted(index, block.call().id, block.call().name))
                        block.type == "text" && block.text.isNotEmpty() -> listOf(ChatEvent.Text(block.text.toString()))
                        else -> emptyList()
                    }
                }
                "content_block_delta" -> delta(index, data["delta"].obj ?: return emptyList())
                "content_block_stop" -> blocks[index]?.takeIf { it.type == "tool_use" }
                    ?.let { listOf(ChatEvent.CallFinished(index, it.call())) }.orEmpty()
                "message_delta" -> {
                    stop = data.at("delta", "stop_reason").text ?: stop
                    usage(data["usage"])
                }
                "message_stop" -> finish()
                "error" -> {
                    ended = true
                    listOf(ChatEvent.Failed(errorFromStream(data["error"], target.secret)))
                }
                else -> emptyList()
            }
        }

        private fun delta(index: Int, delta: JsonObject): List<ChatEvent> {
            val block = blocks[index] ?: return emptyList()
            return when (delta["type"].text) {
                "text_delta" -> delta["text"].text.orEmpty().let {
                    block.text.append(it)
                    listOf(ChatEvent.Text(it))
                }
                "thinking_delta" -> delta["thinking"].text.orEmpty().let {
                    block.text.append(it)
                    if (it.isEmpty()) emptyList() else listOf(ChatEvent.Reasoning(it))
                }
                "signature_delta" -> {
                    block.signature += delta["signature"].text.orEmpty()
                    emptyList()
                }
                "input_json_delta" -> delta["partial_json"].text.orEmpty().let {
                    block.input.append(it)
                    listOf(ChatEvent.CallArguments(index, it))
                }
                else -> emptyList()
            }
        }

        /** Counts are cumulative and later events repeat only some of them. */
        private fun usage(update: JsonElement?): List<ChatEvent> {
            val counts = update.obj ?: return emptyList()
            usage = JsonObject(usage + counts.filter { (name, value) -> value.long != null || name == "cost" })
            val cached = usage["cache_read_input_tokens"].long ?: 0
            val written = usage["cache_creation_input_tokens"].long ?: 0
            val input = (usage["input_tokens"].long ?: 0) + cached + written
            return listOf(ChatEvent.Usage(TokenUsage(input, usage["output_tokens"].long ?: 0, cached, target.reportedCost(usage))))
        }

        private fun finish(): List<ChatEvent> {
            if (ended) return emptyList()
            ended = true
            val reason = when (stop) {
                "end_turn", "stop_sequence" -> StopReason.END
                "tool_use" -> StopReason.TOOL_USE
                "max_tokens", "model_context_window_exceeded" -> StopReason.LENGTH
                "refusal" -> StopReason.REFUSED
                "pause_turn" -> StopReason.PAUSED
                else -> StopReason.OTHER
            }
            return listOf(ChatEvent.Finished(reason, JsonArray(blocks.values.map { it.raw() })))
        }

        override fun close(): List<ChatEvent> = when {
            ended -> emptyList()
            // Some compatible servers leave out message_stop but do send the stop reason.
            stop != null -> finish()
            else -> {
                ended = true
                listOf(ChatEvent.Failed(ApiError(ErrorKind.BROKEN_STREAM)))
            }
        }
    }
}
