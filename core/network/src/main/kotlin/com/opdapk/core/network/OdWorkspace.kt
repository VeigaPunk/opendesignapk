package com.opdapk.core.network

import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.ErrorEnvelope
import com.opdapk.core.model.OdEvent
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink

/** Bytes of one Open Design project file or archive, read with a byte cap. */
class OdRawContent(
    val bytes: ByteArray,
    val contentType: String? = null,
    /** File name from `Content-Disposition`, when the gateway sent one. */
    val fileName: String? = null,
)

/** Limits the workspace helpers enforce before sending a request. */
object OdWorkspaceLimits {
    /** The most bytes a project file read may return. */
    const val FILE_READ_BYTES = 8L * 1024 * 1024

    /** The most bytes an archive batch may return. */
    const val ARCHIVE_BYTES = 128L * 1024 * 1024

    /** The daemon's per-request project upload cap. */
    const val MAX_UPLOAD_FILES = 12

    /** The largest text preview requested for the editor; the daemon clamps to 512 KiB. */
    const val TEXT_PREVIEW_LIMIT = 256 * 1024

    /** Per-event data budget for the project event stream. */
    const val MAX_EVENT_DATA_BYTES = 256 * 1024

    /** Consecutive failed connections before the project event stream stops. */
    const val MAX_EVENT_RECONNECTS = 5
}

private val JSON_MEDIA_TYPE: MediaType = "application/json; charset=utf-8".toMediaType()
private const val MAX_JSON_BYTES = 4L * 1024 * 1024
private const val MAX_ERROR_BODY = 1L * 1024 * 1024
private const val RAW_BUFFER_SIZE = 16 * 1024

// --- project files -------------------------------------------------------------------------------

/**
 * `GET /v1/od/projects/{id}/text-preview/{name}` — bounded UTF-8 text plus the metadata the editor
 * needs to decide whether a file can be edited at all. Query keys travel separately so the client
 * never encodes a `?` into the path.
 */
suspend fun GatewayApi.odProjectFileTextPreview(
    projectId: String,
    name: String,
    limit: Int? = OdWorkspaceLimits.TEXT_PREVIEW_LIMIT,
): JsonObject {
    val query = if (limit == null) {
        emptyMap()
    } else {
        mapOf("limit" to limit.coerceIn(1024, 512 * 1024).toString())
    }
    return odGet("/projects/$projectId/text-preview/$name", query) as? JsonObject ?: JsonObject(emptyMap())
}

/** `GET /v1/od/projects/{id}/files/{name}` — raw bytes of one project file, capped. */
suspend fun GatewayApi.odProjectFileRaw(
    projectId: String,
    name: String,
    maxBytes: Long = OdWorkspaceLimits.FILE_READ_BYTES,
): OdRawContent = rawCall(
    method = "GET",
    path = "/projects/$projectId/files/$name",
    accept = "*/*",
    cap = maxBytes,
)

/**
 * `POST /v1/od/projects/{id}/files` — writes one text file. `overwrite` is only sent when false:
 * the daemon rejects an existing path with `FILE_EXISTS` instead of silently replacing it.
 */
suspend fun GatewayApi.odSaveProjectFile(
    projectId: String,
    name: String,
    content: String,
    overwrite: Boolean = true,
    encoding: String? = null,
    versionLabel: String? = null,
    versionPrompt: String? = null,
    parentVersionId: String? = null,
    versionSource: String? = null,
): JsonObject {
    val body = buildJsonObject {
        put("name", name)
        put("content", content)
        if (!overwrite) put("overwrite", false)
        encoding?.takeIf { it.isNotBlank() }?.let { put("encoding", it) }
        versionLabel?.takeIf { it.isNotBlank() }?.let { put("versionLabel", it) }
        versionPrompt?.takeIf { it.isNotBlank() }?.let { put("versionPrompt", it) }
        parentVersionId?.takeIf { it.isNotBlank() }?.let { put("parentVersionId", it) }
        versionSource?.takeIf { it.isNotBlank() }?.let { put("versionSource", it) }
    }
    return odPost("/projects/$projectId/files", body) as? JsonObject ?: JsonObject(emptyMap())
}

/**
 * `POST /v1/od/projects/{id}/upload` — multipart `files` (at most 12) with the optional `dir`
 * field written before the parts, which is the order the daemon's upload middleware expects.
 */
