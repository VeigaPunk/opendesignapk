package com.opdapk.feature.design

import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.streamingClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** One frame of a run's event stream: the numeric id, the event name and its JSON payload. */
internal data class OdRunEvent(
    val id: Long?,
    val event: String?,
    val data: String,
) {
    /** [data] as a JSON object, or null when it is anything else. */
    fun payload(): JsonObject? = runCatching { OpdJson.parseToJsonElement(data) as? JsonObject }.getOrNull()
}

private enum class StreamOutcome { ENDED, CLOSED, FAILED, UNAUTHORIZED }

private const val MAX_EVENT_DATA = 256 * 1024

/** 1 s, 2 s, 4 s … capped at 30 s. */
private fun backoffMillis(attempt: Int): Long = minOf(30_000L, 1_000L shl minOf(attempt, 5))

/**
 * `GET /v1/od/runs/{id}/events` as a hot stream over the paired client.
 *
 * It keeps what the contract asks a client to keep: numeric ids, event names and the framing, so a
 * drop can resume with `Last-Event-ID` and nothing is replayed twice. `end` completes the flow; a
 * stream that closes without `end` reconnects from the highest id seen. A rejected token ends the
 * flow with [GatewayException.STREAM_ENDED]; a bounded number of reconnects in a row that deliver
 * nothing new does the same. A slow collector holds the socket back instead of losing frames.
 *
 * [startAfterId] resumes a stream the caller already consumed. A single record larger than 256 KiB
 * is skipped rather than ending the stream.
 */
internal fun odRunEventStream(
    api: GatewayApi,
    runId: String,
    startAfterId: Long = 0L,
    maxFailedReconnects: Int = 6,
): Flow<OdRunEvent> = callbackFlow {
    val client = api.streamingClient()
    val highestId = AtomicLong(startAfterId)
    val currentCall = AtomicReference<Call?>(null)
    var sawEnd = false

    val worker = launch(Dispatchers.IO) {
        var failedReconnects = 0
        try {
            while (isActive && !sawEnd) {
                val last = highestId.get()
                val request = Request.Builder()
                    .url(api.odUrl(OdPaths.run(runId) + "/events"))
                    .header("Accept", "text/event-stream")
                    .header("Cache-Control", "no-cache")
                    .apply {
                        api.authHeaders().forEach { (name, value) -> header(name, value) }
                        if (last > 0L) header("Last-Event-ID", last.toString())
                    }
                    .build()
                val call = client.newCall(request)
                currentCall.set(call)
                val outcome = try {
                    call.execute().use { response ->
                        readRunEvents(response, highestId) { frame -> trySendBlocking(frame) }
                    }
                } catch (_: IOException) {
                    StreamOutcome.FAILED
                } finally {
                    currentCall.set(null)
                }
                when (outcome) {
                    StreamOutcome.ENDED -> sawEnd = true
                    StreamOutcome.UNAUTHORIZED -> {
                        close(
                            GatewayException(
                                code = GatewayException.STREAM_ENDED,
                                message = "The run event stream ended because the gateway rejected this " +
                                    "device's token. Pair with the gateway again.",
                                retryable = false,
                                httpStatus = 401,
                            ),
                        )
                        return@launch
                    }

                    StreamOutcome.FAILED, StreamOutcome.CLOSED -> {
                        if (highestId.get() > last) failedReconnects = 0
                        if (++failedReconnects > maxFailedReconnects) {
                            close(
                                GatewayException.transport(
                                    GatewayException.STREAM_ENDED,
                                    "The run event stream ended before the run reported completion.",
                                    retryable = true,
                                ),
                            )
                            return@launch
                        }
                        delay(backoffMillis(failedReconnects))
                    }
                }
            }
        } finally {
            currentCall.getAndSet(null)?.cancel()
        }
        close()
    }

    awaitClose {
        worker.cancel()
        currentCall.getAndSet(null)?.cancel()
    }
}

/** Reads one response's frames until the stream stops; returns why it stopped. */
private fun readRunEvents(
    response: Response,
    highestId: AtomicLong,
    emit: (OdRunEvent) -> Unit,
): StreamOutcome {
    if (response.code == 401) return StreamOutcome.UNAUTHORIZED
    if (!response.isSuccessful) return StreamOutcome.FAILED
    val source = response.body.source()
    var id: Long? = null
    var event: String? = null
    val data = StringBuilder()
    var oversized = false
    while (true) {
        val line = source.readUtf8Line() ?: break
        if (line.isEmpty()) {
            val payload = data.toString().trimEnd('\n')
            if (!oversized && payload.isNotEmpty() && payload.length <= MAX_EVENT_DATA) {
                id?.let { highestId.accumulateAndGet(it, ::maxOf) }
                emit(OdRunEvent(id = id, event = event, data = payload))
                if (event == "end") return StreamOutcome.ENDED
            }
            id = null
            event = null
            data.setLength(0)
            oversized = false
            continue
        }
        if (line.startsWith(":")) continue // keepalive comment
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        val value = if (colon < 0) "" else line.substring(colon + 1).removePrefix(" ")
        when (field) {
            "id" -> id = value.trim().toLongOrNull()
            "event" -> event = value.trim()
            "data" -> {
                if (data.length + value.length > MAX_EVENT_DATA) oversized = true
                else data.append(value).append('\n')
            }
        }
    }
    return StreamOutcome.CLOSED
}

/**
 * The event name for a payload that arrived without one.
 *
 * Every frame the gateway sends carries its `event:` name; this classifies a payload that does
 * not, by its own shape only. An unrecognised shape returns null and is ignored.
 */
internal fun inferEventName(payload: JsonObject): String? {
    payload.string("kind")?.let { return it }
    val type = payload.string("type") ?: payload.string("name")
    if (type != null && type in AGENT_SUBTYPES) return "agent"
    if (type != null && type in STREAM_EVENT_NAMES) return type
    if (payload.string("runId") != null && payload.string("agentId") != null) return "start"
    if (payload.string("status") != null &&
        (payload.string("terminalAt") != null || payload.string("artifactPaths") != null)
    ) {
        return "end"
    }
    if (payload.string("chunk") != null && payload.size == 1) return "stderr"
    return null
}

/** The top-level event names this app folds; anything else is ignored. */
internal val STREAM_EVENT_NAMES = setOf(
    "pipeline_stage_started",
    "pipeline_stage_completed",
    "start",
    "agent",
    "stderr",
    "end",
    "diagnostic",
)

/** The `agent` envelope subtypes this app folds; anything else is ignored. */
internal val AGENT_SUBTYPES = setOf(
    "thinking_start",
    "thinking_delta",
    "text_delta",
    "status",
    "usage",
    "tool_use",
    "tool_in_flight",
    "tool_result",
    "diagnostic",
)
