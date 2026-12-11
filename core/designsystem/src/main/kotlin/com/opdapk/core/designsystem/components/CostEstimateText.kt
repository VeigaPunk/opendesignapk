package com.opdapk.core.designsystem.components

import com.opdapk.core.model.CostEstimate

/**
 * Honest text for a gateway [CostEstimate]. `fixed` renders the published amount, `range` always
 * renders both bounds when the gateway published them, and `unknown` (or a fixed estimate without
 * an amount) yields nothing — a missing estimate is never formatted as zero.
 */
object CostEstimateText {
    const val UNAVAILABLE = "Estimate unavailable"

    /** The amount or range, or null when no honest number exists. Never `"$0.00"` for "unknown". */
    fun amount(estimate: CostEstimate?): String? {
        if (estimate == null || !estimate.isKnown) return null
        return when (estimate.kind) {
            "fixed" -> estimate.label()
            "range" -> when {
                // Both published bounds stay visible; `label()` already renders them as a range.
                estimate.min != null && estimate.max != null -> estimate.label()
                estimate.min != null -> estimate.label()?.plus(" (upper bound not published)")
                estimate.max != null -> estimate.label()?.plus(" (lower bound not published)")
                else -> null
            }
            else -> null
        }
    }

    /** A short line that keeps a catalogue range distinct from a firm quote. */
    fun provenance(estimate: CostEstimate?): String? {
        if (amount(estimate) == null) return null
        return when (estimate?.kind) {
            "fixed" -> "Published amount."
            "range" -> "Published range, not a quote."
            else -> null
        }
    }
}
