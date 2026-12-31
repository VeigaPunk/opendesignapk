package com.opdapk.core.connect.publish

import com.opdapk.core.connect.OAuth
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.address
import com.opdapk.core.connect.bearer
import com.opdapk.core.connect.invalid
import com.opdapk.core.connect.segment
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.bool
import com.opdapk.core.model.int
import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import java.security.SecureRandom
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody.Companion.toRequestBody

/** The X API v2: a chunked media upload, then the post. */
internal class XPosts(desk: Desk) : Channel(
    Service.X, Limits(listOf(Audience.PUBLIC), text = 280, bytes = 512_000_000, labelsSynthetic = true), desk,
) {
    /** A link counts 23, most Latin, Greek and Cyrillic characters 1, everything else 2. */
    override fun measure(text: String): Int {
        val links = LINK.findAll(text).count()
        return 23 * links + codePoints(LINK.replace(text, "")).sumOf { code ->
            val narrow = code <= 0x10FF || code in 0x2000..0x200D || code in 0x2010..0x201F || code in 0x2032..0x2037
            val width: Int = if (narrow) 1 else 2
            width
        }
    }

    override suspend fun upload(post: Post, progress: Progress) {
        val size = post.media.size
        if ("media" !in progress) {
            val data = api.json("POST", "$MEDIA/initialize", "the start of the upload", auth, buildJsonObject {
                put("media_type", post.media.mime)
                put("total_bytes", size)
                put("media_category", "tweet_video")
            }).obj("data")
            val id = data?.string("id") ?: throw missing("the upload's ID")
            val lasts = (data.long("expires_after_secs") ?: 3600) * 1000
            progress.put("media" to id, "pieces" to "0", "expires" to (desk.now() + lasts - 300_000).toString())
        }
        val media = "$MEDIA/${segment(progress.need("media"))}"
        while (progress.number("pieces") * PIECE < size) {
            val from = progress.number("pieces") * PIECE
            val fields = mapOf("segment_index" to progress.need("pieces"))
            api.call("POST", "$media/append", "the upload", auth, form(post, "media", fields, from, minOf(PIECE, size - from)))
            progress.put("pieces" to (progress.number("pieces") + 1).toString())
        }
        var info = if ("finalized" in progress) status(progress) else {
            working(api.json("POST", "$media/finalize", "the end of the upload", auth)).also { progress.put("finalized" to "yes") }
        }
        var waited = 0L
        while (info != null && info.string("state") != "succeeded") {
            val pause = maxOf(info.long("check_after_secs") ?: 5, 1) * 1000
            waited += pause
            if (waited > PATIENCE) throw ServiceException(Problem.STILL_WORKING, "X is still working on the video. Try again in a few minutes; nothing is sent twice.")
            desk.pause(pause)
            info = status(progress)
        }
    }

    private suspend fun status(progress: Progress): JsonObject? =
        working(api.json("GET", address(MEDIA, "command" to "STATUS", "media_id" to progress.need("media")), "the look at the upload", auth))

    /** What X is still doing with the file; null when it is ready. */
    private fun working(answer: JsonObject): JsonObject? {
        val info = answer.obj("data")?.obj("processing_info")
        if (info?.string("state") == "failed") throw rejected(info.obj("error")?.string("message"))
        return info
    }

    override suspend fun publish(post: Post, progress: Progress): Sent {
        val made = api.json("POST", "$API/2/tweets", "the post", auth, buildJsonObject {
            put("text", post.text)
            putJsonObject("media") { putJsonArray("media_ids") { add(JsonPrimitive(progress.need("media"))) } }
            put("made_with_ai", post.synthetic)
        })
        val id = made.obj("data")?.string("id") ?: throw missing("the post's ID")
        return Sent(id, "https://x.com/i/status/$id")
    }

    private companion object {
        const val API = "https://api.x.com"
        const val MEDIA = "$API/2/media/upload"
        const val PIECE = 4_000_000L
        const val PATIENCE = 30 * 60_000L
    }
}

