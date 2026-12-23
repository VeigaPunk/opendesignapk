package com.opdcode.engine.provider

import kotlinx.serialization.Serializable

/** The four wire formats this app speaks. A key keeps the one its preset (or the person) chose. */
@Serializable
enum class Protocol { ANTHROPIC, RESPONSES, GEMINI, CHAT }

/** Which reasoning fields a chat-completions server wants back with its own earlier messages. */
enum class ReasoningEcho { NONE, CONTENT, DETAILS }

/**
 * Where one OpenAI-compatible server differs from the plain protocol. Every field here comes from the
 * provider's documentation; the defaults are what an unknown server is most likely to accept.
 */
data class Quirks(
    val streamUsage: Boolean = true,
    val outputLimitField: String? = null,
    val echo: ReasoningEcho = ReasoningEcho.NONE,
    /** Switches set to true when the request carries tools. */
    val toolFlags: List<String> = emptyList(),
    /** Path that answers 401 for a bad key, for providers whose model list is public. */
    val keyCheckPath: String? = null,
    /** Append `/v1` when the address has no path, which is how people type a local server. */
    val addV1: Boolean = false,
    /** Ask Ollama's own API for context size and capabilities, which its `/v1/models` leaves out. */
    val ollamaDetails: Boolean = false,
)

data class Preset(
    val id: String,
    val name: String,
    val protocol: Protocol,
    val baseUrl: String,
    val keysUrl: String? = null,
    val note: String? = null,
    val needsKey: Boolean = true,
    /** The person has to type the address themselves. */
    val customAddress: Boolean = false,
    val quirks: Quirks = Quirks(),
    /** Offered only when the provider's list cannot be read, and shown as unconfirmed. */
    val fallbackModels: List<String> = emptyList(),
)

