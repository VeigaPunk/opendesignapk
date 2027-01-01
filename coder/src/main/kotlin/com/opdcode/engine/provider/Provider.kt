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
    /** Answers carry their price in US dollars in `usage.cost`. */
    val reportsCost: Boolean = false,
    /** Mark what a gateway should cache for Claude models. Anthropic's own API does it by itself. */
    val cacheMarks: Boolean = false,
    /** Requests can carry an effort level, in the way each format documents it. */
    val effort: Boolean = false,
    /** Every reasoning model takes low, high and max in Chat Completions, also one the list says nothing more about. */
    val effortWhenReasoning: Boolean = false,
    /** DeepSeek and Nemotron models read the effort from `chat_template_kwargs`, as NVIDIA's own examples send it. */
    val effortInTemplate: Boolean = false,
)

/** How a provider lets a key read its own usage. Every way here is documented or used by the provider's own tools. */
enum class UsageSource { OMP_PASS, VERCEL, OPEN_DESIGN, OPENROUTER, DEEPSEEK, MOONSHOT, MISTRAL, ZAI_CODING, OPENCODE_GO, MINIMAX }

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
    val usage: UsageSource? = null,
    /** Where the person sees usage and billing themselves. */
    val accountUrl: String? = null,
    /** How this provider's keys start, when that tells them apart from every other provider's. */
    val keyPrefixes: List<String> = emptyList(),
    /** Names these keys usually have in an `.env` file. */
    val envNames: List<String> = emptyList(),
    /** For a gateway that speaks several formats: the native one of a model, or null for the preset's own. */
    val wire: (String) -> Protocol? = { null },
    /** Where a format lives when it is not below [baseUrl]. */
    val wireUrls: Map<Protocol, String> = emptyMap(),
)

/** Gateways name models `vendor/model`; Open Design leaves the vendor out. */
private fun nativeWire(id: String): Protocol? = when {
    id.startsWith("anthropic/") || id.startsWith("claude-") -> Protocol.ANTHROPIC
    id.startsWith("openai/") || id.startsWith("gpt-") -> Protocol.RESPONSES
    else -> null
}

