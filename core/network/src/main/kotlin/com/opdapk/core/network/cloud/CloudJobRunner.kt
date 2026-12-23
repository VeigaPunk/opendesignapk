package com.opdapk.core.network.cloud

import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.ErrorBody
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.GatewayEvent
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobProgress
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import com.opdapk.core.network.GatewayException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job as CoroutineJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl

internal class FileDigest(val sha256: String, val bytes: Long)

/** Copies [input] into [target] and hashes the same bytes on the way. */
internal fun digestInto(input: InputStream, target: File, onProgress: (Long) -> Unit = {}): FileDigest {
    val digest = MessageDigest.getInstance("SHA-256")
    var total = 0L
    target.outputStream().use { out ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
            out.write(buffer, 0, read)
            total += read
            onProgress(total)
        }
    }
    return FileDigest(digest.digest().toHex(), total)
}

private fun digestOf(file: File): FileDigest {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return FileDigest(digest.digest().toHex(), file.length())
}

/**
 * A short mark that tells one key from another. Eight hex digits of a hash say nothing about a
 * random key, so it can be kept beside the jobs and the saved connections.
 */
fun keyFingerprint(key: String): String =
    MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).toHex().take(8)

internal fun accountOf(key: String?): String? = key?.let(::keyFingerprint)

/** A job in progress and the runner that has its key. */
internal class CloudWorker(val runner: CloudJobRunner, val job: CoroutineJob)

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/**
 * Takes one stored job at a time from "confirmed" to a file on the phone.
 *
 * What was reached is written down before the next step, so a job continues where it stopped: an
 * accepted task is only asked about again, and a submission whose answer was lost goes out again
 * unchanged under its own idempotency key, for a short while. After that the app says it does not
 * know, because a new submission could be charged a second time.
 */
