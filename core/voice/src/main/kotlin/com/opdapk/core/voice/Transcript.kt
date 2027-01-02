package com.opdapk.core.voice

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What was said so far: words that are final, and the last ones, which can still change. */
class Transcript {
    private val said = mutableListOf<Word>()
    private var open = emptyList<Word>()

    /** Takes in the events of one push. */
    fun take(events: String) {
        for (event in json.decodeFromString<List<Event>>(events)) {
            when (event.type) {
                "commit" -> said += event.words
                "replace" -> {
                    said.clear()
                    said += event.words
                    open = emptyList()
                }
                "partial" -> open = event.open + event.tail
            }
        }
    }

    val text: String
        get() = buildString {
            for (word in said + open) {
                if (isNotEmpty() && !word.join) append(' ')
                append(word.text)
            }
        }.trim()

    @Serializable
    private class Event(val type: String, val words: List<Word> = emptyList(), val open: List<Word> = emptyList(), val tail: List<Word> = emptyList())

    @Serializable
    private class Word(val text: String, val join: Boolean = false)

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** Puts [said] behind what the field already holds. */
internal fun continued(before: String, said: String): String = when {
    said.isEmpty() -> before
    before.isEmpty() || before.last().isWhitespace() -> before + said
    else -> "$before $said"
}

/**
 * Tells a field's own echo from a change by the person. What is written comes back a moment later,
 * and several texts can be on their way at once.
 */
internal class Echo(start: String) {
    private val coming = ArrayDeque(listOf(start))

    fun wrote(text: String) {
        if (coming.last() != text) coming += text
    }

    /** False when [text] did not come from here. */
    fun saw(text: String): Boolean {
        val at = coming.indexOf(text)
        if (at < 0) return false
        repeat(at) { coming.removeFirst() }
        return true
    }
}
