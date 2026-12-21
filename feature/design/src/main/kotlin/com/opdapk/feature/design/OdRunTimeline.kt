package com.opdapk.feature.design

import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.bool
import com.opdapk.core.model.int
import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import kotlinx.serialization.json.JsonObject

/**
 * What the live run screen shows, folded from the raw `data:` payloads of
 * `GET /v1/od/runs/{id}/events`.
 *
 * The reducer is pure and bounded on purpose:
 * - stages can arrive before `start`, and every event is folded in the order it arrives;
 * - thinking and answer text are coalesced and capped, because reasoning is not the answer;
 * - tool activity is correlated by id, tolerates the extra in-flight event and keeps only a short
 *   excerpt of input and output;
 * - unknown event names and unknown agent subtypes are ignored, never fatal;
 * - nothing but this state survives the screen: raw payloads are never retained or persisted.
 */
internal data class OdRunTimeline(
    val started: Boolean = false,
    val agentId: String? = null,
    val model: String? = null,
    val stages: List<Stage> = emptyList(),
    val status: String? = null,
    val thinking: String = "",
    val thinkingTruncated: Boolean = false,
    val answer: String = "",
    val answerTruncated: Boolean = false,
    val tools: List<Tool> = emptyList(),
    val usage: Usage? = null,
    val notes: List<String> = emptyList(),
    val stderr: String? = null,
    val ended: Boolean = false,
    val endStatus: String? = null,
    val exitCode: Int? = null,
    val artifacts: List<String> = emptyList(),
    val failure: String? = null,
) {

    data class Stage(
        val id: String,
        val iteration: Int,
        val startedAt: Long?,
        val completedAt: Long?,
        val converged: Boolean?,
    ) {
        val isRunning: Boolean get() = completedAt == null
        val label: String get() = id.replaceFirstChar { it.uppercase() } + if (iteration > 0) " · pass ${iteration + 1}" else ""
    }

    data class Tool(
        val id: String,
        val name: String,
        val inputExcerpt: String,
        val outputExcerpt: String?,
        val isError: Boolean,
        val inFlight: Boolean,
        val startedAt: Long?,
        val completedAt: Long?,
    ) {
        val isRunning: Boolean get() = completedAt == null
    }

    data class Usage(
        val inputTokens: Long?,
        val outputTokens: Long?,
        val totalTokens: Long?,
        val durationMs: Long?,
    ) {
        val summary: String
            get() = buildList {
                totalTokens?.let { add("$it tokens") }
                durationMs?.let { add("${it / 1000}s") }
            }.joinToString(" · ")
    }

    /** True while the run may still produce events. */
    val isLive: Boolean get() = !ended

    /** Everything the screen prints, bounded so a long run stays readable. */
    fun activeTools(): List<Tool> = tools.filter { it.isRunning }

    companion object {
        const val MAX_TEXT = 8_000
        const val MAX_EXCERPT = 240
        const val MAX_NOTES = 12
        const val MAX_TOOLS = 40
        const val MAX_STAGES = 12
    }
}

/**
 * Folds one `data:` payload into [OdRunTimeline].
 *
 * [eventName] is the SSE `event:` field; the payload also carries `kind` or `type`, and the
 * `agent` envelope uses `type` for its subtype.
 */
internal fun OdRunTimeline.fold(eventName: String?, data: String): OdRunTimeline {
    val payload = runCatching { OpdJson.parseToJsonElement(data) as? JsonObject }.getOrNull()
    return if (payload == null) this else fold(eventName, payload)
}

