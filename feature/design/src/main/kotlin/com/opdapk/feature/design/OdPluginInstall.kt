package com.opdapk.feature.design

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.model.OdEvent
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.bool
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One step of a plugin installation: the daemon's progress messages, then exactly one terminal
 * `success` or `error`. A frame it cannot place is dropped rather than guessed at.
 */
internal sealed interface PluginInstallFrame {
    data class Progress(val message: String) : PluginInstallFrame

    data class Success(val pluginId: String) : PluginInstallFrame

    data class Failed(val message: String) : PluginInstallFrame
}

/**
 * One SSE frame to the install outcome, or null for a keepalive the daemon sends.
 *
 * The daemon names the frame's kind in the JSON payload and, for older events, in the SSE `event:`
 * line; the payload wins. Only `kind` decides success or failure: a plugin record with an odd
 * field is still progress. A non-JSON payload on a named event is the daemon's plain-text progress
 * message, never an error.
 */
internal fun OdEvent.toPluginInstallFrame(): PluginInstallFrame? {
    val parsed: JsonElement? = runCatching { OpdJson.parseToJsonElement(data) }.getOrNull()
    val record = parsed as? JsonObject
    val kind = record?.string("kind") ?: event
    val message = record?.string("message")
    return when (kind) {
        "error" -> PluginInstallFrame.Failed(
            message?.takeIf { it.isNotBlank() } ?: "The design service refused the install.",
        )

        "success" -> record?.obj("plugin")?.string("id")?.takeIf { it.isNotBlank() }
            ?.let(PluginInstallFrame::Success)
            ?: PluginInstallFrame.Failed(
                "The design service reported success without naming the plugin.",
            )

        else -> {
            val progress = message?.takeIf { it.isNotBlank() }
                ?: data.trim().takeIf { parsed == null && kind != null && it.isNotEmpty() }
            progress?.let(PluginInstallFrame::Progress)
        }
    }
}

/**
 * The whole install as a frame stream: emits Progress messages, ends after one Success, or emits
 * Failed on an `error` frame / a stream that ends before success. Never resends.
 */
internal fun Flow<OdEvent>.pluginInstallFrames(): Flow<PluginInstallFrame> = flow {
    // takeWhile stops the upstream at the terminal frame but drops it, so it is emitted afterwards.
    var terminal: PluginInstallFrame? = null
    this@pluginInstallFrames
        .mapNotNull { event -> event.toPluginInstallFrame() }
        .takeWhile { frame ->
            if (frame is PluginInstallFrame.Progress) {
                true
            } else {
                terminal = frame
                false
            }
        }
        .collect { emit(it) }
    val last = terminal
    if (last != null) {
        emit(last)
    } else {
        emit(
            PluginInstallFrame.Failed(
                "The install stream ended before the design service reported completion.",
            ),
        )
    }
}

/**
 * Why [source] cannot be sent as a plugin source, or null when it can.
 *
 * The design service reads a source that starts with `/`, `./` or `~` as a folder on its own
 * computer. Such a folder gets the same shape check as a folder import: a leading `//` or any
 * backslash would be read as a network share by a Windows service, so it is refused here.
 * Marketplace names, `github:` and `https://` sources are the service's to judge.
 */
internal fun pluginSourceProblem(source: String): String? {
    val local = source.startsWith("/") || source.startsWith("./") || source.startsWith("~")
    if (!local) return null
    val refused = source.startsWith("//") || '\\' in source || source.any { it.isISOControl() }
    return if (refused) {
        "A plugin folder is a plain path on the design service's computer, with no leading // and " +
            "no backslashes."
    } else {
        null
    }
}

/** What an uninstall answer means for the person, including the service's own warning. */
internal fun pluginUninstallMessage(title: String, answer: JsonElement?): String {
    val record = answer as? JsonObject
    val warning = record?.string("warning")?.takeIf { it.isNotBlank() }
    val base = if (record?.bool("ok") == false) {
        "$title was not fully removed."
    } else {
        "$title was uninstalled."
    }
    return if (warning == null) base else "$base $warning"
}

/** The install call, narrowed so the state holder can be tested with a fake stream. */
internal fun interface PluginInstallApi {
    fun install(source: String): Flow<OdEvent>
}

internal fun GatewayApi.asPluginInstallApi(): PluginInstallApi = PluginInstallApi { source ->
    odPostEvents(OdPaths.PLUGINS_INSTALL, buildJsonObject { put("source", source) })
}

internal data class PluginInstallState(
    val installing: Boolean = false,
    val progress: String? = null,
    val error: String? = null,
    /** The plugin the last install added; the screen announces it once and clears it. */
    val installedId: String? = null,
)

/**
 * One plugin install at a time. An install changes the design service for every project and the
 * service cannot tell a repeated request from a new one, so the install and its progress stream live
 * here: a rotation keeps following the same install instead of offering the button again.
 */
internal class PluginInstallViewModel(private val api: () -> PluginInstallApi?) : ViewModel() {

    private val _state = MutableStateFlow(PluginInstallState())
    val state: StateFlow<PluginInstallState> = _state.asStateFlow()

    private var job: Job? = null

    fun install(source: String) {
        if (_state.value.installing) return
        val trimmed = source.trim()
        if (trimmed.isEmpty()) return
        pluginSourceProblem(trimmed)?.let { problem ->
            _state.value = PluginInstallState(error = problem)
            return
        }
        val client = api() ?: return
        _state.value = PluginInstallState(installing = true)
        job = viewModelScope.launch {
            try {
                client.install(trimmed).pluginInstallFrames().collect { frame ->
                    when (frame) {
                        is PluginInstallFrame.Progress -> _state.update { it.copy(progress = frame.message) }
                        is PluginInstallFrame.Success -> _state.update { it.copy(installedId = frame.pluginId) }
                        is PluginInstallFrame.Failed -> _state.update { it.copy(error = frame.message) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(error = describe(e)) }
            } finally {
                _state.update { it.copy(installing = false, progress = null) }
            }
        }
    }

    /** Stops following the install; the service may still finish it. */
    fun stopWaiting() {
        job?.cancel()
    }

    fun installedShown() {
        _state.update { it.copy(installedId = null) }
    }
}
