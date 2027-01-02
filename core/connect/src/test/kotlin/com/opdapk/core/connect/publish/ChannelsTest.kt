package com.opdapk.core.connect.publish

import com.opdapk.core.connect.Account
import com.opdapk.core.connect.Asked
import com.opdapk.core.connect.Media
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.Services
import com.opdapk.core.connect.Services.Companion.answer
import com.opdapk.core.connect.TestSealer
import com.opdapk.core.connect.problemOf
import com.opdapk.core.connect.temporaryFolder
import com.opdapk.core.model.bool
import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every platform from the first request to the post, against pretended servers. */
class ChannelsTest {
    private val services = Services()
    private val folder = temporaryFolder()
    private val accounts = mutableMapOf<Service, Account>()
    private var clock = 1_800_000_000_000L
    private val publisher = Publisher(File(folder, "posts.sealed"), TestSealer, services.http, { accounts.getValue(it) }, { clock }, { clock += it })

    @After fun close() {
        services.close()
        folder.deleteRecursively()
        assertEquals(emptyList<String>(), services.unexpected.toList())
    }

    private fun account(service: Service, vararg details: Pair<String, String>) {
        accounts[service] = Account("Trend", mapOf("token" to "token-of-the-test"), details.toMap())
    }

    private fun post(size: Long = 1000, audience: Audience = Audience.PUBLIC, title: String = "A title", description: String = "What it shows", seconds: Double? = 20.0, mime: String = "video/mp4", tags: List<String> = listOf("ai", "design")): Post {
        val file = File(folder, "clip-$size.mp4")
        if (!file.exists()) RandomAccessFile(file, "rw").use { it.setLength(size); it.write(1) }
        return Post(Media(file, "clip.mp4", mime, 1080, 1920, seconds), title, description, tags, audience, synthetic = true)
    }

    private fun send(service: Service, post: Post, progress: (Float) -> Unit = {}): Sent = runBlocking { publisher.send(service, "asset-1", post, progress) }

    /** Takes `Content-Range` pieces in order, and says how much arrived. */
    private class Pieces(private val size: Long) {
        var got = 0L
        fun take(asked: Asked): Boolean {
            val range = asked.header("Content-Range").orEmpty()
            assertTrue(range, range.endsWith("/$size"))
            if (range.startsWith("bytes */")) return got == size
            val (first, last) = range.removePrefix("bytes ").substringBefore('/').split('-').map { it.toLong() }
            assertEquals("a piece starts where the last one ended", got, first)
            assertEquals(last - first + 1, asked.body.size.toLong())
            got = last + 1
            return got == size
        }
    }

    @Test fun youTube() {
        account(Service.YOUTUBE)
        val pieces = Pieces(20_000_000)
        services.on("POST www.googleapis.com/upload/youtube/v3/videos") { answer(200, "", "Location" to "https://www.googleapis.com/upload/youtube/v3/session/1?upload_id=u") }
        services.on("PUT www.googleapis.com/upload/youtube/v3/session/1") { asked ->
            if (pieces.take(asked)) answer(200, """{"id":"abc"}""") else answer(308, "", "Range" to "bytes=0-${pieces.got - 1}")
        }
        val seen = mutableListOf<Float>()
        assertEquals("https://youtu.be/abc", send(Service.YOUTUBE, post(20_000_000, Audience.UNLISTED), seen::add).link)
        assertEquals(20_000_000, pieces.got)
        assertEquals(1f, seen.last())
        val video = services.asked.first().json
        assertEquals("unlisted", video.obj("status")?.string("privacyStatus"))
        assertEquals(true, video.obj("status")?.bool("containsSyntheticMedia"))
        assertEquals(false, video.obj("status")?.bool("selfDeclaredMadeForKids"))
        assertEquals(listOf("ai", "design"), video.obj("snippet")?.strings("tags"))
        assertEquals("Bearer token-of-the-test", services.asked.first().header("Authorization"))
        assertNull("the address of an upload is its own key", services.asked.last().header("Authorization"))
    }

