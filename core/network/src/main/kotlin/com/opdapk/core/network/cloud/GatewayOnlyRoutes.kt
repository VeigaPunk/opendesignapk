package com.opdapk.core.network.cloud

import com.opdapk.core.model.ComposeTemplate
import com.opdapk.core.model.CoverRequest
import com.opdapk.core.model.Device
import com.opdapk.core.model.DraftRequest
import com.opdapk.core.model.DraftResponse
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
import com.opdapk.core.model.PlanRequest
import com.opdapk.core.model.Platform
import com.opdapk.core.model.ProbeRequest
import com.opdapk.core.model.UploadRequest
import com.opdapk.core.model.VerifyRequest
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The routes only a computer can answer: Open Design projects, the FFmpeg pipeline, covers, platform
 * uploads, prompt drafts and paired devices. All of them fail with the one typed "needs a gateway"
 * result, so a screen can explain it instead of showing a failure or an empty list.
 */
abstract class GatewayOnlyRoutes : GatewayApi {

    private fun needsGateway(): Nothing = throw GatewayException.needsGateway()

    override suspend fun pair(code: String, deviceName: String): PairResponse = needsGateway()

    override suspend fun devices(): Page<Device> = needsGateway()

    override suspend fun revokeDevice(id: String): Unit = needsGateway()

    override suspend fun draft(request: DraftRequest): DraftResponse = needsGateway()

    override suspend fun composeTemplates(): List<ComposeTemplate> = needsGateway()

    override suspend fun composeCover(request: CoverRequest): Job = needsGateway()

    override suspend fun platforms(): List<Platform> = needsGateway()

    override suspend fun mediaProbe(request: ProbeRequest): Job = needsGateway()

    override suspend fun mediaPlan(request: PlanRequest): Job = needsGateway()

    override suspend fun mediaRender(request: PlanRequest): Job = needsGateway()

    override suspend fun mediaVerify(request: VerifyRequest): Job = needsGateway()

    override suspend fun mediaLoudness(request: LoudnessRequest): Job = needsGateway()

    override suspend fun mediaMetadata(request: MetadataRequest): Job = needsGateway()

    override suspend fun mediaUpload(request: UploadRequest): Job = needsGateway()

    override suspend fun odStatus(): OdStatus = needsGateway()

    override suspend fun odGet(path: String, query: Map<String, String>): JsonElement = needsGateway()

    override suspend fun odPost(path: String, body: JsonElement?): JsonElement = needsGateway()

    override suspend fun odDelete(path: String): JsonElement = needsGateway()

    override suspend fun odPut(path: String, body: JsonElement?): JsonElement = needsGateway()

    override suspend fun odPatch(path: String, body: JsonElement?): JsonElement = needsGateway()

    override suspend fun odProjects(): OdProjects = needsGateway()

    override suspend fun odProject(id: String): OdProjectDetail = needsGateway()

    override suspend fun odCreateProject(body: JsonObject): OdProjectDetail = needsGateway()

    override suspend fun odDeleteProject(id: String): Unit = needsGateway()

    override suspend fun odRuns(projectId: String?, conversationId: String?, status: String?): OdRuns = needsGateway()

    override suspend fun odStartRun(body: JsonObject): JsonObject = needsGateway()

    override suspend fun odCancelRun(id: String): JsonObject = needsGateway()

    override suspend fun odCatalog(area: String, field: String): OdCatalog = needsGateway()

    override suspend fun odPreviewScope(projectId: String, entry: String?): OdPreviewScope = needsGateway()

    override suspend fun odExport(projectId: String, request: OdExportRequest): Job = needsGateway()

    override suspend fun odPush(projectId: String, assetId: String, name: String?): Job = needsGateway()

    override suspend fun odMediaModels(projectId: String?, cloud: Boolean): OdMediaModelList = needsGateway()

    override suspend fun odMediaTasks(projectId: String, includeDone: Boolean): OdMediaTasks = needsGateway()

    override suspend fun odGenerateMedia(projectId: String, request: OdMediaGenerateRequest): OdMediaGenerateResponse = needsGateway()

    override suspend fun odWaitMediaTask(taskId: String, since: Long?, timeoutMs: Int?): OdMediaTaskSnapshot = needsGateway()

    override fun odRunEvents(runId: String): Flow<String> = flow { needsGateway() }

    override fun odPostEvents(path: String, body: JsonElement?): Flow<OdEvent> = flow { needsGateway() }
}
