package com.opdapk.feature.library

import com.opdapk.core.data.connection.ConnectionSnapshot
import com.opdapk.core.model.AmrAudioRequest
import com.opdapk.core.model.AmrImageRequest
import com.opdapk.core.model.AmrModelList
import com.opdapk.core.model.AmrVideoRequest
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.ComposeTemplate
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.CoverRequest
import com.opdapk.core.model.Device
import com.opdapk.core.model.DraftRequest
import com.opdapk.core.model.DraftResponse
import com.opdapk.core.model.ErrorBody
import com.opdapk.core.model.GatewayEvent
import com.opdapk.core.model.Health
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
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
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.Page
import com.opdapk.core.model.PairResponse
import com.opdapk.core.model.Platform
import com.opdapk.core.model.PlanRequest
import com.opdapk.core.model.ProbeRequest
import com.opdapk.core.model.Status
import com.opdapk.core.model.UploadRequest
import com.opdapk.core.model.VerifyRequest
import com.opdapk.core.network.AssetContent
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.UploadSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Copy of `core/data`'s test double: every route is present and throws, so a test overrides only
 * the verbs the Library calls. It lives here because that module's test source set is not on this
 * module's classpath.
 */
abstract class FakeGatewayApi : GatewayApi {

    override suspend fun health(): Health = unsupported()

    override suspend fun pair(code: String, deviceName: String): PairResponse = unsupported()

    override suspend fun devices(): Page<Device> = unsupported()

    override suspend fun revokeDevice(id: String): Unit = unsupported()

    override suspend fun status(): Status = unsupported()

    override suspend fun jobs(kind: String?, status: String?, limit: Int, cursor: String?): Page<Job> = unsupported()

    override suspend fun job(id: String): Job = unsupported()

    override suspend fun cancelJob(id: String): Job = unsupported()

    override suspend fun assets(
        kind: AssetKind?,
        origin: AssetOrigin?,
        synthetic: Boolean?,
        limit: Int,
        cursor: String?,
    ): Page<Asset> = unsupported()

    override suspend fun asset(id: String): Asset = unsupported()

    override suspend fun deleteAsset(id: String): Unit = unsupported()

    override suspend fun uploadAsset(
        source: UploadSource,
        name: String?,
        onProgress: (Long, Long) -> Unit,
    ): Asset = unsupported()

    override suspend fun assetContent(id: String, start: Long?, endInclusive: Long?): AssetContent = unsupported()

    override fun assetContentUrl(id: String): String = unsupported()

    override fun thumbnailUrl(id: String): String = unsupported()

    override fun authHeaders(): Map<String, String> = unsupported()

    override fun httpClient(): OkHttpClient = unsupported()

    override suspend fun amrModels(kind: String?): AmrModelList = unsupported()

    override suspend fun amrImage(request: AmrImageRequest): Job = unsupported()

    override suspend fun amrVideo(request: AmrVideoRequest): Job = unsupported()

    override suspend fun amrAudio(request: AmrAudioRequest): Job = unsupported()

    override suspend fun draft(request: DraftRequest): DraftResponse = unsupported()

    override suspend fun composeTemplates(): List<ComposeTemplate> = unsupported()

    override suspend fun composeCover(request: CoverRequest): Job = unsupported()

    override suspend fun platforms(): List<Platform> = unsupported()

    override suspend fun mediaProbe(request: ProbeRequest): Job = unsupported()

    override suspend fun mediaPlan(request: PlanRequest): Job = unsupported()

    override suspend fun mediaRender(request: PlanRequest): Job = unsupported()

    override suspend fun mediaVerify(request: VerifyRequest): Job = unsupported()

    override suspend fun mediaLoudness(request: LoudnessRequest): Job = unsupported()

    override suspend fun mediaMetadata(request: MetadataRequest): Job = unsupported()

    override suspend fun mediaUpload(request: UploadRequest): Job = unsupported()

    override fun events(): Flow<GatewayEvent> = unsupported()

    override suspend fun odStatus(): OdStatus = unsupported()

    override suspend fun odGet(path: String, query: Map<String, String>): JsonElement = unsupported()

    override suspend fun odPost(path: String, body: JsonElement?): JsonElement = unsupported()

    override suspend fun odDelete(path: String): JsonElement = unsupported()

    override suspend fun odPut(path: String, body: JsonElement?): JsonElement = unsupported()

    override suspend fun odPatch(path: String, body: JsonElement?): JsonElement = unsupported()

    override suspend fun odProjects(): OdProjects = unsupported()

    override suspend fun odProject(id: String): OdProjectDetail = unsupported()

    override suspend fun odCreateProject(body: JsonObject): OdProjectDetail = unsupported()

    override suspend fun odDeleteProject(id: String): Unit = unsupported()

    override suspend fun odRuns(projectId: String?, conversationId: String?, status: String?): OdRuns = unsupported()

