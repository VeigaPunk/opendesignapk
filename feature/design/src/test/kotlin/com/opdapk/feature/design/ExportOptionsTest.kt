package com.opdapk.feature.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The export sheet's rules: what a renderer can deliver, and why the rest cannot. */
class ExportOptionsTest {

    private fun option(format: String, renderer: String?, mp4: List<String> = emptyList()) =
        exportOptions(renderer, mp4).first { it.format == format }

    @Test
    fun headlessDeliversHtmlAndZip() {
        val options = exportOptions("headless", emptyList())
        assertTrue(option("html", "headless").isAvailable)
        assertTrue(option("zip", "headless").isAvailable)
        assertEquals(6, options.size)
    }

    @Test
    fun desktopOnlyFormatsNameTheMissingRenderer() {
        listOf("pdf", "pptx", "image").forEach { format ->
            val option = option(format, "headless")
            assertEquals(ExportAvailability.NEEDS_DESKTOP_RENDERER, option.availability)
            assertFalse(option.isAvailable)
            assertNotNull("a disabled format must explain itself", option.reason)
        }
    }

    @Test
    fun desktopRendererEnablesEveryFormat() {
        val options = exportOptions("desktop", listOf("clip.mp4"))
        assertTrue(options.all { it.isAvailable })
        assertTrue(options.all { it.reason == null })
    }

    @Test
    fun videoNeedsAnExistingMp4AndNeverRendersOne() {
        val without = option("mp4", "headless", emptyList())
        assertEquals(ExportAvailability.NO_MP4_FILE, without.availability)
        assertFalse(without.isAvailable)
        assertTrue(without.reason!!.contains("already in the project"))

        val withVideo = option("mp4", "headless", listOf("render.mp4"))
        assertTrue(withVideo.isAvailable)
    }

    @Test
    fun unreachableRendererEnablesNothing() {
        listOf(null, "none", "something-new").forEach { renderer ->
            val options = exportOptions(renderer, listOf("render.mp4"))
            assertTrue("renderer=$renderer", options.none { it.isAvailable })
            assertTrue(options.all { it.reason != null })
        }
    }

    @Test
    fun everyUnavailableFormatCarriesAReasonAndEveryAvailableOneDoesNot() {
        exportOptions("headless", emptyList()).forEach { option ->
            if (option.isAvailable) assertNull(option.format, option.reason)
            else assertNotNull(option.format, option.reason)
        }
    }
}
