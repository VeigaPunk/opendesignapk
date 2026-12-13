package com.opdapk.feature.pipeline

import com.opdapk.core.model.Platform
import com.opdapk.core.model.Transport
import org.junit.Assert.assertEquals
import org.junit.Test

class SurfaceForTest {

    private fun platform(vararg transports: Transport) =
        Platform(id = "test", name = "Test", transports = transports.toList())

    @Test
    fun keepsTheCurrentSurfaceWhenThePlatformOffersIt() {
        val vimeo = platform(
            Transport(id = "api", available = true),
            Transport(id = "webbridge", available = true),
        )
        assertEquals("webbridge", vimeo.surfaceFor("webbridge"))
        assertEquals("api", vimeo.surfaceFor("api"))
    }

    @Test
    fun fallsBackToTheFirstAvailableSurfaceWhenTheCurrentOneIsMissing() {
        val youtube = platform(
            Transport(id = "api", available = false),
            Transport(id = "webbridge", available = true),
            Transport(id = "agent-browser", available = true),
        )
        assertEquals("webbridge", youtube.surfaceFor("api"))
    }

    @Test
    fun keepsTheSurfaceWhenThePlatformHasNoWorkingTransport() {
        val pornhub = platform(
            Transport(id = "api", available = false),
            Transport(id = "webbridge", available = false),
        )
        assertEquals("api", pornhub.surfaceFor("api"))
    }
}