/** [fold] for a payload the caller already parsed. */
internal fun OdRunTimeline.fold(eventName: String?, payload: JsonObject): OdRunTimeline =
    when (eventName) {
        "pipeline_stage_started" -> stageStarted(payload)
        "pipeline_stage_completed" -> stageCompleted(payload)
        "start" -> copy(
            started = true,
            agentId = payload.string("agentId") ?: agentId,
            model = payload.string("model") ?: model,
        )

        "agent" -> foldAgent(payload)
        "stderr" -> copy(stderr = (payload.string("chunk") ?: "").take(OdRunTimeline.MAX_EXCERPT))
        "end" -> copy(
            ended = true,
            endStatus = payload.string("status") ?: endStatus,
            exitCode = payload.int("code") ?: exitCode,
            artifacts = payload.strings("artifactPaths").ifEmpty { artifacts },
            failure = payload.string("failureDetail") ?: payload.string("failureAction") ?: failure,
        )

        "diagnostic" -> noteFrom(payload)
        // An event name this app does not know about must never break a live run.
        else -> this
    }

private fun OdRunTimeline.stageStarted(payload: JsonObject): OdRunTimeline {
    val id = payload.string("stageId") ?: return this
    val iteration = payload.int("iteration") ?: 0
    val existing = stages.indexOfFirst { it.id == id && it.iteration == iteration }
    val stage = OdRunTimeline.Stage(
        id = id,
        iteration = iteration,
        startedAt = payload.long("startedAt"),
        completedAt = null,
        converged = null,
    )
    val next = if (existing >= 0) {
        stages.toMutableList().also { it[existing] = stage }
    } else {
        (stages + stage).takeLast(OdRunTimeline.MAX_STAGES)
    }
    return copy(stages = next)
}

private fun OdRunTimeline.stageCompleted(payload: JsonObject): OdRunTimeline {
    val id = payload.string("stageId") ?: return this
    val iteration = payload.int("iteration") ?: 0
    val existing = stages.indexOfFirst { it.id == id && it.iteration == iteration }
    val stage = OdRunTimeline.Stage(
        id = id,
        iteration = iteration,
        startedAt = if (existing >= 0) stages[existing].startedAt else null,
        completedAt = payload.long("completedAt"),
        converged = payload.bool("converged"),
    )
    val next = if (existing >= 0) {
        stages.toMutableList().also { it[existing] = stage }
    } else {
        (stages + stage).takeLast(OdRunTimeline.MAX_STAGES)
    }
    return copy(stages = next)
}

private fun OdRunTimeline.foldAgent(payload: JsonObject): OdRunTimeline = when (payload.string("type")) {
    "thinking_start" -> this
    "thinking_delta" -> appendThinking(payload.string("delta").orEmpty())
    "text_delta" -> appendAnswer(payload.string("delta").orEmpty())
    "status" -> copy(
        status = payload.string("label") ?: status,
        model = payload.string("model") ?: model,
    )

    "usage" -> copy(usage = usageOf(payload))
    "tool_use", "tool_in_flight" -> toolStarted(payload, inFlight = payload.string("type") == "tool_in_flight")
    "tool_result" -> toolFinished(payload)
    "diagnostic" -> noteFrom(payload)
    // `done_key`, session-recovery envelopes and anything new: nothing to show, nothing to store.
    else -> this
}

private fun OdRunTimeline.appendThinking(delta: String): OdRunTimeline {
    if (delta.isEmpty()) return this
    val room = OdRunTimeline.MAX_TEXT - thinking.length
    if (room <= 0) return copy(thinkingTruncated = true)
    return copy(
        thinking = thinking + delta.take(room),
        thinkingTruncated = thinkingTruncated || delta.length > room,
    )
}

private fun OdRunTimeline.appendAnswer(delta: String): OdRunTimeline {
    if (delta.isEmpty()) return this
    val room = OdRunTimeline.MAX_TEXT - answer.length
    if (room <= 0) return copy(answerTruncated = true)
    val appended = answer + delta.take(room)
    return copy(
        // The agent's own completion tag rides in the answer text; it is bookkeeping, never the
        // answer, so the reader never sees it.
        answer = if ('<' in appended) DONE_MARKER.replace(appended, "") else appended,
        answerTruncated = answerTruncated || delta.length > room,
    )
}

