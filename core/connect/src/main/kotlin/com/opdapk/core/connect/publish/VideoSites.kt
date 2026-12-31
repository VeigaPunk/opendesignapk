package com.opdapk.core.connect.publish

import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.Reply
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.address
import com.opdapk.core.connect.invalid
import com.opdapk.core.connect.segment
import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

internal val JSON = "application/json; charset=utf-8".toMediaType()

internal fun list(items: List<String>) = buildJsonArray { items.forEach { add(JsonPrimitive(it)) } }

/**
 * The YouTube Data API's resumable upload. The last piece of the file is what creates the video, so it
 * is the [publish] step; YouTube then says for the same address whether it has it.
 */
internal class YouTube(desk: Desk) : Channel(
    Service.YOUTUBE,
    Limits(
        listOf(Audience.PUBLIC, Audience.UNLISTED, Audience.PRIVATE), title = 100, description = 5000, bytes = 256L shl 30,
        seconds = 0.0..43_200.0, tags = 500, asksKids = true, labelsSynthetic = true,
    ),
    desk,
) {
    override suspend fun upload(post: Post, progress: Progress) {
        if (listOf(post.title, post.description).any { '<' in it || '>' in it }) throw invalid("YouTube does not allow < and > in the title or the description.")
        if ("session" !in progress) {
            val opened = api.call(
                "POST", "https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status", "the start of the upload",
                auth + mapOf("X-Upload-Content-Length" to post.media.size.toString(), "X-Upload-Content-Type" to post.media.mime),
                video(post).toString().toRequestBody(JSON),
            )
            progress.put("session" to api.trusted(opened.header("Location"), "googleapis.com"), "sent" to "0", "expires" to later(6))
        } else {
            val asked = ask(progress, post)
            // With everything there already, the publish step only asks for the video.
            progress.put("sent" to (if (asked.status == MORE) received(asked) else post.media.size).toString())
        }
        while (post.media.size - progress.number("sent") > CHUNK) {
            val from = progress.number("sent")
            val reply = piece(post, progress, from, CHUNK)
            if (reply.status != MORE) return progress.put("sent" to post.media.size.toString())
            val at = received(reply)
            if (at <= from) throw ServiceException(Problem.FAILED, "YouTube did not take the next piece of the file. Try again later.")
            progress.put("sent" to at.toString())
        }
    }

    override suspend fun publish(post: Post, progress: Progress): Sent {
        var from = progress.number("sent")
        repeat(MAX_PIECES) {
            val reply = if (from < post.media.size) piece(post, progress, from, minOf(CHUNK, post.media.size - from)) else ask(progress, post)
            if (reply.status != MORE) return sent(reply)
            from = received(reply)
        }
        throw ServiceException(Problem.FAILED, "YouTube did not take the end of the file. Try again later.")
    }

    override suspend fun recover(post: Post, progress: Progress): Sent? {
        if ("session" !in progress) return null
        val reply = try {
            ask(progress, post)
        } catch (e: ServiceException) {
            if (e.problem == Problem.NOT_FOUND) return super.recover(post, progress)
            throw e
        }
        if (reply.status != MORE) return sent(reply)
        progress.put("sent" to received(reply).toString())
        return null
    }

    private suspend fun ask(progress: Progress, post: Post): Reply =
        api.call("PUT", progress.need("session"), "the upload", mapOf("Content-Range" to "bytes */${post.media.size}"), ok = ::fine)

    private suspend fun piece(post: Post, progress: Progress, from: Long, length: Long): Reply = api.call(
        "PUT", progress.need("session"), "the upload", mapOf("Content-Range" to "bytes $from-${from + length - 1}/${post.media.size}"), part(post, from, length), ::fine,
    )

    private fun fine(status: Int) = status in 200..299 || status == MORE

    /** `Range: bytes=0-N` names the last byte YouTube holds. */
    private fun received(reply: Reply): Long = reply.header("Range")?.substringAfterLast('-')?.trim()?.toLongOrNull()?.plus(1) ?: 0

    private fun sent(reply: Reply): Sent {
        val id = reply.json().string("id") ?: throw missing("the video's ID")
        return Sent(id, "https://youtu.be/$id")
    }

    private fun video(post: Post): JsonObject = buildJsonObject {
        putJsonObject("snippet") {
            put("title", post.title)
            put("description", post.description)
            put("categoryId", "22")
            if (post.tags.isNotEmpty()) put("tags", list(post.tags))
        }
        putJsonObject("status") {
            // Left out, it would mean public.
            put("privacyStatus", when (post.audience) { Audience.PUBLIC -> "public"; Audience.UNLISTED -> "unlisted"; else -> "private" })
            put("selfDeclaredMadeForKids", post.madeForKids)
            put("containsSyntheticMedia", post.synthetic)
        }
    }

    private companion object {
        /** “Resume Incomplete”, in this protocol. */
        const val MORE = 308
        const val CHUNK = 8L * 1024 * 1024
        const val MAX_PIECES = 5
    }
}

