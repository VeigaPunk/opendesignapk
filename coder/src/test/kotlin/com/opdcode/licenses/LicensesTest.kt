package com.opdcode.licenses

import com.opdcode.engine.agent.bundledCatalogue
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The licence screen has to match what the APK ships: the modules come from the build itself. */
class LicensesTest {
    private val resolved = File(System.getProperty("opdcode.licences.runtimeClasspath")!!).readLines().filter { it.isNotBlank() }
        .associate { it.substringBeforeLast(':') to it.substringAfterLast(':') }

    @Test fun `every shipped module has a row with its version, and no row claims more`() {
        assertTrue(resolved.size > 30)
        val listed = Licenses.entries.flatMap { entry -> entry.artifacts.map { it to entry.version } }
        assertEquals("a module is listed once", listed.size, listed.toMap().size)
        assertEquals(resolved, listed.toMap().toSortedMap())
    }

    @Test fun `rows are complete, grouped and point to a web page`() {
        assertEquals(Licenses.entries.map { it.group }, Licenses.entries.map { it.group }.sortedBy { it.ordinal })
        Licenses.entries.forEach { entry ->
            assertTrue(entry.name, entry.url.startsWith("https://"))
            assertTrue(entry.name, entry.artifacts.isNotEmpty() || !entry.shipsIn.isNullOrBlank())
            assertTrue(entry.name, entry.license in setOf("Apache-2.0", "MIT", "OFL-1.1"))
        }
    }

    @Test fun `every origin of the design content is credited and its licence text ships`() {
        val rows = Licenses.entries.filter { it.group == LicenseGroup.CONTENT }
        val index = bundledCatalogue.index
        (index.systems.map { it.origin } + index.templates.map { it.origin }).toSet().forEach { origin ->
            val name = origin.substringBefore(" (").substringAfterLast('/')
            assertTrue("$origin has no row", rows.any { it.name == name })
        }
        Licenses.licenceTexts.forEach { assertTrue(it.assetPath, File("src/main/assets/${it.assetPath}").length() > 500) }
        val mit = File("src/main/assets/licenses/design-content-mit.txt").readText()
        rows.filter { it.license == "MIT" }.forEach { assertTrue(it.name, it.url.removePrefix("https://github.com/") in mit) }
    }

    @Test fun `the row of GitHub's tool names the version that is built`() {
        val built = File("../tools/gh/build.sh").readLines().single { it.startsWith("VERSION=") }.substringAfter('=')
        assertEquals(built, Licenses.entries.single { it.name == "GitHub CLI" }.version)
    }

    @Test fun `the rows of the speech recognition name what is built`() {
        val script = File("../tools/tinyasr/build.sh").readLines()
        fun built(name: String) = script.single { it.startsWith("$name=") }.substringAfter('=')
        assertEquals(built("COMMIT").take(12), Licenses.entries.single { it.name == "TinyASR" }.version)
        assertEquals(built("RUST"), Licenses.entries.single { it.name == "Rust standard library" }.version)
    }

    @Test fun `NOTICE lists the same rows`() {
        val section = File("../NOTICE").readText().substringAfter("\n## OPD Code\n").substringBefore("\n## ")
        val rows = section.lines().filter { it.startsWith("| ") && !it.startsWith("| Component") && !it.startsWith("| ---") }
        val expected = Licenses.entries.map { entry ->
            val ships = entry.shipsIn?.let { path -> "`$path`" + entry.note?.let { "; $it" }.orEmpty() } ?: entry.note ?: "APK classes"
            "| ${entry.name} | ${entry.version} | ${entry.license} | $ships |"
        }
        assertEquals(expected, rows)
    }
}