object Presets {
    val all: List<Preset> = listOf(
        Preset(
            id = "anthropic", name = "Anthropic", protocol = Protocol.ANTHROPIC,
            baseUrl = "https://api.anthropic.com",
            keysUrl = "https://platform.claude.com/docs/en/get-api-key",
        ),
        Preset(
            id = "openai", name = "OpenAI", protocol = Protocol.RESPONSES,
            baseUrl = "https://api.openai.com/v1",
            keysUrl = "https://platform.openai.com/api-keys",
        ),
        Preset(
            id = "gemini", name = "Google Gemini", protocol = Protocol.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            keysUrl = "https://aistudio.google.com/apikey",
        ),
        Preset(
            id = "openrouter", name = "OpenRouter", protocol = Protocol.CHAT,
            baseUrl = "https://openrouter.ai/api/v1",
            keysUrl = "https://openrouter.ai/keys",
            note = "One key for models from many companies.",
            quirks = Quirks(echo = ReasoningEcho.DETAILS, keyCheckPath = "key"),
        ),
        Preset(
            id = "xai", name = "xAI", protocol = Protocol.CHAT,
            baseUrl = "https://api.grok.com/v1",
            keysUrl = "https://console.x.ai",
            note = "The current official docs use api.grok.com. Many guides still say api.x.ai; " +
                "change the address if your key only works there.",
        ),
        Preset(
            id = "deepseek", name = "DeepSeek", protocol = Protocol.CHAT,
            baseUrl = "https://api.deepseek.com",
            keysUrl = "https://platform.deepseek.com",
            quirks = Quirks(echo = ReasoningEcho.CONTENT, outputLimitField = "max_tokens"),
        ),
        Preset(
            id = "mistral", name = "Mistral", protocol = Protocol.CHAT,
            baseUrl = "https://api.mistral.ai/v1",
            keysUrl = "https://console.mistral.ai/api-keys",
            // Usage arrives in the last chunk without asking, and unknown fields are refused.
            quirks = Quirks(streamUsage = false),
        ),
        Preset(
            id = "groq", name = "Groq", protocol = Protocol.CHAT,
            baseUrl = "https://api.groq.com/openai/v1",
            keysUrl = "https://console.groq.com/keys",
        ),
        Preset(
            id = "moonshot", name = "Moonshot (Kimi)", protocol = Protocol.CHAT,
            baseUrl = "https://api.moonshot.ai/v1",
            keysUrl = "https://platform.kimi.ai/console/api-keys",
            quirks = Quirks(echo = ReasoningEcho.CONTENT, outputLimitField = "max_completion_tokens"),
        ),
        Preset(
            id = "zai", name = "Z.ai (GLM)", protocol = Protocol.CHAT,
            baseUrl = "https://api.z.ai/api/paas/v4",
            keysUrl = "https://z.ai/manage-apikey/apikey-list",
            note = "Z.ai does not document a model list. If none loads, type the model name from its docs. " +
                "A Coding Plan key uses another address; paste that one here.",
            quirks = Quirks(echo = ReasoningEcho.CONTENT, toolFlags = listOf("tool_stream")),
            fallbackModels = listOf("glm-5.2", "glm-5.1", "glm-5", "glm-4.7", "glm-4.6"),
        ),
        Preset(
            id = "vercel", name = "Vercel AI Gateway", protocol = Protocol.CHAT,
            baseUrl = "https://ai-gateway.vercel.sh/v1",
            keysUrl = "https://vercel.com/docs/ai-gateway",
            quirks = Quirks(echo = ReasoningEcho.DETAILS, keyCheckPath = "credits"),
        ),
        Preset(
            id = "together", name = "Together AI", protocol = Protocol.CHAT,
            baseUrl = "https://api.together.ai/v1",
            keysUrl = "https://api.together.ai/settings/projects/~current/api-keys",
        ),
        Preset(
            id = "huggingface", name = "Hugging Face", protocol = Protocol.CHAT,
            baseUrl = "https://router.huggingface.co/v1",
            keysUrl = "https://huggingface.co/settings/tokens",
        ),
        Preset(
            id = "nvidia", name = "NVIDIA", protocol = Protocol.CHAT,
            baseUrl = "https://integrate.api.nvidia.com/v1",
            keysUrl = "https://build.nvidia.com",
        ),
        Preset(
            id = "ollama", name = "Ollama on your network", protocol = Protocol.CHAT,
            baseUrl = "http://192.168.1.10:11434/v1",
            note = "Type the address of the computer that runs Ollama. It must listen on the network: " +
                "start it with OLLAMA_HOST=0.0.0.0. How much it can read is the server's own num_ctx setting.",
            needsKey = false, customAddress = true,
            quirks = Quirks(addV1 = true, ollamaDetails = true),
        ),
        Preset(
            id = "custom-openai", name = "Other (OpenAI-compatible)", protocol = Protocol.CHAT,
            baseUrl = "",
            note = "Any server with /chat/completions: vLLM, LM Studio, llama.cpp or a hosted one. " +
                "Plain http:// works only for addresses on your own network.",
            needsKey = false, customAddress = true,
            quirks = Quirks(addV1 = true, echo = ReasoningEcho.CONTENT),
        ),
        Preset(
            id = "custom-anthropic", name = "Other (Anthropic-compatible)", protocol = Protocol.ANTHROPIC,
            baseUrl = "",
            note = "Any server with /v1/messages. Plain http:// works only for addresses on your own network.",
            needsKey = false, customAddress = true,
        ),
    )

    private val byId = all.associateBy { it.id }

    /** An id from an older or newer build still opens as a plain compatible server. */
    fun of(id: String): Preset = byId[id] ?: byId.getValue("custom-openai")
}

/** One configured key, opened for a single request. The secret never leaves this object in text form. */
class Target(
    val preset: Preset,
    val protocol: Protocol,
    val baseUrl: String,
    val secret: String,
    val label: String = preset.name,
) {
    /** True when the request goes to the provider's own documented address. */
    val official: Boolean get() = !preset.customAddress && baseUrl.trimEnd('/') == preset.baseUrl.trimEnd('/')

    override fun toString(): String = "Target(${preset.id}, $baseUrl)"
}