/** Vimeo's tus upload into a video nobody can see; [publish] then sets who may. */
internal class Vimeo(desk: Desk) : Channel(
    Service.VIMEO,
    Limits(listOf(Audience.PUBLIC, Audience.UNLISTED, Audience.PRIVATE), title = 128, description = 5000, bytes = 300_000_000_000, seconds = 0.0..86_400.0),
    desk,
) {
    override val auth get() = mapOf("Authorization" to "bearer ${account.secret("token")}", "Accept" to ACCEPT)

    override suspend fun upload(post: Post, progress: Progress) {
        val size = post.media.size
        if ("link" !in progress) {
            val made = api.json("POST", "$API/me/videos", "the start of the upload", auth, buildJsonObject {
                putJsonObject("upload") { put("approach", "tus"); put("size", size) }
                put("name", post.title)
                put("description", post.description)
                putJsonObject("privacy") { put("view", "nobody") }
            })
            val uri = made.string("uri")?.takeIf { it.startsWith("/videos/") } ?: throw missing("the video's address")
            progress.put(
                "uri" to uri, "link" to api.trusted(made.obj("upload")?.string("upload_link"), "vimeo.com"),
                "page" to made.string("link").orEmpty(), "expires" to later(20),
            )
        }
        var at = offset(progress)
        repeat(2) {
            if (at < size) {
                api.call(
                    "PATCH", progress.need("link"), "the upload", mapOf("Tus-Resumable" to "1.0.0", "Upload-Offset" to at.toString()),
                    part(post, at, type = "application/offset+octet-stream"),
                )
                at = offset(progress)
            }
        }
        if (at != size) throw ServiceException(Problem.FAILED, "Vimeo did not get the whole file. Try again.")
    }

    private suspend fun offset(progress: Progress): Long =
        api.call("HEAD", progress.need("link"), "the upload", mapOf("Tus-Resumable" to "1.0.0", "Accept" to ACCEPT)).header("Upload-Offset")?.trim()?.toLongOrNull()
            ?: throw missing("how much of the file it has")

    override suspend fun publish(post: Post, progress: Progress): Sent {
        val view = when (post.audience) { Audience.PUBLIC -> "anybody"; Audience.UNLISTED -> "unlisted"; else -> "nobody" }
        val now = api.json("PATCH", API + progress.need("uri"), "the choice of who can see the video", auth, buildJsonObject {
            putJsonObject("privacy") { put("view", view) }
        })
        val id = progress.need("uri").substringAfterLast('/')
        return Sent(id, now.string("link") ?: progress["page"]?.takeIf { it.isNotEmpty() } ?: "https://vimeo.com/$id", note = "Vimeo needs a few minutes to prepare the video.")
    }

    /** Setting the same thing twice changes nothing. */
    override suspend fun recover(post: Post, progress: Progress): Sent? = null

    private companion object {
        const val API = "https://api.vimeo.com"
        const val ACCEPT = "application/vnd.vimeo.*+json;version=3.4"
    }
}

