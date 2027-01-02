package com.opdapk.core.connect.publish

import com.opdapk.core.connect.Account
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.SealedJson
import com.opdapk.core.connect.Sealer
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.hexOf
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.OkHttpClient

@Serializable
enum class Step { UPLOADING, POSTING, DONE, DRAFT }

/** One file on one platform: how far it is, or where it is. */
@Serializable
class Publication(
    val service: String,
    /** The file, by an id of the app's own. */
    val source: String,
    val title: String,
    val step: Step,
    val at: Long,
    /** What was asked for, without the file, so that changed words start over. */
    val digest: String = "",
    val progress: Map<String, String> = emptyMap(),
    val id: String? = null,
    val link: String? = null,
    val note: String? = null,
) {
    val finished: Boolean get() = step == Step.DONE || step == Step.DRAFT
}

/**
 * Posts files, each at most once. Every step is written down before it is taken, so that a try after a
 * broken connection or a closed app continues the upload, and asks the platform first when the answer to
 * a post was lost.
 */
class Publisher(
    file: File,
    sealer: Sealer,
    private val http: OkHttpClient,
    /** The signed-in account with a token that is still good. */
    private val account: suspend (Service) -> Account,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val store = SealedJson(file, sealer, ListSerializer(Publication.serializer())) { emptyList() }

    /** Newest first; null until the file has been read. */
    val records: StateFlow<List<Publication>?> = store.state

    suspend fun load(): List<Publication> = store.load()

    /** Forgets a file on a platform, so that it can be posted there again. */
    suspend fun forget(service: Service, source: String) = store.change { all -> all.filterNot { it.service == service.id && it.source == source } }

    suspend fun send(service: Service, source: String, post: Post, onProgress: (Float) -> Unit = {}): Sent {
        val desk = Desk(http, account(service), onProgress, now, pause)
        Channel.of(service, desk).check(post)
        val old = load().firstOrNull { it.service == service.id && it.source == source && !it.finished }
        val digest = digest(post)
        var unanswered = old?.step == Step.POSTING

        suspend fun keep(step: Step, progress: Map<String, String>, sent: Sent? = null) {
            val record = Publication(service.id, source, post.title, step, now(), digest, progress, sent?.id, sent?.link, sent?.note)
            store.change { all -> (listOf(record) + all.filterNot { it.service == service.id && it.source == source }).take(KEPT) }
        }

        val progress = Progress(old?.progress.orEmpty()) { keep(Step.UPLOADING, it) }
        val sent = try {
            val found = if (unanswered) Channel.of(service, desk).recover(post, progress) else null
            found ?: run {
                if (old?.digest != digest) unanswered = false
                if (!unanswered && (old?.digest != digest || progress.number("expires") < now())) progress.clear()
                if (!unanswered) upload(Channel.of(service, desk), post, progress)
                // A long upload can outlast the token.
                val channel = Channel.of(service, Desk(http, account(service), onProgress, now, pause))
                keep(Step.POSTING, progress.toMap())
                try {
                    channel.publish(post, Progress(progress.toMap()) { keep(Step.POSTING, it) })
                } catch (e: ServiceException) {
                    // Refused or never sent, so there is no post, and the uploaded file still serves the next try.
                    if (!e.sent || e.status in 400..499) {
                        if (e.status in GONE) progress.clear() else keep(Step.UPLOADING, progress.toMap())
                    }
                    throw e
                }
            }
        } catch (e: ServiceException) {
            if (e.problem == Problem.REJECTED) forget(service, source)
            throw e
        }
        keep(if (sent.draft) Step.DRAFT else Step.DONE, emptyMap(), sent)
        return sent
    }

    /** One more try by itself: after a broken connection it continues, after a lost upload it starts over. */
    private suspend fun upload(channel: Channel, post: Post, progress: Progress) {
        try {
            channel.upload(post, progress)
        } catch (e: ServiceException) {
            when {
                e.problem == Problem.OFFLINE -> pause(3_000)
                e.status in GONE && progress.toMap().isNotEmpty() -> progress.clear()
                else -> throw e
            }
            channel.upload(post, progress)
        }
    }

    private fun digest(post: Post): String {
        val words = listOf(post.title, post.description, post.tags.joinToString("\u0000"), post.audience.name, "${post.synthetic}", "${post.madeForKids}", "${post.media.size}")
        return hexOf(MessageDigest.getInstance("SHA-256").digest(words.joinToString("\u0001").encodeToByteArray()))
    }

    private companion object {
        /** Answers of an upload that cannot be continued. */
        val GONE = setOf(404, 409, 410, 416)
        const val KEPT = 200
    }
}
