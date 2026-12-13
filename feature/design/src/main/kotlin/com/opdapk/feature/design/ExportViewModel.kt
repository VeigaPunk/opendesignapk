package com.opdapk.feature.design

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.model.Job
import com.opdapk.core.model.OdExportRequest
import com.opdapk.core.network.GatewayApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

internal const val EXPORT_POLL_LIMIT = 90
internal const val EXPORT_POLL_INTERVAL_MS = 1_000L

/** The calls the export sheet makes, narrowed so the state holder can be tested with a fake. */
internal interface ProjectExportApi {
    /** The sheet's rows: the gateway's renderer and the project's MP4 files decide them. */
    suspend fun options(projectId: String): List<ExportOption>

    suspend fun export(projectId: String, format: String): Job

    suspend fun job(id: String): Job
}

internal fun GatewayApi.asProjectExportApi(): ProjectExportApi = GatewayExportApi(this)

private class GatewayExportApi(private val gateway: GatewayApi) : ProjectExportApi {
    override suspend fun options(projectId: String): List<ExportOption> = coroutineScope {
        val status = async { gateway.status() }
        val manifest = async {
            gateway.odGet(OdPaths.projectExportManifest(projectId)) as? JsonObject
        }
        exportOptions(
            renderer = status.await().openDesign.renderer,
            mp4Files = manifest.await()?.let(::OdExportManifest)?.mp4Files.orEmpty(),
        )
    }

    override suspend fun export(projectId: String, format: String): Job =
        gateway.odExport(projectId, OdExportRequest(format))

    override suspend fun job(id: String): Job = gateway.job(id)
}

internal data class ExportState(
    /** The formats on offer; empty until they load. */
    val options: List<ExportOption> = emptyList(),
    /** Why the formats did not load, while none are known. */
    val optionsError: String? = null,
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
 *
 * The formats on offer live here too, so a sheet rebuilt by a rotation, or opened again, shows them
 * at once instead of fetching them behind placeholders.
 */
internal class ExportViewModel(
    private val projectId: String,
    private val api: () -> ProjectExportApi?,
) : ViewModel() {

    private val _state = MutableStateFlow(ExportState())
    val state: StateFlow<ExportState> = _state.asStateFlow()

    private var optionsLoading = false

    /**
     * Fetches the formats once for this project; later calls (a sheet rebuilt by a rotation, or
     * opened again) keep what is shown. After a failure, a call asks again.
     */
    fun loadOptions() {
        if (optionsLoading || _state.value.options.isNotEmpty()) return
        val client = api() ?: return
        optionsLoading = true
        _state.update { it.copy(optionsError = null) }
        viewModelScope.launch {
            try {
                val options = client.options(projectId)
                _state.update { it.copy(options = options, optionsError = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(optionsError = describe(e)) }
            } finally {
                optionsLoading = false
            }
        }
    }

    fun start(format: String) {
        if (_state.value.running) return
        val client = api() ?: return
        _state.update { it.copy(format = format, job = null, failure = null) }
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
        if (_state.value.running) return
        _state.update { it.copy(format = null, job = null, failure = null) }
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
