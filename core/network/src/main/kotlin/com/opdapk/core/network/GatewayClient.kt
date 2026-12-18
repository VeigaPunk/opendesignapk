package com.opdapk.core.network

import com.opdapk.core.model.AmrAudioRequest
import com.opdapk.core.model.AmrImageRequest
import com.opdapk.core.model.AmrModelList
import com.opdapk.core.model.AmrVideoRequest
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.ComposeTemplate
import com.opdapk.core.model.CoverRequest
import com.opdapk.core.model.Device
import com.opdapk.core.model.DraftRequest
import com.opdapk.core.model.DraftResponse
import com.opdapk.core.model.ErrorEnvelope
import com.opdapk.core.model.GatewayEvent
import com.opdapk.core.model.Health
import com.opdapk.core.model.Job
import com.opdapk.core.model.LoudnessRequest
import com.opdapk.core.model.MetadataRequest
import com.opdapk.core.model.OdCatalog
import com.opdapk.core.model.OdEvent
import com.opdapk.core.model.OdExportRequest
import com.opdapk.core.model.OdMediaGenerateRequest
import com.opdapk.core.model.OdMediaGenerateResponse
import com.opdapk.core.model.OdMediaModelList
import com.opdapk.core.model.OdMediaTaskSnapshot
import com.opdapk.core.model.OdMediaTasks
import com.opdapk.core.model.OdMediaWaitRequest
import com.opdapk.core.model.OdPreviewScope
import com.opdapk.core.model.OdProjectDetail
import com.opdapk.core.model.OdProjects
import com.opdapk.core.model.OdRuns
import com.opdapk.core.model.OdStatus
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.Page
import com.opdapk.core.model.PairRequest
import com.opdapk.core.model.PairResponse
import com.opdapk.core.model.Platform
import com.opdapk.core.model.PlanRequest
import com.opdapk.core.model.ProbeRequest
import com.opdapk.core.model.Status
import com.opdapk.core.model.UploadRequest
import com.opdapk.core.model.VerifyRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resumeWithException

/**
 * [GatewayApi] over a single redirect-free, optionally certificate-pinned OkHttp client.
 *
 * Every public suspend function either returns the decoded contract type or throws
 * [GatewayException]: gateway envelopes keep their `code`, `message`, `retryable` and `detail`;
 * transport failures arrive as [GatewayException.TLS_REJECTED], [GatewayException.TIMEOUT] or
 * [GatewayException.UNREACHABLE]; bodies are capped and always closed.
 *
 * The bearer token is read from [tokenProvider] for every call, so re-pairing is picked up without
 * rebuilding the client. `health` and `pair` are the only unauthenticated calls.
 */