/** A post with a video on Bluesky. Its key is chosen here, so the server can always say whether it exists. */
internal class Bluesky(desk: Desk) : Channel(
    Service.BLUESKY, Limits(listOf(Audience.PUBLIC), text = 300, bytes = 300_000_000, seconds = 0.0..600.0), desk,
) {
    /** At least as many as the characters Bluesky counts: whole code points without combining marks. */
    override fun measure(text: String): Int = codePoints(text).count { it > 0xFFFF || it.toChar().category !in MARKS }

    private class Session(val did: String, val server: String, val auth: Map<String, String>)

    private suspend fun signIn(): Session {
        val answer = api.json("POST", "$HOST/xrpc/com.atproto.server.createSession", "the sign-in", body = buildJsonObject {
            put("identifier", account.detail("target"))
            put("password", account.secret("token"))
        })
        val did = answer.string("did") ?: throw missing("the account")
        val token = answer.string("accessJwt") ?: throw missing("a session")
        val server = answer.obj("didDoc")?.objects("service").orEmpty().firstOrNull { it.string("id").orEmpty().endsWith("#atproto_pds") }?.string("serviceEndpoint")
        return Session(did, (server?.takeIf { it.startsWith("https://") } ?: HOST).trimEnd('/'), bearer(token))
    }

    private suspend fun pass(session: Session, audience: String, method: String): Map<String, String> {
        val url = address(
            "${session.server}/xrpc/com.atproto.server.getServiceAuth",
            "aud" to "did:web:$audience", "lxm" to method, "exp" to (desk.now() / 1000 + 1800).toString(),
        )
        return bearer(api.json("GET", url, "the pass for the upload", session.auth).string("token") ?: throw missing("a pass for the upload"))
    }

    override suspend fun upload(post: Post, progress: Progress) {
        if ("blob" in progress) return
        if ("job" !in progress) {
            val session = signIn()
            val limits = api.json("GET", "$VIDEO/xrpc/app.bsky.video.getUploadLimits", "the question for the daily limit", pass(session, "video.bsky.app", "app.bsky.video.getUploadLimits"))
            if (limits.bool("canUpload") == false) {
                throw ServiceException(Problem.LIMITED, "Bluesky takes no video from this account now. It says: ${api.clean(limits.string("message") ?: limits.string("error").orEmpty())}")
            }
            val url = address("$VIDEO/xrpc/app.bsky.video.uploadVideo", "did" to session.did, "name" to "${OAuth.random(9)}.mp4")
            val pass = pass(session, session.server.toHttpUrl().host, "com.atproto.repo.uploadBlob")
            // 409 names the finished job of the same file.
            val answer = api.call("POST", url, "the upload", pass, part(post), { it == 200 || it == 409 }).json()
            val job = answer.obj("jobStatus") ?: answer
            progress.put("job" to (job.string("jobId") ?: throw rejected(job.string("message") ?: job.string("error"))), "expires" to later(1))
        }
        val blob = wait("the video") {
            val job = api.json("GET", address("$VIDEO/xrpc/app.bsky.video.getJobStatus", "jobId" to progress.need("job")), "the look at the upload").obj("jobStatus")
            if (job?.string("state") == "JOB_STATE_FAILED" && job.obj("blob") == null) throw rejected(job.string("message") ?: job.string("error"))
            job?.obj("blob")
        }
        progress.put("blob" to blob.toString(), "rkey" to key(desk.now()), "created" to Instant.ofEpochMilli(desk.now()).toString())
    }

    private fun record(post: Post, progress: Progress): JsonObject = buildJsonObject {
        put("\$type", "app.bsky.feed.post")
        put("text", post.text)
        put("createdAt", progress.need("created"))
        putJsonObject("embed") {
            put("\$type", "app.bsky.embed.video")
            put("video", OpdJson.parseToJsonElement(progress.need("blob")))
            put("alt", post.title)
            val (width, height) = post.media.width to post.media.height
            if (width != null && height != null && width > 0 && height > 0) putJsonObject("aspectRatio") { put("width", width); put("height", height) }
        }
        // A link can only be tapped with a facet, whose places count UTF-8 bytes.
        val links = LINK.findAll(post.text).toList()
        if (links.isNotEmpty()) put("facets", buildJsonArray {
            links.forEach { link ->
                add(buildJsonObject {
                    putJsonObject("index") {
                        put("byteStart", post.text.substring(0, link.range.first).encodeToByteArray().size)
                        put("byteEnd", post.text.substring(0, link.range.last + 1).encodeToByteArray().size)
                    }
                    putJsonArray("features") { add(buildJsonObject { put("\$type", "app.bsky.richtext.facet#link"); put("uri", link.value) }) }
                })
            }
        })
    }

    override suspend fun publish(post: Post, progress: Progress): Sent {
        val session = signIn()
        api.json("POST", "${session.server}/xrpc/com.atproto.repo.createRecord", "the post", session.auth, buildJsonObject {
            put("repo", session.did)
            put("collection", "app.bsky.feed.post")
            put("rkey", progress.need("rkey"))
            put("record", record(post, progress))
        })
        return sent(session, progress)
    }

    private fun sent(session: Session, progress: Progress) =
        Sent("at://${session.did}/app.bsky.feed.post/${progress.need("rkey")}", "https://bsky.app/profile/${session.did}/post/${progress.need("rkey")}")

    override suspend fun recover(post: Post, progress: Progress): Sent? {
        if ("rkey" !in progress) return null
        val session = signIn()
        val url = address("${session.server}/xrpc/com.atproto.repo.getRecord", "repo" to session.did, "collection" to "app.bsky.feed.post", "rkey" to progress.need("rkey"))
        val reply = api.call("GET", url, "the look for the post", session.auth, ok = { it == 200 || it == 400 || it == 404 })
        if (reply.status == 200) return sent(session, progress)
        if (reply.status == 404 || reply.json().string("error") == "RecordNotFound") return null
        throw api.refusal(reply, "the look for the post")
    }

    /** A record key that sorts by time: 53 bits of microseconds and 10 random ones in base 32. */
    private fun key(now: Long): String {
        val value = (now * 1000 shl 10) or SecureRandom().nextInt(1024).toLong()
        return (60 downTo 0 step 5).map { ALPHABET[((value shr it) and 31).toInt()] }.joinToString("")
    }

    private companion object {
        const val HOST = "https://bsky.social"
        const val VIDEO = "https://video.bsky.app"
        const val ALPHABET = "234567abcdefghijklmnopqrstuvwxyz"
        val MARKS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.ENCLOSING_MARK, CharCategory.COMBINING_SPACING_MARK)
    }
}

