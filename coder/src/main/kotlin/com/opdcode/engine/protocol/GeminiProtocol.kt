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
import com.opdcode.engine.provider.ModelFilter
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.provider.ModelPage
import com.opdcode.engine.provider.Target
import com.opdcode.engine.provider.effort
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
 * Gemini's own API. Every part of an answer is kept in order and sent back as it came, because newer
 * models answer 400 when a `thoughtSignature` is missing, even one that arrived on an empty text part.
 */
object GeminiProtocol : ChatProtocol {
    private const val OWN_ID = "opd-call-"

    override fun chat(target: Target, request: ChatRequest): Request {
        val body = buildJsonObject {
            if (request.system.isNotBlank()) {
                putJsonObject("systemInstruction") { putJsonArray("parts") { textPart(request.system) } }
            }
            if (request.tools.isNotEmpty()) {
                putJsonArray("tools") {
                    addJsonObject {
                        putJsonArray("functionDeclarations") {
                            request.tools.forEach { tool ->
                                addJsonObject {
                                    put("name", tool.name)
                                    put("description", tool.description)
                                    put("parameters", geminiSchema(tool.schema))
                                }
                            }
                        }
                    }
                }
            }
            val effort = target.effort(request.model, request.effort)
            if (request.model.reasoning == true || effort != null) {
                putJsonObject("generationConfig") {
                    putJsonObject("thinkingConfig") {
                        put("includeThoughts", true)
                        effort?.let { put("thinkingLevel", it) }
                    }
                }
            }
            putJsonArray("contents") { request.messages.forEach { content(it) } }
        }
        val url = target.url("models/${request.model.id}:streamGenerateContent") { addQueryParameter("alt", "sse") }
        return Request.Builder().url(url).auth(target).json(body).build()
    }

