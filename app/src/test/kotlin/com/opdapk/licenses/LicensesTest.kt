package com.opdapk.licenses

import java.io.File
import java.net.URI
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The licence screen is only honest if its data matches what the APK really ships. The coordinates
 * come from the build itself: `:app:generateLicenceClasspath` resolves the debug runtime classpath
 * and writes every published `group:name:version` to a file whose path arrives in
 * [COORDINATES_PROPERTY]. Adding a dependency without a licence row, or letting a row drift from the
 * resolved version, therefore fails the build.
 */
class LicensesTest {

    @Test
    fun everyProjectPageIsPlainHttps() {
        Licenses.entries.forEach { entry ->
            assertTrue("${entry.name}: ${entry.url}", entry.url.startsWith("https://"))
            val uri = runCatching { URI(entry.url) }.getOrNull()
            assertTrue("${entry.name}: unparsable project page ${entry.url}", uri != null)
            assertEquals("${entry.name}: scheme", "https", uri!!.scheme)
            assertFalse("${entry.name}: project page has no host", uri.host.isNullOrBlank())
        }
    }

    @Test
    fun everyLicenceIsOneOfTheKnownNames() {
        val known = setOf("Apache-2.0", "BSD-3-Clause", "MIT", "OFL-1.1")
        Licenses.entries.forEach { entry ->
            assertTrue("${entry.name}: unknown licence ${entry.license}", entry.license in known)
        }
        assertEquals("all four licences ship", known, Licenses.entries.map { it.license }.toSet())
    }

    @Test
    fun everyResolvedComponentHasALicenceRow() {
        val resolved = resolvedCoordinates()
        val rowsByModule = Licenses.entries
            .filterNot { it.aliasOnly }
            .flatMap { entry -> entry.artifacts.map { artifact -> artifact to entry } }
            .toMap()

        val missing = mutableListOf<String>()
        val drifted = mutableListOf<String>()
        resolved.forEach { coordinate ->
            val module = coordinate.substringBeforeLast(':')
            val version = coordinate.substringAfterLast(':')
            val row = rowsByModule[module]
            when {
                row == null -> missing += coordinate
                row.version != version -> drifted += "$module ships $version, ${row.name} says ${row.version}"
            }
        }
        assertTrue("shipped components without a licence row: $missing", missing.isEmpty())
        assertTrue("licence rows with a stale version: $drifted", drifted.isEmpty())
    }

    @Test
    fun aliasRowsNeverClaimAShippedArtifact() {
        val shippedModules = resolvedCoordinates().map { it.substringBeforeLast(':') }.toSet()
        val aliasRows = Licenses.entries.filter { it.aliasOnly }
        assertTrue("the member projects' alias modules must stay listed", aliasRows.isNotEmpty())
        aliasRows.forEach { entry ->
            assertTrue("${entry.name}: an alias row needs its coordinates", entry.artifacts.isNotEmpty())
            assertTrue(
                "${entry.name}: an alias row lists a module that ships a file",
                entry.artifacts.none { it in shippedModules },
            )
        }
    }

    @Test
    fun everyCodeRowCoversSomethingThatShips() {
        val shippedModules = resolvedCoordinates().map { it.substringBeforeLast(':') }.toSet()
        Licenses.entries.filterNot { it.aliasOnly }.forEach { entry ->
            if (entry.artifacts.isEmpty()) {
                assertFalse(
                    "${entry.name} ships no classes but does not say where it lands",
                    entry.shipsIn.isNullOrBlank(),
                )
            } else {
                assertTrue(
                    "${entry.name} claims no module the build resolves: ${entry.artifacts}",
                    entry.artifacts.any { it in shippedModules },
                )
            }
        }
    }

    @Test
    fun rowsThatShipOutsideTheDexNameTheirApkEntry() {
        val shipped = Licenses.entries.mapNotNull { it.shipsIn }
        assertTrue(
            "the OkHttp public-suffix database ships as assets/PublicSuffixDatabase.list",
            shipped.any { it.endsWith("PublicSuffixDatabase.list") },
        )
        assertTrue(
            "the Media3 UI font ships as res/font/roboto_medium_numbers.ttf",
            shipped.any { it.endsWith("roboto_medium_numbers.ttf") },
        )
        assertTrue(
            "the signature font ships as res/font/jetbrains_mono_nl_*.ttf",
            shipped.any { it.startsWith("res/font/jetbrains_mono_nl_") },
        )
    }

    @Test
    fun theBundledLicenceTextsAreTheUpstreamBytes() {
        assertEquals(
            "the screen shows every bundled licence text",
            LICENCE_TEXTS.keys,
            Licenses.licenceTexts.map { it.assetPath }.toSet(),
        )
        LICENCE_TEXTS.forEach { (path, expectedSha256) ->
            val file = File("src/main/assets/$path")
            assertTrue("missing bundled licence text $file", file.isFile)
            assertEquals("$path is not the bytes the artifact ships", expectedSha256, sha256(file))
        }
    }