/** TikTok's Content Posting API: a draft for the person's inbox, or a post. The last piece of the file completes either. */
internal class TikTok(desk: Desk) : Channel(
    Service.TIKTOK,
    Limits(
        listOf(Audience.DRAFT, Audience.PRIVATE, Audience.FRIENDS, Audience.FOLLOWERS, Audience.PUBLIC), text = 2200, bytes = 4_000_000_000,
        seconds = 0.0..600.0, labelsSynthetic = true,
    ),
    desk,
) {
    private fun level(audience: Audience) = when (audience) {
        Audience.PUBLIC -> "PUBLIC_TO_EVERYONE"
        Audience.FOLLOWERS -> "FOLLOWER_OF_CREATOR"
        Audience.FRIENDS -> "MUTUAL_FOLLOW_FRIENDS"
        else -> "SELF_ONLY"
    }

    /** The size of a piece and how many there are; what is left over joins the last one. */
    private fun pieces(size: Long): Pair<Long, Int> = maxOf(1, (size / PIECE).toInt()).let { (if (it == 1) size else PIECE) to it }

    /** TikTok can answer 200 with an error inside, so the code decides. */
    private suspend fun ask(path: String, what: String, body: JsonObject = JsonObject(emptyMap())): JsonObject {
        val answer = api.json("POST", "$API/v2/post/publish/$path", what, auth, body)
        val error = answer.obj("error")
        val code = error?.string("code")
        if (code != "ok") {
            throw when (code) {
                "unaudited_client_can_only_post_to_private_accounts" -> ServiceException(Problem.FORBIDDEN, "TikTok has not reviewed your developer app yet, so it only posts to private accounts. Send a draft instead, or choose “Only me”.")
                "scope_not_authorized" -> ServiceException(Problem.SIGNED_OUT, "TikTok did not get the permission for this. Sign in again and allow everything it lists.")
                "spam_risk_too_many_posts", "spam_risk_too_many_pending_share", "rate_limit_exceeded" -> ServiceException(Problem.LIMITED, "TikTok takes no more posts from this account for now. Try again tomorrow.")
                else -> ServiceException(Problem.FORBIDDEN, "TikTok refused $what. It says: ${api.clean(error?.string("message").orEmpty().ifBlank { code.orEmpty() })}")
            }
        }
        return answer.obj("data") ?: JsonObject(emptyMap())
    }

    override suspend fun upload(post: Post, progress: Progress) {
        val (piece, count) = pieces(post.media.size)
        if ("publish_id" !in progress) {
            var creator = ""
            if (post.audience != Audience.DRAFT) {
                val info = ask("creator_info/query/", "the question what this account allows")
                val allowed = info.strings("privacy_level_options")
                if (level(post.audience) !in allowed) throw invalid("This TikTok account does not offer “${post.audience.label}”.")
                creator = info.string("creator_username").orEmpty()
            }
            val body = buildJsonObject {
                putJsonObject("source_info") {
                    put("source", "FILE_UPLOAD")
                    put("video_size", post.media.size)
                    put("chunk_size", piece)
                    put("total_chunk_count", count)
                }
                if (post.audience != Audience.DRAFT) putJsonObject("post_info") {
                    put("title", post.text)
                    put("privacy_level", level(post.audience))
                    put("is_aigc", post.synthetic)
                    put("brand_content_toggle", false)
                    put("brand_organic_toggle", false)
                }
            }
            val opened = ask(if (post.audience == Audience.DRAFT) "inbox/video/init/" else "video/init/", "the start of the upload", body)
            progress.put(
                "publish_id" to (opened.string("publish_id") ?: throw missing("the upload's ID")),
                "url" to api.trusted(opened.string("upload_url"), "tiktokapis.com", "tiktok.com"), "pieces" to "0", "creator" to creator, "expires" to later(1),
            )
        }
        while (progress.number("pieces") < count - 1) {
            put(post, progress)
            progress.put("pieces" to (progress.number("pieces") + 1).toString())
        }
    }

    private suspend fun put(post: Post, progress: Progress) {
        val size = post.media.size
        val (piece, count) = pieces(size)
        val index = progress.number("pieces")
        val first = index * piece
        val last = if (index == count - 1L) size - 1 else first + piece - 1
        api.call("PUT", progress.need("url"), "the upload", mapOf("Content-Range" to "bytes $first-$last/$size"), part(post, first, last - first + 1))
    }

    private suspend fun status(progress: Progress): JsonObject {
        val status = ask("status/fetch/", "the look at the upload", buildJsonObject { put("publish_id", progress.need("publish_id")) })
        if (status.string("status") == "FAILED") throw rejected(status.string("fail_reason"))
        return status
    }

    private fun done(post: Post, progress: Progress, status: JsonObject): Sent? {
        val state = status.string("status")
        val id = progress.need("publish_id")
        if (post.audience == Audience.DRAFT) {
            return if (state == "SEND_TO_USER_INBOX" || state == "PUBLISH_COMPLETE") Sent(id, draft = true, note = DRAFT) else null
        }
        if (state != "PUBLISH_COMPLETE") return null
        // The field really is spelled this way.
        val public = (status["publicaly_available_post_id"] as? kotlinx.serialization.json.JsonArray)?.firstOrNull()?.let { (it as? JsonPrimitive)?.content }
        val creator = progress["creator"].orEmpty()
        return Sent(public ?: id, if (public != null && creator.isNotEmpty()) "https://www.tiktok.com/@$creator/video/$public" else null)
    }

    override suspend fun publish(post: Post, progress: Progress): Sent {
        put(post, progress)
        for (pause in pauses(limit = 180_000)) {
            desk.pause(pause)
            val status = try {
                status(progress)
            } catch (e: ServiceException) {
                if (e.problem == Problem.REJECTED) throw e
                // TikTok has every byte, so a failed look must not undo that.
                break
            }
            done(post, progress, status)?.let { return it }
        }
        return Sent(progress.need("publish_id"), draft = post.audience == Audience.DRAFT, note = "TikTok has the video and is still working on it.")
    }

    override suspend fun recover(post: Post, progress: Progress): Sent? {
        val status = status(progress)
        if (status.string("status") == "PROCESSING_UPLOAD" && (status.long("uploaded_bytes") ?: 0) < post.media.size) return null
        return done(post, progress, status) ?: Sent(progress.need("publish_id"), draft = post.audience == Audience.DRAFT, note = "TikTok has the video and is still working on it.")
    }

    private companion object {
        const val API = "https://open.tiktokapis.com"
        const val PIECE = 32_000_000L
        const val DRAFT = "Open TikTok's inbox to add the caption, choose who can see it and post it."
    }
}