suspend fun GatewayApi.odUploadProjectFiles(
    projectId: String,
    sources: List<UploadSource>,
    dir: String? = null,
    onProgress: (bytesSent: Long, totalBytes: Long) -> Unit = { _, _ -> },
): JsonObject {
    if (sources.isEmpty()) throw invalidRequest("Choose at least one file to upload.")
    if (sources.size > OdWorkspaceLimits.MAX_UPLOAD_FILES) {
        throw invalidRequest("Up to ${OdWorkspaceLimits.MAX_UPLOAD_FILES} files can be uploaded at once.")
    }
    val total = if (sources.any { it.sizeBytes < 0 }) -1L else sources.sumOf { it.sizeBytes }
    val sent = AtomicLong(0)
    val multipart = MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .apply {
            dir?.takeIf { it.isNotBlank() }?.let { addFormDataPart("dir", it) }
            sources.forEach { source ->
                addFormDataPart(
                    "files",
                    source.fileName,
                    StreamUploadBody(source) { written -> onProgress(sent.addAndGet(written.toLong()), total) },
                )
            }
        }
        .build()
    return multipartJson("/projects/$projectId/upload", multipart)
}

/** `POST /v1/od/projects/{id}/files/rename` — `{from, to}` for a project-relative path. */
suspend fun GatewayApi.odRenameProjectFile(projectId: String, from: String, to: String): JsonObject {
    val body = buildJsonObject {
        put("from", from)
        put("to", to)
    }
    return odPost("/projects/$projectId/files/rename", body) as? JsonObject ?: JsonObject(emptyMap())
}

/** `DELETE /v1/od/projects/{id}/files/{name}` — removes one project-relative file. */
suspend fun GatewayApi.odDeleteProjectFile(projectId: String, name: String): JsonObject =
    odDelete("/projects/$projectId/files/$name") as? JsonObject ?: JsonObject(emptyMap())

/** `POST /v1/od/projects/{id}/archive/batch` — a ZIP of the named project files. */
suspend fun GatewayApi.odArchiveBatch(projectId: String, files: List<String>): OdRawContent {
    val body = buildJsonObject {
        putJsonArray("files") { files.forEach { add(JsonPrimitive(it)) } }
    }
    return rawCall(
        method = "POST",
        path = "/projects/$projectId/archive/batch",
        body = body.toString().toRequestBody(JSON_MEDIA_TYPE),
        accept = "application/zip",
        cap = OdWorkspaceLimits.ARCHIVE_BYTES,
        streaming = true,
    )
}

// --- file versions ------------------------------------------------------------------------------

/** `GET /v1/od/projects/{id}/files/{name}/versions` — `bootstrap=false` sends `bootstrap=0`. */
suspend fun GatewayApi.odProjectFileVersions(
    projectId: String,
    name: String,
    bootstrap: Boolean? = null,
): JsonObject {
    val query = if (bootstrap == false) mapOf("bootstrap" to "0") else emptyMap()
    return odGet("/projects/$projectId/files/$name/versions", query) as? JsonObject ?: JsonObject(emptyMap())
}

/** `GET /v1/od/projects/{id}/files/{name}/versions/{versionId}` — `{version, content}`. */
suspend fun GatewayApi.odProjectFileVersion(
    projectId: String,
    name: String,
    versionId: String,
): JsonObject = odGet("/projects/$projectId/files/$name/versions/$versionId") as? JsonObject
    ?: JsonObject(emptyMap())

/** `POST /v1/od/projects/{id}/files/{name}/versions/{versionId}/restore` */
suspend fun GatewayApi.odRestoreProjectFileVersion(
    projectId: String,
    name: String,
    versionId: String,
    prompt: String? = null,
): JsonObject {
    val body = buildJsonObject {
        prompt?.trim()?.takeIf { it.isNotEmpty() }?.let { put("prompt", it) }
    }
    return odPost("/projects/$projectId/files/$name/versions/$versionId/restore", body) as? JsonObject
        ?: JsonObject(emptyMap())
}

// --- tabs ----------------------------------------------------------------------------------------

/** `GET /v1/od/projects/{id}/tabs` */
suspend fun GatewayApi.odProjectTabs(projectId: String): JsonObject =
    odGet("/projects/$projectId/tabs") as? JsonObject ?: JsonObject(emptyMap())

/** `PUT /v1/od/projects/{id}/tabs` */
suspend fun GatewayApi.odSetProjectTabs(projectId: String, body: JsonObject): JsonObject =
    odPut("/projects/$projectId/tabs", body) as? JsonObject ?: JsonObject(emptyMap())