class GatewayClient(
    private val endpoint: GatewayEndpoint,
    private val tokenProvider: () -> String?,
    private val reconnectDelayMs: (attempt: Int) -> Long = { a -> minOf(30_000L, 1_000L shl minOf(a, 5)) },
) : GatewayApi, java.io.Closeable {

    private val baseUrl: HttpUrl = endpoint.baseUrl.toHttpUrlOrNull()
        ?: throw IllegalArgumentException("The gateway address must be a valid http or https URL.")

    /** The one client for ordinary calls: no redirects, no retries, bounded body reads. */
    private val client: OkHttpClient = buildClient()

    /** A second connection to the same pool whose read and call timeouts never kill a live stream. */
    private val sseClient: OkHttpClient = client.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val sseFactory = EventSources.createFactory(sseClient)

    /** Request bodies spell out every field the contract lists, including `false` and `[]`. */
    private val requestJson: Json = Json(OpdJson) { encodeDefaults = true }

    // --- pairing and connection ------------------------------------------------------------------

    override suspend fun health(): Health = getJson(routeUrl("health"), authenticated = false)

    override suspend fun pair(code: String, deviceName: String): PairResponse {
        val body = requestJson.encodeToString(PairRequest(code = code, deviceName = deviceName))
        val text = callJson("POST", routeUrl("pair"), body = body, authenticated = false)
        return decodeJson(text)
    }

    override suspend fun devices(): Page<Device> = getJson(routeUrl("devices"))

    override suspend fun revokeDevice(id: String) {
        callJson("DELETE", routeUrl("devices", id))
    }

    override suspend fun status(): Status = getJson(routeUrl("status"))

    // --- jobs ------------------------------------------------------------------------------------

    override suspend fun jobs(
        kind: String?,
        status: String?,
        limit: Int,
        cursor: String?,
    ): Page<Job> = getJson(
        routeUrl(
            "jobs",
            query = queryOf(
                "kind" to kind,
                "status" to status,
                "limit" to limit.toString(),
                "cursor" to cursor,
            ),
        ),
    )

    override suspend fun job(id: String): Job = getJson(routeUrl("jobs", id))

    override suspend fun cancelJob(id: String): Job =
        decodeJson(callJson("POST", routeUrl("jobs", id, "cancel")))

    // --- assets ----------------------------------------------------------------------------------

    override suspend fun assets(
        kind: AssetKind?,
        origin: AssetOrigin?,
        synthetic: Boolean?,
        limit: Int,
        cursor: String?,
    ): Page<Asset> = getJson(
        routeUrl(
            "assets",
            query = queryOf(
                "kind" to kind?.wire(),
                "origin" to origin?.wire(),
                "synthetic" to synthetic?.toString(),
                "limit" to limit.toString(),
                "cursor" to cursor,
            ),
        ),
    )

    override suspend fun asset(id: String): Asset = getJson(routeUrl("assets", id))

    override suspend fun deleteAsset(id: String) {
        callJson("DELETE", routeUrl("assets", id))
    }

    override suspend fun uploadAsset(
        source: UploadSource,
        name: String?,
        onProgress: (bytesSent: Long, totalBytes: Long) -> Unit,
    ): Asset {
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .apply {
                if (name != null) addFormDataPart("name", name)
                addFormDataPart("file", source.fileName, ProgressRequestBody(source, onProgress))
            }
            .build()
        val request = requestBuilder(routeUrl("assets")).post(multipart).build()
        val text = withContext(Dispatchers.IO) {
            val response = execute(request)
            response.use { r ->
                if (!r.isSuccessful) throw errorFrom(r)
                readCapped(r, MAX_JSON_BYTES).decodeToString()
            }
        }
        return decodeJson(text)
    }

    override suspend fun assetContent(id: String, start: Long?, endInclusive: Long?): AssetContent {
        val request = requestBuilder(routeUrl("assets", id, "content"))
            .header("Accept", "application/octet-stream")
            .apply {
                if (start != null) {
                    header("Range", if (endInclusive != null) "bytes=$start-$endInclusive" else "bytes=$start-")
                }
            }
            .build()
        return withContext(Dispatchers.IO) {
            val response = execute(request)
            response.use { r ->
                if (!r.isSuccessful) throw errorFrom(r)
                val bytes = readCapped(r, MAX_ASSET_BYTES)
                val total = r.header("Content-Range")
                    ?.substringAfter('/', missingDelimiterValue = "")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && it != "*" }
                    ?.toLongOrNull()
                    ?: r.body.contentLength().takeIf { it >= 0 }
                AssetContent(
                    bytes = bytes,
                    contentType = r.header("Content-Type"),
                    totalBytes = total,
                    partial = r.code == 206,
                )
            }
        }
    }

    override fun assetContentUrl(id: String): String = routeUrl("assets", id, "content").toString()

    override fun thumbnailUrl(id: String): String = routeUrl("assets", id, "thumbnail").toString()

    override fun authHeaders(): Map<String, String> {
        val token = currentToken() ?: return emptyMap()
        return mapOf("Authorization" to "Bearer $token")
    }

    override fun httpClient(): OkHttpClient = client

    override fun streamHttpClient(): OkHttpClient = sseClient

    // --- AMR -------------------------------------------------------------------------------------

    override suspend fun amrModels(kind: String?): AmrModelList =
        getJson(routeUrl("amr", "models", query = queryOf("kind" to kind)))

    override suspend fun amrImage(request: AmrImageRequest): Job =
        decodeJson(postBody(routeUrl("amr", "images"), request))

    override suspend fun amrVideo(request: AmrVideoRequest): Job =
        decodeJson(postBody(routeUrl("amr", "videos"), request))

    override suspend fun amrAudio(request: AmrAudioRequest): Job =
        decodeJson(postBody(routeUrl("amr", "audio"), request))

    override suspend fun draft(request: DraftRequest): DraftResponse =
        decodeJson(postBody(routeUrl("amr", "draft"), request))

    // --- compose ---------------------------------------------------------------------------------

    override suspend fun composeTemplates(): List<ComposeTemplate> =
        getJson(routeUrl("compose", "templates"))

    override suspend fun composeCover(request: CoverRequest): Job =
        decodeJson(postBody(routeUrl("compose", "cover"), request))

    // --- platforms and pipeline -------------------------------------------------------------------

    override suspend fun platforms(): List<Platform> = getJson(routeUrl("platforms"))

    override suspend fun mediaProbe(request: ProbeRequest): Job =
        decodeJson(postBody(routeUrl("media", "probe"), request))

    override suspend fun mediaPlan(request: PlanRequest): Job =
        decodeJson(postBody(routeUrl("media", "plan"), request))

    override suspend fun mediaRender(request: PlanRequest): Job =
        decodeJson(postBody(routeUrl("media", "render"), request))

    override suspend fun mediaVerify(request: VerifyRequest): Job =
        decodeJson(postBody(routeUrl("media", "verify"), request))

    override suspend fun mediaLoudness(request: LoudnessRequest): Job =
        decodeJson(postBody(routeUrl("media", "loudness"), request))

    override suspend fun mediaMetadata(request: MetadataRequest): Job =
        decodeJson(postBody(routeUrl("media", "metadata"), request))

    override suspend fun mediaUpload(request: UploadRequest): Job =
        decodeJson(postBody(routeUrl("media", "upload"), request))

    // --- events ----------------------------------------------------------------------------------

    /**
     * Reconnecting stream of `GET /v1/events`. A reconnect delay is taken from [reconnectDelayMs]
     * and its attempt counter resets after every successful open; a 401 ends the flow so the data
     * layer can re-pair instead of retrying a dead token.
     */
    override fun events(): Flow<GatewayEvent> = callbackFlow {
        val current = AtomicReference<EventSource?>(null)
        val attempt = AtomicInteger(0)
        val worker = launch(Dispatchers.IO) {
            try {
                while (isActive) {
                    val outcome = CompletableDeferred<StreamOutcome>()
                    val request = sseRequest(routeUrl("events"))
                    val source = sseFactory.newEventSource(
                        request,
                        object : EventSourceListener() {
                            override fun onOpen(eventSource: EventSource, response: Response) {
                                attempt.set(0)
                                trySend(GatewayEvent.Connected)
                            }

                            override fun onEvent(
                                eventSource: EventSource,
                                id: String?,
                                type: String?,
                                data: String,
                            ) {
                                decodeEvent(type, data)?.let { trySend(it) }
                            }

                            override fun onClosed(eventSource: EventSource) {
                                outcome.complete(StreamOutcome(REASON_CLOSED, unauthorized = false))
                            }

                            override fun onFailure(
                                eventSource: EventSource,
                                t: Throwable?,
                                response: Response?,
                            ) {
                                if (response?.code == 401) {
                                    outcome.complete(StreamOutcome(REASON_UNAUTHORIZED, unauthorized = true))
                                } else {
                                    outcome.complete(
                                        StreamOutcome(reasonFor(response), unauthorized = false),
                                    )
                                }
                            }
                        },
                    )
                    current.set(source)
                    val result = outcome.await()
                    current.getAndSet(null)?.cancel()
                    trySend(GatewayEvent.Disconnected(result.reason))
                    if (result.unauthorized) break
                    delay(reconnectDelayMs(attempt.get()))
                    attempt.incrementAndGet()
                }
            } finally {
                current.getAndSet(null)?.cancel()
            }
            // A finished stream (401 or a closed collector) ends the flow; reconnects happen above.
            this@callbackFlow.close()
        }
        awaitClose {
            worker.cancel()
            current.getAndSet(null)?.cancel()
        }
    }

    // --- Open Design proxy ------------------------------------------------------------------------

    override suspend fun odStatus(): OdStatus = getJson(routeUrl("od", "status"))

    override suspend fun odGet(path: String, query: Map<String, String>): JsonElement =
        elementOf(callJson("GET", odRouteUrl(path, query)))

    override suspend fun odPost(path: String, body: JsonElement?): JsonElement =
        elementOf(
            callJson(
                "POST",
                odRouteUrl(path),
                body = body?.toString(),
            ),
        )

    override suspend fun odDelete(path: String): JsonElement =
        elementOf(callJson("DELETE", odRouteUrl(path)))

    override suspend fun odPut(path: String, body: JsonElement?): JsonElement =
        elementOf(
            callJson(
                "PUT",
                odRouteUrl(path),
                body = body?.toString(),
            ),
        )

    override suspend fun odPatch(path: String, body: JsonElement?): JsonElement =
        elementOf(
            callJson(
                "PATCH",
                odRouteUrl(path),
                body = body?.toString(),
            ),
        )

    override suspend fun odProjects(): OdProjects {
        val element = odGet("/projects")
        return OdProjects(element as? JsonObject ?: JsonObject(mapOf("projects" to element)))
    }

    override suspend fun odProject(id: String): OdProjectDetail =
        OdProjectDetail(objectAt(odGet("/projects/$id")))

    override suspend fun odCreateProject(body: JsonObject): OdProjectDetail =
        OdProjectDetail(objectAt(odPost("/projects", body)))

    override suspend fun odDeleteProject(id: String) {
        odDelete("/projects/$id")
    }

    override suspend fun odRuns(projectId: String?, conversationId: String?, status: String?): OdRuns =
        OdRuns(
            objectAt(
                odGet(
                    "/runs",
                    query = buildMap {
                        projectId?.let { put("projectId", it) }
                        conversationId?.let { put("conversationId", it) }
                        status?.let { put("status", it) }
                    },
                ),
            ),
        )

    override suspend fun odStartRun(body: JsonObject): JsonObject = objectAt(odPost("/runs", body))

    override suspend fun odCancelRun(id: String): JsonObject = objectAt(odPost("/runs/$id/cancel"))

    override suspend fun odCatalog(area: String, field: String): OdCatalog = OdCatalog(field, odGet("/$area"))

    override suspend fun odPreviewScope(projectId: String, entry: String?): OdPreviewScope {
        val body = if (entry == null) {
            JsonObject(emptyMap())
        } else {
            JsonObject(mapOf("entry" to JsonPrimitive(entry)))
        }
        val text = callJson(
            "POST",
            odRouteUrl("/projects/$projectId/preview-scope"),
            body = body.toString(),
        )
        return decodeJson(text)
    }

    override suspend fun odExport(projectId: String, request: OdExportRequest): Job =
        decodeJson(
            callJson(
                "POST",
                odRouteUrl("/projects/$projectId/export"),
                body = requestJson.encodeToString(request),
            ),
        )

    override suspend fun odPush(projectId: String, assetId: String, name: String?): Job {
        val body = JsonObject(
            buildMap {
                put("assetId", JsonPrimitive(assetId))
                if (name != null) put("name", JsonPrimitive(name))
            },
        )
        return decodeJson(
            callJson(
                "POST",
                odRouteUrl("/projects/$projectId/push"),
                body = body.toString(),
            ),
        )
    }

    /**
     * Raw `data:` payloads of a run's event stream. The stream resumes from the highest `id:`
     * seen after any drop, completes on the terminal `end` event, and drops a single event whose
     * data exceeds 256 KiB instead of ending the stream. A rejected token ends it with
     * [GatewayException.STREAM_ENDED]; five failed reconnects in a row do the same.
     */
    override fun odRunEvents(runId: String): Flow<String> = callbackFlow {
        val current = AtomicReference<EventSource?>(null)
        val highestId = AtomicLong(0L)
        val sawEnd = AtomicBoolean(false)
        val worker = launch(Dispatchers.IO) {
            try {
                val url = odRouteUrl("/runs/$runId/events")
                var attempt = 0
                var failedReconnects = 0
                while (isActive && !sawEnd.get()) {
                    val outcome = CompletableDeferred<StreamOutcome>()
                    val opened = AtomicBoolean(false)
                    val request = sseRequest(url).newBuilder()
                        .apply {
                            val last = highestId.get()
                            if (last > 0L) header("Last-Event-ID", last.toString())
                        }
                        .build()
                    val source = sseFactory.newEventSource(
                        request,
                        object : EventSourceListener() {
                            override fun onOpen(eventSource: EventSource, response: Response) {
                                opened.set(true)
                            }

                            override fun onEvent(
                                eventSource: EventSource,
                                id: String?,
                                type: String?,
                                data: String,
                            ) {
                                if (sawEnd.get()) return
                                id?.toLongOrNull()?.let { highestId.accumulateAndGet(it, ::maxOf) }
                                if (type == "end") {
                                    sawEnd.set(true)
                                    if (data.isNotEmpty() && !isOversizedEventData(data)) trySend(data)
                                    outcome.complete(StreamOutcome(REASON_ENDED, unauthorized = false))
                                    return
                                }
                                if (data.isNotEmpty() && !isOversizedEventData(data)) trySend(data)
                            }

                            override fun onClosed(eventSource: EventSource) {
                                outcome.complete(StreamOutcome(REASON_CLOSED, unauthorized = false))
                            }

                            override fun onFailure(
                                eventSource: EventSource,
                                t: Throwable?,
                                response: Response?,
                            ) {
                                outcome.complete(
                                    StreamOutcome(reasonFor(response), unauthorized = response?.code == 401),
                                )
                            }
                        },
                    )
                    current.set(source)
                    val result = outcome.await()
                    current.getAndSet(null)?.cancel()
                    if (result.unauthorized) {
                        close(
                            GatewayException(
                                code = GatewayException.STREAM_ENDED,
                                message = "The run event stream ended because the gateway rejected this " +
                                    "device's token. Pair with the gateway again.",
                                retryable = false,
                                httpStatus = 401,
                            ),
                        )
                        return@launch
                    }
                    if (sawEnd.get()) break
                    if (opened.get()) {
                        failedReconnects = 0
                        attempt = 0
                    } else if (++failedReconnects > MAX_OD_EVENT_RECONNECTS) {
                        close(
                            GatewayException.transport(
                                GatewayException.STREAM_ENDED,
                                "The run event stream ended before the run reported completion.",
                                retryable = true,
                            ),
                        )
                        return@launch
                    }
                    delay(reconnectDelayMs(attempt))
                    attempt++
                }
                close()
            } finally {
                current.getAndSet(null)?.cancel()
            }
        }
        awaitClose {
            worker.cancel()
            current.getAndSet(null)?.cancel()
        }
    }

    /**
     * One frame per SSE record of a single `POST` answer. The sseClient's unbounded timeouts keep a
     * slow install alive; the request is never replayed, because a second install is a second write.
     */
    override fun odPostEvents(path: String, body: JsonElement?): Flow<OdEvent> = callbackFlow {
        val current = AtomicReference<Call?>(null)
        val worker = launch(Dispatchers.IO) {
            try {
                val request = requestBuilder(odRouteUrl(path))
                    .header("Accept", "text/event-stream")
                    .header("Content-Type", "application/json")
                    .post((body ?: JsonObject(emptyMap())).toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                val call = sseClient.newCall(request)
                current.set(call)
                if (!isActive) {
                    // The collector cancelled before the call was registered; never post the write.
                    call.cancel()
                    return@launch
                }
                call.execute().use { response ->
                    if (!response.isSuccessful) throw errorFrom(response)
                    readOdEventFrames(response.body.byteStream()) { frame ->
                        trySendBlocking(frame).isSuccess
                    }
                }
                close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: GatewayException) {
                if (isActive) close(e)
            } catch (e: IOException) {
                if (isActive) close(mapTransportFailure(e))
            } catch (e: Throwable) {
                if (isActive) close(e)
            } finally {
                current.getAndSet(null)?.cancel()
            }
        }
        awaitClose {
            worker.cancel()
            current.getAndSet(null)?.cancel()
        }
    }

    override suspend fun odMediaModels(projectId: String?, cloud: Boolean): OdMediaModelList {
        val query = buildMap {
            if (cloud) put("cloud", "true")
            projectId?.takeIf { it.isNotBlank() }?.let { put("projectId", it) }
        }
        return OdMediaModelList(objectAt(odGet("/media/models", query)))
    }

    override suspend fun odMediaTasks(projectId: String, includeDone: Boolean): OdMediaTasks =
        OdMediaTasks(
            odGet(
                "/projects/$projectId/media/tasks",
                if (includeDone) mapOf("includeDone" to "true") else emptyMap(),
            ),
        )

    override suspend fun odGenerateMedia(
        projectId: String,
        request: OdMediaGenerateRequest,
    ): OdMediaGenerateResponse =
        OdMediaGenerateResponse(
            objectAt(
                elementOf(
                    callJson(
                        "POST",
                        odRouteUrl("/projects/$projectId/media/generate"),
                        body = requestJson.encodeToString(request),
                    ),
                ),
            ),
        )

    override suspend fun odWaitMediaTask(taskId: String, since: Long?, timeoutMs: Int?): OdMediaTaskSnapshot {
        val body = requestJson.encodeToString(OdMediaWaitRequest(since = since, timeoutMs = timeoutMs))
        return OdMediaTaskSnapshot(
            objectAt(
                elementOf(
                    callJson("POST", odRouteUrl("/media/tasks/$taskId/wait"), body = body),
                ),
            ),
        )
    }

    override fun odUrl(path: String): String = odBuilder(path).build().toString()

    // --- lifecycle -------------------------------------------------------------------------------

    /** Stops the shared dispatcher and drops pooled connections; in-flight calls fail. */
    override fun close() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    // --- client construction ---------------------------------------------------------------------

    private fun buildClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            // The gateway closes an idle keep-alive connection after 65 s. This client never
            // retries a failed call (a retry could replay a request on a new connection), so a
            // pooled connection must not outlive the server's timeout: hold it for 30 s at most.
            .connectionPool(ConnectionPool(5, 30, TimeUnit.SECONDS))
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        val pin = endpoint.pinSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (pin != null) {
            val trustManager = PinnedTrustManager(pin)
            val sslContext = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
            }
            builder.sslSocketFactory(sslContext.socketFactory, trustManager)
            // The pinned leaf, not the hostname, is the identity of a self-signed gateway.
            builder.hostnameVerifier { _, _ -> true }
        }
        return builder.build()
    }

    // --- URLs and headers ------------------------------------------------------------------------

    private fun basePathBuilder(): HttpUrl.Builder =
        baseUrl.newBuilder().query(null).fragment(null)

    private fun routeUrl(vararg segments: String, query: Map<String, String> = emptyMap()): HttpUrl {
        val builder = basePathBuilder().addPathSegment("v1")
        for (segment in segments) builder.addPathSegment(segment)
        for ((name, value) in query) builder.addQueryParameter(name, value)
        return builder.build()
    }

    private fun odBuilder(path: String): HttpUrl.Builder {
        val builder = basePathBuilder().addPathSegment("v1").addPathSegment("od")
        for (part in path.split('/')) {
            if (part.isNotEmpty()) builder.addPathSegment(part)
        }
        return builder
    }

    private fun odRouteUrl(path: String, query: Map<String, String> = emptyMap()): HttpUrl {
        val builder = odBuilder(path)
        for ((name, value) in query) builder.addQueryParameter(name, value)
        return builder.build()
    }

    private fun currentToken(): String? = tokenProvider()?.takeIf { it.isNotBlank() }

    private fun requestBuilder(url: HttpUrl, authenticated: Boolean = true): Request.Builder {
        val builder = Request.Builder().url(url).header("Accept", "application/json")
        if (authenticated) {
            currentToken()?.let { builder.header("Authorization", "Bearer $it") }
        }
        return builder
    }

    private fun sseRequest(url: HttpUrl): Request =
        requestBuilder(url).header("Accept", "text/event-stream").build()

    // --- calls and bodies ------------------------------------------------------------------------

    private suspend fun callJson(
        method: String,
        url: HttpUrl,
        body: String? = null,
        authenticated: Boolean = true,
        cap: Long = MAX_JSON_BYTES,
    ): String {
        val builder = requestBuilder(url, authenticated)
        when {
            body != null -> builder.method(method, body.toRequestBody(JSON_MEDIA_TYPE))
            method == "GET" -> builder.get()
            else -> builder.method(method, EMPTY_BODY)
        }
        return textOf(builder.build(), cap)
    }

    private suspend fun textOf(request: Request, cap: Long = MAX_JSON_BYTES): String =
        withContext(Dispatchers.IO) {
            val response = execute(request)
            response.use { r ->
                if (!r.isSuccessful) throw errorFrom(r)
                readCapped(r, cap).decodeToString()
            }
        }

    private suspend fun execute(request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(mapTransportFailure(e))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        continuation.resume(response) { _, value, _ -> value.close() }
                    }
                },
            )
        }

    private fun mapTransportFailure(e: IOException): GatewayException {
        if (e is UploadSourceException) {
            return GatewayException.transport(
                GatewayException.SOURCE_UNREADABLE,
                e.message ?: "That file could not be read.",
                retryable = false,
                cause = e,
            )
        }
        if (e.isTlsFailure()) {
            return GatewayException.transport(
                GatewayException.TLS_REJECTED,
                if (endpoint.hasPin) PIN_MISMATCH else CERTIFICATE_NOT_TRUSTED,
                retryable = false,
                cause = e,
            )
        }
        if (e is SocketTimeoutException) {
            return GatewayException.transport(
                GatewayException.TIMEOUT,
                "The gateway at ${endpoint.displayName} did not answer in time.",
                retryable = true,
                cause = e,
            )
        }
        return GatewayException.transport(
            GatewayException.UNREACHABLE,
            "The gateway at ${endpoint.displayName} could not be reached.",
            retryable = true,
            cause = e,
        )
    }

    /** True when the failure, or anything it wraps, comes from TLS verification. */
    private fun Throwable.isTlsFailure(): Boolean {
        var current: Throwable? = this
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is SSLException || current is CertificateException) return true
            current = current.cause
            depth++
        }
        return false
    }

    private fun errorFrom(response: Response): GatewayException {
        val status = response.code
        val text = runCatching { readPrefix(response, MAX_ERROR_BODY).decodeToString() }.getOrNull()
        val envelope = text
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { OpdJson.decodeFromString<ErrorEnvelope>(it) }.getOrNull() }
        if (envelope != null) return GatewayException.fromErrorBody(envelope.error, status)
        return GatewayException.http(status, httpMessage(status))
    }

    /** Reads a body and fails with [GatewayException.PAYLOAD_TOO_LARGE] beyond [cap] bytes. */
    private fun readCapped(response: Response, cap: Long): ByteArray {
        val body = response.body
        val declared = body.contentLength()
        if (declared > cap) throw tooLarge()
        val initial = if (declared in 0..cap) declared.toInt() else 0
        val out = ByteArrayOutputStream(initial.coerceAtLeast(MIN_BUFFER))
        val buffer = ByteArray(BUFFER_SIZE)
        body.byteStream().use { input ->
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > cap) throw tooLarge()
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    /** Reads at most [cap] bytes, for an error body that may be absurdly large. */
    private fun readPrefix(response: Response, cap: Long): ByteArray {
        val out = ByteArrayOutputStream(MIN_BUFFER)
        val buffer = ByteArray(BUFFER_SIZE)
        response.body.byteStream().use { input ->
            var total = 0L
            while (total < cap) {
                val want = minOf(buffer.size.toLong(), cap - total).toInt()
                val read = input.read(buffer, 0, want)
                if (read == -1) break
                out.write(buffer, 0, read)
                total += read
            }
        }
        return out.toByteArray()
    }

    private fun tooLarge(): GatewayException = GatewayException.transport(
        GatewayException.PAYLOAD_TOO_LARGE,
        "The gateway's answer is larger than this app can load.",
        retryable = false,
    )

    private fun httpMessage(status: Int): String = when (status) {
        400 -> "The gateway rejected the request."
        401 -> "The gateway rejected this device's token. Pair with the gateway again."
        403 -> "This device may not do that."
        404 -> "The gateway has no such route or item."
        409 -> "The gateway reported a conflict."
        413 -> "That upload is larger than the gateway accepts."
        429 -> "The gateway is limiting how often this device may ask."
        502 -> "The gateway's upstream service failed."
        503 -> "The gateway is not ready yet."
        in 500..599 -> "The gateway failed with HTTP $status."
        else -> "The gateway answered HTTP $status."
    }

    // --- decoding --------------------------------------------------------------------------------

    private suspend inline fun <reified T> getJson(url: HttpUrl, authenticated: Boolean = true): T =
        decodeJson(callJson("GET", url, authenticated = authenticated))

    private suspend inline fun <reified T> postBody(url: HttpUrl, value: T): String =
        callJson("POST", url, body = requestJson.encodeToString(value))

    private inline fun <reified T> decodeJson(text: String): T =
        try {
            OpdJson.decodeFromString<T>(text)
        } catch (e: SerializationException) {
            throw badResponse(e)
        } catch (e: IllegalArgumentException) {
            // A type mismatch in a JSON field (a number where a string belongs, say) is a malformed
            // answer, not a crash.
            throw badResponse(e)
        }


    private fun elementOf(text: String): JsonElement {
        if (text.isBlank()) return JsonNull
        return try {
            OpdJson.parseToJsonElement(text)
        } catch (e: SerializationException) {
            throw badResponse(e)
        }
    }

    private fun objectAt(element: JsonElement): JsonObject = element as? JsonObject ?: JsonObject(emptyMap())

    private fun badResponse(cause: Throwable): GatewayException = GatewayException.transport(
        GatewayException.BAD_RESPONSE,
        "The gateway returned an answer this app could not read.",
        retryable = false,
        cause = cause,
    )

    private fun decodeEvent(type: String?, data: String): GatewayEvent? {
        if (isOversizedEventData(data)) return null
        return when (type) {
            "job" -> runCatching { GatewayEvent.JobChanged(OpdJson.decodeFromString<Job>(data)) }.getOrNull()
            "asset" -> runCatching { GatewayEvent.AssetChanged(OpdJson.decodeFromString<Asset>(data)) }.getOrNull()
            "ping" -> GatewayEvent.Ping
            else -> null
        }
    }

    private fun reasonFor(response: Response?): String =
        if (response != null) "The gateway answered HTTP ${response.code}." else REASON_UNREACHABLE

    /**
     * Reads SSE frames from [input] until it ends or [onFrame] returns false. `event:`, `data:` and
     * `id:` are kept, multi-line data is joined with `\n`, comments and frames without data are
     * skipped, and an unterminated last frame with data is still delivered. A frame above the
     * per-event budget fails with [GatewayException.PAYLOAD_TOO_LARGE].
     */
    private fun readOdEventFrames(input: InputStream, onFrame: (OdEvent) -> Boolean) {
        val reader = input.bufferedReader(Charsets.UTF_8)
        var event: String? = null
        var id: String? = null
        var data = StringBuilder()
        var hasData = false

        fun dispatch(): Boolean {
            val frame = OdEvent(event = event, data = data.toString(), id = id)
            event = null
            id = null
            data = StringBuilder()
            val deliver = hasData
            hasData = false
            if (!deliver) return true
            if (isOversizedEventData(frame.data)) throw tooLarge()
            return onFrame(frame)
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
                    data.append(value)
                    hasData = true
                }
                "id" -> if ('\u0000' !in value) id = value
                else -> Unit // `retry` and unknown fields are ignored.
            }
        }
        dispatch()
    }

    /** True when [data] would exceed the 256 KiB per-event budget as UTF-8. */
    private fun isOversizedEventData(data: String): Boolean {
        if (data.length > MAX_EVENT_DATA_BYTES) return true
        if (data.length <= MAX_EVENT_DATA_BYTES / 3) return false
        var bytes = 0
        var index = 0
        while (index < data.length) {
            val c = data[index]
            bytes += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                c.isHighSurrogate() && index + 1 < data.length && data[index + 1].isLowSurrogate() -> {
                    index++
                    4
                }
                else -> 3
            }
            if (bytes > MAX_EVENT_DATA_BYTES) return true
            index++
        }
        return false
    }

    private fun queryOf(vararg pairs: Pair<String, String?>): Map<String, String> =
        pairs.mapNotNull { (key, value) -> value?.let { key to it } }.toMap()

    private fun AssetKind.wire(): String = when (this) {
        AssetKind.IMAGE -> "image"
        AssetKind.VIDEO -> "video"
        AssetKind.AUDIO -> "audio"
        AssetKind.DOCUMENT -> "document"
        AssetKind.OTHER -> "other"
        AssetKind.UNKNOWN -> "unknown"
    }

    private fun AssetOrigin.wire(): String = when (this) {
        AssetOrigin.UPLOAD -> "upload"
        AssetOrigin.AMR -> "amr"
        AssetOrigin.COMPOSE -> "compose"
        AssetOrigin.RENDER -> "render"
        AssetOrigin.METADATA -> "metadata"
        AssetOrigin.OD_EXPORT -> "od-export"
        AssetOrigin.OD_MEDIA -> "od-media"
        AssetOrigin.UNKNOWN -> "unknown"
    }

    private data class StreamOutcome(val reason: String, val unauthorized: Boolean)

    private companion object {
        val JSON_MEDIA_TYPE: MediaType = "application/json; charset=utf-8".toMediaType()

        /** Request bodies for routes that take no payload. */
        val EMPTY_BODY: RequestBody = ByteArray(0).toRequestBody(null)

        const val CONNECT_TIMEOUT_SECONDS = 10L
        const val READ_TIMEOUT_SECONDS = 30L
        const val WRITE_TIMEOUT_SECONDS = 30L
        const val CALL_TIMEOUT_SECONDS = 120L

        const val MAX_JSON_BYTES = 4L * 1024 * 1024
        const val MAX_ASSET_BYTES = 64L * 1024 * 1024
        const val MAX_ERROR_BODY = 1L * 1024 * 1024
        const val MAX_EVENT_DATA_BYTES = 256 * 1024
        const val MAX_OD_EVENT_RECONNECTS = 5

        const val BUFFER_SIZE = 8 * 1024
        const val MIN_BUFFER = 1024
        const val MAX_CAUSE_DEPTH = 8

        /** The fingerprint always comes from the gateway's pairing QR, just scanned or scanned before. */
        const val PIN_MISMATCH =
            "The gateway's certificate does not match the fingerprint from its pairing QR code. Scan the " +
                "code the gateway shows now; if this keeps happening, something between this phone and " +
                "the gateway may be intercepting the connection."

        /** No pin, so the system trust store judged the certificate, and a self-signed gateway fails it. */
        const val CERTIFICATE_NOT_TRUSTED =
            "The gateway's certificate is not trusted by this phone. Pair by scanning the QR code the " +
                "gateway shows, so its certificate can be pinned."

        const val REASON_CLOSED = "The gateway closed the event stream."
        const val REASON_ENDED = "The run reported completion."
        const val REASON_UNAUTHORIZED = "The gateway rejected this device's token."
        const val REASON_UNREACHABLE = "The event stream could not reach the gateway."
    }
}

