package com.opdapk.licenses

import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * `NOTICE` is the hand-maintained copy of what the licence screen shows. It is not packed into the
 * APK, so nothing else fails when it drifts: these checks compare it against [Licenses.entries]
 * row by row and against the bundled licence texts byte by byte.
 */
class NoticeTest {

    private val notice: File = File("../NOTICE")

    @Test
    fun noticeRowsMatchTheLicenceList() {
        val lines = noticeLines()
        val android = lines.indexOf(ANDROID_HEADING)
        val texts = lines.indexOf(TEXTS_HEADING)
        assertTrue("NOTICE has no `$ANDROID_HEADING` heading", android >= 0)
        assertTrue("NOTICE has no `$TEXTS_HEADING` heading", texts >= 0)
        assertTrue("`$ANDROID_HEADING` must come before `$TEXTS_HEADING`", android < texts)

        val rows = lines.subList(android + 1, texts)
            .map { it.trim() }
            .filter { it.startsWith("|") }
            .map { it.removePrefix("|").removeSuffix("|").split("|").map { cell -> cell.trim() } }
            .filterNot { cells -> cells.firstOrNull() == "Component" }
            .filterNot { cells -> cells.isSeparator() }

        rows.forEach { cells ->
            assertTrue(
                "NOTICE row must have 4 cells, found ${cells.size}: | ${cells.joinToString(" | ")} |",
                cells.size == 4,
            )
        }

        val noticeRows = rows.map { cells -> "| ${cells.joinToString(" | ")} |" }
        val expected = Licenses.entries.map { entry ->
            val ships = when {
                entry.aliasOnly -> "alias module, no code"
                entry.shipsIn != null -> "`${entry.shipsIn}`" + (entry.note?.let { "; $it" } ?: "")
                else -> entry.note ?: "APK classes"
            }
            "| ${entry.name} | ${entry.version} | ${entry.license} | $ships |"
        }

        val firstDifference = expected.indices
            .firstOrNull { noticeRows.getOrNull(it) != expected[it] }
            ?: expected.size.takeIf { noticeRows.size > expected.size }
        if (noticeRows.size != expected.size || firstDifference != null)
            fail(rowDriftMessage(expected, noticeRows, rows.map { it[0] }, firstDifference))
    }

    @Test
    fun noticeLicenceTextsAreTheBundledBytes() {
        val lines = noticeLines()
        FENCED_TEXTS.forEach { (heading, assetPath) ->
            val headingIndex = lines.indexOf(heading)
            assertTrue("NOTICE has no `$heading` heading", headingIndex >= 0)
            val open = (headingIndex + 1 until lines.size).firstOrNull { lines[it] == "```text" }
            assertNotNull("`$heading` is not followed by a ```text fence", open)
            val close = (open!! + 1 until lines.size).firstOrNull { lines[it] == "```" }
            assertNotNull("the ```text block under `$heading` is never closed", close)
            val block = lines.subList(open + 1, close!!).joinToString("\n") + "\n"

            val asset = File(assetPath)
            assertTrue("missing bundled licence text $asset", asset.isFile)
            val bundled = asset.readText()
            if (block != bundled && block != bundled + "\n")
                fail(blockDriftMessage(heading, asset, block, bundled))
        }
    }

    /** Gradle runs `:app` unit tests with the module directory as the working directory. */
    private fun noticeLines(): List<String> {
        assumeTrue(
            "NOTICE is read from the repository root; skipped when :app is built outside the " +
                "repository (expected $notice)",
            notice.isFile,
        )
        return notice.readText().split("\n")
    }

    private fun List<String>.isSeparator(): Boolean =
        isNotEmpty() && all { cell -> cell.isNotEmpty() && cell.all { it == '-' || it == ':' } }

    private fun rowDriftMessage(
        expected: List<String>, actual: List<String>, noticeNames: List<String>, firstDifference: Int?,
    ): String = buildString {
        append("NOTICE's Android table has ${actual.size} rows; Licenses.entries has ${expected.size}")
        if (firstDifference != null) {
            append("\nfirst differing row $firstDifference:")
            append("\n  NOTICE:   ${actual.getOrElse(firstDifference) { "<no row>" }}")
            append("\n  expected: ${expected.getOrElse(firstDifference) { "<no row>" }}")
        }
        val entryNames = Licenses.entries.map { it.name }.toSet()
        append("\nnames only in NOTICE: ${noticeNames.toSet() - entryNames}")
        append("\nnames only in Licenses.entries: ${entryNames - noticeNames.toSet()}")
    }

    private fun blockDriftMessage(heading: String, asset: File, block: String, bundled: String): String {
        val blockLines = block.split("\n")
        val assetLines = bundled.split("\n")
        val firstDifference = (0 until maxOf(blockLines.size, assetLines.size))
            .first { blockLines.getOrNull(it) != assetLines.getOrNull(it) }
        val blockBytes = block.toByteArray(Charsets.UTF_8).size
        val assetBytes = bundled.toByteArray(Charsets.UTF_8).size
        return buildString {
            append("`$heading`: the fenced NOTICE block differs from $asset")
            append("\n  NOTICE block $blockBytes bytes, asset $assetBytes bytes")
            append("\n  first differing line $firstDifference:")
            append("\n    NOTICE: ${blockLines.getOrNull(firstDifference) ?: "<no line>"}")
            append("\n    asset:  ${assetLines.getOrNull(firstDifference) ?: "<no line>"}")
        }
    }

    private companion object {
        const val ANDROID_HEADING = "## Android app"
        const val TEXTS_HEADING = "## Licence texts"

        /** NOTICE heading to the asset it reproduces, in the order the file presents them. */
        val FENCED_TEXTS = listOf(
            "### Apache License 2.0" to "src/main/assets/licenses/apache-2.0.txt",
            "### MIT License (Checker Framework qualifiers)" to
                "src/main/assets/licenses/checker-framework-mit.txt",
            "### BSD 3-Clause License (Protocol Buffers runtime, as shaded into AndroidX DataStore)" to
                "src/main/assets/licenses/bsd-3-clause.txt",
            "### Notices for Eclipse Jakarta Dependency Injection" to
                "src/main/assets/licenses/jakarta-inject-notice.md",
            "### SIL Open Font License 1.1 (JetBrains Mono Nerd Font Mono NL)" to
                "src/main/assets/licenses/ofl-1.1.txt",
        )
    }
}