private val DONE_MARKER = Regex("""[ \t]*<od-done\b[^>]*?/?>""", RegexOption.IGNORE_CASE)

private fun OdRunTimeline.toolStarted(payload: JsonObject, inFlight: Boolean): OdRunTimeline {
    val id = payload.string("id") ?: return this
    val name = payload.string("name") ?: "Tool"
    val excerpt = excerptOf(payload["input"])
    val existing = tools.indexOfFirst { it.id == id }
    val tool = OdRunTimeline.Tool(
        id = id,
        name = name,
        inputExcerpt = excerpt,
        outputExcerpt = if (existing >= 0) tools[existing].outputExcerpt else null,
        isError = false,
        inFlight = inFlight,
        startedAt = payload.long("startedAt") ?: (if (existing >= 0) tools[existing].startedAt else null),
        completedAt = if (existing >= 0) tools[existing].completedAt else null,
    )
    val next = if (existing >= 0) {
        tools.toMutableList().also { it[existing] = tool }
    } else {
        (tools + tool).takeLast(OdRunTimeline.MAX_TOOLS)
    }
    return copy(tools = next)
}

private fun OdRunTimeline.toolFinished(payload: JsonObject): OdRunTimeline {
    val id = payload.string("toolUseId") ?: payload.string("id") ?: return this
    val existing = tools.indexOfFirst { it.id == id }
    val output = excerptOf(payload["content"])
    val tool = if (existing >= 0) {
        tools[existing].copy(
            outputExcerpt = output,
            isError = payload.bool("isError") ?: false,
            completedAt = payload.long("completedAt"),
        )
    } else {
        OdRunTimeline.Tool(
            id = id,
            name = "Tool",
            inputExcerpt = "",
            outputExcerpt = output,
            isError = payload.bool("isError") ?: false,
            inFlight = false,
            startedAt = null,
            completedAt = payload.long("completedAt"),
        )
    }
    val next = if (existing >= 0) {
        tools.toMutableList().also { it[existing] = tool }
    } else {
        (tools + tool).takeLast(OdRunTimeline.MAX_TOOLS)
    }
    return copy(tools = next)
}

/** Keeps a short, single-line excerpt of tool input or output; the raw value is never retained. */
private fun excerptOf(value: kotlinx.serialization.json.JsonElement?): String {
    val text = when (value) {
        null -> ""
        is kotlinx.serialization.json.JsonPrimitive -> value.content
        else -> value.toString()
    }
    val flat = text.replace(WHITESPACE_RUN, " ").trim()
    return if (flat.length <= OdRunTimeline.MAX_EXCERPT) flat else flat.take(OdRunTimeline.MAX_EXCERPT - 1) + "…"
}

private fun usageOf(payload: JsonObject): OdRunTimeline.Usage {
    val usage = payload.obj("usage")
    return OdRunTimeline.Usage(
        inputTokens = usage?.long("input_tokens") ?: usage?.long("inputTokens"),
        outputTokens = usage?.long("output_tokens") ?: usage?.long("outputTokens"),
        totalTokens = usage?.long("total_tokens") ?: usage?.long("totalTokens"),
        durationMs = payload.long("durationMs"),
    )
}

private fun OdRunTimeline.noteFrom(payload: JsonObject): OdRunTimeline {
    val type = payload.string("type") ?: payload.string("kind") ?: return this
    val detail = when (type) {
        "runtime_close" -> payload.string("status")?.let { "Runtime closed: $it" }
        "deliverable_syntax_validation" -> payload.string("status")?.let { "Deliverable check: $it" }
        else -> payload.obj(type)?.string("state")?.let { "$type: $it" }
            ?: payload.string("name")?.let { "$type · $it" }
    } ?: return this
    if (detail in notes) return this
    return copy(notes = (notes + detail).takeLast(OdRunTimeline.MAX_NOTES))
}
