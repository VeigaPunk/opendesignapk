package com.opdapk.core.network.cloud

import com.opdapk.core.model.array
import com.opdapk.core.model.bool
import com.opdapk.core.model.int
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudCatalogueTest {

    private val merged = CloudCatalogue.merge(entitled(), catalogue).associateBy { it.model.id }

    private fun pricing(id: String): JsonObject? = catalogue.objects("models").first { it.string("model") == id }.obj("pricing")

    @Test
    fun `only kinds with a form are offered`() {
        assertEquals(
            setOf(
                "gpt-image-2", "seedream-5.5", "magi-2", "kling-4.5-preview", "wan3.0-video",
                "doubao-seedance-2-5-260628", "elevenlabs-v3", "elevenlabs-music-v2", "elevenlabs-sound-v3",
            ),
            merged.keys,
        )
        assertEquals(setOf("image", "video", "audio"), merged.values.map { it.model.kind }.toSet())
    }

    @Test
    fun `the workspace list decides what is offered and the catalogue adds the rest`() {
        val bare = objectOf(
            "models" to JsonArray(
                listOf(
                    objectOf("model" to JsonPrimitive("gpt-image-2"), "kind" to JsonPrimitive("image")),
                    objectOf("model" to JsonPrimitive("magi-2"), "enabled" to JsonPrimitive(false)),
                ),
            ),
        )
        val rows = CloudCatalogue.merge(bare, catalogue)
        assertEquals(listOf("gpt-image-2", "magi-2"), rows.map { it.model.id })
        assertEquals("GPT Image 2.0", rows[0].model.name)
        assertNotNull(rows[0].model.generationSchema)
        assertFalse(rows[1].model.enabled)
    }

    @Test
    fun `a missing catalogue costs the prices and not the models`() {
        val rows = CloudCatalogue.merge(
            objectOf(
                "models" to JsonArray(entitled("gpt-image-2").objects("models").map { JsonObject(it - "pricing") }),
            ),
            null,
        )
        assertEquals("gpt-image-2", rows.single().model.id)
        assertEquals("unknown", rows.single().model.estimate?.kind)
        assertNotNull(rows.single().model.generationSchema)
    }

    @Test
    fun `image capabilities come from the edit schema`() {
        val model = merged.getValue("gpt-image-2")
        val capabilities = model.model.native!!.capabilities!!
        assertEquals(true, capabilities.bool("edits"))
        assertEquals(10, capabilities.int("max_input_images"))
        assertTrue(capabilities.obj("profiles")!!.obj("edits")!!.array("profiles")!!.isNotEmpty())
        assertEquals("images/generations", model.submitPath)
        assertEquals("images/edits", model.editPath)
        // The pair control already covers these two, and several pictures per task are not handled.
        val fields = model.model.generationSchema!!.obj("properties")!!.keys
        assertTrue("output" in fields)
        assertTrue(fields.intersect(setOf("aspect_ratio", "resolution", "n")).isEmpty())
    }

    @Test
    fun `video capabilities come from the task schema`() {
        val capabilities = merged.getValue("magi-2").model.native!!.capabilities!!
        assertEquals(10, capabilities.int("max_input_images"))
        assertEquals(5, capabilities.obj("durations")!!.int("default"))
        assertEquals(27, capabilities.obj("durations")!!.array("values")!!.size)
        // More than the app sends at once is not promised.
        assertEquals(16, merged.getValue("doubao-seedance-2-5-260628").model.native!!.capabilities!!.int("max_input_images"))
        assertEquals(listOf("first_frame", "last_frame"), merged.getValue("kling-4.5-preview").imageRoles)
    }

    @Test
    fun `tiers become a range and a chosen tier becomes its own price`() {
        val range = CloudPricing.estimate(pricing("gpt-image-2"))
        assertEquals("range", range.kind)
        assertEquals("$0.006–$0.211 per image", range.label())
        val chosen = CloudPricing.estimate(pricing("gpt-image-2"), objectOf("quality" to JsonPrimitive("medium")))
        assertEquals("fixed", chosen.kind)
        assertEquals("$0.053 per image", chosen.label())
    }

    @Test
    fun `a price per second is worked out for the chosen length`() {
        val clip = CloudPricing.estimate(pricing("wan3.0-video"), objectOf("resolution" to JsonPrimitive("720p")), durationSec = 10)
        assertEquals("fixed", clip.kind)
        assertEquals(0.82513, clip.min!!, 1e-9)
        assertEquals("10-second clip", clip.unit)
    }

    @Test
    fun `a price only written in words is read from them`() {
        assertEquals("$0.08 per 1,000 characters", CloudPricing.estimate(pricing("elevenlabs-v3")).label())
        // A tiny price must not be rounded down to nothing.
        assertEquals("$0.000165 per provider credit", CloudPricing.estimate(pricing("elevenlabs-sound-v3")).label())
    }

    @Test
    fun `an unreadable price stays unknown and is never zero`() {
        val cases = listOf(
            null,
            objectOf("unit" to JsonPrimitive("per_moon"), "currency" to JsonPrimitive("USD"), "display" to JsonPrimitive("$3 / moon")),
            objectOf("unit" to JsonPrimitive("per_image"), "currency" to JsonPrimitive("USD"), "display" to JsonPrimitive("ask us")),
            objectOf("unit" to JsonPrimitive("per_image"), "currency" to JsonPrimitive("CNY"), "display" to JsonPrimitive("¥3 / image")),
        )
        for (case in cases) {
            val estimate = CloudPricing.estimate(case)
            assertEquals("unknown", estimate.kind)
            assertNull(estimate.min)
            assertNull(estimate.label())
        }
    }
}