    override suspend fun odStartRun(body: JsonObject): JsonObject = unsupported()

    override suspend fun odCancelRun(id: String): JsonObject = unsupported()

    override suspend fun odCatalog(area: String, field: String): OdCatalog = unsupported()

    override suspend fun odPreviewScope(projectId: String, entry: String?): OdPreviewScope = unsupported()

    override suspend fun odExport(projectId: String, request: OdExportRequest): Job = unsupported()

    override suspend fun odPush(projectId: String, assetId: String, name: String?): Job = unsupported()

    override suspend fun odMediaModels(projectId: String?, cloud: Boolean): OdMediaModelList = unsupported()

    override suspend fun odMediaTasks(projectId: String, includeDone: Boolean): OdMediaTasks = unsupported()

    override suspend fun odGenerateMedia(
        projectId: String,
        request: OdMediaGenerateRequest,
    ): OdMediaGenerateResponse = unsupported()

    override suspend fun odWaitMediaTask(
        taskId: String,
        since: Long?,
        timeoutMs: Int?,
    ): OdMediaTaskSnapshot = unsupported()

    override fun odPostEvents(path: String, body: JsonElement?): Flow<OdEvent> = unsupported()

    override fun odRunEvents(runId: String): Flow<String> = unsupported()

    override fun odUrl(path: String): String = unsupported()

    private fun unsupported(): Nothing =
        throw UnsupportedOperationException("This fake does not implement the requested route.")
}

/** One `GET /v1/assets` request, as the gateway receives it. */
internal data class AssetsCall(
    val kind: AssetKind?,
    val origin: AssetOrigin?,
    val synthetic: Boolean?,
    val limit: Int,
    val cursor: String?,
)

/** One `GET /v1/jobs` request, as the gateway receives it. */
internal data class JobsCall(
    val kind: String?,
    val status: String?,
    val limit: Int,
    val cursor: String?,
)

/** One `POST /v1/od/projects/{id}/push` request. */
internal data class PushCall(
    val projectId: String,
    val assetId: String,
    val name: String?,
)

/**
 * The gateway the Library talks to in tests: answers the routes the view model calls, records the
 * requests, and lets a test hold an upload open so progress and cancellation can be observed.
 */
internal class TestGateway : FakeGatewayApi() {

    val assetCalls = mutableListOf<AssetsCall>()
    var onAssets: suspend (AssetsCall) -> Page<Asset> = { Page() }

    val jobCalls = mutableListOf<JobsCall>()
    var onJobs: suspend (JobsCall) -> Page<Job> = { Page() }

    val requestedAssetIds = mutableListOf<String>()
    var onAsset: suspend (String) -> Asset = { id -> throw notFound("asset", id) }

    val deletedAssetIds = mutableListOf<String>()
    var onDeleteAsset: suspend (String) -> Unit = {}

    val uploadedSources = mutableListOf<UploadSource>()
    var uploadProgress: Pair<Long, Long>? = null
    var uploadGate: CompletableDeferred<Unit>? = null
    var uploadedAsset: Asset? = null

    val requestedJobIds = mutableListOf<String>()
    var onJob: suspend (String) -> Job = { id -> throw notFound("job", id) }

    val cancelledJobIds = mutableListOf<String>()
    var onCancelJob: suspend (String) -> Job = { id -> throw notFound("job", id) }

    val probedAssetIds = mutableListOf<String>()
    var onProbe: suspend (ProbeRequest) -> Job = { throw stubbed("mediaProbe") }

    val pushedAssets = mutableListOf<PushCall>()
    var onPush: suspend (PushCall) -> Job = { throw stubbed("odPush") }

    val coverRequests = mutableListOf<CoverRequest>()
    var onCover: suspend (CoverRequest) -> Job = { throw stubbed("composeCover") }

    var platformCalls = 0

    override suspend fun assets(
        kind: AssetKind?,
        origin: AssetOrigin?,
        synthetic: Boolean?,
        limit: Int,
        cursor: String?,
    ): Page<Asset> {
        val call = AssetsCall(kind = kind, origin = origin, synthetic = synthetic, limit = limit, cursor = cursor)
        assetCalls += call
        return onAssets(call)
    }

    override suspend fun jobs(kind: String?, status: String?, limit: Int, cursor: String?): Page<Job> {
        val call = JobsCall(kind = kind, status = status, limit = limit, cursor = cursor)
        jobCalls += call
        return onJobs(call)
    }

    override suspend fun asset(id: String): Asset {
        requestedAssetIds += id
        return onAsset(id)
    }

    override suspend fun deleteAsset(id: String) {
        deletedAssetIds += id
        onDeleteAsset(id)
    }