object Presets {
    val all: List<Preset> = listOf(
        Preset(
            id = "omp-pass", name = "omp pass", protocol = Protocol.CHAT,
            baseUrl = "https://cloud.stencil.so/v1",
            keysUrl = "https://cloud.stencil.so",
            accountUrl = "https://pass.omp.sh",
            note = "One pass for Claude, GPT, Gemini and DeepSeek models. Create a personal key that starts with sk-omp- in Stencil Cloud. " +
                "Some models may be kept for the omp command line; the app tells you when one is.",
            quirks = Quirks(echo = ReasoningEcho.CONTENT, cacheMarks = true, effort = true),
            usage = UsageSource.OMP_PASS, keyPrefixes = listOf("sk-omp-"), envNames = listOf("STENCIL_API_KEY", "OMP_PASS_API_KEY"),
            wire = ::nativeWire,
        ),
        Preset(
            id = "vercel", name = "Vercel", protocol = Protocol.CHAT,
            baseUrl = "https://ai-gateway.vercel.sh/v1",
            keysUrl = "https://vercel.com/d?to=%2F%5Bteam%5D%2F%7E%2Fai-gateway%2Fapi-keys",
            accountUrl = "https://vercel.com/d?to=%2F%5Bteam%5D%2F%7E%2Fai-gateway",
            note = "AI Gateway and Token Pass use the same key. Token Pass pays for its featured models first.",
            quirks = Quirks(echo = ReasoningEcho.DETAILS, keyCheckPath = "credits", reportsCost = true, cacheMarks = true, effort = true),
            usage = UsageSource.VERCEL, keyPrefixes = listOf("vck_"), envNames = listOf("AI_GATEWAY_API_KEY", "VERCEL_AI_GATEWAY_API_KEY"),
            wire = ::nativeWire,
        ),
        Preset(
            id = "open-design", name = "Open Design", protocol = Protocol.CHAT,
            baseUrl = "https://amr-link.open-design.ai/v1",
            keysUrl = "https://open-design.ai/cloud/dashboard",
            accountUrl = "https://open-design.ai/cloud/dashboard",
            note = "Text models from many companies on one Open Design key. Larger models need credit in the workspace's API wallet.",
            quirks = Quirks(echo = ReasoningEcho.CONTENT, reportsCost = true, cacheMarks = true, effort = true, effortWhenReasoning = true),
            usage = UsageSource.OPEN_DESIGN, keyPrefixes = listOf("sk-amr-"), envNames = listOf("OPEN_DESIGN_API_KEY", "AMR_API_KEY", "VELA_API_KEY"),
            wire = ::nativeWire,
        ),
        Preset(
            id = "anthropic", name = "Anthropic", protocol = Protocol.ANTHROPIC,
            baseUrl = "https://api.anthropic.com",
            keysUrl = "https://platform.claude.com/docs/en/get-api-key",
            quirks = Quirks(effort = true),
            accountUrl = "https://platform.claude.com/usage", keyPrefixes = listOf("sk-ant-"), envNames = listOf("ANTHROPIC_API_KEY"),
        ),
        Preset(
            id = "openai", name = "OpenAI", protocol = Protocol.RESPONSES,
            baseUrl = "https://api.openai.com/v1",
            keysUrl = "https://platform.openai.com/api-keys",
            quirks = Quirks(effort = true),
            accountUrl = "https://platform.openai.com/usage", keyPrefixes = listOf("sk-proj-", "sk-svcacct-", "sk-admin-"), envNames = listOf("OPENAI_API_KEY"),
        ),
        Preset(
            id = "gemini", name = "Google Gemini", protocol = Protocol.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            keysUrl = "https://aistudio.google.com/apikey",
            quirks = Quirks(effort = true),
            accountUrl = "https://aistudio.google.com/usage", keyPrefixes = listOf("AIza"), envNames = listOf("GEMINI_API_KEY", "GOOGLE_API_KEY"),
        ),
        Preset(
            id = "openrouter", name = "OpenRouter", protocol = Protocol.CHAT,
            baseUrl = "https://openrouter.ai/api/v1",
            keysUrl = "https://openrouter.ai/keys",
            note = "One key for models from many companies.",
            quirks = Quirks(reportsCost = true, echo = ReasoningEcho.DETAILS, keyCheckPath = "key", effort = true),
            usage = UsageSource.OPENROUTER, accountUrl = "https://openrouter.ai/activity", keyPrefixes = listOf("sk-or-"), envNames = listOf("OPENROUTER_API_KEY"),
        ),
        Preset(
            id = "xai", name = "xAI", protocol = Protocol.CHAT,
            baseUrl = "https://api.grok.com/v1",
            keysUrl = "https://console.x.ai",
            quirks = Quirks(effort = true),
            note = "The current official docs use api.grok.com. Many guides still say api.x.ai; " +
                "change the address if your key only works there.",
            accountUrl = "https://console.x.ai", keyPrefixes = listOf("xai-"), envNames = listOf("XAI_API_KEY"),
        ),
        Preset(
            id = "deepseek", name = "DeepSeek", protocol = Protocol.CHAT,
            baseUrl = "https://api.deepseek.com",
            keysUrl = "https://platform.deepseek.com",
            quirks = Quirks(echo = ReasoningEcho.CONTENT, outputLimitField = "max_tokens", effort = true, effortWhenReasoning = true),
            usage = UsageSource.DEEPSEEK, accountUrl = "https://platform.deepseek.com/usage", envNames = listOf("DEEPSEEK_API_KEY"),
        ),
        Preset(
            id = "mistral", name = "Mistral", protocol = Protocol.CHAT,
            baseUrl = "https://api.mistral.ai/v1",
            keysUrl = "https://console.mistral.ai/api-keys",
            // Usage arrives in the last chunk without asking, and unknown fields are refused.
            quirks = Quirks(streamUsage = false, effort = true),
            usage = UsageSource.MISTRAL, accountUrl = "https://console.mistral.ai/usage", envNames = listOf("MISTRAL_API_KEY"),
        ),
        Preset(
            id = "groq", name = "Groq", protocol = Protocol.CHAT,
            baseUrl = "https://api.groq.com/openai/v1",
            keysUrl = "https://console.groq.com/keys",
            quirks = Quirks(effort = true),
            accountUrl = "https://console.groq.com/dashboard/usage", keyPrefixes = listOf("gsk_"), envNames = listOf("GROQ_API_KEY"),
        ),
        Preset(
            id = "moonshot", name = "Moonshot (Kimi)", protocol = Protocol.CHAT,
            baseUrl = "https://api.moonshot.ai/v1",
            keysUrl = "https://platform.kimi.ai/console/api-keys",
            quirks = Quirks(echo = ReasoningEcho.CONTENT, outputLimitField = "max_completion_tokens", effort = true),
            usage = UsageSource.MOONSHOT, accountUrl = "https://platform.kimi.ai/console", envNames = listOf("MOONSHOT_API_KEY", "KIMI_API_KEY"),
        ),
        Preset(
            id = "zai", name = "Z.ai (GLM)", protocol = Protocol.CHAT,
            baseUrl = "https://api.z.ai/api/paas/v4",
            keysUrl = "https://z.ai/manage-apikey/apikey-list",
            note = "Pay as you go. For a GLM Coding Plan choose Z.ai Coding Plan instead. " +
                "Z.ai does not document a model list; if none loads, type the model name from its docs.",
            quirks = Quirks(echo = ReasoningEcho.CONTENT, toolFlags = listOf("tool_stream"), effort = true),
            fallbackModels = listOf("glm-5.2", "glm-5.1", "glm-5", "glm-4.7", "glm-4.6"),
            accountUrl = "https://z.ai/manage-apikey/billing", envNames = listOf("ZAI_API_KEY", "ZHIPU_API_KEY"),
        ),
        Preset(
            id = "zai-coding", name = "Z.ai Coding Plan", protocol = Protocol.CHAT,
            baseUrl = "https://api.z.ai/api/coding/paas/v4",
            keysUrl = "https://z.ai/manage-apikey/apikey-list",
            quirks = Quirks(echo = ReasoningEcho.CONTENT, toolFlags = listOf("tool_stream"), effort = true),
            fallbackModels = listOf("glm-5.3-flash", "glm-5.3", "glm-5.2"),
            usage = UsageSource.ZAI_CODING, accountUrl = "https://z.ai/manage-apikey/subscription",
        ),
        Preset(
            id = "opencode-go", name = "OpenCode Go", protocol = Protocol.CHAT,
            baseUrl = "https://opencode.ai/inference/go/openai/v1",
            wireUrls = mapOf(
                Protocol.ANTHROPIC to "https://opencode.ai/inference/go/anthropic/v1",
                Protocol.GEMINI to "https://opencode.ai/inference/go/google/v1beta",
            ),
            keysUrl = "https://opencode.ai/auth",
            quirks = Quirks(echo = ReasoningEcho.CONTENT, effort = true),
            usage = UsageSource.OPENCODE_GO, accountUrl = "https://opencode.ai/auth", envNames = listOf("OPENCODE_API_KEY"),
        ),
        Preset(
            id = "minimax", name = "MiniMax Token Plan", protocol = Protocol.ANTHROPIC,
            baseUrl = "https://api.minimax.io/anthropic",
            keysUrl = "https://platform.minimax.io/subscribe/token-plan",
            quirks = Quirks(effort = true),
            fallbackModels = listOf("MiniMax-M4", "MiniMax-M3.1-Flash"),
            usage = UsageSource.MINIMAX, accountUrl = "https://platform.minimax.io/subscribe/token-plan",
            keyPrefixes = listOf("sk-cp-"), envNames = listOf("MINIMAX_API_KEY", "MINIMAX_CODE_API_KEY"),
        ),
        Preset(
            id = "together", name = "Together AI", protocol = Protocol.CHAT,
            baseUrl = "https://api.together.ai/v1",
            keysUrl = "https://api.together.ai/settings/projects/~current/api-keys",
            quirks = Quirks(effort = true),
            accountUrl = "https://api.together.ai/settings/billing", keyPrefixes = listOf("tgp_"), envNames = listOf("TOGETHER_API_KEY"),
        ),
        Preset(
            id = "huggingface", name = "Hugging Face", protocol = Protocol.CHAT,
            baseUrl = "https://router.huggingface.co/v1",
            keysUrl = "https://huggingface.co/settings/tokens",
            quirks = Quirks(effort = true),
            accountUrl = "https://huggingface.co/settings/billing", keyPrefixes = listOf("hf_"), envNames = listOf("HF_TOKEN", "HUGGINGFACE_API_KEY"),
        ),
        Preset(
            id = "nvidia", name = "NVIDIA", protocol = Protocol.CHAT,
            baseUrl = "https://integrate.api.nvidia.com/v1",
            keysUrl = "https://build.nvidia.com",
            quirks = Quirks(effort = true, effortInTemplate = true),
            accountUrl = "https://build.nvidia.com", keyPrefixes = listOf("nvapi-"), envNames = listOf("NVIDIA_API_KEY"),
        ),
        Preset(
            id = "ollama", name = "Ollama on your network", protocol = Protocol.CHAT,
            baseUrl = "http://192.168.1.10:11434/v1",
            note = "Type the address of the computer that runs Ollama. It must listen on the network: " +
                "start it with OLLAMA_HOST=0.0.0.0. How much it can read is the server's own num_ctx setting.",
            needsKey = false, customAddress = true,
            quirks = Quirks(addV1 = true, ollamaDetails = true, effort = true),
        ),
        Preset(
            id = "custom-openai", name = "Other (OpenAI-compatible)", protocol = Protocol.CHAT,
            baseUrl = "",
            note = "Any server with /chat/completions: vLLM, LM Studio, llama.cpp or a hosted one. " +
                "Plain http:// works only for addresses on your own network.",
            needsKey = false, customAddress = true,
            quirks = Quirks(addV1 = true, echo = ReasoningEcho.CONTENT, effort = true),
        ),
        Preset(
            id = "custom-anthropic", name = "Other (Anthropic-compatible)", protocol = Protocol.ANTHROPIC,
            baseUrl = "",
            note = "Any server with /v1/messages. Plain http:// works only for addresses on your own network.",
            needsKey = false, customAddress = true,
            quirks = Quirks(effort = true),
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
    /** Which saved key this is, so that what it uses can be counted; null for one that is only being tried. */
    val keyId: String? = null,
) {
    /** True when the request goes to the provider's own documented address. */
    val official: Boolean get() = !preset.customAddress && baseUrl.trimEnd('/') == preset.baseUrl.trimEnd('/')

    /** This target in the format [model] speaks natively, when the provider offers more than one. */
    fun forModel(model: ModelInfo): Target {
        val native = model.protocol ?: preset.wire(model.id)
        if (native == null || native == protocol || protocol != preset.protocol) return this
        return Target(preset, native, preset.wireUrls[native]?.takeIf { official } ?: baseUrl, secret, label, keyId)
    }

    override fun toString(): String = "Target(${preset.id}, $baseUrl)"
}
