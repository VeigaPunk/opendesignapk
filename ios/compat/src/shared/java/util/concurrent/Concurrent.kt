package java.util.concurrent

enum class TimeUnit(private val millis: Long) {
    MILLISECONDS(1), SECONDS(1_000), MINUTES(60_000), HOURS(3_600_000), DAYS(86_400_000);

    fun toMillis(amount: Long): Long = amount * millis
}
