package com.opdcode.engine.usage

import kotlinx.serialization.Serializable

/** One allowance that fills up and starts again, such as five hours or a month. */
@Serializable
data class UsageWindow(
    val name: String,
    /** 0 is untouched, 1 is all used; null when the provider only gives amounts. */
    val used: Double? = null,
    /** The amounts behind it, such as `$3.10 of $20`. */
    val detail: String? = null,
    val resetsAt: Long? = null,
)

/** A plain number the provider reports, such as credit left. */
@Serializable
data class UsageFact(val name: String, val value: String)

/** What a provider itself says a key has used. Nothing in here is worked out or guessed by the app. */
@Serializable
data class UsageReport(
    val plan: String? = null,
    val windows: List<UsageWindow> = emptyList(),
    val facts: List<UsageFact> = emptyList(),
    val fetchedAt: Long = 0,
) {
    val isEmpty: Boolean get() = plan == null && windows.isEmpty() && facts.isEmpty()
}