// --- conversations -------------------------------------------------------------------------------

/** `POST /v1/od/projects/{id}/conversations` — body `{title?, sessionMode?}`. */
suspend fun GatewayApi.odCreateConversation(projectId: String, body: JsonObject): JsonObject =
    odPost("/projects/$projectId/conversations", body) as? JsonObject ?: JsonObject(emptyMap())

/** `PATCH /v1/od/projects/{id}/conversations/{cid}` — body `{title?, sessionMode?}`. */
suspend fun GatewayApi.odPatchConversation(
    projectId: String,
    conversationId: String,
    body: JsonObject,
): JsonObject = odPatch("/projects/$projectId/conversations/$conversationId", body) as? JsonObject
    ?: JsonObject(emptyMap())

/** `DELETE /v1/od/projects/{id}/conversations/{cid}` */
suspend fun GatewayApi.odDeleteConversation(projectId: String, conversationId: String): JsonObject =
    odDelete("/projects/$projectId/conversations/$conversationId") as? JsonObject ?: JsonObject(emptyMap())

/**
 * `GET /v1/od/projects/{id}/conversations/{cid}/messages` — always answers `{messages: [...]}`.
 *
 * The daemon can answer JSON or NDJSON depending on `Accept`; both are accepted here so a gateway
 * that forwards either shape never breaks the transcript screen. Malformed non-empty bodies are a
 * bad response, not an empty transcript.
 */
suspend fun GatewayApi.odConversationMessages(projectId: String, conversationId: String): JsonObject {
    val raw = rawCall(
        method = "GET",
        path = "/projects/$projectId/conversations/$conversationId/messages",
        accept = "application/json, application/x-ndjson;q=0.9",
        cap = MAX_JSON_BYTES,
    )
    return normalizeMessageList(raw.bytes)
}

/** `PUT /v1/od/projects/{id}/conversations/{cid}/messages/{mid}` — `id` always equals the path id. */
suspend fun GatewayApi.odPutConversationMessage(
    projectId: String,
    conversationId: String,
    messageId: String,
    message: JsonObject,
): JsonObject {
    val body = if (message.string("id") == messageId) {
        message
    } else {
        JsonObject(message + ("id" to JsonPrimitive(messageId)))
    }
    return odPut(
        "/projects/$projectId/conversations/$conversationId/messages/$messageId",
        body,
    ) as? JsonObject ?: JsonObject(emptyMap())
}

// --- run feedback, steering, notices, critique -----------------------------------------------

/** `POST /v1/od/runs/{id}/feedback` — only the four feedback fields belong in [body]. */
suspend fun GatewayApi.odRunFeedback(runId: String, body: JsonObject): JsonObject =
    odPost("/runs/$runId/feedback", body) as? JsonObject ?: JsonObject(emptyMap())

/** `POST /v1/od/runs/{id}/steer` — body `{text}`; a 409 keeps its gateway error code. */
suspend fun GatewayApi.odSteerRun(runId: String, body: JsonObject): JsonObject =
    odPost("/runs/$runId/steer", body) as? JsonObject ?: JsonObject(emptyMap())

/** `GET /v1/od/run-notices?after=` — the query always travels as a query key, never in the path. */
suspend fun GatewayApi.odRunNotices(after: Long): JsonObject =
    odGet("/run-notices", mapOf("after" to after.coerceAtLeast(0L).toString())) as? JsonObject
        ?: JsonObject(emptyMap())

/** `POST /v1/od/projects/{id}/critique/{runId}/interrupt` — no request body. */
suspend fun GatewayApi.odInterruptCritique(projectId: String, runId: String): JsonObject =
    odPost("/projects/$projectId/critique/$runId/interrupt") as? JsonObject ?: JsonObject(emptyMap())

/** `POST /v1/od/projects/{id}/figma/import` — multipart `file` plus optional `notes`. */
suspend fun GatewayApi.odImportFigma(
    projectId: String,
    source: UploadSource,
    notes: String? = null,
    onProgress: (bytesSent: Long, totalBytes: Long) -> Unit = { _, _ -> },
): JsonObject {
    val total = source.sizeBytes
    val sent = AtomicLong(0)
    val multipart = MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .apply {
            addFormDataPart(
                "file",
                source.fileName,
                StreamUploadBody(source) { written -> onProgress(sent.addAndGet(written.toLong()), total) },
            )
            notes?.trim()?.takeIf { it.isNotEmpty() }?.let { addFormDataPart("notes", it) }
        }
        .build()
    return multipartJson("/projects/$projectId/figma/import", multipart)
}

