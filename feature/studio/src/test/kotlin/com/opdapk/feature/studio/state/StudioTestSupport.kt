package com.opdapk.feature.studio.state

import com.opdapk.core.data.connection.ConnectionSnapshot
import com.opdapk.core.data.jobs.JobsState
import com.opdapk.core.model.AmrAudioRequest
import com.opdapk.core.model.AmrImageRequest
import com.opdapk.core.model.AmrModel
import com.opdapk.core.model.AmrModelList
import com.opdapk.core.model.AmrNative
import com.opdapk.core.model.AmrVideoRequest
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.ComposeTemplate
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.CostEstimate
import com.opdapk.core.model.CoverRequest
import com.opdapk.core.model.Device
import com.opdapk.core.model.DraftRequest
import com.opdapk.core.model.DraftResponse
import com.opdapk.core.model.ErrorBody
import com.opdapk.core.model.ErrorCodes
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
import com.opdapk.core.model.PlanRequest
import com.opdapk.core.model.Platform
import com.opdapk.core.model.ProbeRequest
import com.opdapk.core.model.Status
import com.opdapk.core.model.UploadRequest
import com.opdapk.core.model.VerifyRequest
import com.opdapk.core.network.AssetContent
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.UploadSource
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/**
 * Copy of `core/data`'s test double: every route is present and throws, so a test overrides only
 * the verbs Studio calls. It lives here because no other module's test source set is on this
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

/**
 * The gateway routes Studio calls. Every paid request is recorded with its `confirm` flag; a
 * handler may suspend on a [CompletableDeferred] so a test decides when the response lands.
 */
internal class StudioGateway(
    var catalogue: suspend () -> AmrModelList = { AmrModelList(listOf(imageModel())) },
    var onImage: suspend (AmrImageRequest) -> Job = { request -> quoteOrJob(request.confirm) },
) : FakeGatewayApi() {
    val imageRequests = mutableListOf<AmrImageRequest>()
    val draftRequests = mutableListOf<DraftRequest>()
    var onDraft: suspend (DraftRequest) -> DraftResponse = { DraftResponse(model = "text-1", text = "a drafted prompt") }
    val assetLookups = mutableListOf<String>()
    var onAsset: suspend (String) -> Asset = { id -> throw notFound(id) }
    var catalogueCalls = 0
        private set
    var statusCalls = 0
        private set
    var platformList: List<Platform> = emptyList()
    var templateList: List<ComposeTemplate> = emptyList()
    var statusResult: suspend () -> Status = { Status() }

    val confirmFlags: List<Boolean> get() = imageRequests.map { it.confirm }

    override suspend fun amrModels(kind: String?): AmrModelList {
        catalogueCalls++
        return catalogue()
    }

    /** Answers like the cloud client: media only, everything else needs a gateway. */
    var mediaOnly = false

    override suspend fun platforms(): List<Platform> =
        if (mediaOnly) throw GatewayException.needsGateway() else platformList

    override suspend fun composeTemplates(): List<ComposeTemplate> =
        if (mediaOnly) throw GatewayException.needsGateway() else templateList

    override suspend fun status(): Status {
        statusCalls++
        return statusResult()
    }

    override suspend fun amrImage(request: AmrImageRequest): Job {
        imageRequests += request
        return onImage(request)
    }

    override suspend fun draft(request: DraftRequest): DraftResponse {
        draftRequests += request
        return onDraft(request)
    }

    override suspend fun asset(id: String): Asset {
        assetLookups += id
        return onAsset(id)
    }
}

internal fun notFound(id: String): GatewayException = GatewayException(
    code = "not_found",
    message = "No asset $id.",
    httpStatus = 404,
)

/** Studio's app seam, with the paired gateway and the shared flows under the test's control. */
internal class FakeStudioEnvironment(
    override var api: GatewayApi?,
    val connectionFlow: MutableStateFlow<ConnectionSnapshot> = MutableStateFlow(connectionSnapshot()),
    val jobsFlow: MutableStateFlow<JobsState> = MutableStateFlow(JobsState()),
) : StudioEnvironment {
    val canceled = mutableListOf<String>()
    var cancelFailure: Exception? = null

    override val connection: StateFlow<ConnectionSnapshot> get() = connectionFlow

    override val jobs: StateFlow<JobsState> get() = jobsFlow

    override suspend fun cancelJob(id: String) {
        canceled += id
        cancelFailure?.let { throw it }
    }

    /** Pairs another gateway (or none) the way the app does: a new client, then a new snapshot. */
    fun repair(next: GatewayApi?) {
        api = next
        connectionFlow.value = connectionSnapshot(checkedAt = (connectionFlow.value.checkedAt ?: 0) + 1)
    }
}

internal fun connectionSnapshot(
    state: ConnectionState = ConnectionState.ONLINE,
    checkedAt: Long? = null,
): ConnectionSnapshot = ConnectionSnapshot(
    state = state,
    pairing = null,
    health = null,
    status = null,
    error = null,
    checkedAt = checkedAt,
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

internal val FIXED_ESTIMATE = CostEstimate(kind = "fixed", min = 0.04, unit = "image")

/** An image model with a published schema, so a prompt alone makes a clean form. */
internal fun imageModel(id: String = "img-1", estimate: CostEstimate? = null): AmrModel = AmrModel(
    id = id,
    kind = "image",
    estimate = estimate,
    native = AmrNative(
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("prompt", buildJsonObject { put("type", "string") }) })
        },
    ),
)

/** The gateway's cost gate for an unconfirmed paid call. */
internal fun confirmationRequired(
    model: String? = "img-1",
    estimate: CostEstimate? = FIXED_ESTIMATE,
    withDetail: Boolean = true,
): GatewayException = GatewayException(
    code = ErrorCodes.CONFIRMATION_REQUIRED,
    message = "confirmation required",
    httpStatus = 409,
    detail = if (!withDetail) {
        null
    } else {
        buildJsonObject {
            if (model != null) put("model", model)
            put("kind", "image")
            if (estimate != null) {
                put(
                    "estimate",
                    OpdJson.encodeToJsonElement(CostEstimate.serializer(), estimate),
                )
            }
        }
    },
)

internal fun quoteOrJob(confirm: Boolean, jobId: String = "job-1"): Job {
    if (!confirm) throw confirmationRequired()
    return Job(id = jobId, kind = JobKinds.AMR_IMAGE, status = JobStatus.RUNNING)
}