    @Test fun vimeo() {
        account(Service.VIMEO)
        var got = 0L
        services.on("POST api.vimeo.com/me/videos", """{"uri":"/videos/77","link":"https://vimeo.com/77","upload":{"upload_link":"https://asia-files.tus.vimeo.com/files/77"}}""")
        services.on("HEAD asia-files.tus.vimeo.com/files/77") { answer(200, "", "Upload-Offset" to "$got") }
        services.on("PATCH asia-files.tus.vimeo.com/files/77") { asked ->
            assertEquals("$got", asked.header("Upload-Offset"))
            got += asked.body.size
            answer(204)
        }
        services.on("PATCH api.vimeo.com/videos/77", """{"link":"https://vimeo.com/77/secret"}""")
        assertEquals("https://vimeo.com/77/secret", send(Service.VIMEO, post(5000, Audience.UNLISTED)).link)
        assertEquals("nobody sees it before it is complete", "nobody", services.asked.first().json.obj("privacy")?.string("view"))
        assertEquals("unlisted", services.asked.last().json.obj("privacy")?.string("view"))
        assertEquals(5000, got)
    }

    private fun prepareTikTok(size: Long, states: MutableList<String>): Pieces {
        val pieces = Pieces(size)
        account(Service.TIKTOK)
        services.on("POST open.tiktokapis.com/v2/post/publish/creator_info/query/", """{"data":{"creator_username":"trend","privacy_level_options":["PUBLIC_TO_EVERYONE","SELF_ONLY"]},"error":{"code":"ok"}}""")
        for (path in listOf("inbox/video/init/", "video/init/")) {
            services.on("POST open.tiktokapis.com/v2/post/publish/$path", """{"data":{"publish_id":"p1","upload_url":"https://open-upload.tiktokapis.com/video/?id=1"},"error":{"code":"ok"}}""")
        }
        services.on("PUT open-upload.tiktokapis.com/video/") { asked -> answer(if (pieces.take(asked)) 201 else 206) }
        services.on("POST open.tiktokapis.com/v2/post/publish/status/fetch/") {
            answer(200, """{"data":{"status":"${if (states.size > 1) states.removeAt(0) else states[0]}","publicaly_available_post_id":[7001]},"error":{"code":"ok"}}""")
        }
        return pieces
    }

    @Test fun tikTokDraft() {
        val pieces = prepareTikTok(70_000_000, mutableListOf("PROCESSING_UPLOAD", "SEND_TO_USER_INBOX"))
        val sent = send(Service.TIKTOK, post(70_000_000, Audience.DRAFT))
        assertTrue(sent.draft)
        assertEquals(70_000_000, pieces.got)
        val source = services.asked.first().json.obj("source_info")
        assertEquals(32_000_000L, source?.long("chunk_size"))
        assertEquals("what is left over joins the last piece", 2L, source?.long("total_chunk_count"))
        assertEquals(Step.DRAFT, runBlocking { publisher.load() }.single().step)
    }

    @Test fun tikTokPost() {
        prepareTikTok(1000, mutableListOf("PUBLISH_COMPLETE"))
        assertEquals("https://www.tiktok.com/@trend/video/7001", send(Service.TIKTOK, post()).link)
        val info = services.last("POST open.tiktokapis.com/v2/post/publish/video/init/").json.obj("post_info")
        assertEquals("PUBLIC_TO_EVERYONE", info?.string("privacy_level"))
        assertEquals(true, info?.bool("is_aigc"))
        assertEquals("A title\n\nWhat it shows", info?.string("title"))
    }

