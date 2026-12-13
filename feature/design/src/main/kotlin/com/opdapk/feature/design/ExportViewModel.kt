package com.opdapk.feature.design

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.model.Job
import com.opdapk.core.model.OdExportRequest
import com.opdapk.core.network.GatewayApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val EXPORT_POLL_LIMIT = 90
internal const val EXPORT_POLL_INTERVAL_MS = 1_000L

/** The two calls an export makes, narrowed so the state holder can be tested with a fake. */
internal interface ProjectExportApi {
    suspend fun export(projectId: String, format: String): Job

    suspend fun job(id: String): Job
}

internal fun GatewayApi.asProjectExportApi(): ProjectExportApi = GatewayExportApi(this)

private class GatewayExportApi(private val gateway: GatewayApi) : ProjectExportApi {
    override suspend fun export(projectId: String, format: String): Job =
        gateway.odExport(projectId, OdExportRequest(format))

    override suspend fun job(id: String): Job = gateway.job(id)
}

internal data class ExportState(
    val format: String? = null,
    val job: Job? = null,
    val failure: String? = null,
) {
    /** One export is on its way: options stay off until it ends or fails. */
    val running: Boolean get() = format != null && failure == null && job?.isTerminal != true
}

/**
 * One export at a time for [projectId], followed until its job ends. The start and the follow live
 * here, not in the sheet, so a rotation while the export is starting neither loses the job (and
 * leaves the sheet saying "Starting…" for good) nor lets a second export of the same project begin.
 */
internal class ExportViewModel(
    private val projectId: String,
    private val api: () -> ProjectExportApi?,
) : ViewModel() {

    private val _state = MutableStateFlow(ExportState())
    val state: StateFlow<ExportState> = _state.asStateFlow()

    fun start(format: String) {
        if (_state.value.running) return
        val client = api() ?: return
        _state.value = ExportState(format = format)
        viewModelScope.launch {
            val started = try {
                client.export(projectId, format)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(failure = describe(e)) }
                return@launch
            }
            _state.update { it.copy(job = started) }
            follow(client, started)
        }
    }

    /** Clears a finished or failed export so another format can be chosen; a running one stays. */
    fun reset() {
        if (!_state.value.running) _state.value = ExportState()
    }

    private suspend fun follow(client: ProjectExportApi, started: Job) {
        if (started.isTerminal) return
        repeat(EXPORT_POLL_LIMIT) {
            delay(EXPORT_POLL_INTERVAL_MS)
            val current = try {
                client.job(started.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(failure = describe(e)) }
                return
            }
            _state.update { it.copy(job = current) }
            if (current.isTerminal) return
        }
        _state.update {
            it.copy(
                failure = "This export is taking longer than expected. It may still finish; check " +
                    "Library in a moment.",
            )
        }
    }
}