    private fun JsonArrayBuilder.content(message: Message) {
        when (message) {
            is Message.User -> addJsonObject {
                put("role", "user")
                putJsonArray("parts") {
                    message.images.forEach { image ->
                        addJsonObject {
                            putJsonObject("inlineData") {
                                put("mimeType", image.mediaType)
                                put("data", image.base64)
                            }
                        }
                    }
                    textPart(message.text)
                }
            }

            is Message.Assistant -> {
                val parts = message.raw.at("parts").arr.orEmpty()
                addJsonObject {
                    put("role", "model")
                    if (parts.isEmpty()) putJsonArray("parts") { textPart(message.text) } else put("parts", JsonArray(parts))
                }
            }

            is Message.ToolResults -> addJsonObject {
                put("role", "user")
                putJsonArray("parts") {
                    message.results.forEach { result ->
                        addJsonObject {
                            putJsonObject("functionResponse") {
                                if (!result.callId.startsWith(OWN_ID)) put("id", result.callId)
                                put("name", result.name)
                                putJsonObject("response") { put(if (result.failed) "error" else "output", result.text) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun JsonArrayBuilder.textPart(text: String) = addJsonObject { put("text", text.ifEmpty { " " }) }

    /** Gemini takes a subset of JSON Schema with upper-case type names and no `additionalProperties`. */
    private fun geminiSchema(schema: JsonObject): JsonObject = JsonObject(
        schema.filterKeys { it != "additionalProperties" }.mapValues { (key, value) ->
            when {
                key == "type" -> JsonPrimitive(value.text.orEmpty().uppercase())
                key == "properties" -> JsonObject(value.obj.orEmpty().mapValues { geminiSchema(it.value.obj ?: JsonObject(emptyMap())) })
                key == "items" -> geminiSchema(value.obj ?: JsonObject(emptyMap()))
                else -> value
            }
        },
    )

    private fun Request.Builder.auth(target: Target): Request.Builder =
        if (target.secret.isEmpty()) this else header("x-goog-api-key", target.secret)

    override fun models(target: Target, page: String?): Request {
        val url = target.url("models") {
            addQueryParameter("pageSize", "1000")
            page?.let { addQueryParameter("pageToken", it) }
        }
        return Request.Builder().url(url).auth(target).build()
    }

    override fun readModels(target: Target, body: JsonElement): ModelPage {
        val models = body.at("models").arr.orEmpty().mapNotNull { item ->
            val id = item.at("name").text?.removePrefix("models/") ?: return@mapNotNull null
            val methods = item.at("supportedGenerationMethods").arr?.mapNotNull { it.text }
            if (methods != null && "generateContent" !in methods) return@mapNotNull null
            ModelInfo(
                id = id,
                name = item.at("displayName").text ?: id,
                contextTokens = item.at("inputTokenLimit").long,
                maxOutputTokens = item.at("outputTokenLimit").long,
                reasoning = item.at("thinking").flag,
            ).takeIf { ModelFilter.canChat(id) }
        }
        return ModelPage(models, body.at("nextPageToken").text?.takeIf { it.isNotEmpty() })
    }

    override fun reader(target: Target): StreamReader = Reader(target.secret)

    private class Reader(private val secret: String) : StreamReader {
        private val parts = mutableListOf<JsonObject>()
        private var calls = 0
        private var finish: String? = null
        private var ended = false

        override fun read(event: SseEvent): List<ChatEvent> {
            val data = parseJson(event.data).obj ?: return emptyList()
            if ("error" in data) {
                ended = true
                return listOf(ChatEvent.Failed(errorFromStream(data["error"], secret)))
            }
            val out = mutableListOf<ChatEvent>()
            data.at("promptFeedback", "blockReason").text?.let { finish = "SAFETY" }
            val candidate = data["candidates"].arr?.firstOrNull()
            candidate.at("content", "parts").arr.orEmpty().forEach { part(it.obj ?: return@forEach, out) }
            candidate.at("finishReason").text?.let { finish = it }
            data["usageMetadata"].obj?.let {
                val output = (it["candidatesTokenCount"].long ?: 0) + (it["thoughtsTokenCount"].long ?: 0)
                out += ChatEvent.Usage(
                    TokenUsage(it["promptTokenCount"].long ?: 0, output, it["cachedContentTokenCount"].long ?: 0),
                )
            }
            return out
        }

        private fun part(part: JsonObject, out: MutableList<ChatEvent>) {
            val call = part["functionCall"].obj
            val text = part["text"].text
            when {
                call != null -> {
                    val index = calls++
                    val finished = ToolCall(
                        id = call["id"].text ?: "$OWN_ID$index",
                        name = call["name"].text.orEmpty(),
                        arguments = (call["args"].obj ?: JsonObject(emptyMap())).toString(),
                    )
                    out += ChatEvent.CallStarted(index, finished.id, finished.name)
                    out += ChatEvent.CallArguments(index, finished.arguments)
                    out += ChatEvent.CallFinished(index, finished)
                }
                text.isNullOrEmpty() -> Unit
                part["thought"].flag == true -> out += ChatEvent.Reasoning(text)
                else -> out += ChatEvent.Text(text)
            }
            keep(part)
        }

        /** Joins plain text parts, so a long answer is not replayed as hundreds of fragments. */
        private fun keep(part: JsonObject) {
            val last = parts.lastOrNull()
            val plain = part.keys == setOf("text")
            when {
                part["thought"].flag == true && "thoughtSignature" !in part -> Unit
                plain && last != null && last.keys == setOf("text") ->
                    parts[parts.lastIndex] = JsonObject(mapOf("text" to JsonPrimitive(last["text"].text + part["text"].text)))
                else -> parts += part
            }
        }

        override fun close(): List<ChatEvent> {
            if (ended) return emptyList()
            ended = true
            val stop = when (finish) {
                null -> return listOf(ChatEvent.Failed(ApiError(ErrorKind.BROKEN_STREAM)))
                "STOP" -> if (calls > 0) StopReason.TOOL_USE else StopReason.END
                "MAX_TOKENS" -> StopReason.LENGTH
                "SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII" -> StopReason.REFUSED
                "MALFORMED_FUNCTION_CALL", "UNEXPECTED_TOOL_CALL" ->
                    return listOf(ChatEvent.Failed(ApiError(ErrorKind.BROKEN_STREAM, "The model wrote a tool call that cannot be read.")))
                else -> StopReason.OTHER
            }
            val raw = buildJsonObject {
                put("role", "model")
                put("parts", JsonArray(parts))
            }
            return listOf(ChatEvent.Finished(stop, raw))
        }
    }
}
