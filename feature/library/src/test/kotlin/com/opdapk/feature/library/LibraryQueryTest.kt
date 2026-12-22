package com.opdapk.feature.library

import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The local filters, search and orders the Library applies to the assets it has loaded. */
class LibraryQueryTest {

    @Test
    fun searchMatchesNameMimeIdKindAndOriginLabelIgnoringCaseAndWhitespace() {
        val beach = asset(
            id = "ast_beach",
            name = "Beach Sunset",
            kind = AssetKind.IMAGE,
            origin = AssetOrigin.UPLOAD,
            mime = "image/png",
        )
        val studio = asset(
            id = "ast_studio",
            name = "Studio Take",
            kind = AssetKind.VIDEO,
            origin = AssetOrigin.RENDER,
            mime = "video/mp4",
        )
        val assets = listOf(beach, studio)

        fun matches(text: String): List<String> =
            assets.applyQuery(AssetQuery(search = text)).map { it.id }

        assertEquals(listOf("ast_beach"), matches("beach"))
        assertEquals(listOf("ast_beach"), matches("BEACH"))
        assertEquals(listOf("ast_beach"), matches("  Beach  "))
        assertEquals(listOf("ast_studio"), matches("MP4"))
        assertEquals(listOf("ast_beach"), matches("AST_BEACH"))
        assertEquals(listOf("ast_beach"), matches("IMAGE"))
        assertEquals(listOf("ast_studio"), matches("RENDERED"))
    }

    @Test
    fun emptySearchMatchesEverything() {
        val beach = asset("ast_beach", name = "Beach Sunset")
        val studio = asset("ast_studio", name = "Studio Take")
        val assets = listOf(beach, studio)

        val result = assets.applyQuery(AssetQuery(search = "   "))

        assertEquals(2, result.size)
        assertEquals(setOf("ast_beach", "ast_studio"), result.map { it.id }.toSet())
    }

    @Test
    fun searchThatMatchesNothingReturnsAnEmptyListNotTheUnfilteredList() {
        val assets = listOf(
            asset("ast_beach", name = "Beach Sunset"),
            asset("ast_studio", name = "Studio Take"),
        )

        val result = assets.applyQuery(AssetQuery(search = "no asset has this name"))

        assertTrue(result.isEmpty())
    }

    @Test
    fun syntheticFilterIsExclusiveAndHasThreeStates() {
        val synthetic = asset("synthetic", synthetic = true)
        val real = asset("real", synthetic = false)
        val assets = listOf(synthetic, real)

        assertEquals(
            setOf("synthetic", "real"),
            assets.applyQuery(AssetQuery(synthetic = SyntheticFilter.ANY)).map { it.id }.toSet(),
        )
        assertEquals(
            listOf("synthetic"),
            assets.applyQuery(AssetQuery(synthetic = SyntheticFilter.ONLY_SYNTHETIC)).map { it.id },
        )
        assertEquals(
            listOf("real"),
            assets.applyQuery(AssetQuery(synthetic = SyntheticFilter.NOT_SYNTHETIC)).map { it.id },
        )
    }

    @Test
    fun onlyFiltersAreCountedAndTheOrderNeverNarrowsTheList() {
        val sorted = AssetQuery(sort = AssetSort.NAME)
        assertEquals(0, sorted.filterCount)
        assertEquals(false, sorted.isNarrowed)

        val searched = AssetQuery(search = "beach")
        assertEquals(0, searched.filterCount)
        assertTrue(searched.isNarrowed)

        val filtered = AssetQuery(
            kind = AssetKind.IMAGE,
            origin = AssetOrigin.UPLOAD,
            synthetic = SyntheticFilter.NOT_SYNTHETIC,
        )
        assertEquals(3, filtered.filterCount)
        assertTrue(filtered.isNarrowed)
    }