// --- project events ------------------------------------------------------------------------------

/**
 * `GET /v1/od/projects/{id}/events` as a hot SSE stream.
 *
 * Project events have no `end` frame or replay cursor: a dropped connection reconnects and emits
 * the daemon's `ready` frame again, which a collector treats as a refresh signal. A rejected token
 * (401) or a 4xx refusal ends the stream with that error; consecutive failed connections stop with
 * [GatewayException.STREAM_ENDED]. A single oversized frame is skipped instead of ending the stream.
 */
fun GatewayApi.odProjectEvents(
    projectId: String,
    maxFailedReconnects: Int = OdWorkspaceLimits.MAX_EVENT_RECONNECTS,
    reconnectDelayMs: (attempt: Int) -> Long = { a -> minOf(30_000L, 1_000L shl minOf(a, 5)) },
): Flow<OdEvent> = callbackFlow {
    val client: OkHttpClient = streamHttpClient()
    val current = AtomicReference<Call?>(null)
    val worker = launch(Dispatchers.IO) {
        var failedReconnects = 0
        var attempt = 0
        try {
            while (isActive) {
                val request = Request.Builder()
                    .url(odUrl("/projects/$projectId/events"))
                    .header("Accept", "text/event-stream")
                    .header("Cache-Control", "no-cache")
                    .apply { authHeaders().forEach { (name, value) -> header(name, value) } }
                    .build()
                val call = client.newCall(request)
                current.set(call)
                var opened = false
                var terminal = false
                try {
                    call.execute().use { response ->
                        if (response.code == 401) {
                            close(unauthorizedStream())
                            terminal = true
                            return@use
                        }
                        if (!response.isSuccessful) {
                            val error = response.toGatewayError()
                            if (response.code in 400..499 && response.code != 429) {
                                close(error)
                                terminal = true
                                return@use
                            }
                            throw error
                        }
                        opened = true
                        failedReconnects = 0
                        attempt = 0
                        readOdFrames(response.body.byteStream()) { frame ->
                            trySendBlocking(frame).isSuccess
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GatewayException) {
                    if (!isActive) return@launch
                    if (e.httpStatus == 401 || (e.httpStatus in 400..499 && e.httpStatus != 429)) {
                        close(e)
                        return@launch
                    }
                } catch (_: IOException) {
                    if (!isActive) return@launch
                } finally {
                    current.getAndSet(null)?.cancel()
                }
                if (terminal) return@launch
                if (!opened && ++failedReconnects > maxFailedReconnects) {
                    close(
                        GatewayException.transport(
                            GatewayException.STREAM_ENDED,
                            "The project event stream ended because the gateway did not answer.",
                            retryable = true,
                        ),
                    )
                    return@launch
                }
                delay(reconnectDelayMs(attempt))
                attempt++
            }
        } finally {
            current.getAndSet(null)?.cancel()
        }
        close()
    }
    awaitClose {
        worker.cancel()
        current.getAndSet(null)?.cancel()
    }
}

// --- internals -----------------------------------------------------------------------------------

private fun invalidRequest(message: String): GatewayException = GatewayException(
    code = ErrorCodes.INVALID_REQUEST,
    message = message,
    retryable = false,
    httpStatus = 400,
)

private fun unauthorizedStream(): GatewayException = GatewayException(
    code = GatewayException.STREAM_ENDED,
    message = "The project event stream ended because the gateway rejected this device's token. " +
        "Pair with the gateway again.",
    retryable = false,
    httpStatus = 401,
)

/** Streams a POST multipart body and answers the decoded JSON object. */
private suspend fun GatewayApi.multipartJson(path: String, multipart: MultipartBody): JsonObject {
    val raw = rawCall(
        method = "POST",
        path = path,
        body = multipart,
        accept = "application/json",
        cap = MAX_JSON_BYTES,
        streaming = true,
    )
    return parseJsonObjectBytes(raw.bytes)
}

private suspend fun GatewayApi.rawCall(
    method: String,
    path: String,
    body: RequestBody? = null,
    accept: String,
    cap: Long,
    query: Map<String, String> = emptyMap(),
    streaming: Boolean = false,
): OdRawContent {
    val url = odUrl(path).toHttpUrl().newBuilder().apply {
        for ((name, value) in query) addQueryParameter(name, value)
    }.build()
    val builder = Request.Builder().url(url).header("Accept", accept)
    authHeaders().forEach { (name, value) -> builder.header(name, value) }
    when {
        body != null -> builder.method(method, body)
        method == "GET" -> builder.get()
        else -> builder.method(method, ByteArray(0).toRequestBody(null))
    }
    val client = if (streaming) streamHttpClient() else httpClient()
    val response = client.newCall(builder.build()).awaitResponse()
    // The continuation resumes on the caller's dispatcher (Main in ViewModels); reading the
    // response body is network I/O and must run off the main thread on Android.
    return withContext(Dispatchers.IO) {
        response.use { r ->
            if (!r.isSuccessful) throw r.toGatewayError()
            val bytes = readCapped(r.body.byteStream(), cap)
            OdRawContent(
                bytes = bytes,
                contentType = r.header("Content-Type"),
                fileName = contentDispositionName(r.header("Content-Disposition")),
            )
        }
    }
}

private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { runCatching { cancel() } }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(mapRawFailure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) {
                    continuation.resume(response) { _, value, _ -> value.close() }
                } else {
                    response.close()
                }
            }
        },
    )
}

