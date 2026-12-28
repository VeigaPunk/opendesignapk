package java.math

/** The shortest decimal that reads back as the same [Double], without an exponent. */
class BigDecimal internal constructor(private val text: String) {
    fun stripTrailingZeros() = if ('.' in text) BigDecimal(text.trimEnd('0').trimEnd('.')) else this
    fun toPlainString(): String = text

    companion object {
        internal fun of(value: Double): BigDecimal {
            val (digits, power) = value.toString().split('E').let { it[0] to (it.getOrNull(1)?.toInt() ?: 0) }
            val sign = if (digits.startsWith('-')) "-" else ""
            val (whole, part) = digits.removePrefix("-").split('.').let { it[0] to it.getOrElse(1) { "" } }
            val all = whole + part
            val point = whole.length + power
            val plain = when {
                point <= 0 -> "0." + "0".repeat(-point) + all
                point >= all.length -> all + "0".repeat(point - all.length)
                else -> all.take(point) + "." + all.drop(point)
            }
            return BigDecimal(sign + plain)
        }
    }
}