    @Test fun tikTokSaysNoInsideAGoodAnswer() {
        prepareTikTok(1000, mutableListOf("PUBLISH_COMPLETE"))
        assertEquals("not offered to this account", Problem.INVALID, runBlocking { problemOf { publisher.send(Service.TIKTOK, "a", post(audience = Audience.FOLLOWERS)) } })
        services.on("POST open.tiktokapis.com/v2/post/publish/video/init/", """{"error":{"code":"unaudited_client_can_only_post_to_private_accounts","message":"x"}}""")
        assertEquals(Problem.FORBIDDEN, runBlocking { problemOf { publisher.send(Service.TIKTOK, "a", post()) } })
        assertEquals(0, services.count("PUT open-upload.tiktokapis.com/video/"))
    }

    @Test fun x() {
        account(Service.X)
        val parts = mutableListOf<String>()
        services.on("POST api.x.com/2/media/upload/initialize", """{"data":{"id":"55","expires_after_secs":86400}}""")
        services.on("POST api.x.com/2/media/upload/55/append") { asked -> parts += asked.text.substringAfter("segment_index").substringAfter("\r\n\r\n").substringBefore("\r\n"); answer(204) }
        services.on("POST api.x.com/2/media/upload/55/finalize", """{"data":{"id":"55","processing_info":{"state":"pending","check_after_secs":3}}}""")
        services.on("GET api.x.com/2/media/upload", """{"data":{"processing_info":{"state":"succeeded"}}}""")
        services.on("POST api.x.com/2/tweets", """{"data":{"id":"900"}}""")
        assertEquals("https://x.com/i/status/900", send(Service.X, post(9_000_000)).link)
        assertEquals(listOf("0", "1", "2"), parts)
        val asked = services.last("POST api.x.com/2/tweets").json
        assertEquals(listOf("55"), asked.obj("media")?.strings("media_ids"))
        assertEquals(true, asked.bool("made_with_ai"))
    }

    @Test fun xThatCannotReadTheFile() {
        account(Service.X)
        services.on("POST api.x.com/2/media/upload/initialize", """{"data":{"id":"55"}}""")
        services.on("POST api.x.com/2/media/upload/55/append") { answer(204) }
        services.on("POST api.x.com/2/media/upload/55/finalize", """{"data":{"processing_info":{"state":"failed","error":{"message":"unsupported codec"}}}}""")
        assertEquals(Problem.REJECTED, runBlocking { problemOf { publisher.send(Service.X, "a", post()) } })
        assertTrue("the next try starts over", runBlocking { publisher.load() }.isEmpty())
    }

    @Test fun bluesky() {
        account(Service.BLUESKY, "target" to "trend.bsky.social")
        services.on("POST bsky.social/xrpc/com.atproto.server.createSession", """{"did":"did:plc:1","accessJwt":"jwt-of-the-session","didDoc":{"service":[{"id":"#atproto_pds","serviceEndpoint":"https://pds.example"}]}}""")
        services.on("GET pds.example/xrpc/com.atproto.server.getServiceAuth") { asked -> answer(200, """{"token":"pass-for-${asked.query("lxm")}"}""") }
        services.on("GET video.bsky.app/xrpc/app.bsky.video.getUploadLimits", """{"canUpload":true}""")
        services.on("POST video.bsky.app/xrpc/app.bsky.video.uploadVideo", """{"jobStatus":{"jobId":"j1","state":"JOB_STATE_CREATED"}}""")
        var looks = 0
        services.on("GET video.bsky.app/xrpc/app.bsky.video.getJobStatus") {
            answer(200, if (++looks < 3) """{"jobStatus":{"state":"JOB_STATE_ENCODING"}}""" else """{"jobStatus":{"state":"JOB_STATE_COMPLETED","blob":{"${'$'}type":"blob","size":5}}}""")
        }
        services.on("POST pds.example/xrpc/com.atproto.repo.createRecord", "{}")
        val sent = send(Service.BLUESKY, post(description = "Grüße https://example.com/a now"))
        assertTrue(sent.link, sent.link.orEmpty().startsWith("https://bsky.app/profile/did:plc:1/post/"))
        assertEquals("did:web:pds.example", services.asked.first { it.query("lxm") == "com.atproto.repo.uploadBlob" }.query("aud"))
        assertEquals("Bearer pass-for-com.atproto.repo.uploadBlob", services.last("POST video.bsky.app/xrpc/app.bsky.video.uploadVideo").header("Authorization"))
        val asked = services.last("POST pds.example/xrpc/com.atproto.repo.createRecord").json
        assertTrue(asked.string("rkey").orEmpty().matches(Regex("[2-7a-z]{13}")))
        val record = asked.obj("record")
        val index = record?.objects("facets")?.single()?.obj("index")
        val bytes = record?.string("text").orEmpty().encodeToByteArray()
        assertEquals("https://example.com/a", bytes.copyOfRange(index?.long("byteStart")!!.toInt(), index.long("byteEnd")!!.toInt()).decodeToString())
        assertEquals(1080L, record?.obj("embed")?.obj("aspectRatio")?.long("width"))
    }