    override suspend fun uploadAsset(
        source: UploadSource,
        name: String?,
        onProgress: (Long, Long) -> Unit,
    ): Asset {
        uploadedSources += source
        uploadProgress?.let { (sent, total) -> onProgress(sent, total) }
        uploadGate?.await()
        return uploadedAsset ?: throw stubbed("uploadAsset")
    }

    override suspend fun job(id: String): Job {
        requestedJobIds += id
        return onJob(id)
    }

    override suspend fun cancelJob(id: String): Job {
        cancelledJobIds += id
        return onCancelJob(id)
    }

    override suspend fun mediaProbe(request: ProbeRequest): Job {
        probedAssetIds += request.assetId
        return onProbe(request)
    }

    override suspend fun odPush(projectId: String, assetId: String, name: String?): Job {
        val call = PushCall(projectId = projectId, assetId = assetId, name = name)
        pushedAssets += call
        return onPush(call)
    }

    override suspend fun composeCover(request: CoverRequest): Job {
        coverRequests += request
        return onCover(request)
    }

    override suspend fun platforms(): List<Platform> {
        platformCalls++
        return emptyList()
    }

    override suspend fun composeTemplates(): List<ComposeTemplate> = emptyList()

    override suspend fun odProjects(): OdProjects = OdProjects(JsonObject(emptyMap()))

    private fun notFound(kind: String, id: String) = GatewayException(
        code = "not_found",
        message = "That $kind ($id) does not exist.",
        httpStatus = 404,
    )
}

private fun stubbed(route: String): Nothing =
    throw UnsupportedOperationException("The test did not stub the $route route.")

/** The view model's app seam, with the live cache under the test's control. */
internal class FakeLibraryEnvironment(
    override var api: GatewayApi?,
    val assetCache: MutableStateFlow<List<Asset>> = MutableStateFlow(emptyList()),
    val jobCache: MutableStateFlow<List<Job>> = MutableStateFlow(emptyList()),
    val connectionFlow: MutableStateFlow<ConnectionSnapshot> = MutableStateFlow(connectionSnapshot()),
) : LibraryEnvironment {
    override val connection: StateFlow<ConnectionSnapshot> get() = connectionFlow

    override val liveAssets: StateFlow<List<Asset>> get() = assetCache

    override val liveJobs: StateFlow<List<Job>> get() = jobCache

    val deleteRequests = mutableListOf<String>()

    /** Like the app's cache: the gateway deletes first, and only a delete it accepted drops the row. */
    override suspend fun deleteAsset(id: String) {
        deleteRequests += id
        val client = api ?: throw GatewayException(code = "not_paired", message = "Pair this device first.", httpStatus = 409)
        client.deleteAsset(id)
        assetCache.value = assetCache.value.filterNot { it.id == id }
    }
}

internal fun connectionSnapshot(state: ConnectionState = ConnectionState.ONLINE): ConnectionSnapshot =
    ConnectionSnapshot(
        state = state,
        pairing = null,
        health = null,
        status = null,
        error = null,
        checkedAt = null,
    )

/** The phone on its own Open Design key, with no gateway behind it. */
internal fun cloudSnapshot(): ConnectionSnapshot = connectionSnapshot().copy(
    pairing = com.opdapk.core.data.pairing.Pairing(
        endpoint = com.opdapk.core.network.GatewayEndpoint.parse("https://cloud.test"),
        deviceId = null,
        deviceName = null,
        gatewayName = "Open Design Cloud",
        gatewayVersion = null,
        mode = com.opdapk.core.model.ConnectionMode.CLOUD,
    ),
)

internal fun asset(
    id: String,
    name: String = id,
    kind: AssetKind = AssetKind.IMAGE,
    origin: AssetOrigin = AssetOrigin.UPLOAD,
    mime: String = "image/png",
    bytes: Long = 0,
    createdAt: String? = null,
    synthetic: Boolean = false,
): Asset = Asset(
    id = id,
    kind = kind,
    mime = mime,
    bytes = bytes,
    name = name,
    createdAt = createdAt,
    origin = origin,
    synthetic = synthetic,
)

internal fun job(
    id: String,
    kind: String = JobKinds.MEDIA_PROBE,
    status: JobStatus = JobStatus.QUEUED,
    createdAt: String? = null,
    input: JsonObject? = null,
    error: ErrorBody? = null,
    providerTaskId: String? = null,
): Job = Job(
    id = id,
    kind = kind,
    status = status,
    createdAt = createdAt,
    input = input,
    error = error,
    providerTaskId = providerTaskId,
)

internal fun jsonObject(text: String): JsonObject =
    OpdJson.parseToJsonElement(text) as JsonObject

/** An upload source with no bytes behind it; the fake gateway never opens the stream. */
internal class TestUploadSource(
    override val fileName: String,
    override val sizeBytes: Long,
    override val mimeType: String = "application/octet-stream",
) : UploadSource {
    override fun openStream(): InputStream = ByteArrayInputStream(ByteArray(0))
}
