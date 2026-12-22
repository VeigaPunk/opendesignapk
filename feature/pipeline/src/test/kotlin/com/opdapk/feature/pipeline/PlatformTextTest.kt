package com.opdapk.feature.pipeline

import com.opdapk.core.model.Disclosure
import com.opdapk.core.model.Platform
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

/** The words a platform card shows for its limits, its disclosure and its upload paths. */
class PlatformTextTest {

    private fun inEnglish(body: () -> Unit) {
        val before = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            body()
        } finally {
            Locale.setDefault(before)
        }
    }

    private val full = Platform(
        id = "p",
        name = "P",
        profile = buildJsonObject {
            put("default_frame", "landscape")
            put("max_bytes", 10_000_000_000L)
            put("max_duration_seconds", 600)
            put("profiles", buildJsonObject {
                put("landscape", JsonObject(emptyMap()))
                put("square", JsonObject(emptyMap()))
            })
            put("metadata", buildJsonObject {
                put("title_max_chars", 65)
                put("description_max_chars", 5000)
            })
        },
    )

    @Test
    fun limitsReadAsSentences() = inEnglish {
        assertEquals(
            listOf(
                "Title up to 65, description up to 5,000 characters",
                "Video up to 10 GB, 10:00 long",
                "Frame: landscape (default), square",
            ),
            full.limitSentences(),
        )
        assertEquals(emptyList<String>(), Platform(id = "x", name = "X").limitSentences())
    }

    @Test
    fun wholeHourLimitsAreWords() = inEnglish {
        assertEquals("24 hours", formatDurationLimit(86_400.0))
        assertEquals("1 hour", formatDurationLimit(3_600.0))
        assertEquals("1:30:00", formatDurationLimit(5_400.0))
        assertEquals("10:00", formatDurationLimit(600.0))
    }

    @Test
    fun theDisclosureIsSaidOnceAndNeverDropped() {
        val step = "Tick the AI box."
        fun text(field: String?, operatorStep: String?) =
            Platform(id = "x", name = "X", disclosure = Disclosure(field, operatorStep)).disclosureText()

        assertEquals(step, text(field = "status.ai", operatorStep = step))
        assertEquals("The upload sets the field status.ai.", text(field = "status.ai", operatorStep = " "))
        assertNull(text(field = null, operatorStep = null))
    }

    @Test
    fun anUnchosenPlatformSaysHowAFileGetsThere() {
        assertEquals("Upload by platform API or your browser", vimeo().uploadSummary())
        assertEquals("Upload by isolated browser", tiktok().uploadSummary())
        assertEquals("No upload from this gateway", Platform(id = "x", name = "X").uploadSummary())
    }

    @Test
    fun theMissingChoiceIsNamed() {
        assertEquals("Choose a video and a platform", missingChoice(null, null))
        assertEquals("Choose a platform", missingChoice("a", null))
        assertEquals("Choose a video", missingChoice(null, "p"))
        assertEquals("Choose a video", missingChoice(null, null, needsPlatform = false))
        assertNull(missingChoice("a", null, needsPlatform = false))
        assertNull(missingChoice("a", "p"))
    }

    @Test
    fun sizesDropAnEmptyDecimalAndUseOneUnitStyle() = inEnglish {
        assertEquals("10 GB", formatBytes(10_000_000_000))
        assertEquals("2.3 MB", formatBytes(2_300_000))
        assertEquals("24 KB", formatBytes(24_100))
        assertEquals("999 B", formatBytes(999))
    }
}
