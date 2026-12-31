package com.opdapk.core.connect.publish

import com.opdapk.core.connect.Account
import com.opdapk.core.connect.Media
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.Services
import com.opdapk.core.connect.Services.Companion.answer
import com.opdapk.core.connect.TestSealer
import com.opdapk.core.connect.problemOf
import com.opdapk.core.connect.temporaryFolder
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The promise that a file is posted at most once, whatever breaks in between. */
class PublisherTest {
    private val services = Services()
    private val folder = temporaryFolder()
    private var clock = 1_800_000_000_000L
    private val session = "www.googleapis.com/upload/youtube/v3/session/1"
    private val details = mapOf("target" to "trend.bsky.social", "server" to "https://mastodon.example")

    /** A new one each time, as after a restart of the app. */
    private fun publisher() = Publisher(
        File(folder, "posts.sealed"), TestSealer, services.http, { Account("Trend", mapOf("token" to "token-of-the-test"), details) }, { clock }, { clock += it },
    )

    @After fun close() {
        services.close()
        folder.deleteRecursively()
        assertEquals(emptyList<String>(), services.unexpected.toList())
    }

    private fun post(title: String = "A title", audience: Audience = Audience.PUBLIC, size: Int = 1000) =
        Post(Media(File(folder, "clip.mp4").apply { writeBytes(ByteArray(size)) }, "clip.mp4", "video/mp4", seconds = 20.0), title, "", emptyList(), audience, synthetic = false)

    private fun send(service: Service, post: Post = post()): Sent = runBlocking { publisher().send(service, "asset-1", post) }
    private fun fails(service: Service, post: Post = post()): Problem? = runBlocking { problemOf { publisher().send(service, "asset-1", post) } }
    private fun step(): Step? = runBlocking { publisher().load() }.firstOrNull()?.step

    private fun prepareYouTube(size: Int = 1000, onPiece: (got: Int) -> Boolean): () -> Int {
        var got = 0
        services.on("POST www.googleapis.com/upload/youtube/v3/videos") { got = 0; answer(200, "", "Location" to "https://$session") }
        services.on("PUT $session") { asked ->
            val before = got
            got += asked.body.size
            when {
                asked.body.size > 0 && !onPiece(before) -> Services.lost()
                got == size -> answer(200, """{"id":"abc"}""")
                got == 0 -> answer(308)
                else -> answer(308, "", "Range" to "bytes=0-${got - 1}")
            }
        }
        return { got }
    }

    @Test fun aLostAnswerIsAskedForInsteadOfPostingAgain() {
        prepareYouTube { false }
        assertEquals(Problem.OFFLINE, fails(Service.YOUTUBE))
        assertEquals(Step.POSTING, step())
        assertEquals("abc", send(Service.YOUTUBE).id)
        assertEquals("one upload, one video", 1, services.count("POST www.googleapis.com/upload/youtube/v3/videos"))
        assertEquals(Step.DONE, step())
    }

    @Test fun anUploadContinuesAfterTheAppWasClosed() {
        var breaks = 2
        val size = 20 * 1024 * 1024
        prepareYouTube(size) { before -> before < 8 * 1024 * 1024 || --breaks < 0 }
        // The first break is mended by itself, the second one hits the piece that makes the video.
        assertEquals(Problem.OFFLINE, fails(Service.YOUTUBE, post(size = size)))
        assertEquals("abc", send(Service.YOUTUBE, post(size = size)).id)
        assertEquals(1, services.count("POST www.googleapis.com/upload/youtube/v3/videos"))
    }

    @Test fun otherWordsStartOver() {
        prepareYouTube { true }
        services.on("PUT $session") { answer(503) }
        assertEquals(Problem.FAILED, fails(Service.YOUTUBE))
        prepareYouTube { true }
        services.on("PUT $session") { asked -> if (asked.body.size == 0) answer(308) else answer(200, """{"id":"abc"}""") }
        send(Service.YOUTUBE, post(title = "Another title"))
        assertEquals("Another title", services.last("POST www.googleapis.com/upload/youtube/v3/videos").json.obj("snippet")?.string("title"))
        assertEquals(2, services.count("POST www.googleapis.com/upload/youtube/v3/videos"))
    }

    @Test fun aPlatformThatCannotSayLeavesItToThePerson() {
        services.on("POST api.telegram.org/bottoken-of-the-test/sendVideo") { Services.lost() }
        val post = post(audience = Audience.CHAT)
        assertEquals(Problem.OFFLINE, fails(Service.TELEGRAM, post))
        assertEquals(Problem.UNCERTAIN, fails(Service.TELEGRAM, post))
        assertEquals(1, services.asked.size)
        services.on("POST api.telegram.org/bottoken-of-the-test/sendVideo", """{"ok":true,"result":{"message_id":12}}""")
        runBlocking { publisher().forget(Service.TELEGRAM, "asset-1") }
        assertEquals("12", send(Service.TELEGRAM, post).id)
    }

    @Test fun aRequestThatNeverLeftThePhoneMayBeRepeated() {
        services.unreachable += "api.telegram.org"
        val post = post(audience = Audience.CHAT)
        assertEquals(Problem.OFFLINE, fails(Service.TELEGRAM, post))
        assertEquals(Step.UPLOADING, step())
        services.unreachable.clear()
        services.on("POST api.telegram.org/bottoken-of-the-test/sendVideo", """{"ok":true,"result":{"message_id":12}}""")
        assertEquals("12", send(Service.TELEGRAM, post).id)
    }

