package com.opdcode.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.opdapk.core.designsystem.theme.OpdFontFamily
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * A small Markdown reader for answers: headings, bullet and numbered
 * lists, fenced code and paragraphs.
 * It never fetches anything, so a body can only show its own text.
 */
@Composable
internal fun MarkdownBlock(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { markdownBlocks(text) }
    val cut = remember(text) { text.trimEnd().lineSequence().drop(MAX_MARKDOWN_LINES).any() }
    val codeBackground = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownPart.Heading -> Text(
                    text = inlineMarkdownStyle(block.text, codeBackground),
                    style = if (block.level <= 1) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )

                is MarkdownPart.ListItem -> Row(
                    // Deeper levels stop indenting before a phone runs out of width for the text.
                    modifier = Modifier
                        .padding(start = OpdSpacing.lg * minOf(block.depth, MAX_LIST_INDENT))
                        .semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    Text(text = block.marker, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = inlineMarkdownStyle(block.text, codeBackground),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                }

                MarkdownPart.Rule -> HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                is MarkdownPart.Code -> Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = MaterialTheme.shapes.small,
                ) {
                    // No scroll inside this block: a detail screen is itself a vertical scroll, and
                    // a nested one is measured with an unbounded height and crashes the screen.
                    Text(
                        text = block.text,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily),
                        modifier = Modifier.padding(OpdSpacing.sm),
                    )
                }

                is MarkdownPart.Paragraph -> Text(
                    text = inlineMarkdownStyle(block.text, codeBackground),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (cut) {
            Text(
                text = "Only the first $MAX_MARKDOWN_LINES lines are shown.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Styling for the inline markers a message or an answer can carry: `**bold**`, `*italic*`,
 * `` `code` ``, `[text](url)` and image alt text. It only annotates the string: a link is words on
 * screen, never a click target, and an image is never fetched.
 */
@Composable
private fun inlineMarkdownStyle(text: String, codeBackground: Color): AnnotatedString {
    val codeStyle = SpanStyle(fontFamily = OpdFontFamily, background = codeBackground)
    return buildAnnotatedString {
        text.split('\n').forEachIndexed { index, line ->
            if (index > 0) append('\n')
            appendInlineMarkdown(line, SpanStyle(), codeStyle)
        }
    }
}

private const val INLINE_ESCAPABLE = "*_`[]()\\"
private const val INLINE_MARKERS = "*`![\\"

/** Writes one line with its inline markers applied; a marker never spans two lines. */
private fun AnnotatedString.Builder.appendInlineMarkdown(
    line: String,
    style: SpanStyle,
    codeStyle: SpanStyle,
) {
    var index = 0
    while (index < line.length) {
        val char = line[index]
        when {
            char == '\\' && index + 1 < line.length && line[index + 1] in INLINE_ESCAPABLE -> {
                withStyle(style) { append(line[index + 1]) }
                index += 2
            }

            char == '`' -> {
                val close = line.indexOf('`', index + 1)
                if (close < 0) {
                    withStyle(style) { append(char) }
                    index++
                } else {
                    withStyle(style + codeStyle) { append(line.substring(index + 1, close)) }
                    index = close + 1
                }
            }

            line.startsWith("![", index) -> {
                val labelEnd = line.indexOf("](", index + 2)
                val urlEnd = if (labelEnd < 0) -1 else line.indexOf(')', labelEnd + 2)
                if (labelEnd < 0 || urlEnd < 0) {
                    withStyle(style) { append("![") }
                    index += 2
                } else {
                    // A picture is never loaded: only its alt text reaches the reader.
                    val alt = line.substring(index + 2, labelEnd)
                    if (alt.isNotBlank()) {
                        withStyle(style) {
                            append('[')
                            append(alt)
                            append(']')
                        }
                    }
                    index = urlEnd + 1
                }
            }

            char == '[' -> {
                val labelEnd = line.indexOf("](", index + 1)
                val urlEnd = if (labelEnd < 0) -1 else line.indexOf(')', labelEnd + 2)
                if (labelEnd < 0 || urlEnd < 0) {
                    withStyle(style) { append(char) }
                    index++
                } else {
                    appendMarkdownLink(
                        label = line.substring(index + 1, labelEnd),
                        url = line.substring(labelEnd + 2, urlEnd),
                        style = style,
                    )
                    index = urlEnd + 1
                }
            }

            line.startsWith("**", index) -> {
                val close = line.indexOf("**", index + 2)
                if (close < 0) {
                    withStyle(style) { append("**") }
                    index += 2
                } else {
                    appendInlineMarkdown(
                        line = line.substring(index + 2, close),
                        style = style + SpanStyle(fontWeight = FontWeight.Bold),
                        codeStyle = codeStyle,
                    )
                    index = close + 2
                }
            }

            char == '*' -> {
                val close = findItalicClose(line, index + 1)
                if (close < 0) {
                    withStyle(style) { append(char) }
                    index++
                } else {
                    appendInlineMarkdown(
                        line = line.substring(index + 1, close),
                        style = style + SpanStyle(fontStyle = FontStyle.Italic),
                        codeStyle = codeStyle,
                    )
                    index = close + 1
                }
            }

            else -> {
                var end = index
                while (end < line.length && line[end] !in INLINE_MARKERS) end++
                if (end == index) end++
                withStyle(style) { append(line, index, end) }
                index = end
            }
        }
    }
}

/** The visible words of a link, plus the address only when a browser could open it. */
private fun AnnotatedString.Builder.appendMarkdownLink(label: String, url: String, style: SpanStyle) {
    val trimmedUrl = url.trim()
    val scheme = trimmedUrl.substringBefore(':', missingDelimiterValue = "").lowercase()
    withStyle(style) {
        append(label)
        if (scheme == "http" || scheme == "https") {
            if (label.isNotBlank()) append(' ')
            append('(')
            append(trimmedUrl)
            append(')')
        }
    }
}

/** The closing `*` of a single-asterisk span on this line, or -1 when the marker is unmatched. */
private fun findItalicClose(line: String, start: Int): Int {
    var index = start
    while (index < line.length) {
        if (line[index] == '*') {
            val partOfDouble = (index > 0 && line[index - 1] == '*') ||
                (index + 1 < line.length && line[index + 1] == '*')
            if (!partOfDouble) return index
        }
        index++
    }
    return -1
}

private const val MAX_LIST_INDENT = 3
