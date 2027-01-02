package com.opdapk.core.network

import com.opdapk.core.model.AmrAudioRequest
import com.opdapk.core.model.AmrImageRequest
import com.opdapk.core.model.AmrModelList
import com.opdapk.core.model.AmrVideoRequest
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.ChatLine
import com.opdapk.core.model.ChatModel
import com.opdapk.core.model.ComposeTemplate
import com.opdapk.core.model.CoverRequest
import com.opdapk.core.model.Device
import com.opdapk.core.model.DraftRequest
import com.opdapk.core.model.DraftResponse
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
import com.opdapk.core.model.OdPreviewScope
import com.opdapk.core.model.OdProjectDetail
import com.opdapk.core.model.OdProjects
import com.opdapk.core.model.OdRuns
import com.opdapk.core.model.OdStatus
import com.opdapk.core.model.Page
import com.opdapk.core.model.PairResponse
import com.opdapk.core.model.Platform
import com.opdapk.core.model.PlanRequest
import com.opdapk.core.model.ProbeRequest
import com.opdapk.core.model.Status
import com.opdapk.core.model.UploadRequest
import com.opdapk.core.model.VerifyRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient

/**
 * Typed access to `opdgw`, one function per contract route. Implementations must throw
 * [GatewayException] for every failure and never leak an OkHttp type to a caller.
 */
interface GatewayApi {
    // --- pairing and connection ------------------------------------------------------------------

    /** `GET /v1/health`, unauthenticated. */
    suspend fun health(): Health

    /** `POST /v1/pair` — exchanges a one-time code for a device token. */
    suspend fun pair(code: String, deviceName: String): PairResponse

    /** `GET /v1/devices` */
    suspend fun devices(): Page<Device>

    /** `DELETE /v1/devices/{id}` */
    suspend fun revokeDevice(id: String)

    /** `GET /v1/status` */
    suspend fun status(): Status

    // --- jobs ------------------------------------------------------------------------------------

    suspend fun jobs(
        kind: String? = null,
        status: String? = null,
        limit: Int = 50,
        cursor: String? = null,
    ): Page<Job>

    suspend fun job(id: String): Job

    /**
     * `POST /v1/jobs/{id}/cancel` — stops the gateway's work and polling only. The provider task is
     * not cancelled (AMR exposes no cancel route), so the result says the provider may still finish.
     */
    suspend fun cancelJob(id: String): Job

    // --- assets ----------------------------------------------------------------------------------

    suspend fun assets(
        kind: AssetKind? = null,
        origin: AssetOrigin? = null,
        synthetic: Boolean? = null,
        limit: Int = 50,
        cursor: String? = null,
    ): Page<Asset>

    suspend fun asset(id: String): Asset

    suspend fun deleteAsset(id: String)