    @Test fun mastodon() {
        account(Service.MASTODON, "server" to "https://mastodon.example")
        services.on("GET mastodon.example/api/v2/instance", """{"configuration":{"statuses":{"max_characters":500},"media_attachments":{"video_size_limit":100000}}}""")
        services.on("POST mastodon.example/api/v2/media") { answer(202, """{"id":"31"}""") }
        var looks = 0
        services.on("GET mastodon.example/api/v1/media/31") { answer(if (++looks < 2) 206 else 200, """{"id":"31"}""") }
        services.on("POST mastodon.example/api/v1/statuses", """{"id":"8","url":"https://mastodon.example/@trend/8"}""")
        assertEquals("https://mastodon.example/@trend/8", send(Service.MASTODON, post(audience = Audience.FOLLOWERS)).link)
        val asked = services.last("POST mastodon.example/api/v1/statuses")
        assertEquals("private", asked.json.string("visibility"))
        assertTrue(asked.header("Idempotency-Key").orEmpty().length > 20)
        assertEquals(Problem.INVALID, runBlocking { problemOf { publisher.send(Service.MASTODON, "b", post(200_000)) } })
    }

    @Test fun telegram() {
        account(Service.TELEGRAM, "target" to "@trend_news")
        accounts[Service.TELEGRAM] = Account("Trend", mapOf("token" to "123:abc"), mapOf("target" to "@trend_news"))
        services.on("POST api.telegram.org/bot123:abc/sendVideo", """{"ok":true,"result":{"message_id":12,"chat":{"username":"trend_news"}}}""")
        services.on("POST api.telegram.org/bot123:abc/sendPhoto", """{"ok":true,"result":{"message_id":13,"chat":{"id":-1}}}""")
        assertEquals("https://t.me/trend_news/12", send(Service.TELEGRAM, post(audience = Audience.CHAT)).link)
        val asked = services.asked.last()
        assertTrue(asked.header("Content-Type").orEmpty().startsWith("multipart/form-data; boundary="))
        for (piece in listOf("name=\"chat_id\"", "@trend_news", "name=\"supports_streaming\"", "name=\"video\"; filename=\"clip.mp4\"")) assertTrue(piece, piece in asked.text)
        assertEquals("13", send(Service.TELEGRAM, post(audience = Audience.CHAT, mime = "image/png")).id)
    }

