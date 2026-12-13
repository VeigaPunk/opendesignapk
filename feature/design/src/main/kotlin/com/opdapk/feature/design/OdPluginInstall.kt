package com.opdapk.feature.design

import com.opdapk.core.model.OdEvent
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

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