/** A status with one file on a Mastodon server. The same key within the hour gives the first status again. */
internal class Mastodon(desk: Desk) : Channel(
    Service.MASTODON, Limits(listOf(Audience.PUBLIC, Audience.UNLISTED, Audience.FOLLOWERS), text = 500, images = true), desk,
) {
    private val server get() = account.detail("server")

    override fun measure(text: String): Int = 23 * LINK.findAll(text).count() + codePoints(LINK.replace(text, "")).count()

    override suspend fun upload(post: Post, progress: Progress) {
        if ("media" !in progress) {
            val limits = api.json("GET", "$server/api/v2/instance", "the question for the server's limits").obj("configuration")
            val kind = if (post.media.mime.startsWith("image/")) "image_size_limit" else "video_size_limit"
            limits?.obj("media_attachments")?.long(kind)?.let { if (post.media.size > it) throw invalid("Your Mastodon server takes files up to ${com.opdapk.core.connect.sizeText(it)}.") }
            limits?.obj("statuses")?.int("max_characters")?.let { if (measure(post.text) > it) throw invalid("Your Mastodon server takes texts up to $it characters.") }
            val media = api.call("POST", "$server/api/v2/media", "the upload", auth, form(post, "file", mapOf("description" to post.title))).json()
            progress.put("media" to (media.string("id") ?: throw missing("the file's ID")), "key" to OAuth.random(18), "expires" to later(12))
        }
        wait("the file", sequenceOf(0L) + pauses()) {
            val reply = api.call("GET", "$server/api/v1/media/${segment(progress.need("media"))}", "the look at the upload", auth)
            reply.takeIf { it.status == 200 }
        }
    }

    override suspend fun publish(post: Post, progress: Progress): Sent {
        if ("asked" !in progress) progress.put("asked" to desk.now().toString())
        val status = api.json("POST", "$server/api/v1/statuses", "the post", auth + ("Idempotency-Key" to progress.need("key")), buildJsonObject {
            put("status", post.text)
            putJsonArray("media_ids") { add(JsonPrimitive(progress.need("media"))) }
            put("visibility", when (post.audience) { Audience.PUBLIC -> "public"; Audience.UNLISTED -> "unlisted"; else -> "private" })
        })
        return Sent(status.string("id") ?: throw missing("the post's ID"), status.string("url"))
    }

    override suspend fun recover(post: Post, progress: Progress): Sent? =
        if (desk.now() - progress.number("asked") < KEY_LASTS) null else super.recover(post, progress)

    private companion object {
        const val KEY_LASTS = 50 * 60_000L
    }
}

