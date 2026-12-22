package com.opdapk.core.designsystem.schema

import kotlin.math.roundToLong

/** Arithmetic of the plus and minus buttons, kept apart from Compose so it can be tested. */
object SchemaSteps {

    /**
     * The value after one press. A field that holds nothing yet starts at its published minimum:
     * the first press must not skip it.
     */
    fun next(field: NumberField, current: Double?, up: Boolean): Double {
        if (current == null && field.minimum != null) return field.minimum
        val base = current ?: 0.0
        val moved = if (up) base + field.step else base - field.step
        return clamp(snapToStep(moved, field.minimum ?: base, field.step, field.integer), field.minimum, field.maximum)
    }

    /** False when a press could not change anything, because the value is already at that end. */
    fun canMove(field: NumberField, current: Double?, up: Boolean): Boolean = when {
        current == null -> true
        up -> field.maximum == null || current < field.maximum
        else -> field.minimum == null || current > field.minimum
    }

    /** "1 to 10" for a range a person can use; null when a bound is missing or only technical. */
    fun rangeHint(field: NumberField): String? {
        val minimum = field.minimum ?: return null
        val maximum = field.maximum ?: return null
        if (maximum <= minimum || maximum > READABLE_BOUND || minimum < -READABLE_BOUND) return null
        return "${visibleNumber(minimum, field.integer)} to ${visibleNumber(maximum, field.integer)}"
    }

    private const val READABLE_BOUND = 1_000_000.0
}

internal fun snapNumber(value: Double, integer: Boolean): Double =
    if (integer) value.roundToLong().toDouble() else (value * 1000.0).roundToLong() / 1000.0

/** Snap a value onto [step] counted from [minimum], keeping integer values exact. */
internal fun snapToStep(value: Double, minimum: Double, step: Double, integer: Boolean): Double {
    if (step <= 0.0) return snapNumber(value, integer)
    val steps = ((value - minimum) / step).roundToLong()
    val snapped = minimum + steps * step
    return if (integer) snapped.roundToLong().toDouble() else snapNumber(snapped, integer)
}

private fun clamp(value: Double, minimum: Double?, maximum: Double?): Double {
    var result = value
    if (minimum != null && result < minimum) result = minimum
    if (maximum != null && result > maximum) result = maximum
    return result
}

internal fun visibleNumber(value: Double, integer: Boolean): String {
    if (integer) return value.roundToLong().toString()
    val snapped = snapNumber(value, integer)
    return if (snapped % 1.0 == 0.0) snapped.toLong().toString() else snapped.toString()
}
