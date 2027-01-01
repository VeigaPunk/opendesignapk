package com.opdcode.engine.provider

import kotlinx.serialization.Serializable

/** One model as its provider describes it. A null field means the provider did not say. */
@Serializable
data class ModelInfo(
    val id: String,
    val name: String = id,
    val contextTokens: Long? = null,
    val maxOutputTokens: Long? = null,
    /** US dollars per million tokens. */
    val inputPrice: Double? = null,
    val outputPrice: Double? = null,
    val cachedInputPrice: Double? = null,
    val tools: Boolean? = null,
    val vision: Boolean? = null,
    val reasoning: Boolean? = null,
    /** Anthropic only: the model accepts `thinking: {type: "adaptive"}`. */
    val adaptiveThinking: Boolean = false,
    /** Typed by the person, or a fallback name the provider has not confirmed. */
    val unconfirmed: Boolean = false,
    val created: Long? = null,
    /** The format the provider recommends for this model, when its list says so. */
    val protocol: Protocol? = null,
    /** The effort levels the provider's list names for this model; empty when it takes none. */
    val efforts: List<String>? = null,
)

/** Drops models that cannot hold a chat: the id is the only hint most providers give. */
object ModelFilter {
    private val NOT_CHAT = Regex(
        "embed|whisper|tts|dall-e|gpt-image|imagen|image-gen|-image|audio|realtime|moderation|transcri|" +
            "speech|sora|veo-|video|rerank|guard|lyria|ocr|flux|stable-diffusion|bge-|voxtral|parakeet|canary|" +
            "robotics|computer-use|aqa",
        RegexOption.IGNORE_CASE,
    )
    private val OPENAI_LEGACY = Regex("^(babbage|davinci|gpt-3\\.5-turbo-instruct)", RegexOption.IGNORE_CASE)

    fun canChat(id: String, presetId: String = ""): Boolean =
        !NOT_CHAT.containsMatchIn(id) && !(presetId == "openai" && OPENAI_LEGACY.containsMatchIn(id))
}

data class ModelPage(val models: List<ModelInfo>, val next: String? = null)
