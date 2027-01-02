package com.opdcode.engine.agent

import com.opdcode.engine.files.ProjectFiles
import com.opdcode.engine.files.ProjectPath
import com.opdcode.engine.net.ApiError
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.ProviderClient
import com.opdcode.engine.protocol.ChatEvent
import com.opdcode.engine.protocol.ChatRequest
import com.opdcode.engine.protocol.ImageData
import com.opdcode.engine.protocol.Message
import com.opdcode.engine.protocol.StopReason
import com.opdcode.engine.protocol.TokenUsage
import com.opdcode.engine.protocol.ToolCall
import com.opdcode.engine.protocol.ToolSpec
import com.opdcode.engine.protocol.argumentsObject
import com.opdcode.engine.provider.Effort
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.provider.Protocol
import com.opdcode.engine.provider.Target
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement

/** What is happening right now, for the line under the chat. */
sealed interface Activity {
    data object Thinking : Activity
    data object Answering : Activity

    /** A tool call the model is still writing. [path] appears as soon as it can be read. */
    data class Drafting(val tool: String, val path: String?, val characters: Int) : Activity
    data class Running(val summary: String, val helpers: List<Helper> = emptyList()) : Activity
    data class Waiting(val error: ApiError, val untilMillis: Long) : Activity
}

/** One subagent, as the chat shows it while it works. */
data class Helper(val title: String, val doing: String, val done: Boolean = false)

/** The unfinished answer while it streams. */
data class LiveAnswer(val text: String = "", val reasoning: String = "", val activity: Activity = Activity.Thinking)

/** Where the loop keeps and shows its state. [update] must have saved the chat before it returns. */
interface LoopHost {
    val log: ChatLog
    suspend fun update(log: ChatLog)
    fun live(answer: LiveAnswer?)
    fun loadImage(ref: ImageRef): ImageData?
    fun now(): Long

    /** Adds to the chat what others wrote to it while the model worked. True when there was something. */
    suspend fun arrivals(): Boolean = false

    /** One answer arrived. [usage] and [costUsd] are null when nobody said. */
    fun used(model: ModelInfo, usage: TokenUsage?, costUsd: Double?) = Unit
}

data class LoopSetup(
    val target: Target,
    val model: ModelInfo,
    val system: String,
    /** The same project choices with file blocks instead of tools, for models that cannot call them. */
    val systemWithoutTools: String,
    val useTools: Boolean,
    val effort: Effort? = null,
    val tools: List<ToolSpec> = Tools.all,
)

sealed interface LoopEnd {
    data object Finished : LoopEnd
    data class Failed(val error: ApiError) : LoopEnd

    /** The model declined. Trying the same words again rarely helps. */
    data object Refused : LoopEnd

    /** The step limit was reached with work still open. */
    data object StepLimit : LoopEnd
}

/**
 * Drives one request to its end: ask the model, run its tool calls, send the results, repeat.
 *
 * Every answer and every tool result is saved as soon as it exists. A run that stops for any reason is
 * continued by calling [run] again on the same log.
 */
