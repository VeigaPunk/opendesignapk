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

/**
 * What a family of models takes, from the providers' own documentation. It is used where a model list does
 * not say. The first match counts.
 */
private val FAMILIES: List<Pair<Regex, List<String>>> = listOf(
    "claude-(opus|sonnet|haiku|fable|mythos)-[5-9]" to ALL_LEVELS,
    "claude-(opus|sonnet)-4[.-][6-9]" to ALL_LEVELS,
    "gpt-[0-9.]+-chat" to emptyList(),
    "gpt-(5\\.[6-9]|[6-9])" to ALL_LEVELS,
    "gpt-5\\.[2-5]-pro" to listOf("high", "xhigh"),
    "gpt-5\\.([2-5]|1-codex-max)" to listOf("low", "high", "xhigh"),
    "gpt-5-pro" to listOf("high"),
    "gpt-5" to listOf("low", "high"),
    "gemini-(helium|4-neon|4-hydrogen)" to listOf("low", "high", "xhigh"),
    "gemini-[3-9]" to listOf("low", "high"),
    "grok-4\\.[67]" to listOf("low", "high", "xhigh"),
    "grok-4\\.[35]" to listOf("low", "high"),
    "kimi-k3" to ALL_LEVELS,
    "glm-5\\.[34]" to ALL_LEVELS,
    "glm-5\\.2" to listOf("high", "max"),
    "minimax-(m4|m3\\.1)" to ALL_LEVELS,
).map { (pattern, levels) -> Regex("^$pattern", RegexOption.IGNORE_CASE) to levels }

private fun Preset.levels(model: ModelInfo): List<String> {
    if (!quirks.effort) return emptyList()
    model.efforts?.let { return it }
    if (quirks.effortWhenReasoning && model.reasoning == true && wire(model.id) == null) return ALL_LEVELS
    // Gateways write `vendor/model`.
    val id = model.id.substringAfterLast('/')
    return FAMILIES.firstOrNull { it.first.containsMatchIn(id) }?.second.orEmpty()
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

/** What to send for the picked [effort]. A key set to another format than its provider's own gets nothing. */
fun Target.effort(model: ModelInfo, effort: Effort?): String? {
    val native = model.protocol ?: preset.wire(model.id) ?: preset.protocol
    return if (effort == null || protocol != native) null else preset.wireName(model, effort)
}
