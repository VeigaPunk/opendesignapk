package com.opdapk.feature.design

import com.opdapk.feature.design.MarkdownPart.Code
import com.opdapk.feature.design.MarkdownPart.Heading
import com.opdapk.feature.design.MarkdownPart.ListItem
import com.opdapk.feature.design.MarkdownPart.Paragraph
import com.opdapk.feature.design.MarkdownPart.Rule
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownParserTest {

    private fun check(text: String, vararg expected: MarkdownPart) =
        assertEquals(expected.toList(), markdownBlocks(text))

    @Test
    fun `a numbered list keeps one entry per line`() = check(
        "I drafted **six slides:**\n\n1. Title\n2. The table\n3. How a round works\n\nOpen `index.html`.",
        Paragraph("I drafted **six slides:**"),
        ListItem("1.", 0, "Title"),
        ListItem("2.", 0, "The table"),
        ListItem("3.", 0, "How a round works"),
        Paragraph("Open `index.html`."),
    )

    @Test
    fun `a list may follow a paragraph without a blank line`() {
        check("Slides:\n1. Title\n2. Table", Paragraph("Slides:"), ListItem("1.", 0, "Title"), ListItem("2.", 0, "Table"))
        check("Slides:\n- Title\n* Table", Paragraph("Slides:"), ListItem("•", 0, "Title"), ListItem("•", 0, "Table"))
    }

    @Test
    fun `numbers are shown as written`() = check(
        "3) Third\n4) Fourth\n10) Tenth",
        ListItem("3)", 0, "Third"),
        ListItem("4)", 0, "Fourth"),
        ListItem("10)", 0, "Tenth"),
    )

    @Test
    fun `nested lists keep their depth and return to the outer list`() = check(
        "1. One\n   - a\n     - deep\n   - b\n2. Two\n- x\n\t1. y",
        ListItem("1.", 0, "One"),
        ListItem("•", 1, "a"),
        ListItem("•", 2, "deep"),
        ListItem("•", 1, "b"),
        ListItem("2.", 0, "Two"),
        ListItem("•", 0, "x"),
        ListItem("1.", 1, "y"),
    )

    @Test
    fun `one stray space does not nest an entry`() =
        check("- a\n - b", ListItem("•", 0, "a"), ListItem("•", 0, "b"))

    @Test
    fun `a wrapped entry stays one entry`() = check(
        "1. A long entry\n   that wraps\nlazily\n2. Next\n\n   Second paragraph\n\nAfter",
        ListItem("1.", 0, "A long entry that wraps lazily"),
        ListItem("2.", 0, "Next\nSecond paragraph"),
        Paragraph("After"),
    )

    @Test
    fun `blank lines between entries do not end the list`() =
        check("1. a\n\n2. b\n\n\n3. c", ListItem("1.", 0, "a"), ListItem("2.", 0, "b"), ListItem("3.", 0, "c"))

    @Test
    fun `a year at the start of a line is text`() {
        check("2026. That was the year.", Paragraph("2026. That was the year."))
        check("It shipped in\n2026. Then it grew.", Paragraph("It shipped in 2026. Then it grew."))
        check("1. It shipped in\n2026. Then it grew.", ListItem("1.", 0, "It shipped in 2026. Then it grew."))
    }

    @Test
    fun `a number that wraps to a new line is text`() {
        check("We sold\n12. Then we stopped.", Paragraph("We sold 12. Then we stopped."))
        check("- We sold\n12. Then we stopped.", ListItem("•", 0, "We sold 12. Then we stopped."))
        check("1.5 times\n1.Title", Paragraph("1.5 times 1.Title"))
    }

    @Test
    fun `code inside an entry keeps the list open`() = check(
        "1. Run\n   ```sh\n   a\n     b\n   ```\n2. Done",
        ListItem("1.", 0, "Run"),
        Code("a\n  b"),
        ListItem("2.", 0, "Done"),
    )

    @Test
    fun `list markers inside code stay code`() =
        check("```\n1. a\n- b\n# c", Code("1. a\n- b\n# c"))

    @Test
    fun `headings and rules end a list`() = check(
        "- a\n---\n- b\n## Next\n* * *",
        ListItem("•", 0, "a"),
        Rule,
        ListItem("•", 0, "b"),
        Heading(2, "Next"),
        Rule,
    )

    @Test
    fun `bold text at the start of a line is not a bullet`() =
        check("**Bold** start\n*soft* end", Paragraph("**Bold** start *soft* end"))
}
