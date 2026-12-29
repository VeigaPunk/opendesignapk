package java.time.temporal

import java.time.LocalDate
import kotlinx.datetime.daysUntil

enum class ChronoUnit {
    DAYS;

    fun between(from: LocalDate, to: LocalDate): Long = from.date.daysUntil(to.date).toLong()
}