private fun mapRawFailure(e: IOException): GatewayException {
    if (e is UploadSourceException || e.cause is UploadSourceException) {
        return GatewayException.transport(
            GatewayException.SOURCE_UNREADABLE,
            e.message ?: "That file could not be read.",
            retryable = false,
            cause = e,
        )
    }
    if (e is SocketTimeoutException) {
        return GatewayException.transport(
            GatewayException.TIMEOUT,
            "The gateway did not answer in time.",
            retryable = true,
            cause = e,
        )
    }
    return GatewayException.transport(
        GatewayException.UNREACHABLE,
        "The gateway could not be reached.",
        retryable = true,
        cause = e,
    )
}

private fun Response.toGatewayError(): GatewayException {
    val status = code
    val text = runCatching { readPrefix(body.byteStream(), MAX_ERROR_BODY).decodeToString() }.getOrNull()
    val envelope = text
        ?.takeIf { it.isNotBlank() }
        ?.let { runCatching { OpdJson.decodeFromString<ErrorEnvelope>(it) }.getOrNull() }
    if (envelope != null) return GatewayException.fromErrorBody(envelope.error, status)
    val plain = text
        ?.let { runCatching { OpdJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        ?.string("error")
        ?.takeIf { it.isNotBlank() }
    if (plain != null) return GatewayException.http(status, plain)
    return GatewayException.http(status, "The gateway answered HTTP $status.")
}

private fun parseJsonObjectBytes(bytes: ByteArray): JsonObject {
    if (bytes.isEmpty()) return JsonObject(emptyMap())
    return try {
        OpdJson.parseToJsonElement(bytes.decodeToString()) as? JsonObject ?: JsonObject(emptyMap())
    } catch (e: SerializationException) {
        throw badResponse(e)
    }
}

private fun badResponse(cause: Throwable? = null): GatewayException = GatewayException.transport(
    GatewayException.BAD_RESPONSE,
    "The gateway returned an answer this app could not read.",
    retryable = false,
    cause = cause,
)

private fun normalizeMessageList(bytes: ByteArray): JsonObject {
    val text = bytes.decodeToString().trim()
    if (text.isEmpty()) return JsonObject(mapOf("messages" to JsonArray(emptyList())))
    val whole = runCatching { OpdJson.parseToJsonElement(text) }.getOrNull()
    when (whole) {
        is JsonArray -> return JsonObject(mapOf("messages" to whole))
        is JsonObject -> {
            if (whole["messages"] is JsonArray) return whole
            if (whole.string("type") == "message" && whole.obj("message") != null) {
                return JsonObject(mapOf("messages" to JsonArray(listOf(whole.getValue("message")))))
            }
            if (whole.string("type") == "end") {
                return JsonObject(mapOf("messages" to JsonArray(emptyList())))
            }
            if (whole.string("role") != null && whole.string("id") != null) {
                return JsonObject(mapOf("messages" to JsonArray(listOf(whole))))
            }
        }

        else -> Unit
    }
    val messages = mutableListOf<JsonElement>()
    var records = 0
    text.lineSequence().forEach { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return@forEach
        val record = runCatching { OpdJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: return@forEach
        records++
        when (record.string("type")) {
            "message" -> record.obj("message")?.let { messages.add(it) }
            "end" -> Unit
            null -> {
                val list = record["messages"] as? JsonArray
                if (list != null) {
                    messages.addAll(list)
                } else if (record.string("role") != null && record.string("id") != null) {
                    messages.add(record)
                }
            }
        }
    }
    if (records == 0) throw badResponse()
    return JsonObject(mapOf("messages" to JsonArray(messages)))
}

private fun contentDispositionName(header: String?): String? {
    if (header.isNullOrBlank()) return null
    val star = Regex("""filename\*\s*=\s*([^']*)'[^']*'([^;]+)""", RegexOption.IGNORE_CASE).find(header)
    if (star != null) {
        val encoded = star.groupValues[2].trim().trim('"')
        return runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)
    }
    val plain = Regex("""filename\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE).find(header)
        ?: Regex("""filename\s*=\s*([^;]+)""", RegexOption.IGNORE_CASE).find(header)
    return plain?.groupValues?.get(1)?.trim()?.trim('"')?.takeIf { it.isNotEmpty() }
}

private fun readCapped(input: java.io.InputStream, cap: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(RAW_BUFFER_SIZE)
    var total = 0L
    input.use { stream ->
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            total += read
            if (total > cap) {
                throw GatewayException.transport(
                    GatewayException.PAYLOAD_TOO_LARGE,
                    "The gateway's answer is larger than this app can load.",
                    retryable = false,
                )
            }
            out.write(buffer, 0, read)
        }
    }
    return out.toByteArray()
}

private fun readPrefix(input: java.io.InputStream, cap: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(RAW_BUFFER_SIZE)
    input.use { stream ->
        var total = 0L
        while (total < cap) {
            val want = minOf(buffer.size.toLong(), cap - total).toInt()
            val read = stream.read(buffer, 0, want)
            if (read == -1) break
            out.write(buffer, 0, read)
            total += read
        }
    }
    return out.toByteArray()
}

/**
 * Reads SSE frames from [input] until it ends. `event:`, `data:` and `id:` are kept, multi-line
 * data is joined with `\n`, comments and frames without data are skipped, and a frame above the
 * per-event budget is dropped without ending the stream.
 */
private fun readOdFrames(input: java.io.InputStream, onFrame: (OdEvent) -> Boolean) {
    val reader = input.bufferedReader(Charsets.UTF_8)
    var event: String? = null
    var id: String? = null
    val data = StringBuilder()
    var hasData = false
    var oversized = false

    fun dispatch(): Boolean {
        val deliver = hasData && !oversized && data.length <= OdWorkspaceLimits.MAX_EVENT_DATA_BYTES
        val frame = if (deliver) OdEvent(event = event, data = data.toString(), id = id) else null
        event = null
        id = null
        data.setLength(0)
        hasData = false
        oversized = false
        return frame == null || onFrame(frame)
    }

    while (true) {
        val line = reader.readLine() ?: break
        if (line.isEmpty()) {
            if (!dispatch()) return
            continue
        }
        if (line.startsWith(':')) continue
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        val raw = if (colon < 0) "" else line.substring(colon + 1)
        val value = if (raw.startsWith(' ')) raw.substring(1) else raw
        when (field) {
            "event" -> event = value
            "data" -> {
                if (hasData) data.append('\n')
                if (data.length + value.length > OdWorkspaceLimits.MAX_EVENT_DATA_BYTES) {
                    oversized = true
                } else {
                    data.append(value)
                }
                hasData = true
            }

            "id" -> if ('\u0000' !in value) id = value
            else -> Unit
        }
    }
    dispatch()
}

/** A request part that streams one [UploadSource] and reports written bytes as it goes. */
private class StreamUploadBody(
    private val source: UploadSource,
    private val onWritten: (Int) -> Unit,
) : RequestBody() {
    override fun contentType(): MediaType? = source.mimeType.toMediaTypeOrNull()

    override fun contentLength(): Long = source.sizeBytes.takeIf { it >= 0 } ?: -1L

    override fun writeTo(sink: BufferedSink) {
        val input = try {
            source.openStream()
        } catch (e: UploadSourceException) {
            throw e
        } catch (e: Exception) {
            throw UploadSourceException("That file could not be read.", e)
        }
        input.use { stream ->
            val buffer = ByteArray(RAW_BUFFER_SIZE)
            while (true) {
                val read = try {
                    stream.read(buffer)
                } catch (e: UploadSourceException) {
                    throw e
                } catch (e: Exception) {
                    throw UploadSourceException("That file could not be read.", e)
                }
                if (read == -1) break
                sink.write(buffer, 0, read)
                onWritten(read)
            }
        }
    }
}
