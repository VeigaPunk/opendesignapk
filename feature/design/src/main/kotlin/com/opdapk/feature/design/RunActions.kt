package com.opdapk.feature.design

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.data.chat.chatTitle
import com.opdapk.core.model.OdProjectDetail
import com.opdapk.core.model.OdRun
import com.opdapk.core.model.obj
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.odInterruptCritique
import com.opdapk.core.network.odRunFeedback
import com.opdapk.core.network.odRunNotices
import com.opdapk.core.network.odSteerRun
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The run calls that change something on the daemon, narrowed so they can be tested with a fake. */
internal interface DesignRunApi {
    suspend fun startRun(body: JsonObject): JsonObject

    /** Creates an empty project called [name]. */
    suspend fun createProject(name: String): OdProjectDetail

    /** Starts the daemon's critique run for a project; it answers like [startRun]. */
    suspend fun startCritique(projectId: String): JsonObject

    /** Runs a routine now; the answer names the run it started, in the routine's own shape. */
    suspend fun startRoutine(routineId: String): JsonObject

    suspend fun cancelRun(runId: String): JsonObject

    /** `POST /runs/{id}/feedback` — body carries rating/reasons only, never run identity. */
    suspend fun feedback(runId: String, body: JsonObject): JsonObject

    /** `POST /runs/{id}/steer` — a 409 arrives as [com.opdapk.core.network.GatewayException]. */
    suspend fun steer(runId: String, body: JsonObject): JsonObject

    /** `POST /projects/{id}/critique/{runId}/interrupt` — no request body. */
    suspend fun interruptCritique(projectId: String, runId: String): JsonObject

    /** `GET /run-notices?after=` — `after` travels as a query key. */
    suspend fun notices(after: Long): JsonObject
}

internal fun GatewayApi.asDesignRunApi(): DesignRunApi = GatewayRunApi(this)

private class GatewayRunApi(private val gateway: GatewayApi) : DesignRunApi {
    override suspend fun startRun(body: JsonObject): JsonObject = gateway.odStartRun(body)

    override suspend fun createProject(name: String): OdProjectDetail =
        gateway.odCreateProject(buildJsonObject { put("name", name) })

    override suspend fun startCritique(projectId: String): JsonObject =
        gateway.odPost(OdPaths.projectCritique(projectId), JsonObject(emptyMap())) as? JsonObject
            ?: JsonObject(emptyMap())

    override suspend fun startRoutine(routineId: String): JsonObject =
        gateway.odPost(OdPaths.routineRun(routineId)) as? JsonObject ?: JsonObject(emptyMap())

    override suspend fun cancelRun(runId: String): JsonObject = gateway.odCancelRun(runId)

    override suspend fun feedback(runId: String, body: JsonObject): JsonObject =
        gateway.odRunFeedback(runId, body)

    override suspend fun steer(runId: String, body: JsonObject): JsonObject =
        gateway.odSteerRun(runId, body)

    override suspend fun interruptCritique(projectId: String, runId: String): JsonObject =
        gateway.odInterruptCritique(projectId, runId)

    override suspend fun notices(after: Long): JsonObject = gateway.odRunNotices(after)
}

internal data class RunStartState(
    val starting: Boolean = false,
    val error: String? = null,
    /** The daemon's answer once it accepted the run; the screen shows it, then calls [RunStartViewModel.opened]. */
    val started: JsonObject? = null,
    /** The project made for the run by [RunStartViewModel.fromScratch]. */
    val newProjectId: String? = null,
) {
    val startedRunId: String? get() = started?.let { OdRunCreated(it).runId }?.takeIf { it.isNotBlank() }
}

/**
 * Starts one agent run: from the composer, as a project critique, or by running a routine. A run
 * costs money on the daemon and the daemon has no way to recognise a repeated request, so the start
 * lives here rather than in the screen: it survives a rotation while the request is in flight, and a
 * second tap is ignored while one start is pending or until the screen has taken the one that
 * started.
 */
internal class RunStartViewModel(private val api: () -> DesignRunApi?) : ViewModel() {

