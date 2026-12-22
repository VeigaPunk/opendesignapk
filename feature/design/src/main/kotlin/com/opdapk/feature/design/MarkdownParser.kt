package com.opdapk.feature.design

/** Longer bodies are cut here, and [MarkdownBlock] says so: every block is laid out at once. */
internal const val MAX_MARKDOWN_LINES = 400

internal sealed interface MarkdownPart {
    data class Heading(val level: Int, val text: String) : MarkdownPart

    /** One list entry. [marker] is what the reader sees ("•", "3."), [depth] is 0 for the outer list. */
    data class ListItem(val marker: String, val depth: Int, val text: String) : MarkdownPart
    data class Code(val text: String) : MarkdownPart
    data class Paragraph(val text: String) : MarkdownPart
    data object Rule : MarkdownPart
}

// Three digits at most, so a sentence that wraps onto "2026. " stays a sentence.
private val LIST_ITEM = Regex("""^(\s*)([-*+]|\d{1,3}[.)])\s+(\S.*)$""")
private val RULE = Regex("""^ {0,3}([-*_])(?:\s*\1){2,}$""")
private const val NESTING_INDENT = 2

/** Splits a body into the blocks [MarkdownBlock] draws. Unknown syntax stays readable as text. */
internal fun markdownBlocks(text: String): List<MarkdownPart> = MarkdownReader().read(text)

private class MarkdownReader {
    private class Level(val indent: Int, val ordered: Boolean)

    private val out = mutableListOf<MarkdownPart>()
    private val paragraph = StringBuilder()
    private val code = StringBuilder()
    private val item = StringBuilder()
    private var marker: String? = null
    private var blankAfterItem = false
    private var fenceIndent = -1

    /** The lists that are open around the current line, outermost first. */
    private val levels = mutableListOf<Level>()

    fun read(text: String): List<MarkdownPart> {
        text.lineSequence().take(MAX_MARKDOWN_LINES).forEach { line(it.trimEnd().replace("\t", "    ")) }
        if (fenceIndent >= 0) flushCode()
        flush()
        return out
    }

    private fun line(line: String) {
        val indent = line.length - line.trimStart().length
        if (line.trimStart().startsWith("```")) {
            if (fenceIndent >= 0) {
                flushCode()
                fenceIndent = -1
            } else {
                flush()
                if (indent == 0) levels.clear()
                fenceIndent = indent
            }
            return
        }
        if (fenceIndent >= 0) {
            if (code.isNotEmpty()) code.append('\n')
            // A fence inside a list item is indented with it; that indent is not part of the code.
            code.append(line.drop(minOf(indent, fenceIndent)))
            return
        }
        val entry = LIST_ITEM.matchEntire(line)
        when {
            line.isBlank() -> {
                flushParagraph()
                if (marker != null) blankAfterItem = true
            }

            line.startsWith("#") -> {
                flush()
                levels.clear()
                val level = line.takeWhile { it == '#' }.length
                out += MarkdownPart.Heading(level, line.drop(level).trim())
            }

            RULE.matches(line) -> {
                flush()
                levels.clear()
                out += MarkdownPart.Rule
            }

            entry != null && startsItem(entry.groupValues[2]) -> {
                flush()
                openLevel(indent, ordered = entry.groupValues[2][0].isDigit())
                marker = entry.groupValues[2].takeIf { it[0].isDigit() } ?: "•"
                item.append(entry.groupValues[3])
            }

            marker != null && continuesItem(line, indent) -> {
                item.append(if (blankAfterItem) '\n' else ' ').append(line.trim())
                blankAfterItem = false
            }

            else -> {
                flushItem()
                if (indent == 0) levels.clear()
                if (paragraph.isNotEmpty()) paragraph.append(' ')
                paragraph.append(line.trim())
            }
        }
    }

    /**
     * A number in the middle of running text is only a list when it is 1 or a numbered list is
     * already open; otherwise "…we sold\n12. Then…" would turn a sentence into an entry.
     */
    private fun startsItem(mark: String): Boolean {
        val inText = paragraph.isNotEmpty() || (marker != null && !blankAfterItem)
        return !inText || !mark[0].isDigit() || mark.dropLast(1).toInt() == 1 || levels.any { it.ordered }
    }

    private fun continuesItem(line: String, indent: Int): Boolean = if (blankAfterItem) {
        indent >= levels.last().indent + NESTING_INDENT
    } else {
        line.trimStart().first() !in ">|"
    }

    private fun openLevel(indent: Int, ordered: Boolean) {
        while (levels.isNotEmpty() && indent < levels.last().indent) levels.removeAt(levels.lastIndex)
        if (levels.isEmpty() || indent >= levels.last().indent + NESTING_INDENT) {
            levels += Level(indent, ordered)
        } else {
            levels[levels.lastIndex] = Level(levels.last().indent, ordered)
        }
    }

    private fun flush() {
        flushParagraph()
        flushItem()
    }

    private fun flushParagraph() {
        val value = paragraph.toString().trim()
        if (value.isNotEmpty()) out += MarkdownPart.Paragraph(value)
        paragraph.setLength(0)
    }

    private fun flushItem() {
        marker?.let { out += MarkdownPart.ListItem(it, levels.size - 1, item.toString()) }
        marker = null
        item.setLength(0)
        blankAfterItem = false
    }

    private fun flushCode() {
        val value = code.toString().trimEnd()
        if (value.isNotEmpty()) out += MarkdownPart.Code(value)
        code.setLength(0)
    }
}