    @Test
    fun theComponentsReadersExpectArePresent() {
        val claimed = Licenses.entries
            .filterNot { it.aliasOnly }
            .flatMap { it.artifacts }
            .toSet()
        val required = listOf(
            "org.jetbrains.kotlin:kotlin-stdlib",
            "com.squareup.okio:okio",
            "com.google.guava:guava",
            "com.google.dagger:dagger",
            "com.google.accompanist:accompanist-drawablepainter",
            "org.checkerframework:checker-qual",
            "androidx.datastore:datastore-preferences-external-protobuf",
            "com.google.zxing:core",
            "androidx.media3:media3-exoplayer",
            "io.coil-kt.coil3:coil",
            "androidx.camera:camera-camera2",
            "org.jspecify:jspecify",
            "org.jetbrains.kotlinx:atomicfu",
            "org.jetbrains.kotlinx:kotlinx-coroutines-core",
            "org.jetbrains.kotlinx:kotlinx-serialization-json",
            "com.squareup.okhttp3:okhttp",
            "androidx.lifecycle:lifecycle-runtime-compose",
            "androidx.compose.runtime:runtime",
            "androidx.compose.ui:ui",
            "androidx.compose.foundation:foundation",
            "androidx.compose.material3:material3",
        )
        required.forEach { module ->
            assertTrue("$module ships but has no licence row", module in claimed)
        }
    }

    /** The tool is built from source by a script, so no resolved module tells its version. */
    @Test
    fun theRowOfGitHubsToolNamesTheVersionThatIsBuilt() {
        val built = File("../tools/gh/build.sh").readLines().single { it.startsWith("VERSION=") }.substringAfter('=')
        assertEquals(built, Licenses.entries.single { it.name == "GitHub CLI" }.version)
    }

    @Test
    fun theRowsOfTheSpeechRecognitionNameWhatIsBuilt() {
        val script = File("../tools/tinyasr/build.sh").readLines()
        fun built(name: String) = script.single { it.startsWith("$name=") }.substringAfter('=')
        assertEquals(built("COMMIT").take(12), Licenses.entries.single { it.name == "TinyASR" }.version)
        assertEquals(built("RUST"), Licenses.entries.single { it.name == "Rust standard library" }.version)
    }

    @Test
    fun theListStaysGroupedForTheScreen() {
        val groups = Licenses.entries.map { it.group }
        assertEquals("groups must not interleave", groups, groups.sortedBy { it.ordinal })
        assertEquals(
            "the screen shows every group",
            LicenseGroup.entries.toSet(),
            groups.toSet(),
        )
    }

    @Test
    fun theBsdNoticeBelongsToTheProtobufEntry() {
        val bsd = Licenses.entries.single { it.license == "BSD-3-Clause" }
        assertEquals(Licenses.protobufEntry, bsd)
        assertTrue(Licenses.protobufNotice.contains("Redistribution and use in source and binary forms"))
        assertTrue(bsd.name.contains("Protocol Buffers"))
    }

    private fun resolvedCoordinates(): List<String> {
        val path = System.getProperty(COORDINATES_PROPERTY)
        assertNotNull(
            "Gradle must pass the coordinate file; run ./gradlew :app:testDebugUnitTest",
            path,
        )
        val file = File(path!!)
        assertTrue("the resolved coordinate file $file does not exist", file.isFile)
        val coordinates = file.readLines().map { it.trim() }.filter { it.isNotEmpty() }
        assertTrue("the resolved coordinate file $file is empty", coordinates.isNotEmpty())
        coordinates.forEach { coordinate ->
            assertEquals("malformed coordinate $coordinate", 2, coordinate.count { it == ':' })
        }
        return coordinates
    }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes())
            .joinToString(separator = "") { "%02x".format(it) }

    private companion object {
        /** Set by the `generateLicenceClasspath` task in `app/build.gradle.kts`. */
        const val COORDINATES_PROPERTY = "opdapk.licences.runtimeClasspath"

        /** SHA-256 of each licence text as the published artifact ships it. */
        val LICENCE_TEXTS = mapOf(
            "licenses/apache-2.0.txt" to
                "809fa1ed21450f59827d1e9aec720bbc4b687434fa22283c6cb5dd82a47ab9c0",
            "licenses/checker-framework-mit.txt" to
                "e90eaa08dea089df10f2bf7f9dba63a5f6237c01562c4741e2e86773e78582d5",
            "licenses/bsd-3-clause.txt" to
                "a01b712fbb30f80b86851468b6fa58e80eab68f69f325e88bbc7ddf47cf1b063",
            "licenses/jakarta-inject-notice.md" to
                "992ed62dd3ee17d73ce6a4a5e02dd0fed9eb326bf386aa5304e6a512214df540",
            "licenses/ofl-1.1.txt" to
                "f717c665bbd60d0d3067a776cd80041cbaf7ed22c522b0ded19a439818758bbb",
        )
    }
}