    @Test fun aRefusedPostMayBeRepeated() {
        services.on("POST api.telegram.org/bottoken-of-the-test/sendVideo") { answer(403, """{"description":"bot is not a member"}""") }
        assertEquals(Problem.FORBIDDEN, fails(Service.TELEGRAM, post(audience = Audience.CHAT)))
        assertEquals(Problem.FORBIDDEN, fails(Service.TELEGRAM, post(audience = Audience.CHAT)))
        assertEquals(2, services.asked.size)
    }

    private fun prepareMastodon() {
        services.on("GET mastodon.example/api/v2/instance", "{}")
        services.on("POST mastodon.example/api/v2/media", """{"id":"31"}""")
        services.on("GET mastodon.example/api/v1/media/31", """{"id":"31"}""")
        services.on("POST mastodon.example/api/v1/statuses") { Services.lost() }
    }

    @Test fun mastodonGetsTheSameKeyAgainWithinTheHour() {
        prepareMastodon()
        assertEquals(Problem.OFFLINE, fails(Service.MASTODON))
        services.on("POST mastodon.example/api/v1/statuses", """{"id":"8"}""")
        clock += 10 * 60_000
        assertEquals("8", send(Service.MASTODON).id)
        val keys = services.asked.filter { it.at == "POST mastodon.example/api/v1/statuses" }.map { it.header("Idempotency-Key") }
        assertEquals(2, keys.size)
        assertEquals(keys[0], keys[1])
        assertEquals("the file went up once", 1, services.count("POST mastodon.example/api/v2/media"))
    }

    @Test fun mastodonForgetsTheKeyAfterAnHour() {
        prepareMastodon()
        assertEquals(Problem.OFFLINE, fails(Service.MASTODON))
        clock += 60 * 60_000
        assertEquals(Problem.UNCERTAIN, fails(Service.MASTODON))
        assertEquals(1, services.count("POST mastodon.example/api/v1/statuses"))
    }

    @Test fun blueskyIsAskedForThePostItWouldHave() {
        services.on("POST bsky.social/xrpc/com.atproto.server.createSession", """{"did":"did:plc:1","accessJwt":"jwt-of-the-session"}""")
        services.on("GET bsky.social/xrpc/com.atproto.server.getServiceAuth", """{"token":"pass"}""")
        services.on("GET video.bsky.app/xrpc/app.bsky.video.getUploadLimits", """{"canUpload":true}""")
        services.on("POST video.bsky.app/xrpc/app.bsky.video.uploadVideo", """{"jobId":"j1"}""")
        services.on("GET video.bsky.app/xrpc/app.bsky.video.getJobStatus", """{"jobStatus":{"blob":{"size":5}}}""")
        services.on("POST bsky.social/xrpc/com.atproto.repo.createRecord") { Services.lost() }
        assertEquals(Problem.OFFLINE, fails(Service.BLUESKY))
        services.on("GET bsky.social/xrpc/com.atproto.repo.getRecord", "{}")
        val key = services.last("POST bsky.social/xrpc/com.atproto.repo.createRecord").json.string("rkey").orEmpty()
        assertTrue(send(Service.BLUESKY).link.orEmpty().endsWith("/$key"))
        assertEquals(1, services.count("POST bsky.social/xrpc/com.atproto.repo.createRecord"))

        // The same thing again, but this time the post is not there.
        runBlocking { publisher().forget(Service.BLUESKY, "asset-1") }
        assertEquals(Problem.OFFLINE, fails(Service.BLUESKY))
        services.on("GET bsky.social/xrpc/com.atproto.repo.getRecord") { answer(400, """{"error":"RecordNotFound"}""") }
        services.on("POST bsky.social/xrpc/com.atproto.repo.createRecord", "{}")
        val second = services.last("POST bsky.social/xrpc/com.atproto.repo.createRecord").json.string("rkey").orEmpty()
        assertNotEquals(key, second)
        assertTrue(send(Service.BLUESKY).link.orEmpty().endsWith("/$second"))
    }

    @Test fun anUploadThePlatformForgotStartsOver() {
        var known = false
        services.on("POST www.googleapis.com/upload/youtube/v3/videos") { known = true; answer(200, "", "Location" to "https://$session") }
        services.on("PUT $session") { asked -> if (!known) answer(404) else if (asked.body.size == 0) answer(308) else answer(503) }
        assertEquals(Problem.FAILED, fails(Service.YOUTUBE, post()))
        // The step was the one that makes the video, so YouTube has to be asked, and it no longer knows.
        known = false
        assertEquals(Problem.UNCERTAIN, fails(Service.YOUTUBE, post()))
    }

    @Test fun anotherPostOfTheSameFileIsAllowedOnceItIsDone() {
        services.on("POST api.telegram.org/bottoken-of-the-test/sendVideo", """{"ok":true,"result":{"message_id":12}}""")
        send(Service.TELEGRAM, post(audience = Audience.CHAT))
        send(Service.TELEGRAM, post(audience = Audience.CHAT))
        assertEquals(2, services.asked.size)
        assertEquals(1, runBlocking { publisher().load() }.size)
        assertFalse("A title" in File(folder, "posts.sealed").readText())
    }
}
