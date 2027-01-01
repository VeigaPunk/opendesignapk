package com.opdcode.engine.provider

import kotlinx.serialization.Serializable

/** How long a model may think before it answers. Nothing is sent until the person picks one. */
@Serializable
enum class Effort(val label: String, val note: String) {
    LOW("Low", "Quick and cheap, for small changes"),
    HIGH("High", "Thinks well, for most work"),
    MAX("Max", "Thinks the longest, for the best result"),
}

/** The names providers use, in the order the app offers them. */
private val ALL_LEVELS = listOf("low", "high", "max")

private fun table(vararg rows: Pair<String, List<String>>): List<Pair<Regex, List<String>>> =
    rows.map { (pattern, levels) -> Regex("^($pattern)", RegexOption.IGNORE_CASE) to levels }

/**
 * What a family of models takes, from the companies' own documentation and from the lists that name levels.
 * It is used where a model list does not say. The first match counts.
 */
private val FAMILIES = table(
    "claude-(opus|sonnet|haiku|fable|mythos)-[5-9]" to ALL_LEVELS,
    "claude-(opus|sonnet)-4\\.[6-9]" to ALL_LEVELS,
    "deepseek-v4\\.[1-9]|deepseek-v4-(flash|pro)-(0731|0813|vision)" to ALL_LEVELS,
    "deepseek-v4" to listOf("high", "max"),
    "gpt-oss" to listOf("low", "high"),
    "gpt-[0-9.]+-chat" to emptyList(),
    "gpt-(5\\.[6-9]|[6-9])" to ALL_LEVELS,
    "gpt-5\\.[2-5]-pro" to listOf("high", "xhigh"),
    "gpt-5\\.([2-5]|1-codex-max)" to listOf("low", "high", "xhigh"),
    "gpt-5-pro" to listOf("high"),
    "gpt-5" to listOf("low", "high"),
    "o1-(mini|preview)" to emptyList(),
    "o[134](-|$)" to listOf("low", "high"),
    "gemini-(helium|4-neon|4-hydrogen)" to listOf("low", "high", "xhigh"),
    "gemini-[3-9]" to listOf("low", "high"),
    "grok-4\\.([67]|20-multi-agent)" to listOf("low", "high", "xhigh"),
    "grok-4\\.[35]" to listOf("low", "high"),
    "kimi-k3" to ALL_LEVELS,
    "glm-5\\.[34]" to ALL_LEVELS,
    "glm-5\\.2" to listOf("high", "max"),
    "minimax-(m4|m3\\.1)" to ALL_LEVELS,
    "muse-(ember|wonder|spark-1\\.3)" to ALL_LEVELS,
    "muse-(glimmer|spark)" to listOf("low", "high", "xhigh"),
    "qwen(4|3\\.8-max)" to listOf("low", "high", "xhigh"),
    "qwen3\\.8" to listOf("low", "xhigh"),
    "mistral-5" to ALL_LEVELS,
    "mistral-large-4" to listOf("low", "high"),
    "mistral-(small-(4|2603)|medium-3\\.5)" to listOf("high"),
    "(nvidia-)?nemotron-3(\\.5)?-super" to listOf("low"),
    "(nvidia-)?nemotron-3-ultra" to listOf("high"),
    "step-5" to ALL_LEVELS,
    "step-3\\.7" to listOf("low", "high"),
    "(hy4(?!\\.)|granite-4\\.2)" to listOf("low", "high"),
    "hy4\\.1" to listOf("high"),
    "inkling|intellect-4|solar-(pro|mini)-?4" to ALL_LEVELS,
)

/** Where one provider takes other levels than the model does elsewhere, or uses its own names. */
private val EXCEPTIONS = mapOf(
    "omp-pass" to table("gemini-" to listOf("low", "high")),
    "groq" to table("qwen3\\.8" to listOf("low", "high")),
    "mistral" to table(
        "mistral-large(-latest)?$" to listOf("low", "high"),
        "mistral-(small|medium)-latest" to listOf("high"),
        "zai-glm-5\\.[34]" to ALL_LEVELS,
    ),
    "nvidia" to table(
        "deepseek-v4" to listOf("high", "max"),
        "nemotron-3(\\.5)?-super|muse-glimmer|step-5" to listOf("low", "high"),
    ),
)

/** Some servers write a version as `4-6` or `3_1`. Dates and sizes such as `8b` stay as they are. */
private val VERSION_MARK = Regex("(?<=\\d)[-_](?=\\d{1,2}(?![\\da-z]))", RegexOption.IGNORE_CASE)

private fun Preset.levels(model: ModelInfo): List<String> {
    if (!quirks.effort) return emptyList()
    model.efforts?.let { return it }
    if (quirks.effortWhenReasoning && model.reasoning == true && wire(model.id) == null) return ALL_LEVELS
    // Gateways write `vendor/model`.
    val name = model.id.substringAfterLast('/').replace(VERSION_MARK, ".")
    (EXCEPTIONS[id].orEmpty() + FAMILIES).firstOrNull { it.first.containsMatchIn(name) }?.let { return it.second }
    // omp pass says that a model reasons but never with which levels. A new family gets the two that nearly all share.
    return if (id == "omp-pass" && model.reasoning == true) listOf("low", "high") else emptyList()
}

/** The provider's name for [effort], or null when [model] does not take it. The highest level is `max` or else `xhigh`. */
private fun Preset.wireName(model: ModelInfo, effort: Effort): String? {
    val levels = levels(model)
    return when (effort) {
        Effort.LOW -> "low"
        Effort.HIGH -> "high"
        Effort.MAX -> if ("max" in levels) "max" else "xhigh"
    }.takeIf { it in levels }
}

/** The steps the person can pick for [model]; empty when the provider takes none. */
fun Preset.efforts(model: ModelInfo): List<Effort> = Effort.entries.filter { wireName(model, it) != null }

/** What to send for the picked [effort]. A key set to another format than its provider's own gets nothing; a server the person typed has no own one. */
fun Target.effort(model: ModelInfo, effort: Effort?): String? {
    val native = model.protocol ?: preset.wire(model.id) ?: preset.protocol
    return if (effort == null || (protocol != native && !preset.customAddress)) null else preset.wireName(model, effort)
}
