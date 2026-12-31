package com.opdapk.core.connect.publish

import com.opdapk.core.connect.Media
import com.opdapk.core.connect.Service
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DraftTest {
    private val video = Media(File(""), "clip.mp4", "video/mp4", 1080, 1920, 20.0, expected = 5_000)

    @Test fun readsTagsTheWayTheyAreTyped() {
        assertEquals(listOf("ai news", "Trend"), Draft(tags = " #ai news, Trend,,trend ").tagList)
        assertEquals(listOf("ai", "news"), Draft(tags = "#ai #news").tagList)
        assertEquals(emptyList<String>(), Draft(tags = "  ").tagList)
    }

    @Test fun nobodyChoosesForThePersonOnTikTok() {
        assertNull(Draft().audience(Service.TIKTOK))
        assertEquals("Choose who can see it.", Draft(title = "A title").problem(Service.TIKTOK, video))
        assertNull(Draft(title = "A title", audiences = mapOf("tiktok" to Audience.PRIVATE)).problem(Service.TIKTOK, video))
    }

    @Test fun knowsTheLimitsBeforeTheFileIsOnThePhone() {
        assertEquals(5_000L, video.size)
        assertNull(Draft(title = "A title").problem(Service.YOUTUBE, video))
        assertEquals("Telegram takes files up to 50 MB.", Draft(title = "A title").problem(Service.TELEGRAM, Media(File(""), "clip.mp4", "video/mp4", expected = 50_000_001)))
        assertEquals("Title and description together are longer than the 280 characters X allows.", Draft(title = "A title", description = "x".repeat(280)).problem(Service.X, video))
    }

    @Test fun everyPlatformHasAnAudienceToStartWith() {
        for (service in Service.platforms) {
            val limits = Channel.limitsOf(service)
            if (service != Service.TIKTOK) assertEquals(service.label, limits.audiences.first(), Draft().audience(service))
            if (limits.images) assertNull(service.label, Draft(title = "A title", audiences = mapOf(service.id to limits.audiences.first())).problem(service, Media(File(""), "a.png", "image/png", expected = 1000)))
        }
    }
}