    @Test fun linkedIn() {
        account(Service.LINKEDIN, "target" to "urn:li:person:abc")
        services.on("POST api.linkedin.com/rest/videos") { asked ->
            if (asked.query("action") == "initializeUpload") {
                answer(200, """{"value":{"video":"urn:li:video:5","uploadToken":"","uploadInstructions":[{"firstByte":0,"lastByte":599,"uploadUrl":"https://www.linkedin.com/dms-uploads/1"},{"firstByte":600,"lastByte":999,"uploadUrl":"https://www.linkedin.com/dms-uploads/2"}]}}""")
            } else {
                answer(200)
            }
        }
        val sizes = mutableListOf<Int>()
        services.on("PUT www.linkedin.com/dms-uploads/*") { asked -> sizes += asked.body.size; answer(200, "", "ETag" to "\"tag-${sizes.size}\"") }
        services.on("GET api.linkedin.com/rest/videos/urn%3Ali%3Avideo%3A5", """{"status":"AVAILABLE"}""")
        services.on("POST api.linkedin.com/rest/posts") { answer(201, "", "x-restli-id" to "urn:li:share:6") }
        assertEquals("https://www.linkedin.com/feed/update/urn:li:share:6/", send(Service.LINKEDIN, post(description = "Made (with) #AI @home")).link)
        assertEquals(listOf(600, 400), sizes)
        val finish = services.asked.first { it.query("action") == "finalizeUpload" }.json.obj("finalizeUploadRequest")
        assertEquals(listOf("tag-1", "tag-2"), finish?.strings("uploadedPartIds"))
        assertEquals("A title\n\nMade \\(with\\) #AI \\@home", services.asked.last().json.string("commentary"))
        assertEquals("202611", services.asked.last().header("Linkedin-Version"))
    }

    @Test fun instagram() {
        account(Service.INSTAGRAM, "target" to "99")
        services.on("POST graph.facebook.com/v27.0/99/media", """{"id":"c1","uri":"https://rupload.facebook.com/ig-api-upload/v27.0/c1"}""")
        services.on("POST rupload.facebook.com/ig-api-upload/v27.0/c1", """{"success":true}""")
        var looks = 0
        services.on("GET graph.facebook.com/v27.0/c1") { answer(200, """{"status_code":"${if (++looks < 3) "IN_PROGRESS" else "FINISHED"}"}""") }
        services.on("POST graph.facebook.com/v27.0/99/media_publish", """{"id":"m1"}""")
        services.on("GET graph.facebook.com/v27.0/m1", """{"permalink":"https://www.instagram.com/reel/x/"}""")
        assertEquals("https://www.instagram.com/reel/x/", send(Service.INSTAGRAM, post()).link)
        val upload = services.last("POST rupload.facebook.com/ig-api-upload/v27.0/c1")
        assertEquals("OAuth token-of-the-test", upload.header("Authorization"))
        assertEquals("1000", upload.header("file_size"))
        assertEquals(true, services.asked.first().json.bool("is_ai_generated"))
    }

    @Test fun facebook() {
        account(Service.FACEBOOK, "target" to "20")
        services.on("POST graph.facebook.com/v27.0/20/video_reels") { asked ->
            answer(200, if (asked.json.string("upload_phase") == "start") """{"video_id":"v1","upload_url":"https://rupload.facebook.com/video-upload/v27.0/v1"}""" else """{"success":true}""")
        }
        services.on("POST rupload.facebook.com/video-upload/v27.0/v1", """{"success":true}""")
        services.on("GET graph.facebook.com/v27.0/v1", """{"permalink_url":"/reel/1"}""")
        assertEquals("https://www.facebook.com/reel/1", send(Service.FACEBOOK, post()).link)
        assertEquals("PUBLISHED", services.last("POST graph.facebook.com/v27.0/20/video_reels").json.string("video_state"))
        assertTrue(send(Service.FACEBOOK, post(audience = Audience.DRAFT)).draft)
        assertEquals("DRAFT", services.last("POST graph.facebook.com/v27.0/20/video_reels").json.string("video_state"))
    }

