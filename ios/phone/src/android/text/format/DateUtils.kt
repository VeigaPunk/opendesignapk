package android.text.format

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object DateUtils {
    const val SECOND_IN_MILLIS = 1000L
    const val MINUTE_IN_MILLIS = 60 * SECOND_IN_MILLIS
    const val HOUR_IN_MILLIS = 60 * MINUTE_IN_MILLIS
    const val DAY_IN_MILLIS = 24 * HOUR_IN_MILLIS

    /** Android's wording: "5 minutes ago", "In 2 hours", "Yesterday", and a date after a week. */
    fun getRelativeTimeSpanString(time: Long, now: Long, @Suppress("UNUSED_PARAMETER") finest: Long): String {
        val past = now >= time
        val far = if (past) now - time else time - now
        fun span(count: Long, unit: String) = "$count $unit${if (count == 1L) "" else "s"}".let { if (past) "$it ago" else "In $it" }
        return when {
            far < HOUR_IN_MILLIS -> span(far / MINUTE_IN_MILLIS, "minute")
            far < DAY_IN_MILLIS -> span(far / HOUR_IN_MILLIS, "hour")
            far < 2 * DAY_IN_MILLIS -> if (past) "Yesterday" else "Tomorrow"
            far < 7 * DAY_IN_MILLIS -> span(far / DAY_IN_MILLIS, "day")
            else -> DateTimeFormatter.ofPattern("MMM d").format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))
        }
    }
}