/** One message from a bot, which carries the file itself. */
internal class Telegram(desk: Desk) : Channel(
    Service.TELEGRAM, Limits(listOf(Audience.CHAT), text = 1024, bytes = 50_000_000, images = true), desk,
) {
    override suspend fun upload(post: Post, progress: Progress) {
        if (post.media.mime.startsWith("image/") && post.media.size > 10_000_000) throw invalid("Telegram takes pictures up to 10 MB.")
    }

    override suspend fun publish(post: Post, progress: Progress): Sent {
        val picture = post.media.mime.startsWith("image/")
        val fields = buildMap {
            put("chat_id", account.detail("target"))
            put("caption", post.text)
            if (!picture) {
                put("supports_streaming", "true")
                val (width, height) = post.media.width to post.media.height
                if (width != null && height != null) { put("width", "$width"); put("height", "$height") }
            }
        }
        val name = if (picture) "photo" else "video"
        val answer = api.call("POST", "https://api.telegram.org/bot${account.secret("token")}/send${name.replaceFirstChar { it.uppercase() }}", "the post", body = form(post, name, fields)).json()
        val message = answer.obj("result")
        val id = message?.long("message_id") ?: throw missing("the message")
        return Sent("$id", message.obj("chat")?.string("username")?.let { "https://t.me/$it/$id" })
    }
}

