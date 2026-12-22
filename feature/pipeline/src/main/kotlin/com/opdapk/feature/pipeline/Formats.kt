package com.opdapk.feature.pipeline

import kotlin.math.abs
import kotlin.math.roundToLong

/** `m:ss`, or `h:mm:ss` past an hour. A null duration reads as an em dash, never as zero. */
internal fun formatDuration(seconds: Double?): String {
    val value = seconds ?: return "—"
    if (!value.isFinite() || value < 0) return "—"
    val total = value.roundToLong()
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, secs) else "%d:%02d".format(minutes, secs)
}

/** A platform's length limit: whole hours are words, because "24:00:00" reads like a time of day. */
internal fun formatDurationLimit(seconds: Double): String {
    val total = if (seconds.isFinite()) seconds.roundToLong() else 0
    return when {
        total <= 0 || total % 3600 != 0L -> formatDuration(seconds)
        total == 3600L -> "1 hour"
        else -> "${total / 3600} hours"
    }
}

/** Seconds with one decimal, for a value a reader compares against a limit. */
internal fun formatSeconds(seconds: Double?): String {
    val value = seconds ?: return "—"
    if (!value.isFinite()) return "—"
    return "%.1f s".format(value)
}

/** Decimal KB/MB/GB, on the asset store's own scale; a round value drops its ".0". */
internal fun formatBytes(bytes: Long?): String {
    val value = bytes ?: return "—"
    if (value < 0) return "—"
    return when {
        value >= 1_000_000_000L -> "${oneDecimal(value / 1_000_000_000.0)} GB"
        value >= 1_000_000L -> "${oneDecimal(value / 1_000_000.0)} MB"
        value >= 1_000L -> "%.0f KB".format(value / 1_000.0)
        else -> "$value B"
    }
}

private fun oneDecimal(value: Double): String {
    val tenths = (value * 10).roundToLong()
    return if (tenths % 10 == 0L) "${tenths / 10}" else "%.1f".format(value)
}

/** A signed loudness value with the true minus sign, so a negative number is not a hyphen. */
internal fun formatDb(value: Double?, unit: String): String {
    if (value == null || !value.isFinite()) return "—"
    val text = "%.1f".format(abs(value))
    return if (value < 0) "−$text $unit" else "$text $unit"
}

/** `6656 kbit/s` from bits per second. */
internal fun formatBitRate(bitsPerSecond: Long?): String {
    val value = bitsPerSecond ?: return "—"
    if (value < 0) return "—"
    return when {
        value >= 1_000_000L -> "%.1f Mbit/s".format(value / 1_000_000.0)
        else -> "${(value / 1000.0).roundToLong()} kbit/s"
    }
}

/** `24 fps` from an ffprobe `num/den` rate; the raw string when it does not parse. */
internal fun formatFrameRate(raw: String?): String {
    val value = raw?.takeIf { it.isNotBlank() } ?: return "—"
    val parts = value.split('/')
    if (parts.size != 2) return value
    val numerator = parts[0].trim().toDoubleOrNull() ?: return value
    val denominator = parts[1].trim().toDoubleOrNull() ?: return value
    if (denominator == 0.0) return value
    val fps = numerator / denominator
    if (!fps.isFinite()) return value
    return if (fps % 1.0 == 0.0) "${fps.toInt()} fps" else "%.2f fps".format(fps)
}

/** `48 kHz` from a sample rate in Hz. */
internal fun formatSampleRate(hertz: Long?): String {
    val value = hertz ?: return "—"
    if (value <= 0) return "—"
    val khz = value / 1000.0
    return if (khz % 1.0 == 0.0) "${khz.toInt()} kHz" else "%.1f kHz".format(khz)
}

/** `1 asset` / `3 assets`. */
internal fun plural(count: Int, singular: String, plural: String = singular + "s"): String =
    if (count == 1) "1 $singular" else "$count $plural"
