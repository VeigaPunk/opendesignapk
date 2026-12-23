package com.opdapk.core.data

import com.opdapk.core.data.pairing.Pairing
import com.opdapk.core.data.pairing.PairingStore
import com.opdapk.core.data.pairing.SaveResult
import com.opdapk.core.data.pairing.SavedConnection
import com.opdapk.core.data.pairing.SavedConnections
import com.opdapk.core.model.AmrAudioRequest
import com.opdapk.core.model.AmrImageRequest
import com.opdapk.core.model.AmrModelList
import com.opdapk.core.model.AmrVideoRequest
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.ComposeTemplate
import com.opdapk.core.model.CoverRequest
import com.opdapk.core.model.ConnectionMode
import com.opdapk.core.model.Device
import com.opdapk.core.model.DraftRequest
import com.opdapk.core.model.DraftResponse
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
import com.opdapk.core.model.Platform
import com.opdapk.core.model.PlanRequest
import com.opdapk.core.model.ProbeRequest
import com.opdapk.core.model.Status
import com.opdapk.core.model.UploadRequest
import com.opdapk.core.model.VerifyRequest
import com.opdapk.core.network.AssetContent
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.UploadSource
import com.opdapk.core.network.cloud.keyFingerprint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient

/**
 * Every route of [GatewayApi] is present but throws; a test overrides only the verbs it exercises,
 * so adding a route to the interface only needs one line here.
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

/** In-memory [PairingStore]: no preferences, no keystore, same contract as the DataStore one. */
class FakePairingStore(
    initialPairing: Pairing? = null,
    initialToken: String? = null,
) : PairingStore {

    private val rows = MutableStateFlow(SavedConnections())
    private val secrets = HashMap<String, String?>()
    private var nextId = 0

    init {
        if (initialPairing != null) add(initialPairing, initialToken)
    }

    override val connections: StateFlow<SavedConnections> = rows.asStateFlow()

    /** Adds a connection as if it had been saved before; the first one added is in use. */
    fun add(pairing: Pairing, secret: String?, name: String? = null): String {
        val id = "saved-${++nextId}"
        val cloud = pairing.mode == ConnectionMode.CLOUD
        val row = SavedConnection(
            id = id,
            pairing = pairing,
            customName = name,
            keyHint = secret?.takeLast(4)?.takeIf { cloud },
            keyFingerprint = secret?.takeIf { cloud }?.let(::keyFingerprint),
        )
        secrets[id] = secret
        rows.update { it.copy(items = it.items + row, activeId = it.activeId ?: id) }
        return id
    }

    /** The stored secret of [id] can no longer be opened. */
    fun spoil(id: String) {
        secrets[id] = null
    }

    override fun secretOf(id: String): String? = secrets[id]

    override suspend fun activate(id: String) = rows.update { it.copy(activeId = id) }

    override suspend fun rename(id: String, name: String?) = rows.update { saved ->
        saved.copy(items = saved.items.map { if (it.id == id) it.copy(customName = name?.ifEmpty { null }) else it })
    }

    override suspend fun remove(id: String) {
        secrets -= id
        rows.update { saved ->
            val rest = saved.items.filterNot { it.id == id }
            SavedConnections(rest, if (saved.activeId == id) rest.firstOrNull()?.id else saved.activeId)
        }
    }

    private fun put(pairing: Pairing, token: String?, replacing: String?): SaveResult {
        val mark = token?.takeIf { pairing.mode == ConnectionMode.CLOUD }?.let(::keyFingerprint)
        val same = rows.value.items.firstOrNull {
            it.pairing.mode == pairing.mode && it.keyFingerprint == mark && it.pairing.endpoint.displayName == pairing.endpoint.displayName
        }
        val id = same?.id ?: add(pairing, token)
        secrets[id] = token
        rows.update { saved ->
            SavedConnections(
                saved.items.filterNot { it.id == replacing && it.id != id }.map { if (it.id == id) it.copy(pairing = pairing) else it },
                id,
            )
        }
        return SaveResult(rows.value.active!!, alreadySaved = same != null)
    }

    val tokenValue: String? get() = rows.value.activeId?.let(secrets::get)

    var lastSavedToken: String? = null
        private set

    var lastSavedPairing: Pairing? = null
        private set

    var clearCount: Int = 0
        private set

    override suspend fun token(): String? = tokenValue

    override suspend fun save(pairing: Pairing, token: String?, replacing: String?): SaveResult {
        lastSavedToken = token
        lastSavedPairing = pairing
        return put(pairing, token, replacing)
    }

    override suspend fun clear() {
        clearCount++
        rows.value.activeId?.let { remove(it) }
    }
}

fun pairedEndpoint(url: String = "https://gateway.test:8790") = com.opdapk.core.network.GatewayEndpoint.parse(url)

fun pairing(url: String = "https://gateway.test:8790"): Pairing = Pairing(
    endpoint = pairedEndpoint(url),
    deviceId = "device-1",
    deviceName = "Test device",
    gatewayName = "opdgw",
    gatewayVersion = "1.0.0",
)

fun asset(id: String, createdAt: String?, name: String = id): Asset = Asset(
    id = id,
    kind = AssetKind.IMAGE,
    mime = "image/png",
    bytes = 16,
    sha256 = "sha-$id",
    name = name,
    createdAt = createdAt,
    origin = AssetOrigin.AMR,
    synthetic = true,
)

fun job(id: String, createdAt: String?): Job = Job(
    id = id,
    kind = JobKinds.AMR_IMAGE,
    status = JobStatus.SUCCEEDED,
    createdAt = createdAt,
    updatedAt = createdAt,
)

/**
 * A test scope on the test scheduler whose work counts as foreground, so `advanceUntilIdle()` runs
 * it. `backgroundScope` work is only run by `runTest`'s own background runner and is skipped once
 * no foreground task is queued, which would leave the repositories' collectors unstarted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.repositoryScope(): CoroutineScope =
    CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