    @Test fun dailymotion() {
        account(Service.DAILYMOTION, "target" to "x1")
        services.on("POST api.dailymotion.com/v2/files/upload_sessions", """{"upload_url":"https://upload-01.dailymotion.com/upload?uuid=1"}""")
        services.on("POST upload-01.dailymotion.com/upload", """{"url":"https://upload-01.dailymotion.com/files/1.mp4"}""")
        services.on("POST api.dailymotion.com/v2/profiles/x1/videos", """{"video_id":"x9"}""")
        assertEquals("https://www.dailymotion.com/video/x9", send(Service.DAILYMOTION, post(audience = Audience.PRIVATE)).link)
        val asked = services.asked.last().json
        assertEquals("private", asked.string("visibility"))
        assertEquals("https://upload-01.dailymotion.com/files/1.mp4", asked.obj("source")?.string("file_url"))
        assertNull("the storage server gets no token", services.last("POST upload-01.dailymotion.com/upload").header("Authorization"))
    }

    @Test fun peerTube() {
        account(Service.PEERTUBE, "server" to "https://tube.example", "channel" to "7")
        val pieces = Pieces(40_000_000)
        services.on("POST tube.example/api/v1/videos/upload-resumable") { answer(201, "", "Location" to "//tube.example/api/v1/videos/upload-resumable?upload_id=u%2B1") }
        services.on("PUT tube.example/api/v1/videos/upload-resumable") { asked ->
            assertEquals("u+1", asked.query("upload_id"))
            if (pieces.take(asked)) answer(200, """{"video":{"id":1,"shortUUID":"short","uuid":"long"}}""") else answer(308, "", "Range" to "bytes=0-${pieces.got - 1}")
        }
        assertEquals("https://tube.example/w/short", send(Service.PEERTUBE, post(40_000_000, Audience.UNLISTED)).link)
        assertEquals(2L, services.asked.first().json.long("privacy"))
        assertEquals(7L, services.asked.first().json.long("channelId"))
    }

    @Test fun whatAPlatformWouldRefuseIsNeverSent() = runBlocking {
        Service.platforms.forEach { account(it) }
        suspend fun reason(service: Service, post: Post): String = try {
            publisher.send(service, "a", post)
            "sent"
        } catch (e: ServiceException) {
            assertEquals(Problem.INVALID, e.problem)
            e.message
        }
        assertEquals("YouTube takes videos only.", reason(Service.YOUTUBE, post(mime = "image/png")))
        assertEquals("Enter a title.", reason(Service.YOUTUBE, post(title = " ")))
        assertEquals("The title is longer than the 100 characters YouTube allows.", reason(Service.YOUTUBE, post(title = "x".repeat(101))))
        assertEquals("YouTube does not allow < and > in the title or the description.", reason(Service.YOUTUBE, post(title = "a <b>")))
        assertEquals("Telegram takes files up to 50 MB.", reason(Service.TELEGRAM, post(50_000_001, Audience.CHAT)))
        assertEquals("Facebook Page takes at most 90 seconds.", reason(Service.FACEBOOK, post(seconds = 120.0)))
        assertEquals("Instagram wants at least 3 seconds.", reason(Service.INSTAGRAM, post(seconds = 1.0)))
        assertEquals("X does not offer “Friends”.", reason(Service.X, post(audience = Audience.FRIENDS)))
        assertEquals("Title and description together are longer than the 280 characters X allows.", reason(Service.X, post(description = "x".repeat(280))))
        assertTrue(services.asked.isEmpty())
    }

    @Test fun countsLikeThePlatforms() {
        fun count(service: Service, text: String) = Channel.of(service, Desk(services.http, Account())).measure(text)
        assertEquals(5, count(Service.X, "Grüße"))
        assertEquals(4, count(Service.X, "设计"))
        assertEquals(2, count(Service.X, "\uD83D\uDE80"))
        assertEquals(27, count(Service.X, "See https://example.com/a/very/long/address/that/goes/on"))
        assertEquals(1, count(Service.MASTODON, "\uD83D\uDE80"))
        assertEquals(27, count(Service.MASTODON, "See https://example.com/a/very/long/address/that/goes/on"))
        assertEquals("a letter with a combining accent is one", 1, count(Service.BLUESKY, "e\u0301"))
        assertFalse(Service.platforms.any { Channel.limitsOf(it).audiences.isEmpty() })
    }
}