class AgentLoop(
    private val client: ProviderClient,
    private val files: ProjectFiles,
    private val tools: ToolRunner,
    private val preview: PreviewChecker,
    private val limits: Limits = Limits(),
) {
    data class Limits(
        val steps: Int = 40,
        val retries: Int = 4,
        val firstDelayMillis: Long = 2_000,
        /** A provider that asks for a longer pause than this gets the person's attention instead. */
        val longestDelayMillis: Long = 90_000,
        val fencedRepairs: Int = 3,
        val cutOffAnswers: Int = 3,
    )

    private class Answer(
        val text: String,
        val reasoning: String,
        val calls: List<ToolCall>,
        val usage: TokenUsage?,
        val stop: StopReason,
        val raw: JsonElement?,
    )

    private class RunState(val setup: LoopSetup) {
        var useTools = setup.useTools
        var dropReasoning = false
        var repairs = 0
        var cutOffs = 0
        var forcedCompactions = 0
        // One provider can answer in several formats, and none accepts another one's raw answers.
        val origin = "${setup.target.preset.id}|${setup.target.baseUrl}|${setup.model.id}" +
            if (setup.target.protocol == setup.target.preset.protocol) "" else "|${setup.target.protocol}"
    }

    /** Called when a model turns out not to accept tools, so the choice can be remembered. */
    var onToolsUnsupported: () -> Unit = {}

    suspend fun run(setup: LoopSetup, host: LoopHost): LoopEnd {
        val state = RunState(setup)
        try {
            finishOpenCalls(host)
            // Continuing after a stopped answer: providers refuse a conversation that ends with their own words.
            if ((host.log.turns.lastOrNull() as? Turn.Assistant)?.calls?.isEmpty() == true) note(host, "[Go on where you stopped.]")
            repeat(limits.steps) {
                host.arrivals()
                val answer = when (val result = askWithRetries(state, host)) {
                    is Result.Ok -> result.answer
                    is Result.Error -> return LoopEnd.Failed(result.error)
                }
                // Words that came in during the last answer are still part of this request.
                step(state, host, answer)?.let { end -> if (end != LoopEnd.Finished || !host.arrivals()) return end }
            }
            return LoopEnd.StepLimit
        } finally {
            host.live(null)
        }
    }

    /** Records one answer and does what it asks for. Returns the end of the run, or null to go on. */
    private suspend fun step(state: RunState, host: LoopHost, answer: Answer): LoopEnd? {
        val fenced = if (state.useTools) null else FencedFiles.parse(answer.text)
        val runnable = answer.stop == StopReason.TOOL_USE
        val calls = fenced?.calls ?: answer.calls.takeIf { runnable }.orEmpty()
        // A cut-off answer has half a call in its raw form, which no provider accepts back.
        val raw = answer.raw.takeIf { fenced == null && answer.stop != StopReason.LENGTH && answer.stop != StopReason.REFUSED }
        val cost = answer.usage?.let { it.cost ?: state.setup.model.cost(it) }
        host.used(state.setup.model, answer.usage, cost)
        val turn = Turn.Assistant(
            id = host.log.nextId, time = host.now(),
            text = fenced?.prose ?: answer.text, reasoning = answer.reasoning,
            calls = calls.map { CallRecord(it.id, it.name, it.arguments) },
            raw = raw, origin = state.origin, epoch = epoch(state, host.log),
            modelName = state.setup.model.name, usage = answer.usage, costUsd = cost,
        )
        if (turn.text.isNotBlank() || turn.calls.isNotEmpty() || raw != null || turn.reasoning.isNotBlank()) {
            host.update(host.log.copy(turns = host.log.turns + turn))
        }
        finishOpenCalls(host)

        return when {
            answer.stop == StopReason.REFUSED -> LoopEnd.Refused
            answer.stop == StopReason.LENGTH -> cutOff(state, host, fenced?.unfinished)
            fenced != null -> repairFenced(state, host, fenced)
            answer.stop == StopReason.TOOL_USE || answer.stop == StopReason.PAUSED -> null
            answer.stop == StopReason.OTHER && turn.text.isBlank() && calls.isEmpty() ->
                LoopEnd.Failed(ApiError(ErrorKind.BROKEN_STREAM))
            else -> LoopEnd.Finished
        }
    }

    private suspend fun cutOff(state: RunState, host: LoopHost, unfinished: String?): LoopEnd? {
        if (++state.cutOffs >= limits.cutOffAnswers) {
            return LoopEnd.Failed(ApiError(ErrorKind.BROKEN_STREAM, "The answer kept hitting this model's output limit. A model with a larger output may finish it."))
        }
        val what = unfinished?.let { "The file $it was" } ?: "Any unfinished file or tool call was"
        note(host, "[Your last answer was cut off by the output limit. $what not saved. Go on from there with smaller files, one at a time.]")
        return null
    }

    /** Without tools the model cannot check its own work, so the app does it and reports back. */
    private suspend fun repairFenced(state: RunState, host: LoopHost, answer: FencedFiles.Parsed): LoopEnd? {
        if (answer.calls.isEmpty() && answer.unfinished == null) return LoopEnd.Finished
        val open = (host.log.turns.lastOrNull() as? Turn.Assistant)?.calls.orEmpty().filter { it.failed }.map { it.result.orEmpty() }
        val page = com.opdcode.engine.preview.PreviewServer.entryPage(files.list().map { it.path })
        val problems = buildList {
            addAll(open)
            answer.unfinished?.let { add("The block for $it was not closed, so it was not saved.") }
            if (page != null) {
                host.live(LiveAnswer(activity = Activity.Running("Checking the preview")))
                val report = preview.check(page, PreviewWidth.PHONE)
                if (report.problems > 0) add(report.describe(page, PreviewWidth.PHONE))
            }
        }
        if (problems.isEmpty() || ++state.repairs > limits.fencedRepairs) return LoopEnd.Finished
        note(host, "[The app checked your files and found problems. Fix them by writing the affected files again in full.]\n" + problems.joinToString("\n"))
        return null
    }

    private suspend fun note(host: LoopHost, text: String) =
        host.update(host.log.copy(turns = host.log.turns + Turn.User(host.log.nextId, host.now(), text, automatic = true)))

    /** Runs the calls of the last answer that have no result yet, saving after each one. */
    private suspend fun finishOpenCalls(host: LoopHost) {
        while (true) {
            val turn = host.log.turns.lastOrNull() as? Turn.Assistant ?: return
            val index = turn.calls.indexOfFirst { it.result == null }
            if (index < 0) return
            val record = turn.calls[index]
            val call = ToolCall(record.id, record.name, record.arguments)
            val doing = ToolRunner.summaryOf(call.name, call.argumentsObject(), running = true)
            host.live(LiveAnswer(activity = Activity.Running(doing)))
            val outcome = tools.run(call)
            // The file is already changed; a stop that lands now must not lose the record of it.
            withContext(NonCancellable) {
                val done = record.copy(
                    result = outcome.text, failed = outcome.failed, summary = outcome.summary, thread = outcome.thread, usage = outcome.usage, costUsd = outcome.costUsd,
                )
                val updated = turn.copy(calls = turn.calls.toMutableList().also { it[index] = done })
                host.update(host.log.copy(turns = host.log.turns.dropLast(1) + updated))
            }
        }
    }

    private sealed interface Result {
        class Ok(val answer: Answer) : Result
        class Error(val error: ApiError) : Result
    }

    private suspend fun askWithRetries(state: RunState, host: LoopHost): Result {
        var attempt = 0
        while (true) {
            val request = request(state, host)
            val error = when (val result = ask(state, request, host)) {
                is Result.Ok -> return result
                is Result.Error -> result.error
            }
            when {
                error.kind == ErrorKind.TOOLS_UNSUPPORTED && state.useTools -> {
                    state.useTools = false
                    onToolsUnsupported()
                }
                // Signed reasoning the provider no longer accepts: the answer is worth more than the thought.
                error.kind == ErrorKind.BAD_REQUEST && state.setup.target.protocol == Protocol.ANTHROPIC && !state.dropReasoning &&
                    request.messages.any { it is Message.Assistant && it.raw != null } -> state.dropReasoning = true
                error.kind == ErrorKind.TOO_LONG && state.forcedCompactions < 2 && compact(host, keep = 1) -> state.forcedCompactions++
                error.transient && attempt < limits.retries -> {
                    val wait = error.retryAfterMillis ?: (limits.firstDelayMillis shl attempt)
                    if (wait > limits.longestDelayMillis) return Result.Error(error)
                    attempt++
                    host.live(LiveAnswer(activity = Activity.Waiting(error, host.now() + wait)))
                    delay(wait)
                }
                else -> return Result.Error(error)
            }
        }
    }

    private suspend fun request(state: RunState, host: LoopHost): ChatRequest {
        val limit = ContextBudget.limit(state.setup.model, local = state.setup.target.preset.quirks.ollamaDetails)
        val full = build(state, host)
        if (ContextBudget.estimate(full) <= limit || !compact(host, keep = 4)) return full
        val shorter = build(state, host)
        return if (ContextBudget.estimate(shorter) > limit && compact(host, keep = 1)) build(state, host) else shorter
    }

    private suspend fun compact(host: LoopHost, keep: Int): Boolean {
        val before = ContextBudget.compactBefore(host.log, keep) ?: return false
        host.update(host.log.copy(compactedBefore = before))
        return true
    }

    private fun build(state: RunState, host: LoopHost): ChatRequest {
        val view = HistoryView(
            origin = state.origin, epoch = epoch(state, host.log), loadImage = host::loadImage,
            vision = state.setup.model.vision != false, dropReasoning = state.dropReasoning,
        )
        val messages = view.messages(host.log)
        return if (state.useTools) {
            ChatRequest(state.setup.model, state.setup.system, messages, state.setup.tools, state.setup.effort)
        } else {
            ChatRequest(state.setup.model, state.setup.systemWithoutTools, withCurrentFiles(messages), effort = state.setup.effort)
        }
    }

    /** A model without tools cannot read files, so the last message always carries them as they are now. */
    private fun withCurrentFiles(messages: List<Message>): List<Message> {
        val last = messages.lastOrNull() as? Message.User ?: return messages
        var room = FENCED_FILES_LIMIT
        val entries = files.list()
        if (entries.isEmpty()) return messages
        val text = entries.joinToString("\n\n") { entry ->
            val content = if (ProjectPath.isText(entry.path) && entry.size <= room) files.readText(entry.path) else null
            if (content == null) "${entry.path} (${entry.size} bytes, not shown)" else "${entry.path}:\n````\n$content\n````".also { room -= content.length }
        }
        return messages.dropLast(1) + Message.User("${last.text}\n\n[The project's files right now]\n$text", last.images)
    }

    private fun epoch(state: RunState, log: ChatLog): String {
        val system = if (state.useTools) state.setup.system else state.setup.systemWithoutTools
        return "%08x-%d-%d".format(system.hashCode(), state.setup.tools.hashCode(), log.compactedBefore)
    }

    private suspend fun ask(state: RunState, request: ChatRequest, host: LoopHost): Result {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val calls = sortedMapOf<Int, ToolCall>()
        val drafts = sortedMapOf<Int, Pair<String, StringBuilder>>()
        var usage: TokenUsage? = null
        var end: ChatEvent? = null
        var shownAt = 0L

        fun show(activity: Activity, always: Boolean = false) {
            // A fast model sends hundreds of deltas a second; the screen needs about fifteen.
            val now = System.nanoTime() / 1_000_000
            if (!always && now - shownAt < 60) return
            shownAt = now
            val visible = if (state.useTools) text.toString() else FencedFiles.visible(text.toString())
            host.live(LiveAnswer(visible, reasoning.toString(), activity))
        }

        show(Activity.Thinking, always = true)
        try {
            client.chat(state.setup.target, request).takeWhile { event ->
                when (event) {
                    is ChatEvent.Text -> {
                        text.append(event.delta)
                        show(Activity.Answering)
                    }
                    is ChatEvent.Reasoning -> {
                        reasoning.append(event.delta)
                        show(Activity.Thinking)
                    }
                    is ChatEvent.CallStarted -> {
                        drafts[event.index] = event.name to StringBuilder()
                        show(Activity.Drafting(event.name, null, 0), always = true)
                    }
                    is ChatEvent.CallArguments -> drafts[event.index]?.let { (name, arguments) ->
                        arguments.append(event.delta)
                        show(Activity.Drafting(name, draftPath(arguments), arguments.length))
                    }
                    is ChatEvent.CallFinished -> calls[event.index] = event.call
                    is ChatEvent.Usage -> usage = event.usage
                    is ChatEvent.Finished, is ChatEvent.Failed -> end = event
                }
                end == null
            }.collect {}
        } catch (e: CancellationException) {
            val said = if (state.useTools) text.toString() else FencedFiles.visible(text.toString())
            withContext(NonCancellable) { keepStopped(state, host, said.trim()) }
            throw e
        }

        return when (val last = end) {
            is ChatEvent.Finished -> Result.Ok(Answer(text.toString().trim(), reasoning.toString().trim(), calls.values.toList(), usage, last.stop, last.raw))
            is ChatEvent.Failed -> Result.Error(last.error)
            else -> Result.Error(ApiError(ErrorKind.BROKEN_STREAM))
        }
    }

    /** The person has already read these words, so stopping must not make them disappear. */
    private suspend fun keepStopped(state: RunState, host: LoopHost, text: String) {
        if (text.isEmpty()) return
        val turn = Turn.Assistant(
            host.log.nextId, host.now(), text, origin = state.origin, modelName = state.setup.model.name, stopped = true,
        )
        host.update(host.log.copy(turns = host.log.turns + turn))
    }

    private fun draftPath(arguments: CharSequence): String? =
        PATH.find(arguments.subSequence(0, minOf(arguments.length, 400)))?.groupValues?.get(1)

    private companion object {
        val PATH = Regex(""""(?:path|from)"\s*:\s*"([^"\\]+)"""")
        const val FENCED_FILES_LIMIT = 80_000
    }
}

/** Dollars for [usage], or null when the provider did not publish a price. */
fun ModelInfo.cost(usage: TokenUsage): Double? {
    val input = inputPrice ?: return null
    val output = outputPrice ?: return null
    val cached = usage.cached.coerceAtMost(usage.input)
    return ((usage.input - cached) * input + cached * (cachedInputPrice ?: input) + usage.output * output) / 1_000_000
}
