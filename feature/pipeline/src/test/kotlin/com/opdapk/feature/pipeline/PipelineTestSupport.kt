package com.opdapk.feature.pipeline

import com.opdapk.core.data.connection.ConnectionSnapshot
import com.opdapk.core.data.jobs.JobsState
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
import com.opdapk.core.model.Disclosure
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
import com.opdapk.core.model.Page
import com.opdapk.core.model.PairResponse
import com.opdapk.core.model.PlanRequest
import com.opdapk.core.model.Platform
import com.opdapk.core.model.ProbeRequest
import com.opdapk.core.model.Status
import com.opdapk.core.model.Transport
import com.opdapk.core.model.UploadRequest
import com.opdapk.core.model.UploadSurface
import com.opdapk.core.model.VerifyRequest
import com.opdapk.core.network.AssetContent
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.UploadSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/**
 * Copy of `core/data`'s test double: every route is present and throws, so a test overrides only
 * the verbs the pipeline calls. It lives here because no other module's test source set is on this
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

/** One request the pipeline sent, in the order it reached the gateway. */
internal data class Sent(val route: String, val body: Any)

/**
 * The gateway routes the pipeline calls. Every request is recorded; a handler may suspend on a
 * `CompletableDeferred` so a test decides when the response lands.
 */
internal class PipelineGateway(
    var platformList: List<Platform> = listOf(vimeo()),
    var onPlatforms: suspend () -> List<Platform> = { platformList },
    var onStart: suspend (Sent) -> Job = { sent -> succeeded(sent.route) },
    var onJob: suspend (String) -> Job = { id -> throw IllegalStateException("no job $id") },
    var onDraft: suspend (DraftRequest) -> DraftResponse = { DraftResponse() },
) : FakeGatewayApi() {
    val sent = mutableListOf<Sent>()
    var platformCalls = 0
        private set
    var jobCalls = 0
        private set

    val uploads: List<UploadRequest> get() = sent.filter { it.route == UPLOAD }.map { it.body as UploadRequest }
    fun routes(): List<String> = sent.map { it.route }

    override suspend fun platforms(): List<Platform> {
        platformCalls++
        return onPlatforms()
    }

    override suspend fun job(id: String): Job {
        jobCalls++
        return onJob(id)
    }

    override suspend fun draft(request: DraftRequest): DraftResponse {
        sent += Sent(DRAFT, request)
        return onDraft(request)
    }

    private suspend fun start(route: String, body: Any): Job {
        val request = Sent(route, body)
        sent += request
        return onStart(request)
    }

    override suspend fun mediaProbe(request: ProbeRequest): Job = start(PROBE, request)
    override suspend fun mediaPlan(request: PlanRequest): Job = start(PLAN, request)
    override suspend fun mediaRender(request: PlanRequest): Job = start(RENDER, request)
    override suspend fun mediaVerify(request: VerifyRequest): Job = start(VERIFY, request)
    override suspend fun mediaLoudness(request: LoudnessRequest): Job = start(LOUDNESS, request)
    override suspend fun mediaMetadata(request: MetadataRequest): Job = start(METADATA, request)
    override suspend fun mediaUpload(request: UploadRequest): Job = start(UPLOAD, request)

    companion object {
        const val PROBE = "probe"
        const val PLAN = "plan"
        const val RENDER = "render"
        const val VERIFY = "verify"
        const val LOUDNESS = "loudness"
        const val METADATA = "metadata"
        const val UPLOAD = "upload"
        const val DRAFT = "draft"
    }
}

/** The pipeline's app seam, with the paired gateway and the shared flows under the test's control. */
internal class FakePipelineEnvironment(
    override var api: GatewayApi?,
    assets: List<Asset> = listOf(sourceVideo()),
    val connectionFlow: MutableStateFlow<ConnectionSnapshot> = MutableStateFlow(connectionSnapshot()),
) : PipelineEnvironment {
    val jobsFlow = MutableStateFlow(JobsState(assets = assets, loaded = true))
    val refreshedAssets = mutableListOf<String>()

    override val connection: StateFlow<ConnectionSnapshot> get() = connectionFlow
    override val jobs: StateFlow<JobsState> get() = jobsFlow

    override suspend fun refreshJobs() = Unit

    override suspend fun refreshAsset(id: String) {
        refreshedAssets += id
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

/** Vimeo as the gateway lists it: a native API transport, a disclosure field and a title limit. */
internal fun vimeo(apiAvailable: Boolean = true): Platform = Platform(
    id = "vimeo",
    name = "Vimeo",
    profile = buildJsonObject {
        put("default_frame", "16:9")
        put("metadata", buildJsonObject { put("title_max_chars", 128) })
    },
    disclosure = Disclosure(field = "content_rating"),
    transports = listOf(
        Transport(id = UploadSurface.API.wire, available = apiAvailable),
        Transport(id = UploadSurface.WEB_BRIDGE.wire, available = true),
    ),
)

/** A platform with only browser transports, where the API path would be refused. */
internal fun tiktok(): Platform = Platform(
    id = "tiktok",
    name = "TikTok",
    profile = buildJsonObject { put("default_frame", "9:16") },
    disclosure = Disclosure(operatorStep = "Turn on the AI-generated content label."),
    transports = listOf(
        Transport(id = UploadSurface.API.wire, available = false),
        Transport(id = UploadSurface.AGENT_BROWSER.wire, available = true),
    ),
)

internal fun sourceVideo(id: String = "src-1"): Asset =
    Asset(id = id, kind = AssetKind.VIDEO, name = "clip.mp4", origin = AssetOrigin.UPLOAD)

internal fun syntheticVideo(id: String = "gen-1"): Asset =
    Asset(id = id, kind = AssetKind.VIDEO, name = "generated.mp4", origin = AssetOrigin.AMR, synthetic = true)

private fun kindOf(route: String): String = when (route) {
    PipelineGateway.PROBE -> JobKinds.MEDIA_PROBE
    PipelineGateway.PLAN -> JobKinds.MEDIA_PLAN
    PipelineGateway.RENDER -> JobKinds.MEDIA_RENDER
    PipelineGateway.VERIFY -> JobKinds.MEDIA_VERIFY
    PipelineGateway.LOUDNESS -> JobKinds.MEDIA_LOUDNESS
    PipelineGateway.METADATA -> JobKinds.MEDIA_METADATA
    else -> JobKinds.MEDIA_UPLOAD
}

/** A job that finished at once; a verify reports a passing verdict. */
internal fun succeeded(route: String, id: String = "$route-job"): Job = Job(
    id = id,
    kind = kindOf(route),
    status = JobStatus.SUCCEEDED,
    result = if (route == PipelineGateway.VERIFY) verdict(ok = true) else JsonObject(emptyMap()),
)

internal fun running(route: String, id: String = "$route-job"): Job =
    Job(id = id, kind = kindOf(route), status = JobStatus.RUNNING)

internal fun failed(route: String, id: String = "$route-job", detail: JsonObject? = null): Job = Job(
    id = id,
    kind = kindOf(route),
    status = JobStatus.FAILED,
    error = ErrorBody(code = "invalid_request", message = "the $route step failed", detail = detail),
)

internal fun verdict(ok: Boolean): JsonObject = buildJsonObject {
    put("ok", ok)
    put(
        "checks",
        buildJsonArray {
            add(
                buildJsonObject {
                    put("name", "duration")
                    put("ok", ok)
                    put("detail", if (ok) "12 s" else "200 s over 180 s")
                },
            )
        },
    )
}