/** Dailymotion's API v2. */
internal class Dailymotion(desk: Desk) : Channel(
    Service.DAILYMOTION,
    Limits(listOf(Audience.PUBLIC, Audience.PRIVATE), title = 255, description = 3000, asksKids = true, labelsSynthetic = true),
    desk,
) {
    override suspend fun upload(post: Post, progress: Progress) {
        if ("url" in progress) return
        val session = api.json("POST", "$API/v2/files/upload_sessions", "the start of the upload", auth)
        val target = api.trusted(session.string("upload_url"), "dailymotion.com")
        val stored = api.call("POST", target, "the upload", body = form(post, "file", emptyMap())).json()
        progress.put("url" to api.trusted(stored.string("url"), "dailymotion.com"), "expires" to later(3))
    }

    override suspend fun publish(post: Post, progress: Progress): Sent {
        val made = api.json("POST", "$API/v2/profiles/${segment(account.detail("target"))}/videos", "the post", auth, buildJsonObject {
            put("title", post.title)
            put("visibility", if (post.audience == Audience.PUBLIC) "public" else "private")
            put("is_for_kids", post.madeForKids)
            put("is_ai_altered", post.synthetic)
            putJsonObject("source") { put("file_url", progress.need("url")) }
            if (post.description.isNotBlank()) put("description", post.description)
            if (post.tags.isNotEmpty()) put("tags", list(post.tags))
        })
        val id = made.string("video_id") ?: made.string("id") ?: throw missing("the video's ID")
        return Sent(id, "https://www.dailymotion.com/video/$id")
    }

    private companion object {
        const val API = "https://api.dailymotion.com"
    }
}

/** A PeerTube server's resumable upload; its last piece creates the video. */
internal class PeerTube(desk: Desk) : Channel(
    Service.PEERTUBE,
    Limits(listOf(Audience.PUBLIC, Audience.UNLISTED, Audience.PRIVATE), title = 120, description = 10_000),
    desk,
) {
    private val url get() = "${account.detail("server")}/api/v1/videos/upload-resumable"

    /** No piece may be under a ten-thousandth of the file. */
    private fun piece(size: Long) = maxOf(PIECE, (size + 9_999) / 10_000)

    override suspend fun upload(post: Post, progress: Progress) {
        val size = post.media.size
        if ("upload_id" !in progress) {
            val opened = api.call(
                "POST", url, "the start of the upload", auth + mapOf("X-Upload-Content-Length" to size.toString(), "X-Upload-Content-Type" to post.media.mime),
                buildJsonObject {
                    put("name", post.title)
                    put("channelId", account.detail("channel").toLong())
                    put("filename", post.media.name)
                    put("privacy", when (post.audience) { Audience.PUBLIC -> 1; Audience.UNLISTED -> 2; else -> 3 })
                    if (post.description.isNotBlank()) put("description", post.description)
                    if (post.tags.isNotEmpty()) put("tags", list(post.tags.take(5)))
                }.toString().toRequestBody(JSON),
            )
            // The address may come without a host.
            val location = opened.header("Location").orEmpty()
            val id = (location.toHttpUrlOrNull() ?: "https://server.invalid/?${location.substringAfter('?', "")}".toHttpUrlOrNull())?.queryParameter("upload_id")
            progress.put("upload_id" to (id ?: throw missing("the upload's ID")), "sent" to "0", "expires" to later(1))
        }
        while (size - progress.number("sent") > piece(size)) {
            put(post, progress)
            // An upload stays open for an hour after its last piece.
            progress.put("sent" to (progress.number("sent") + piece(size)).toString(), "expires" to later(1))
        }
    }

    private suspend fun put(post: Post, progress: Progress): Reply {
        val size = post.media.size
        val from = progress.number("sent")
        val last = minOf(from + piece(size), size) - 1
        return api.call(
            "PUT", address(url, "upload_id" to progress.need("upload_id")), "the upload", auth + ("Content-Range" to "bytes $from-$last/$size"),
            part(post, from, last - from + 1, "application/octet-stream"), { it == 200 || it == 308 },
        )
    }

    override suspend fun publish(post: Post, progress: Progress): Sent {
        val video = put(post, progress).json().obj("video")
        val id = video?.string("uuid") ?: throw missing("the video's ID")
        return Sent(id, "${account.detail("server")}/w/${segment(video.string("shortUUID") ?: id)}")
    }

    private companion object {
        const val PIECE = 16L * 1024 * 1024
    }
}