    private val _state = MutableStateFlow(RunStartState())
    val state: StateFlow<RunStartState> = _state.asStateFlow()

    fun start(body: JsonObject) = launchStart { startRun(body) }

    /** The project of a start whose run was refused, so that another try does not leave a second one behind. */
    private var made: Pair<String, OdProjectDetail>? = null

    /** Makes a project named after [message] and starts its first run with it. */
    fun fromScratch(message: String) {
        var projectId: String? = null
        launchStart(newProject = { projectId }) {
            val detail = made?.takeIf { it.first == message }?.second ?: createProject(chatTitle(message)).also { made = message to it }
            val id = detail.project?.id?.takeIf { it.isNotBlank() } ?: throw GatewayException(
                GatewayException.BAD_RESPONSE, "The gateway accepted the request but did not name the new project.", httpStatus = 502,
            )
            projectId = id
            startRun(
                buildJsonObject {
                    put("projectId", id)
                    detail.conversationId?.let { put("conversationId", it) }
                    put("message", message)
                },
            ).also { made = null }
        }
    }

    fun critique(projectId: String) = launchStart { startCritique(projectId) }

    /** A routine's answer carries its run in its own shape, so any accepted answer counts as started. */
    fun runRoutine(routineId: String) = launchStart(needsRunId = false) { startRoutine(routineId) }

    /** Lets the screen start another run once it has taken the one that started. */
    fun opened() {
        _state.update { if (it.started != null) RunStartState() else it }
    }

    /** The screen has shown the failure, so a rotation does not show it again. */
    fun errorShown() {
        _state.update { it.copy(error = null) }
    }

    private fun launchStart(needsRunId: Boolean = true, newProject: () -> String? = { null }, call: suspend DesignRunApi.() -> JsonObject) {
        val current = _state.value
        if (current.starting || current.started != null) return
        val client = api()
        if (client == null) {
            _state.value = RunStartState(error = "This phone is not paired with a gateway.")
            return
        }
        _state.value = RunStartState(starting = true)
        viewModelScope.launch {
            _state.value = try {
                val answer = client.call()
                if (needsRunId && OdRunCreated(answer).runId.isBlank()) {
                    RunStartState(error = "The run started but the service did not return its id.")
                } else {
                    RunStartState(started = answer, newProjectId = newProject())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                RunStartState(error = describe(e))
            }
        }
    }
}

internal data class RunStopState(
    /** The stop confirmation is showing; nothing has been sent yet. */
    val confirming: Boolean = false,
    /** A stop was sent and not refused; the daemon's own `cancelRequested` takes over from here. */
    val requested: Boolean = false,
    val error: String? = null,
    /** The run as the cancel answer returned it, when it returned one. */
    val updatedRun: OdRun? = null,
)

/**
 * Stops [runId] only after the person confirms: stopping throws away the work in progress, and the
 * button sits where a scrolling thumb lands. The request is sent once per confirmation and survives a
 * rotation, so the button cannot come back enabled while the first stop is still on its way.
 */
internal class RunStopViewModel(
    private val runId: String,
    private val api: () -> DesignRunApi?,
) : ViewModel() {

    private val _state = MutableStateFlow(RunStopState())
    val state: StateFlow<RunStopState> = _state.asStateFlow()

    fun requestStop() {
        _state.update { it.copy(confirming = true, error = null) }
    }

    fun dismissStop() {
        _state.update { it.copy(confirming = false) }
    }

    fun confirmStop() {
        val current = _state.value
        if (!current.confirming) return
        val client = api()
        if (client == null) {
            _state.value = current.copy(confirming = false, error = "This phone is not paired with a gateway.")
            return
        }
        _state.value = current.copy(confirming = false, requested = true, error = null)
        viewModelScope.launch {
            try {
                val updated = client.cancelRun(runId).obj("run")?.let(::OdRun)
                if (updated != null) _state.update { it.copy(updatedRun = updated) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(requested = false, error = describe(e)) }
            }
        }
    }
}