/** LinkedIn's Videos and Posts APIs. */
internal class LinkedIn(desk: Desk) : Channel(
    Service.LINKEDIN, Limits(listOf(Audience.PUBLIC, Audience.FRIENDS), text = 3000, bytes = 500_000_000, seconds = 3.0..1800.0), desk,
) {
    override val auth get() = super.auth + mapOf("Linkedin-Version" to VERSION, "X-Restli-Protocol-Version" to "2.0.0")

    override suspend fun upload(post: Post, progress: Progress) {
        if ("video" !in progress) {
            val opened = api.json("POST", "$VIDEOS?action=initializeUpload", "the start of the upload", auth, buildJsonObject {
                putJsonObject("initializeUploadRequest") {
                    put("owner", account.detail("target"))
                    put("fileSizeBytes", post.media.size)
                    put("uploadCaptions", false)
                    put("uploadThumbnail", false)
                }
            }).obj("value")
            val parts = opened?.objects("uploadInstructions").orEmpty().map {
                Triple(it.long("firstByte") ?: 0, it.long("lastByte") ?: 0, api.trusted(it.string("uploadUrl"), "linkedin.com"))
            }
            if (parts.lastOrNull()?.second != post.media.size - 1) throw missing("a complete plan for the upload")
            progress.put(
                "video" to (opened?.string("video") ?: throw missing("the video's ID")), "token" to opened.string("uploadToken").orEmpty(),
                "parts" to buildJsonArray { parts.forEach { (first, last, url) -> add(list(listOf("$first", "$last", url))) } }.toString(), "tags" to "[]", "expires" to later(23),
            )
        }
        if ("finalized" !in progress) {
            val parts = OpdJson.parseToJsonElement(progress.need("parts")).jsonArray.map { it.jsonArray.map { piece -> piece.jsonPrimitive.content } }
            while (tags(progress).size < parts.size) {
                val done = tags(progress)
                val (first, last, url) = parts[done.size]
                val from = first.toLong()
                val reply = api.call("PUT", url, "the upload", mapOf("Content-Type" to "application/octet-stream"), part(post, from, last.toLong() - from + 1, "application/octet-stream"))
                progress.put("tags" to list(done + (reply.header("ETag")?.trim('"') ?: throw missing("a receipt for a piece"))).toString())
            }
            api.json("POST", "$VIDEOS?action=finalizeUpload", "the end of the upload", auth, buildJsonObject {
                putJsonObject("finalizeUploadRequest") {
                    put("video", progress.need("video"))
                    put("uploadToken", progress.need("token"))
                    put("uploadedPartIds", list(tags(progress)))
                }
            })
            progress.put("finalized" to "yes")
        }
        wait("the video") {
            val reply = api.call("GET", "$VIDEOS/${segment(progress.need("video"))}", "the look at the upload", auth, ok = { it == 200 || it == 403 })
            when (reply.json().string("status")) {
                "AVAILABLE" -> true
                "PROCESSING_FAILED" -> throw rejected(null)
                // A token that may post but not read learns the rest from the post itself.
                else -> if (reply.status == 403) true else null
            }
        }
    }

    private fun tags(progress: Progress): List<String> = (OpdJson.parseToJsonElement(progress.need("tags")) as JsonArray).mapNotNull { it.jsonPrimitive.contentOrNull }

    override suspend fun publish(post: Post, progress: Progress): Sent {
        val reply = api.call("POST", "https://api.linkedin.com/rest/posts", "the post", auth, buildJsonObject {
            put("author", account.detail("target"))
            put("commentary", plainText(post.text))
            put("visibility", if (post.audience == Audience.PUBLIC) "PUBLIC" else "CONNECTIONS")
            putJsonObject("distribution") {
                put("feedDistribution", "MAIN_FEED")
                putJsonArray("targetEntities") {}
                putJsonArray("thirdPartyDistributionChannels") {}
            }
            putJsonObject("content") { putJsonObject("media") { put("title", post.title); put("id", progress.need("video")) } }
            put("lifecycleState", "PUBLISHED")
            put("isReshareDisabledByAuthor", false)
        }.toString().toRequestBody(JSON))
        val urn = reply.header("x-restli-id") ?: throw missing("the post's ID")
        return Sent(urn, "https://www.linkedin.com/feed/update/$urn/")
    }

    internal companion object {
        const val VERSION = "202611"
        private const val VIDEOS = "https://api.linkedin.com/rest/videos"

        /** Escapes the signs LinkedIn's text format gives a meaning, and leaves #hashtags alone. */
        fun plainText(text: String): String = buildString {
            text.forEachIndexed { at, char ->
                val word = { index: Int -> text.getOrNull(index)?.let { it.isLetterOrDigit() || it == '_' } == true }
                if (char in "|{}@[]()<>\\*_~" || (char == '#' && (!word(at + 1) || word(at - 1)))) append('\\')
                append(char)
            }
        }
    }
}

/** What Instagram and Facebook share. */
internal abstract class Graph(service: Service, limits: Limits, desk: Desk) : Channel(service, limits, desk) {
    protected suspend fun transfer(url: String?, post: Post, offset: Long = 0) {
        val headers = mapOf("Authorization" to "OAuth ${account.secret("token")}", "offset" to "$offset", "file_size" to "${post.media.size}")
        val reply = api.call("POST", api.trusted(url, "rupload.facebook.com"), "the upload", headers, part(post, offset, type = "application/octet-stream")).json()
        if (reply.bool("success") != true) throw ServiceException(Problem.FAILED, "${service.label} did not confirm that it has the file. Try again.")
    }

    /** The public link, when there is one already; a post without it is still a post. */
    protected suspend fun link(id: String, field: String): String? {
        val link = try {
            api.json("GET", "$API/$id?fields=$field", "the question for the link", auth).string(field)
        } catch (_: ServiceException) {
            null
        }
        return link?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("/")) "https://www.facebook.com$it" else it }
    }

    internal companion object {
        const val API = "https://graph.facebook.com/v27.0"
    }
}

