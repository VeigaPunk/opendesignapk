package com.opdapk.core.connect.publish

import com.opdapk.core.connect.Account
import com.opdapk.core.connect.Caller
import com.opdapk.core.connect.PartOfFile
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.bearer
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient

/**
 * How far one post has come: the platform's own ids, kept in a file so that a broken connection or a
 * closed app continues instead of starting over.
 */
class Progress(kept: Map<String, String> = emptyMap(), private val save: suspend (Map<String, String>) -> Unit = {}) {
    private val values = kept.toMutableMap()

    operator fun get(key: String): String? = values[key]
    fun need(key: String): String = values.getValue(key)
    fun number(key: String): Long = values[key]?.toLongOrNull() ?: 0
    operator fun contains(key: String): Boolean = key in values

    /** Kept on the phone before the next request goes out. */
    suspend fun put(vararg entries: Pair<String, String>) {
        values += entries
        save(values.toMap())
    }

    /** Forgets an upload the platform no longer knows. */
    suspend fun clear() {
        values.clear()
        save(emptyMap())
    }

    fun toMap(): Map<String, String> = values.toMap()
}

/** What a platform client has to work with. [account] always holds a token that is still good. */
class Desk(
    val http: OkHttpClient,
    val account: Account,
    /** Share of the file that is out, from 0 to 1. */
    val onProgress: (Float) -> Unit = {},
    val now: () -> Long = { System.currentTimeMillis() },
    val pause: suspend (Long) -> Unit = { delay(it) },
)

/**
 * One platform's upload interface, in two steps:
 *
 * [upload] moves the file. Nobody can see anything yet, so it may be repeated, continued or started over.
 * [publish] is the single request that creates the post. It is sent once. When its answer is lost,
 * [recover] asks the platform what became of it; a platform that cannot say leaves it to the person.
 */
abstract class Channel(val service: Service, val limits: Limits, protected val desk: Desk) {
    protected val account: Account get() = desk.account
    protected val api = Caller(desk.http, service.label) { account.secrets.values.toList() }
    protected open val auth: Map<String, String> get() = bearer(account.secret("token"))

    /** Length of [text] the way the platform counts it. */
    open fun measure(text: String): Int = text.length

    fun check(post: Post) = limits.check(post, service.label, ::measure)

    abstract suspend fun upload(post: Post, progress: Progress)

    abstract suspend fun publish(post: Post, progress: Progress): Sent

    /** What became of an unanswered [publish]: the post, or null when it certainly did not happen. */
    open suspend fun recover(post: Post, progress: Progress): Sent? = throw ServiceException(
        Problem.UNCERTAIN,
        "${service.label} never answered, so the post may be there already. Look at your account before you post it again.",
    )

    /** A range of the file as it is. */
    protected fun part(post: Post, offset: Long = 0, length: Long = post.media.size - offset, type: String = post.media.mime): okhttp3.RequestBody =
        PartOfFile(post.media.file, type, offset, length) { desk.onProgress((it.toDouble() / post.media.size).toFloat().coerceIn(0f, 1f)) }

    /** [fields] and then a range of the file, the way a web form sends them. */
    protected fun form(post: Post, name: String, fields: Map<String, String>, offset: Long = 0, length: Long = post.media.size - offset): MultipartBody =
        MultipartBody.Builder().setType("multipart/form-data".toMediaType()).apply {
            fields.forEach { (key, value) -> addFormDataPart(key, value) }
            addFormDataPart(name, post.media.name, part(post, offset, length))
        }.build()

    /** Asks [done] again and again with growing pauses until it gives something. */
    protected suspend fun <T : Any> wait(what: String, pauses: Sequence<Long> = pauses(), done: suspend () -> T?): T {
        for (pause in pauses) {
            desk.pause(pause)
            done()?.let { return it }
        }
        throw ServiceException(Problem.STILL_WORKING, "${service.label} is still working on $what. Try again in a few minutes; nothing is sent twice.")
    }

    /** Some [hours] from now, a little early: when the platform forgets what was uploaded. */
    protected fun later(hours: Int): String = (desk.now() + hours * 3_600_000L - 300_000L).toString()

    protected fun rejected(reason: String?): ServiceException =
        ServiceException(Problem.REJECTED, "${service.label} could not process the file." + if (reason.isNullOrBlank()) "" else " It says: ${api.clean(reason)}")

    protected fun missing(what: String) = ServiceException(Problem.FAILED, "${service.label} answered without $what.")

    companion object {
        /** Growing pauses that add up to about [limit] milliseconds. */
        internal fun pauses(first: Long = 2_000, limit: Long = 600_000, longest: Long = 30_000): Sequence<Long> = sequence {
            var next = first
            var spent = 0L
            while (spent < limit) {
                yield(next)
                spent += next
                next = minOf(next * 3 / 2, longest)
            }
        }

        fun of(service: Service, desk: Desk): Channel = when (service) {
            Service.YOUTUBE -> YouTube(desk)
            Service.VIMEO -> Vimeo(desk)
            Service.TIKTOK -> TikTok(desk)
            Service.X -> XPosts(desk)
            Service.INSTAGRAM -> Instagram(desk)
            Service.FACEBOOK -> Facebook(desk)
            Service.LINKEDIN -> LinkedIn(desk)
            Service.BLUESKY -> Bluesky(desk)
            Service.MASTODON -> Mastodon(desk)
            Service.TELEGRAM -> Telegram(desk)
            Service.DAILYMOTION -> Dailymotion(desk)
            Service.PEERTUBE -> PeerTube(desk)
            Service.GITHUB, Service.DRIVE -> throw IllegalArgumentException("${service.label} takes no posts")
        }

        /** What [service] takes, without an account. */
        fun limitsOf(service: Service): Limits = of(service, Desk(OkHttpClient(), Account())).limits
    }
}

/** A URL counts as 23 characters on X and Mastodon, however long it is. */
internal val LINK = Regex("""https?://[^\s<>"]+""")

/** The characters of a text as whole code points. */
internal fun codePoints(text: String): Sequence<Int> = sequence {
    var at = 0
    while (at < text.length) {
        val high = text[at]
        if (high.isHighSurrogate() && at + 1 < text.length && text[at + 1].isLowSurrogate()) {
            yield(0x10000 + ((high.code - 0xD800) shl 10) + (text[at + 1].code - 0xDC00))
            at += 2
        } else {
            yield(high.code)
            at += 1
        }
    }
}