    @Test
    fun everyOriginFilterHasItsOwnWordsAndNoneIsTheUnknownOne() {
        assertTrue(AssetOrigin.UNKNOWN !in FILTER_ORIGINS)
        val labels = FILTER_ORIGINS.map { it.filterLabel } + SyntheticFilter.entries.map { it.label }
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test
    fun theUploadSummarySpeaksOnlyOfUnfinishedAndFailedFiles() {
        fun item(id: Long, status: UploadStatus) =
            UploadItem(id = id, fileName = "f$id", mimeType = "image/png", totalBytes = 1, status = status)

        assertEquals(null, uploadSummary(emptyList()))
        assertEquals(null, uploadSummary(listOf(item(1, UploadStatus.DONE), item(2, UploadStatus.CANCELED))))
        assertEquals("Uploading 1 file", uploadSummary(listOf(item(1, UploadStatus.RUNNING))))
        assertEquals(
            "Uploading 2 files, 1 failed",
            uploadSummary(listOf(item(1, UploadStatus.RUNNING), item(2, UploadStatus.QUEUED), item(3, UploadStatus.FAILED))),
        )
        assertEquals("Uploads: 1 failed", uploadSummary(listOf(item(1, UploadStatus.FAILED))))
    }

    @Test
    fun newestOrderPutsUndatedAssetsLastAndBreaksTiesById() {
        val second = asset("b", createdAt = "2026-01-02T00:00:00Z")
        val first = asset("a", createdAt = "2026-01-01T00:00:00Z")
        val third = asset("c", createdAt = "2026-01-03T00:00:00Z")
        val undated = asset("z")
        val thirdTie = asset("d", createdAt = "2026-01-03T00:00:00Z")

        val result = listOf(second, first, undated, third, thirdTie)
            .applyQuery(AssetQuery(sort = AssetSort.NEWEST))

        assertEquals(listOf("d", "c", "b", "a", "z"), result.map { it.id })
    }

    @Test
    fun oldestOrderIsAscendingAndBreaksTiesById() {
        val a = asset("a", createdAt = "2026-01-02T00:00:00Z")
        val b = asset("b", createdAt = "2026-01-01T00:00:00Z")
        val c = asset("c", createdAt = "2026-01-02T00:00:00Z")

        val result = listOf(a, c, b).applyQuery(AssetQuery(sort = AssetSort.OLDEST))

        assertEquals(listOf("b", "a", "c"), result.map { it.id })
    }

    @Test
    fun nameOrderIgnoresCaseAndUsesTheIdWhenTheNameIsBlank() {
        val alpha = asset("n2", name = "Alpha")
        val beta = asset("n1", name = "beta")
        val betaUpper = asset("n4", name = "Beta")
        val blank = asset("zzz", name = "")

        val result = listOf(beta, alpha, blank, betaUpper).applyQuery(AssetQuery(sort = AssetSort.NAME))

        assertEquals(listOf("n2", "n1", "n4", "zzz"), result.map { it.id })
    }

    @Test
    fun largestAndSmallestOrderByBytesWithTheIdAsTieBreak() {
        val small = asset("l1", bytes = 100)
        val large = asset("l2", bytes = 300)
        val largeTie = asset("l3", bytes = 300)
        val assets = listOf(largeTie, small, large)

        assertEquals(
            listOf("l2", "l3", "l1"),
            assets.applyQuery(AssetQuery(sort = AssetSort.LARGEST)).map { it.id },
        )
        assertEquals(
            listOf("l1", "l2", "l3"),
            assets.applyQuery(AssetQuery(sort = AssetSort.SMALLEST)).map { it.id },
        )
    }

    @Test
    fun everyStatusHasAWireValueExceptUnknown() {
        val expected = mapOf(
            JobStatus.QUEUED to "queued",
            JobStatus.RUNNING to "running",
            JobStatus.SUCCEEDED to "succeeded",
            JobStatus.FAILED to "failed",
            JobStatus.CANCELED to "canceled",
            JobStatus.UNKNOWN to null,
        )

        assertEquals(JobStatus.entries.size, expected.size)
        JobStatus.entries.forEach { status ->
            assertEquals("wire value of $status", expected[status], status.wire)
        }
    }

    @Test
    fun jobFiltersMatchKindAndStatus() {
        val probe = job("j1", kind = JobKinds.MEDIA_PROBE, status = JobStatus.FAILED)

        assertTrue(probe.matchesFilters(JobQuery()))
        assertTrue(probe.matchesFilters(JobQuery(kind = JobKinds.MEDIA_PROBE)))
        assertFalse(probe.matchesFilters(JobQuery(kind = JobKinds.MEDIA_RENDER)))
        assertTrue(probe.matchesFilters(JobQuery(status = JobStatus.FAILED)))
        assertFalse(probe.matchesFilters(JobQuery(status = JobStatus.RUNNING)))
        assertTrue(probe.matchesFilters(JobQuery(kind = JobKinds.MEDIA_PROBE, status = JobStatus.FAILED)))
    }

    @Test
    fun newestFirstOrdersByCreationTimeThenIdDescending() {
        val old = job("a", createdAt = "2026-01-01T00:00:00Z")
        val new = job("b", createdAt = "2026-01-03T00:00:00Z")
        val mid = job("c", createdAt = "2026-01-02T00:00:00Z")
        val newTie = job("d", createdAt = "2026-01-03T00:00:00Z")

        val result = listOf(old, new, mid, newTie).newestFirst()

        assertEquals(listOf("d", "b", "c", "a"), result.map { it.id })
    }

    @Test
    fun knownJobKindsListsEveryJobKindConstantExactlyOnce() {
        val constants = JobKinds::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }

        assertEquals("every JobKinds constant", constants.toSet(), KNOWN_JOB_KINDS.toSet())
        assertEquals("no duplicates", KNOWN_JOB_KINDS.size, KNOWN_JOB_KINDS.distinct().size)
        assertEquals("no extra entries", constants.size, KNOWN_JOB_KINDS.size)
    }
}
