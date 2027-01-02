package com.opdcode.engine.protocol

import com.opdcode.engine.net.SseEvent
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.flag
import com.opdcode.engine.net.long
import com.opdcode.engine.net.number
import com.opdcode.engine.net.obj
import com.opdcode.engine.net.text
import com.opdcode.engine.provider.ModelFilter
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.provider.ModelPage
import com.opdcode.engine.provider.Protocol
import com.opdcode.engine.provider.Target
import com.opdcode.engine.provider.effort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Request

/** Chat Completions, the format most other providers and local servers copy. See [Quirks] for the rest. */
object CompletionsProtocol : ChatProtocol {
    private const val LARGEST_OUTPUT = 64_000L

    override fun chat(target: Target, request: ChatRequest): Request {
        val quirks = target.preset.quirks
        val body = buildJsonObject {
            put("model", request.model.id)
            put("stream", true)
            if (quirks.streamUsage) putJsonObject("stream_options") { put("include_usage", true) }
            target.effort(request.model, request.effort)?.let { effort(request.model.id, it, quirks.effortInTemplate) }
            val limit = request.model.maxOutputTokens
            if (quirks.outputLimitField != null && limit != null) put(quirks.outputLimitField, minOf(limit, LARGEST_OUTPUT))
            putJsonArray("messages") {
                if (request.system.isNotBlank()) {
                    addJsonObject {
                        put("role", "system")
                        put("content", request.system)
                    }
                }
                request.messages.forEach { message(it) }
            }
            if (request.tools.isNotEmpty()) {
                putJsonArray("tools") {
                    request.tools.forEach { tool ->
                        addJsonObject {
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", tool.schema)
                            }
                        }
                    }
                }
                quirks.toolFlags.forEach { put(it, true) }
            }
        }
        return Request.Builder().url(target.url("chat/completions")).bearer(target.secret).json(body).build()
    }

    private fun JsonArrayBuilder.message(message: Message) {
        when (message) {
            is Message.User -> addJsonObject {
                put("role", "user")
                if (message.images.isEmpty()) {
                    put("content", message.text)
                } else {
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", "text")
                            put("text", message.text)
                        }
                        message.images.forEach { image ->
                            addJsonObject {
                                put("type", "image_url")
                                putJsonObject("image_url") { put("url", "data:${image.mediaType};base64,${image.base64}") }
                            }
                        }
                    }
                }
            }

            is Message.Assistant -> {
                val raw = message.raw.obj
                if (raw != null) {
                    // Reasoning here is not signed, and DeepSeek refuses a request that leaves it out.
                    add(raw)
                } else {
                    addJsonObject {
                        put("role", "assistant")
                        put("content", message.text)
                    }
                }
            }

            is Message.ToolResults -> message.results.forEach { result ->
                addJsonObject {
                    put("role", "tool")
                    put("tool_call_id", result.callId)
                    put("content", if (result.failed) "Error: ${result.text}" else result.text)
                }
            }
        }
    }

    override fun models(target: Target, page: String?): Request =
        Request.Builder().url(target.url("models")).bearer(target.secret).build()

    override fun readModels(target: Target, body: JsonElement): ModelPage {
        // Together answers with a bare array, everyone else with {"data": [...]}.
        val items = body.arr ?: body.at("data").arr ?: body.at("models").arr ?: JsonArray(emptyList())
        return ModelPage(items.mapNotNull { model(it.obj ?: return@mapNotNull null, target.preset.id) })
    }

    private fun model(item: JsonObject, presetId: String): ModelInfo? {
        val id = item["id"].text ?: item["name"].text ?: return null
        val type = item["type"].text
        val chat = type == null || type in CHAT_TYPES
        val abilities = item["capabilities"].arr?.mapNotNull { it.text }
        val kind = item["kind"].text
        val usable = item["active"].flag != false && item["available"].flag != false && item["enabled"].flag != false &&
            (kind == null || kind == "chat") && abilities?.contains("streaming") != false && item.at("capabilities", "completion_chat").flag != false
        if (!chat || !usable || !ModelFilter.canChat(id, presetId)) return null

        // Only OpenRouter documents this list as complete. Elsewhere, also behind an address the person typed, it may
        // name just the reasoning switches, so a missing "tools" means nobody said. A refusal still turns tools off.
        val parameters = item["supported_parameters"].arr?.mapNotNull { it.text }
        val listsTools = parameters?.contains("tools")?.takeIf { it || presetId == "openrouter" }
        val tags = item["tags"].arr?.mapNotNull { it.text }
        val inputs = (item.at("architecture", "input_modalities") ?: item["input_modalities"] ?: item.at("modalities", "input")).arr?.mapNotNull { it.text }
        val perToken = presetId in PRICED_PER_TOKEN
        // Both are dollars per million tokens already.
        val listed = item["listPrice"].takeIf { presetId == "omp-pass" }
        val millions = item.at("cost", "text").takeIf { presetId == "opencode-go" }
        return ModelInfo(
            id = id,
            name = item["name"].text ?: item["display_name"].text ?: id,
            contextTokens = CONTEXT_FIELDS.firstNotNullOfOrNull { item[it].long } ?: item.at("top_provider", "context_length").long
                ?: item.at("limit", "context").long,
            maxOutputTokens = item.at("top_provider", "max_completion_tokens").long
                ?: OUTPUT_FIELDS.firstNotNullOfOrNull { item[it].long } ?: item.at("limit", "output").long,
            inputPrice = price(item, perToken, "prompt", "input") ?: listed.at("input").number ?: millions.at("input", "price").number,
            outputPrice = price(item, perToken, "completion", "output") ?: listed.at("output").number ?: millions.at("output", "price").number,
            cachedInputPrice = price(item, perToken, "input_cache_read") ?: listed.at("cacheRead").number ?: millions.at("input", "cache", "read").number,
            tools = abilities?.contains("tools") ?: listsTools ?: tags?.contains("tool-use") ?: item.at("capabilities", "function_calling").flag
                ?: item.at("capabilities", "tools", "supported").flag,
            vision = abilities?.contains("vision") ?: inputs?.any { it.startsWith("image") } ?: tags?.takeIf { "vision" in it }?.let { true }
                ?: item.at("capabilities", "vision").flag ?: item["supports_image_in"].flag,
            reasoning = abilities?.contains("reasoning") ?: parameters?.any { it == "reasoning" || it == "include_reasoning" }
                ?: tags?.contains("reasoning") ?: item.at("capabilities", "reasoning").flag ?: item["supports_reasoning"].flag
                ?: item.at("capabilities", "reasoning", "supported").flag ?: item.at("effort", "supported_levels").arr?.isNotEmpty(),
            adaptiveThinking = ADAPTIVE_CLAUDE.containsMatchIn(id),
            protocol = if (presetId == "opencode-go") OPENCODE_FORMATS[item["recommended_api"].text] else null,
            created = item["created"].long,
            efforts = efforts(item, presetId),
        )
    }

    private fun JsonObjectBuilder.effort(model: String, level: String, inTemplate: Boolean) {
        when {
            inTemplate && "deepseek" in model -> putJsonObject("chat_template_kwargs") {
                put("thinking", true)
                put("reasoning_effort", level)
            }
            inTemplate && "nemotron" in model -> putJsonObject("chat_template_kwargs") {
                put("enable_thinking", true)
                if (level == "low") put("low_effort", true)
            }
            else -> put("reasoning_effort", level)
        }
    }

    /** The levels a list names for a model: none when it describes the reasoning without them, null when it says nothing. */
    private fun efforts(item: JsonObject, presetId: String): List<String>? {
        val reasoning = item["reasoning"].obj
        val options = item["reasoning_options"].arr
        val able = item.at("capabilities", "reasoning").obj
        val listed = item.at("effort", "supported_levels") ?: able?.get("effort")
            ?: options?.firstOrNull { it.at("type").text == "effort" }.at("values") ?: reasoning?.get("supported_efforts")
        return when {
            listed is JsonArray -> listed.mapNotNull { it.text }
            // OpenRouter: null means that every level is accepted.
            listed is JsonNull -> listOf("low", "high", "max")
            reasoning != null || options != null || able != null || presetId == "openrouter" -> emptyList()
            else -> null
        }
    }

    /** Dollars per million tokens. Providers whose price unit is not documented get no price at all. */
    private fun price(item: JsonObject, perToken: Boolean, vararg names: String): Double? {
        if (!perToken) return null
        val value = names.firstNotNullOfOrNull { item.at("pricing", it).number } ?: return null
        // OpenRouter marks "depends on the routed model" with -1.
        return if (value < 0) null else value * 1_000_000
    }

    private val CHAT_TYPES = setOf("language", "chat", "code", "model", "llm", "text-generation", "base")
    /** Claude models that decide for themselves how much to think. Gateways do not list the ability. */
    private val ADAPTIVE_CLAUDE = Regex("(^|/)claude-(opus|sonnet|haiku|fable)-[5-9]")
    private val OPENCODE_FORMATS = mapOf(
        "chat-completions" to Protocol.CHAT, "responses" to Protocol.RESPONSES, "messages" to Protocol.ANTHROPIC,
        "interactions" to Protocol.GEMINI, "generate-content" to Protocol.GEMINI,
    )
    private val PRICED_PER_TOKEN = setOf("openrouter", "vercel")
    private val CONTEXT_FIELDS =
        listOf("context_length", "context_window", "max_context_length", "max_model_len", "context_size", "contextWindow")
    private val OUTPUT_FIELDS = listOf("max_output_tokens", "max_completion_tokens", "max_tokens")

    override fun reader(target: Target): StreamReader = CompletionsReader(target)
}