    /** `POST /v1/assets` multipart; [onProgress] is called from the upload thread. */
    suspend fun uploadAsset(
        source: UploadSource,
        name: String? = null,
        onProgress: (bytesSent: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Asset

    /** `GET /v1/assets/{id}/content`, optionally a byte range (inclusive bounds). */
    suspend fun assetContent(id: String, start: Long? = null, endInclusive: Long? = null): AssetContent

    /** Absolute URL of an asset's bytes; pair with [authHeaders] for Coil or Media3. */
    fun assetContentUrl(id: String): String

    /** Absolute URL of an asset's thumbnail. */
    fun thumbnailUrl(id: String): String

    /** Headers a streaming consumer (Coil, Media3) needs to reach this gateway. */
    fun authHeaders(): Map<String, String>

    /** The pinned, redirect-free client, for streaming consumers that need their own pipeline. */
    fun httpClient(): OkHttpClient

    /**
     * The pinned client for long-lived streams and large uploads. [GatewayClient] answers with a
     * connection whose read and call timeouts are disabled; a fake may reuse [httpClient].
     */
    fun streamHttpClient(): OkHttpClient = httpClient()

    // --- AMR -------------------------------------------------------------------------------------

    suspend fun amrModels(kind: String? = null): AmrModelList

    suspend fun amrImage(request: AmrImageRequest): Job

    suspend fun amrVideo(request: AmrVideoRequest): Job

    /** `POST /v1/amr/audio` — speech, music or sound effects; paid, same confirmation gate. */
    suspend fun amrAudio(request: AmrAudioRequest): Job

    suspend fun draft(request: DraftRequest): DraftResponse

    // --- compose ---------------------------------------------------------------------------------

    suspend fun composeTemplates(): List<ComposeTemplate>

    suspend fun composeCover(request: CoverRequest): Job

    // --- platforms and pipeline -------------------------------------------------------------------

    suspend fun platforms(): List<Platform>

    suspend fun mediaProbe(request: ProbeRequest): Job

    suspend fun mediaPlan(request: PlanRequest): Job

    suspend fun mediaRender(request: PlanRequest): Job

    suspend fun mediaVerify(request: VerifyRequest): Job

    suspend fun mediaLoudness(request: LoudnessRequest): Job

    suspend fun mediaMetadata(request: MetadataRequest): Job

    suspend fun mediaUpload(request: UploadRequest): Job

    // --- events ----------------------------------------------------------------------------------

    /**
     * `GET /v1/events` as a hot stream with backoff reconnect. Emits [GatewayEvent.Connected] after
     * every (re)connect so a collector can refetch; [GatewayEvent.Disconnected] on every drop.
     */
    fun events(): Flow<GatewayEvent>

    // --- Open Design proxy ------------------------------------------------------------------------

    /** `GET /v1/od/status` */
    suspend fun odStatus(): OdStatus

    /** Any allowlisted `GET /v1/od/...` path, e.g. `/projects`. */
    suspend fun odGet(path: String, query: Map<String, String> = emptyMap()): JsonElement

    /** Any allowlisted `POST /v1/od/...` path. */
    suspend fun odPost(path: String, body: JsonElement? = null): JsonElement

    /** Any allowlisted `DELETE /v1/od/...` path. */
    suspend fun odDelete(path: String): JsonElement

    /** Any allowlisted `PUT /v1/od/...` path. */
    suspend fun odPut(path: String, body: JsonElement? = null): JsonElement

    /** Any allowlisted `PATCH /v1/od/...` path. */
    suspend fun odPatch(path: String, body: JsonElement? = null): JsonElement

    suspend fun odProjects(): OdProjects

    suspend fun odProject(id: String): OdProjectDetail

    suspend fun odCreateProject(body: JsonObject): OdProjectDetail

    suspend fun odDeleteProject(id: String)

    suspend fun odRuns(
        projectId: String? = null,
        conversationId: String? = null,
        status: String? = null,
    ): OdRuns

    suspend fun odStartRun(body: JsonObject): JsonObject

    suspend fun odCancelRun(id: String): JsonObject

    suspend fun odCatalog(area: String, field: String): OdCatalog

    suspend fun odPreviewScope(projectId: String, entry: String? = null): OdPreviewScope

    /** `POST /v1/od/projects/{id}/export` — records an `od.export` job and stores the file. */
    suspend fun odExport(projectId: String, request: OdExportRequest): Job

    /** `POST /v1/od/projects/{id}/push` — uploads a gateway asset into the project. */
    suspend fun odPush(projectId: String, assetId: String, name: String? = null): Job

    /**
     * `GET /v1/od/media/models` — the daemon's media catalogue. `cloud=true` with a project asks
     * the account catalogue the daemon can actually place; without it the static registry comes
     * back, which also lists providers that need a key on the daemon.
     */
    suspend fun odMediaModels(projectId: String? = null, cloud: Boolean = false): OdMediaModelList

    /** `GET /v1/od/projects/{id}/media/tasks` — task rows, newest first as the daemon returns them. */
    suspend fun odMediaTasks(projectId: String, includeDone: Boolean = true): OdMediaTasks

    /**
     * `POST /v1/od/projects/{id}/media/generate` — answers 202 with a `od.media` job. Without the
     * literal `confirm:true` in [request] the gateway refuses with `409 confirmation_required` and
     * sends nothing to the daemon. Never retried here: a retry could place a second paid request.
     */
    suspend fun odGenerateMedia(projectId: String, request: OdMediaGenerateRequest): OdMediaGenerateResponse

    /**
     * `POST /v1/od/media/tasks/{id}/wait` — one snapshot. Pass its `nextSince` back as [since].
     * Stopping to wait does not cancel the daemon's task.
     */
    suspend fun odWaitMediaTask(taskId: String, since: Long? = null, timeoutMs: Int? = null): OdMediaTaskSnapshot

    /**
     * Raw `data:` payloads of `GET /v1/od/runs/{id}/events`. The stream resumes with
     * `Last-Event-ID` after a drop, and completes on the terminal `end` event.
     */
    fun odRunEvents(runId: String): Flow<String>

    /**
     * A `POST /v1/od/...` route that answers an SSE stream (plugin install). Emits one [OdEvent]
     * per frame, ignores comments and keepalives, fails with [GatewayException] for a non-2xx answer
     * and never reconnects or retries: installing is a write, and a replay could install twice.
     */
    fun odPostEvents(path: String, body: JsonElement? = null): Flow<OdEvent>

    /**
     * The text models of an Open Design key. Only the phone's own connection to Open Design Cloud has
     * them; through a gateway a chat is a run of the computer's agent.
     */
    suspend fun chatModels(): List<ChatModel> = emptyList()

    /**
     * The next answer of a chat, piece by piece, straight from Open Design Cloud. It is charged to the
     * key's account like any other answer, and is never asked for twice by itself.
     */
    fun chat(model: String, lines: List<ChatLine>): Flow<String> = flow {
        throw GatewayException(GatewayException.BAD_RESPONSE, "This connection cannot chat.", httpStatus = 501)
    }

    /** Absolute URL for an `od` route, for WebView loads that cannot send a bearer. */
    fun odUrl(path: String): String
}

/** Bytes of one asset, as returned by `GET /v1/assets/{id}/content`. */
class AssetContent(
    val bytes: ByteArray,
    val contentType: String?,
    val totalBytes: Long?,
    /** True when the response was a 206 partial to a requested range. */
    val partial: Boolean,
)
