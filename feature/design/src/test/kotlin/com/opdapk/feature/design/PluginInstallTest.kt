package com.opdapk.feature.design

import com.opdapk.core.model.OdEvent
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The plugin install frames: which SSE payloads become progress, success, failure or nothing. */
class PluginInstallTest {

    @Test
    fun jsonProgressUsesItsMessage() {
        val frame = frameOf(
            OdEvent(
                event = "progress",
                data = """{"kind":"progress","message":"Fetching the plugin"}""",
            ),
        )

        assertEquals(PluginInstallFrame.Progress("Fetching the plugin"), frame)
    }

    @Test
    fun theEventLineIsTheKindWhenThePayloadHasNone() {
        val frame = frameOf(OdEvent(event = "progress", data = """{"message":"Downloading"}"""))

        assertEquals(PluginInstallFrame.Progress("Downloading"), frame)
    }

    @Test
    fun aPlainTextFrameIsTheProgressMessage() {
        val frame = frameOf(OdEvent(event = "progress", data = "Installing plugin files"))

        assertEquals(PluginInstallFrame.Progress("Installing plugin files"), frame)
    }

    @Test
    fun anErrorFrameFailsWithItsMessage() {
        val frame = frameOf(
            OdEvent(
                event = "error",
                data = """{"kind":"error","message":"The marketplace refused this plugin."}""",
            ),
        )

        assertEquals(
            PluginInstallFrame.Failed("The marketplace refused this plugin."),
            frame,
        )
    }

    @Test
    fun aSuccessFrameNamesTheInstalledPlugin() {
        val frame = frameOf(
            OdEvent(
                event = "success",
                data = """{"kind":"success","plugin":{"id":"acme/tidy","title":"Tidy"}}""",
            ),
        )

        assertEquals(PluginInstallFrame.Success("acme/tidy"), frame)
    }

    @Test
    fun aSuccessFrameWithoutAPluginIdFails() {
        val frame = frameOf(
            OdEvent(event = "success", data = """{"kind":"success","plugin":{}}"""),
        )

        assertTrue("a nameless success is not a success", frame is PluginInstallFrame.Failed)
    }

    @Test
    fun aStreamThatEndsBeforeSuccessFails() {
        val frames = install(
            OdEvent(event = "progress", data = """{"kind":"progress","message":"Fetching"}"""),
        )

        assertEquals(
            listOf(
                PluginInstallFrame.Progress("Fetching"),
                PluginInstallFrame.Failed(
                    "The install stream ended before the design service reported completion.",
                ),
            ),
            frames,
        )
    }

    @Test
    fun nothingIsEmittedAfterSuccess() {
        val frames = install(
            OdEvent(event = "success", data = """{"kind":"success","plugin":{"id":"acme/tidy"}}"""),
            OdEvent(event = "progress", data = """{"kind":"progress","message":"Still going"}"""),
            OdEvent(event = "error", data = """{"kind":"error","message":"Too late"}"""),
        )

        assertEquals(listOf(PluginInstallFrame.Success("acme/tidy")), frames)
    }

    private fun frameOf(event: OdEvent): PluginInstallFrame? = event.toPluginInstallFrame()

    private fun install(vararg events: OdEvent): List<PluginInstallFrame> = runBlocking {
        flowOf(*events).pluginInstallFrames().toList()
    }
}
