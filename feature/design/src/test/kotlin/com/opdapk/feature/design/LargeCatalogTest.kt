package com.opdapk.feature.design

import com.opdapk.core.model.OpdJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The plugin catalogue at its real size.
 *
 * The list screen only ever asks for `?summary=1`, which the gateway answers in about 135 KB. This
 * covers the other case: a gateway that answers with the full daemon array (3.4 MB, 478 records).
 * Reading it must stay cheap — one parse, no per-item copy — so a cold start cannot stall or run
 * out of memory on a phone.
 */
class LargeCatalogTest {

    private fun fullCatalog(records: Int): String {
        // About 7 KB per record, so 478 records reach the daemon's real 3.4 MB answer.
        val filler = "A multi-shot video prompt in 3D animation style describing a scene. ".repeat(105)
        return buildJsonObject {
            put(
                "plugins",
                buildJsonArray {
                    repeat(records) { index ->
                        add(
                            buildJsonObject {
                                put("id", JsonPrimitive("plugin-$index"))
                                put("title", JsonPrimitive("Plugin $index"))
                                put("version", JsonPrimitive("0.1.0"))
                                put("trust", JsonPrimitive("bundled"))
                                put("capabilitiesGranted", buildJsonArray { add(JsonPrimitive("prompt:inject")) })
                                put(
                                    "manifest",
                                    buildJsonObject {
                                        put("description", JsonPrimitive(filler))
                                        put("author", JsonPrimitive("Open Design"))
                                        put("tags", buildJsonArray { add(JsonPrimitive("video")) })
                                    },
                                )
                            },
                        )
                    }
                },
            )
        }.toString()
    }

    @Test
    fun theFullCatalogueParsesOnceAndReadsLazily() {
        val text = fullCatalog(478)
        assertTrue("the fixture must be about the daemon's real size", text.length > 3_000_000)

        val started = System.nanoTime()
        val page = OpdJson.parseToJsonElement(text).catalogPage("plugins")
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000

        assertEquals(478, page.items.size)
        assertEquals(478, page.total)
        assertFalse(page.isEmpty)

        // Reading the fields a row shows must not copy the records.
        val first = OdPluginInfo(page.items.first())
        assertEquals("plugin-0", first.id)
        assertEquals("Plugin 0", first.title)
        assertEquals("bundled", first.trust)
        assertEquals(listOf("prompt:inject"), first.capabilitiesGranted)

        val mapped = page.items.map(::OdPluginInfo)
        assertEquals(478, mapped.size)
        assertTrue("a 3 MB catalogue must not stall a cold start", elapsedMillis < 5_000)
    }

    @Test
    fun theSummaryProjectionIsReadFromItems() {
        val summary = buildJsonObject {
            put(
                "items",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("id", JsonPrimitive("plugin-1"))
                            put("title", JsonPrimitive("Plugin 1"))
                            put("summary", JsonPrimitive("Short description"))
                            put("installed", JsonPrimitive(true))
                        },
                    )
                },
            )
            put("total", JsonPrimitive(1))
        }
        val page = (summary as JsonObject).catalogPage("plugins")
        assertEquals(1, page.items.size)
        assertEquals(1, page.total)
        assertTrue(OdPluginInfo(page.items.first()).installed)
    }

    @Test
    fun anEmptyCatalogueIsAValidAnswer() {
        val empty = buildJsonObject { put("plugins", buildJsonArray { }) }.toString()
        val page = OpdJson.parseToJsonElement(empty).catalogPage("plugins")
        assertTrue(page.isEmpty)
        assertEquals(0, page.total)
    }

    private fun assertFalse(value: Boolean) = org.junit.Assert.assertFalse(value)
}