internal class CloudJobRunner(
    private val endpoints: CloudEndpoints,
    private val http: CloudHttp,
    private val store: CloudStore,
    private val inspector: MediaInspector,
    private val key: () -> String?,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val pollDelayMs: (Int) -> Long,
    private val onKeyRejected: () -> Unit,
    private val emit: suspend (GatewayEvent) -> Unit,
) {
    /** Shared by every client of the store, so no job is ever worked on twice at the same time. */
    private val running = store.workers

    suspend fun start(confirmed: CloudJobRecord): Job {
        val account = accountOf(key())
        val record = store.save(confirmed.copy(account = account, job = confirmed.job.copy(account = account)))
        emit(GatewayEvent.JobChanged(record.job))
        launchWork(record.job.id)
        return record.job
    }

    /** Picks up this key's unfinished jobs, after a start of the app or once the key works again. */
    fun resumeAll() {
        val account = accountOf(key())
        store.jobs().filter { !it.job.isTerminal && store.isFor(it, account) }.forEach { launchWork(it.job.id) }
    }

    private fun launchWork(id: String) {
        val work = synchronized(running) {
            if (running[id]?.job?.isActive == true) return
            scope.launch(start = CoroutineStart.LAZY) { run(id) }.also { running[id] = CloudWorker(this, it) }
        }
        work.start()
    }

    /**
     * Stops a job that has not begun. The service can only take back an image or a video that still
     * waits in its queue; anything further on will finish and be charged, and the person is told so.
     */
    suspend fun cancel(id: String): Job {
        val other = synchronized(running) { running[id] }?.takeIf { it.job.isActive && it.runner !== this }
        return if (other == null) cancelOwn(id) else other.runner.cancelForAnother(id)
    }

    /** Cancels for the connection in use now, which must not be blamed when it is this key that is refused. */
    private suspend fun cancelForAnother(id: String): Job = try {
        cancelOwn(id)
    } catch (e: GatewayException) {
        throw if (!e.isUnauthorized) e else GatewayException(
            code = ErrorCodes.CONFLICT,
            message = "Open Design no longer accepts the key this was started with, so it could not be cancelled.",
            httpStatus = 409,
        )
    }

    private suspend fun cancelOwn(id: String): Job {
        val before = store.job(id) ?: throw GatewayException(ErrorCodes.NOT_FOUND, "That job is not on this phone.", httpStatus = 404)
        if (before.job.isTerminal) return before.job
        // The worker marks the moment of sending in the store, so this one step decides who was first.
        val asked = store.update(id) {
            when {
                it.job.isTerminal -> it
                it.sentAt == null -> it.finished(JobStatus.CANCELED)
                else -> it.copy(cancelRequested = it.job.kind != JobKinds.AMR_AUDIO)
            }
        } ?: before
        if (asked.job.isTerminal) {
            synchronized(running) { running[id] }?.job?.cancel()
            emit(GatewayEvent.JobChanged(asked.job))
            return asked.job
        }
        if (!asked.cancelRequested) throw started("Audio cannot be stopped once it is sent.")
        // Still on its way: the worker takes it back as soon as it knows the task.
        val task = asked.taskId ?: return asked.job
        try {
            http.delete(taskUrl(asked, task))
        } catch (e: GatewayException) {
            store.update(id) { it.copy(cancelRequested = false) }
            throw if (e.httpStatus == 409 || e.httpStatus == 404) started("This generation has already started.") else e
        }
        synchronized(running) { running[id] }?.job?.cancel()
        val done = store.update(id) { if (it.job.isTerminal) it else it.finished(JobStatus.CANCELED) } ?: asked
        emit(GatewayEvent.JobChanged(done.job))
        return done.job
    }

    private fun started(reason: String) = GatewayException(
        code = ErrorCodes.CONFLICT,
        message = "$reason It will finish, and it is charged.",
        httpStatus = 409,
    )

    // --- one job ---------------------------------------------------------------------------------

    private suspend fun run(id: String) {
        try {
            val sent = submit(id) ?: return
            val task = awaitTask(sent) ?: return
            finish(sent, task)
        } catch (e: CancellationException) {
            throw e
        } catch (e: GatewayException) {
            if (e.isUnauthorized) onKeyRejected()
            // A refused key says nothing about a task that was accepted: it is picked up again later.
            if (e.isUnauthorized && store.job(id)?.taskId != null) return
            fail(id, e)
        } catch (e: IOException) {
            fail(id, GatewayException(ErrorCodes.INTERNAL, "The file could not be saved. Check that the phone has free space.", httpStatus = 500))
        } catch (e: Exception) {
            fail(id, GatewayException(ErrorCodes.INTERNAL, "The app could not finish this generation.", httpStatus = 500))
        }
    }

    /** Sends the job unless that has happened, and returns it with its task. Null when it was cancelled. */
    private suspend fun submit(id: String): CloudJobRecord? {
        var record = store.job(id)?.takeIf { !it.job.isTerminal } ?: return null
        if (record.taskId != null) return record
        // Another key may be another workspace, which would pay for this a second time.
        val late = now() - (record.sentAt ?: createdAt(record)) > RESEND_WINDOW_MS
        if (late || record.account != accountOf(key())) throw if (record.sentAt == null) neverSent() else outcomeUnknown()
        var unconfirmed = record.sentAt != null
        record = progress(id, "submitting", 0.05) ?: return null
        if (!record.ready) record = prepare(record) ?: return null

        var attempt = 0
        while (true) {
            record = store.update(id) { if (it.job.isTerminal) it else it.copy(sentAt = it.sentAt ?: now()) } ?: return null
            if (record.job.isTerminal) return null
            try {
                val answer = http.post(submitUrl(record), record.body, record.idempotencyKey)
                val taskId = taskOf(answer)?.let { it.string("task_id") ?: it.string("id") } ?: throw outcomeUnknown()
                record = change(id) {
                    it.copy(taskId = taskId, job = it.job.copy(providerTaskId = taskId))
                } ?: return null
                break
            } catch (e: GatewayException) {
                val lost = e.isTransport || e.httpStatus in setOf(500, 502, 503, 504)
                // A clear refusal means nothing was started; only a lost answer is worth repeating.
                if (!lost || e.code == GatewayException.TLS_REJECTED) {
                    throw if (unconfirmed && e.httpStatus == 409) outcomeUnknown() else e
                }
                unconfirmed = true
                if (++attempt >= SUBMIT_ATTEMPTS) throw outcomeUnknown()
                delay(pollDelayMs(attempt))
            }
        }
        if (record.cancelRequested) {
            // Cancelled while the request was on its way: take it back if the service still can.
            try {
                if (record.job.kind != JobKinds.AMR_AUDIO) {
                    http.delete(taskUrl(record, record.taskId!!))
                    change(id) { it.finished(JobStatus.CANCELED) }
                    return null
                }
            } catch (e: GatewayException) {
                // It has started, so it is watched like any other.
                store.update(id) { it.copy(cancelRequested = false) }
            }
        }
        return record
    }

    /** Uploads the reference images and writes the final body, which is never changed afterwards. */
    private suspend fun prepare(record: CloudJobRecord): CloudJobRecord? {
        if (record.references.isEmpty()) return store.update(record.job.id) { it.copy(ready = true) }
        val images = record.references.map { reference ->
            val asset = store.asset(reference.assetId)
            val file = store.contentFile(reference.assetId)
            if (asset == null || file == null) {
                throw GatewayException(ErrorCodes.INVALID_REQUEST, "A reference image is no longer on this phone.", httpStatus = 400)
            }
            val slot = http.post(
                endpoints.media("uploads"),
                objectOf("size_bytes" to JsonPrimitive(file.length()), "mime_type" to JsonPrimitive(asset.mime)),
            ) as? JsonObject
            val remote = slot?.string("asset_id") ?: throw unreadable()
            http.upload(slot.string("upload_url") ?: throw unreadable(), file, asset.mime)
            http.post(endpoints.media("uploads", remote, "commit"), JsonObject(emptyMap()))
            if (reference.role == null) JsonPrimitive(remote)
            else objectOf("asset_id" to JsonPrimitive(remote), "role" to JsonPrimitive(reference.role))
        }
        return store.update(record.job.id) {
            it.copy(ready = true, body = JsonObject(it.body + ("images" to JsonArray(images))))
        }
    }

    /** Asks until the task ends. Being offline is not an answer, so it only slows the asking down. */
    private suspend fun awaitTask(record: CloudJobRecord): JsonObject? {
        val id = record.job.id
        progress(id, "generating", null)
        val url = taskUrl(record, record.taskId!!)
        var attempt = 0
        var missing = 0
        while (true) {
            try {
                val task = taskOf(http.get(url)) ?: throw unreadable()
                missing = 0
                when (task.string("status")?.lowercase()) {
                    in SUCCEEDED -> return task
                    in CANCELLED -> {
                        change(id) { it.finished(JobStatus.CANCELED) }
                        return null
                    }
                    in FAILED -> throw CloudErrors.fromTask(task, key())
                    // Any other word means "not yet": a state this app does not know must not end a paid job.
                    else -> if (now() - createdAt(record) > WATCH_LIMIT_MS) throw tooLate()
                }
            } catch (e: GatewayException) {
                val passing = e.isTransport || e.httpStatus == 429 || (e.httpStatus >= 500 && e.code == ErrorCodes.UPSTREAM_ERROR)
                val odd = e.httpStatus == 404 || e.code == GatewayException.BAD_RESPONSE
                when {
                    passing -> Unit
                    // A task can take a moment to appear after it was accepted.
                    odd && ++missing < MAX_MISSING -> Unit
                    e.httpStatus == 404 -> throw unknownTask()
                    else -> throw e
                }
            }
            delay(pollDelayMs(attempt++))
        }
    }

    private suspend fun finish(record: CloudJobRecord, finished: JsonObject) {
        val id = record.job.id
        progress(id, "downloading", 0.85) ?: return
        val part = store.temporary()
        try {
            val declared = download(record, finished, part)
            progress(id, "saving", 0.95) ?: return
            val type = MediaTypes.sniff(part) ?: MediaTypes.ofMime(declared) ?: MediaTypes.ofSuffix(record.fallbackSuffix)
            if (type == null || type.kind != expectedKind(record.job.kind)) {
                throw GatewayException(
                    code = ErrorCodes.JOB_FAILED,
                    message = "The provider returned a file this app cannot read.",
                    httpStatus = 502,
                )
            }
            val digest = digestOf(part)
            val model = record.job.input?.string("model").orEmpty()
            val name = nameOf(model, id, type.suffix)
            val facts = inspector.facts(part, type.mime)
            val manifest = manifest(record, name, digest, facts, type)
            val asset = store(
                part = part, digest = digest, mime = type.mime, kind = type.kind, name = name,
                origin = AssetOrigin.AMR, facts = facts, provenance = manifest, jobId = id, account = record.account,
            )
            change(id) {
                it.copy(
                    job = it.job.copy(
                        assetIds = listOf(asset.id),
                        result = objectOf(
                            "assetId" to JsonPrimitive(asset.id),
                            "assetIds" to JsonArray(listOf(JsonPrimitive(asset.id))),
                            "model" to JsonPrimitive(model),
                            "providerTaskId" to JsonPrimitive(record.taskId),
                            "provenance" to manifest,
                        ),
                    ),
                ).finished(JobStatus.SUCCEEDED)
            }
        } finally {
            part.delete()
        }
    }

    /** Fetches the result. A signed address expires, so a refused one is replaced by asking again. */
    private suspend fun download(record: CloudJobRecord, finished: JsonObject, part: File): String? {
        val url = taskUrl(record, record.taskId!!)
        var task = finished
        var attempt = 0
        while (true) {
            try {
                if (record.job.kind == JobKinds.AMR_VIDEO) {
                    return http.downloadContent(url.newBuilder().addPathSegment("content").build(), part)
                }
                val row = (task.objects("assets") + task.objects("data") + listOfNotNull(task.obj("result"))).firstOrNull()
                val inline = row?.string("b64_json")
                val address = row?.string("url")
                val assetId = row?.string("asset_id") ?: row?.string("id")
                return when {
                    address != null -> http.download(address, part)
                    inline != null -> {
                        part.writeBytes(Base64.getMimeDecoder().decode(inline))
                        null
                    }
                    assetId != null -> http.downloadContent(endpoints.media("assets", assetId, "content"), part)
                    else -> throw unreadable()
                }
            } catch (e: GatewayException) {
                val again = e.isTransport || e.httpStatus in setOf(400, 403, 404, 409, 410, 429) || e.httpStatus >= 500
                if (!again || e.isUnauthorized) throw e
                // The finished file is paid for, so being offline never uses up an attempt.
                if (!e.isTransport && ++attempt >= DOWNLOAD_ATTEMPTS) throw e
                delay(pollDelayMs(attempt + 1))
                task = try {
                    taskOf(http.get(url)) ?: task
                } catch (offline: GatewayException) {
                    if (offline.isUnauthorized) throw offline
                    task
                }
            }
        }
    }

    suspend fun store(
        part: File,
        digest: FileDigest,
        mime: String,
        kind: AssetKind,
        name: String,
        origin: AssetOrigin,
        facts: MediaFacts = inspector.facts(part, mime),
        provenance: JsonObject? = null,
        jobId: String? = null,
        account: String? = null,
    ): Asset {
        val still = store.temporary()
        try {
            val hasStill = kind == AssetKind.VIDEO && inspector.still(part, mime, still)
            val asset = store.add(
                Asset(
                    id = UUID.randomUUID().toString(),
                    kind = kind,
                    mime = mime,
                    bytes = digest.bytes,
                    sha256 = digest.sha256,
                    name = name,
                    width = facts.width,
                    height = facts.height,
                    durationSec = facts.durationSec,
                    createdAt = stamp(),
                    origin = origin,
                    synthetic = origin == AssetOrigin.AMR,
                    provenance = provenance,
                    jobId = jobId,
                    account = account,
                ),
                content = part,
                thumbnail = still.takeIf { hasStill },
            )
            emit(GatewayEvent.AssetChanged(asset))
            return asset
        } finally {
            still.delete()
        }
    }

    /** The same `generation.json` the gateway writes, so a file explains itself in either mode. */
    private fun manifest(record: CloudJobRecord, name: String, digest: FileDigest, facts: MediaFacts, type: MediaType): JsonObject {
        val input = record.job.input
        val request = if (record.job.kind == JobKinds.AMR_AUDIO) {
            objectOf("parameters" to input?.obj("params"), "voice" to (input?.get("voice") ?: JsonNull))
        } else {
            objectOf(
                "prompt" to input?.get("prompt"),
                "duration_seconds" to input?.get("durationSec"),
                "seed" to input?.get("seed"),
                "params" to (input?.obj("params") ?: JsonObject(emptyMap())),
                "references" to JsonArray(record.references.mapNotNull(::describe)),
            )
        }
        return objectOf(
            "schema_version" to JsonPrimitive(1),
            "kind" to JsonPrimitive(type.kind.name.lowercase()),
            "role" to JsonNull,
            "provider" to JsonPrimitive("amr"),
            "model" to input?.get("model"),
            "request" to request,
            "provider_task_id" to JsonPrimitive(record.taskId),
            "output" to objectOf(
                "name" to JsonPrimitive(name),
                "sha256" to JsonPrimitive(digest.sha256),
                "bytes" to JsonPrimitive(digest.bytes),
                "width" to JsonPrimitive(facts.width),
                "height" to JsonPrimitive(facts.height),
                "duration_seconds" to JsonPrimitive(facts.durationSec),
                "postprocess" to JsonArray(emptyList()),
            ),
            "synthetic" to JsonPrimitive(true),
            "started_at" to JsonPrimitive(record.job.createdAt),
            "finished_at" to JsonPrimitive(stamp()),
        )
    }

    private fun describe(reference: CloudReference): JsonElement? = store.asset(reference.assetId)?.let {
        objectOf(
            "assetId" to JsonPrimitive(it.id),
            "name" to JsonPrimitive(it.name),
            "sha256" to JsonPrimitive(it.sha256),
            "mime" to JsonPrimitive(it.mime),
            "role" to reference.role?.let(::JsonPrimitive),
        )
    }

    // --- state -----------------------------------------------------------------------------------

    private suspend fun fail(id: String, e: GatewayException) {
        change(id) {
            it.copy(job = it.job.copy(error = ErrorBody(e.code, e.message, e.retryable && it.sentAt == null, e.detail)))
                .finished(JobStatus.FAILED)
        }
    }

    private suspend fun progress(id: String, phase: String, fraction: Double?): CloudJobRecord? = change(id) {
        it.copy(job = it.job.copy(status = JobStatus.RUNNING, progress = JobProgress(phase, fraction), updatedAt = stamp()))
    }

    /** Applies [change] unless the job has ended meanwhile, and tells the app. Null when it has. */
    private suspend fun change(id: String, change: (CloudJobRecord) -> CloudJobRecord): CloudJobRecord? {
        var ended = false
        val record = store.update(id) {
            ended = it.job.isTerminal
            if (ended) it else change(it)
        }
        if (record == null || ended) return null
        emit(GatewayEvent.JobChanged(record.job))
        return record
    }

    private fun CloudJobRecord.finished(status: JobStatus) =
        copy(job = job.copy(status = status, progress = null, updatedAt = stamp()))

    // --- addresses and names ---------------------------------------------------------------------

    private fun submitUrl(record: CloudJobRecord): HttpUrl = endpoints.media(*record.path.split('/').toTypedArray())

    /** `images/tasks/{id}`, `videos/tasks/{id}` or `audio/tasks/{id}`. */
    private fun taskUrl(record: CloudJobRecord, task: String): HttpUrl =
        endpoints.media(record.path.substringBefore('/'), "tasks", task)

    private fun taskOf(answer: JsonElement): JsonObject? {
        val root = answer as? JsonObject ?: return null
        return if ("status" in root || "task_id" in root) root else root.obj("task") ?: root.obj("data") ?: root
    }

    private fun expectedKind(jobKind: String): AssetKind = when (jobKind) {
        JobKinds.AMR_VIDEO -> AssetKind.VIDEO
        JobKinds.AMR_AUDIO -> AssetKind.AUDIO
        else -> AssetKind.IMAGE
    }

    private fun nameOf(model: String, jobId: String, suffix: String): String {
        val slug = model.lowercase().replace(Regex("[^a-z0-9.]+"), "-").trim('-').take(48).ifEmpty { "model" }
        val short = jobId.filter(Char::isLetterOrDigit).take(8)
        return "amr-$slug-$short-${NAME_TIME.format(Instant.ofEpochMilli(now()))}$suffix"
    }

    private fun stamp(): String = Instant.ofEpochMilli(now()).toString()

    private fun createdAt(record: CloudJobRecord): Long =
        runCatching { Instant.parse(record.job.createdAt).toEpochMilli() }.getOrDefault(now())

    private fun neverSent() = GatewayException(
        code = ErrorCodes.JOB_FAILED,
        message = "The app was closed before this was sent. Nothing was generated or charged.",
        httpStatus = 409,
    )

    private fun tooLate() = GatewayException(
        code = ErrorCodes.JOB_FAILED,
        message = "The provider has not finished after three hours, so the app stopped waiting. ${CloudErrors.CHECK_USAGE}",
        httpStatus = 504,
    )

    private fun unknownTask() = GatewayException(
        code = ErrorCodes.JOB_FAILED,
        message = "Open Design Cloud does not know this task any more, or it belongs to another key. " +
            CloudErrors.CHECK_USAGE,
        httpStatus = 404,
    )

    private fun outcomeUnknown() = GatewayException(
        code = ErrorCodes.JOB_FAILED,
        message = "Open Design Cloud did not confirm this request. ${CloudErrors.CHECK_USAGE}",
        httpStatus = 502,
    )

    private fun unreadable() = GatewayException(
        code = GatewayException.BAD_RESPONSE,
        message = "Open Design Cloud returned an answer this app could not read.",
        httpStatus = 502,
    )

    private companion object {
        val SUCCEEDED = setOf("succeeded", "completed", "success")
        val FAILED = setOf("failed", "error", "expired")
        val CANCELLED = setOf("cancelled", "canceled")
        val NAME_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

        /** The docs give no lifetime for an idempotency key, so a lost answer is only repeated soon after. */
        const val RESEND_WINDOW_MS = 15L * 60 * 1000
        const val WATCH_LIMIT_MS = 3L * 60 * 60 * 1000
        const val SUBMIT_ATTEMPTS = 5
        const val DOWNLOAD_ATTEMPTS = 5
        const val MAX_MISSING = 4
    }
}