/** Trusts exactly one leaf certificate, identified by the lowercase hex SHA-256 of its DER. */
private class PinnedTrustManager(private val pinSha256: String) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull()
            ?: throw CertificateException("The gateway presented no certificate.")
        val actual = MessageDigest.getInstance("SHA-256").digest(leaf.encoded).toHex()
        if (!actual.equals(pinSha256, ignoreCase = true)) {
            throw SSLHandshakeException(
                "The gateway's certificate does not match the fingerprint saved when pairing.",
            )
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

private fun ByteArray.toHex(): String {
    val out = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt() and 0xFF
        out.append(HEX_DIGITS[value ushr 4]).append(HEX_DIGITS[value and 0x0F])
    }
    return out.toString()
}

private const val HEX_DIGITS = "0123456789abcdef"

/**
 * Multipart file part that streams [UploadSource] into the request and reports bytes written.
 * Progress is throttled to roughly sixty callbacks a second, with a final call whose `sent` equals
 * `total` (or `total == -1` when [UploadSource.sizeBytes] is unknown and the body is chunked).
 */
private class ProgressRequestBody(
    private val source: UploadSource,
    private val onProgress: (bytesSent: Long, totalBytes: Long) -> Unit,
) : RequestBody() {

    override fun contentType(): MediaType? = source.mimeType.toMediaTypeOrNull()

    override fun contentLength(): Long {
        val size = source.sizeBytes
        return if (size < 0) -1L else size
    }

    override fun writeTo(sink: BufferedSink) {
        val total = source.sizeBytes
        var sent = 0L
        var lastReportAt = 0L
        val buffer = ByteArray(BUFFER_SIZE)
        onProgress(0L, total)
        openUploadStream().use { input ->
            while (true) {
                val read = readChunk(input, buffer)
                if (read == -1) break
                sink.write(buffer, 0, read)
                sent += read
                val now = System.nanoTime()
                if (now - lastReportAt >= PROGRESS_INTERVAL_NANOS) {
                    onProgress(sent, total)
                    lastReportAt = now
                }
            }
        }
        onProgress(sent, total)
    }

    /** Opens the local source, turning every failure into an [UploadSourceException]. */
    private fun openUploadStream(): InputStream = try {
        source.openStream()
    } catch (e: UploadSourceException) {
        throw e
    } catch (e: Exception) {
        throw UploadSourceException("That file could not be read.", e)
    }

    /** Reads one local chunk; a source failure must not surface as an OkHttp dispatcher crash. */
    private fun readChunk(input: InputStream, buffer: ByteArray): Int = try {
        input.read(buffer)
    } catch (e: UploadSourceException) {
        throw e
    } catch (e: Exception) {
        throw UploadSourceException("That file could not be read.", e)
    }

    private companion object {
        const val BUFFER_SIZE = 8 * 1024
        const val PROGRESS_INTERVAL_NANOS = 16_000_000L
    }
}