/** A Reel on an Instagram professional account. */
internal class Instagram(desk: Desk) : Graph(
    Service.INSTAGRAM, Limits(listOf(Audience.PUBLIC), text = 2200, bytes = 300_000_000, seconds = 3.0..900.0, labelsSynthetic = true), desk,
) {
    override suspend fun upload(post: Post, progress: Progress) {
        if ("container" !in progress) {
            // A container takes the file once, so a broken transfer gets a new one.
            val made = api.json("POST", "$API/${account.detail("target")}/media", "the start of the upload", auth, buildJsonObject {
                put("media_type", "REELS")
                put("upload_type", "resumable")
                put("caption", post.text)
                put("is_ai_generated", post.synthetic)
            })
            val id = made.string("id") ?: throw missing("a place for the file")
            transfer(made.string("uri"), post)
            progress.put("container" to id, "expires" to later(23))
        }
        // Meta asks for at most one look a minute; short videos are ready before the first full one.
        wait("the Reel", sequenceOf(10_000L, 20_000L, 30_000L) + List(10) { 60_000L }) { if (status(progress) == "FINISHED") true else null }
    }

    private suspend fun status(progress: Progress): String? {
        val status = api.json("GET", "$API/${progress.need("container")}?fields=status_code", "the look at the upload", auth).string("status_code")
        if (status == "ERROR" || status == "EXPIRED") throw rejected(null)
        return status
    }

    override suspend fun publish(post: Post, progress: Progress): Sent {
        val id = api.json("POST", "$API/${account.detail("target")}/media_publish", "the post", auth, buildJsonObject { put("creation_id", progress.need("container")) }).string("id")
            ?: throw missing("the post's ID")
        return Sent(id, link(id, "permalink"))
    }

    override suspend fun recover(post: Post, progress: Progress): Sent? {
        if ("container" !in progress || status(progress) != "PUBLISHED") return null
        return Sent(progress.need("container"), note = "Instagram has published the Reel but no longer says under which link.")
    }
}

/** A Reel on a Facebook Page. */
internal class Facebook(desk: Desk) : Graph(
    Service.FACEBOOK, Limits(listOf(Audience.PUBLIC, Audience.DRAFT), seconds = 3.0..90.0, labelsSynthetic = true), desk,
) {
    private val reels get() = "$API/${account.detail("target")}/video_reels"

    override suspend fun upload(post: Post, progress: Progress) {
        if ("transferred" in progress) return
        var offset = 0L
        if ("video" in progress) {
            val phase = status(progress).obj("uploading_phase")
            // Meta's reference spells the field the first way.
            offset = phase?.long("bytes_transfered") ?: phase?.long("bytes_transferred") ?: 0
        } else {
            val made = api.json("POST", reels, "the start of the upload", auth, buildJsonObject { put("upload_phase", "start") })
            progress.put("video" to (made.string("video_id") ?: throw missing("the video's ID")), "url" to made.string("upload_url").orEmpty(), "expires" to later(23))
        }
        if (offset < post.media.size) transfer(progress["url"], post, offset)
        progress.put("transferred" to "yes")
    }

    private suspend fun status(progress: Progress): JsonObject {
        val status = api.json("GET", "$API/${progress.need("video")}?fields=status", "the look at the upload", auth).obj("status") ?: JsonObject(emptyMap())
        if (status.string("video_status") in setOf("error", "expired")) throw rejected(null)
        return status
    }

    override suspend fun publish(post: Post, progress: Progress): Sent {
        val reply = api.json("POST", reels, "the post", auth, buildJsonObject {
            put("upload_phase", "finish")
            put("video_id", progress.need("video"))
            put("title", post.title)
            put("description", post.text)
            put("video_state", if (post.audience == Audience.DRAFT) "DRAFT" else "PUBLISHED")
            put("is_ai_generated", post.synthetic)
        })
        if (reply.bool("success") != true) throw missing("a confirmation of the Reel")
        return sent(post, progress)
    }

    private suspend fun sent(post: Post, progress: Progress): Sent {
        val id = progress.need("video")
        if (post.audience == Audience.DRAFT) return Sent(id, draft = true, note = "Finish the draft in Meta Business Suite.")
        for (pause in pauses(limit = 20_000)) {
            link(id, "permalink_url")?.let { return Sent(id, it) }
            desk.pause(pause)
        }
        return Sent(id, note = "Facebook is still working on the Reel and has no link yet.")
    }

    override suspend fun recover(post: Post, progress: Progress): Sent? {
        val phase = status(progress).obj("publishing_phase")?.string("status")
        return if (phase == null || phase == "not_started") null else sent(post, progress)
    }
}
