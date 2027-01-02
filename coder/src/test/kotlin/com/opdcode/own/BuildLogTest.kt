package com.opdcode.own

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildLogTest {
    @Test fun `the lines that say why are kept and the rest is not`() {
        val log = """
            2027-01-02T03:04:05.1234567Z Downloading everything
            2027-01-02T03:04:05.1234567Z > Task :coder:testDebugUnitTest
            2027-01-02T03:04:05.1234567Z ScreensTest > the bar is there FAILED
            2027-01-02T03:04:05.1234567Z     java.lang.AssertionError at ScreensTest.kt:12
            2027-01-02T03:04:05.1234567Z
            2027-01-02T03:04:05.1234567Z 251 tests completed, 1 failed
            2027-01-02T03:04:05.1234567Z * What went wrong:
            2027-01-02T03:04:05.1234567Z Execution failed for task ':coder:testDebugUnitTest'.
            2027-01-02T03:04:05.1234567Z ##[error]Process completed with exit code 1.
        """.trimIndent()
        assertEquals(
            listOf(
                "ScreensTest > the bar is there FAILED", "    java.lang.AssertionError at ScreensTest.kt:12", "251 tests completed, 1 failed", "* What went wrong:",
                "Execution failed for task ':coder:testDebugUnitTest'.", "##[error]Process completed with exit code 1.",
            ),
            BuildLog.problems(log).lines(),
        )
    }

    @Test fun `without a known line the end of the log is given`() {
        val text = BuildLog.problems((1..500).joinToString("\n") { "line $it" })
        assertEquals("line 500", text.lines().last())
        assertEquals(60, text.lines().size)
    }

    @Test fun `a flood of errors is cut`() {
        val text = BuildLog.problems((1..2_000).joinToString("\n") { "e: coder/App.kt:$it:1 Unresolved reference" })
        assertTrue(text.length < 8_100 && text.endsWith("left out]"))
    }

    @Test fun `only the source of this app is kept`() {
        listOf("coder/src/main/AndroidManifest.xml", "core/connect/build.gradle.kts", "gradle/libs.versions.toml", "NOTICE").forEach { assertTrue(it, OwnSource.keeps(it)) }
        listOf("app/build.gradle.kts", "coder/src/main/assets/od/catalogue.json", ".github/workflows/own-code.yml", "core/network/x.kt", "index.html").forEach { assertTrue(it, !OwnSource.keeps(it)) }
    }

    @Test fun `every module this app is built from comes with the source`() {
        fun uses(module: String): Set<String> = Regex("project\\(\":([a-z:]+)\"\\)").findAll(File("../$module/build.gradle.kts").readText())
            .map { it.groupValues[1].replace(':', '/') }.toSet()
        val all = mutableSetOf("coder")
        while (all.addAll(all.flatMap(::uses))) Unit
        assertTrue("$all", "core/voice" in all)
        all.forEach { assertTrue(it, OwnSource.keeps("$it/build.gradle.kts")) }
    }
}
