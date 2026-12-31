package com.opdcode.engine.provider

import kotlinx.serialization.Serializable

/** How long a model may think before it answers. Nothing is sent until the person picks one. */
@Serializable
enum class Effort(val label: String, val note: String, val wire: String) {
    LOW("Low", "Quick and cheap, for small changes", "low"),
    HIGH("High", "Thinks well, for most work", "high"),
    MAX("Max", "Thinks the longest, for the best result", "max"),
}

/** True where the provider takes an effort for [model]: its Chat Completions, and a model that is known to reason. */
fun Preset.takesEffort(model: ModelInfo): Boolean =
    quirks.effort && model.reasoning == true && (model.protocol ?: wire(model.id) ?: protocol) == Protocol.CHAT
