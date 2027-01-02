package com.opdcode.own

/** Finds in what a build printed the few lines that say why it failed. */
object BuildLog {
    private const val LIMIT = 8_000
    private val TIME = Regex("^\\uFEFF?\\d{4}-\\d\\d-\\d\\dT[\\d:.]+Z ?")
    private val COLOUR = Regex("\\u001B\\[[0-9;]*[A-Za-z]")
    private val MACHINE = Regex("(file://)?/home/runner/work/[^/\\s]+/[^/\\s]+/")

    fun problems(log: String): String {
        val lines = log.lineSequence().map { MACHINE.replace(COLOUR.replace(TIME.replace(it, ""), ""), "").trimEnd() }.toList()
        val found = LinkedHashSet<String>()
        // How many of the lines after this one belong to it.
        var more = 0
        for (line in lines) {
            val follow = when {
                line.startsWith("e: ") || line.startsWith("##[error]") -> 0
                line.startsWith("* What went wrong") -> 10
                line.endsWith(" FAILED") && !line.startsWith("> Task") -> 4
                line.contains(": error: ") || line.startsWith("ERROR: ") -> 3
                else -> null
            }
            if (follow != null) more = maxOf(more, follow) else if (more > 0) more-- else continue
            if (line.isNotBlank() && !line.startsWith("* Try") && !line.startsWith("> Run with")) found += line.take(600)
        }
        val text = (if (found.isEmpty()) lines.filter { it.isNotBlank() }.takeLast(60) else found.toList()).joinToString("\n")
        return if (text.length <= LIMIT) text else text.take(LIMIT) + "\n[… more of the same left out]"
    }
}
