package com.opdcode.engine.protocol

/**
 * Separates `<think>…</think>` from the answer for open models that write their reasoning into the
 * text. A tag can be split over any number of chunks, so an unfinished one is held back.
 */
internal class ThinkTags {
    private val held = StringBuilder()
    private var inside = false
    private var decided = false

    fun feed(delta: String): List<ChatEvent> {
        held.append(delta)
        val out = mutableListOf<ChatEvent>()
        while (held.isNotEmpty()) {
            // Reasoning only ever opens an answer. Later the same letters are just text about HTML.
            if (!inside && decided) {
                out += ChatEvent.Text(take(held.length))
                break
            }
            if (!inside) {
                val start = held.toString().trimStart()
                if (start.length < OPEN.length && OPEN.startsWith(start)) break
                if (start.startsWith(OPEN)) {
                    take(held.indexOf(OPEN) + OPEN.length)
                    inside = true
                } else {
                    decided = true
                }
                continue
            }
            val end = held.indexOf(CLOSE)
            if (end >= 0) {
                if (end > 0) out += ChatEvent.Reasoning(take(end))
                take(CLOSE.length)
                while (held.isNotEmpty() && held[0] == '\n') take(1)
                inside = false
                decided = true
            } else {
                val safe = held.length - partialTail(held, CLOSE)
                if (safe > 0) out += ChatEvent.Reasoning(take(safe))
                break
            }
        }
        return out
    }

    fun flush(): List<ChatEvent> {
        if (held.isEmpty()) return emptyList()
        val rest = take(held.length)
        return listOf(if (inside) ChatEvent.Reasoning(rest) else ChatEvent.Text(rest))
    }

    private fun take(count: Int): String = held.substring(0, count).also { held.delete(0, count) }

    /** How many characters at the end of [text] could still become [tag]. */
    private fun partialTail(text: CharSequence, tag: String): Int =
        (minOf(tag.length - 1, text.length) downTo 1).firstOrNull { text.endsWith(tag.substring(0, it)) } ?: 0

    private companion object {
        const val OPEN = "<think>"
        const val CLOSE = "</think>"
    }
}
