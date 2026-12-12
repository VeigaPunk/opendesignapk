package com.opdapk.feature.pipeline

import com.opdapk.core.model.Platform
import com.opdapk.core.model.Transport
import com.opdapk.feature.pipeline.PipelineShare.decide
import com.opdapk.feature.pipeline.PipelineShare.targetsFor
import com.opdapk.feature.pipeline.PipelineShare.webEntryUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PipelineShareTest {

    private val youtubeEntry = "https://studio.youtube.com/"

    private fun platform(
        id: String,
        name: String,
        entryUrl: String? = youtubeEntry,
        available: Boolean = true,
    ): Platform = Platform(
        id = id,
        name = name,
        transports = listOf(Transport(id = "webbridge", available = available, entryUrl = entryUrl)),
    )

    @Test
    fun pornhubIsWebOnlyAndHasNoPreferredPackages() {
        assertTrue("pornhub" in PipelineShare.webOnly)
        assertNull(PipelineShare.preferredPackages["pornhub"])
    }

    @Test
    fun handlersExcludingSelfDropsThisAppAndKeepsQueryOrder() {
        val handlers = listOf(
            "com.google.android.youtube",
            "com.opdapk",
            "com.twitter.android",
            "com.opdapk",
        )

        assertEquals(
            listOf("com.google.android.youtube", "com.twitter.android"),
            PipelineShare.handlersExcludingSelf(packageName = "com.opdapk", handlerPackages = handlers),
        )
    }

    @Test
    fun targetsForKeepsOnlyPreferredPackagesThatAreHandlers() {
        val targets = targetsFor(
            platform = platform("youtube", "YouTube"),
            mimeType = "video/mp4",
            handlerPackages = listOf("com.google.android.apps.maps"),
        )

        assertEquals("video/mp4", targets.mimeType)
        assertEquals(listOf("com.google.android.apps.maps"), targets.handlerPackages)
        assertTrue(targets.preferredPackages.isEmpty())
        assertFalse(targets.multiplePreferred)
    }

    @Test
    fun targetsForMarksBothTikTokPackagesAsMultiplePreferred() {
        val targets = targetsFor(
            platform = platform("tiktok", "TikTok"),
            mimeType = "video/mp4",
            handlerPackages = listOf(
                "com.zhiliaoapp.musically",
                "com.ss.android.ugc.trill",
                "com.google.android.apps.maps",
            ),
        )

        assertEquals(
            listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
            targets.preferredPackages,
        )
        assertTrue(targets.multiplePreferred)
    }

    @Test
    fun noHandlersOnAPlatformWithoutPreferredPackagesIsBlockedWithTheWebEntryUrl() {
        val rumble = platform("rumble", "Rumble", entryUrl = "https://rumble.com/upload")
        val targets = targetsFor(rumble, "video/mp4", emptyList())

        val decision = decide(rumble, targets, webEntryUrl(rumble))

        assertTrue(decision is ShareDecision.Blocked)
        val blocked = decision as ShareDecision.Blocked
        assertEquals("Rumble has no share target on this device", blocked.title)
        assertEquals("https://rumble.com/upload", blocked.webUrl)
    }

    @Test
    fun exactlyOnePreferredPackageIsPinned() {
        val youtube = platform("youtube", "YouTube")
        val targets = targetsFor(
            youtube,
            "video/mp4",
            listOf("com.google.android.youtube", "com.google.android.apps.maps"),
        )

        val decision = decide(youtube, targets, webEntryUrl(youtube))

        assertTrue(decision is ShareDecision.Pinned)
        val pinned = decision as ShareDecision.Pinned
        assertEquals("com.google.android.youtube", pinned.packageName)
        assertTrue(pinned.explanation.contains("Opening YouTube"))
    }

    @Test
    fun twoPreferredPackagesOpenAChooser() {
        val tiktok = platform("tiktok", "TikTok")
        val targets = targetsFor(
            tiktok,
            "video/mp4",
            listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        )

        val decision = decide(tiktok, targets, webEntryUrl(tiktok))

        assertTrue(decision is ShareDecision.Chooser)
        val chooser = decision as ShareDecision.Chooser
        assertEquals(
            "2 TikTok apps can take this video; choose one in the share sheet.",
            chooser.explanation,
        )
    }

    @Test
    fun handlersWithoutThePreferredPackageSayInstallationCannotBeProven() {
        val youtube = platform("youtube", "YouTube")
        val targets = targetsFor(
            youtube,
            "video/mp4",
            listOf("com.google.android.apps.maps"),
        )

        val decision = decide(youtube, targets, webEntryUrl(youtube))

        assertTrue(decision is ShareDecision.Chooser)
        val chooser = decision as ShareDecision.Chooser
        assertTrue(chooser.explanation.contains("YouTube does not expose a share target here"))
        assertTrue(chooser.explanation.contains("cannot tell whether YouTube is installed"))
        assertTrue(chooser.explanation.contains("only a share target can be proven"))
    }

    @Test
    fun pornhubIsBlockedEvenWhenSomeAppCouldTakeTheVideo() {
        val pornhub = platform("pornhub", "Pornhub", entryUrl = null, available = false)
        val targets = ShareTargets(
            mimeType = "video/mp4",
            handlerPackages = listOf("com.example.videoeditor"),
            preferredPackages = emptyList(),
            multiplePreferred = false,
        )

        val decision = decide(pornhub, targets, webEntryUrl(pornhub))

        assertTrue(decision is ShareDecision.Blocked)
        val blocked = decision as ShareDecision.Blocked
        assertEquals("Pornhub has no share target on this device", blocked.title)
        assertTrue(blocked.message.contains("web uploader"))
        assertNull(blocked.webUrl)
    }

    @Test
    fun webEntryUrlIgnoresUnavailableAndNonHttpsTransports() {
        val platform = Platform(
            id = "youtube",
            name = "YouTube",
            transports = listOf(
                Transport(id = "api", available = false, entryUrl = "https://example.invalid/"),
                Transport(id = "webbridge", available = true, entryUrl = "http://studio.youtube.com/"),
                Transport(id = "agent-browser", available = true, entryUrl = "https://studio.youtube.com/"),
            ),
        )

        assertEquals("https://studio.youtube.com/", webEntryUrl(platform))
    }
}
