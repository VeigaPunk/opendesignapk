package com.opdcode.ui.workspace

import com.opdcode.engine.agent.CallRecord
import com.opdcode.engine.agent.ChatLog
import com.opdcode.engine.agent.FILE_CHANGES
import com.opdcode.engine.agent.ImageRef
import com.opdcode.engine.agent.SubagentTool
import com.opdcode.engine.agent.Turn
import com.opdcode.engine.net.at
import com.opdcode.engine.net.text
import com.opdcode.engine.protocol.ToolCall
import com.opdcode.engine.protocol.argumentsObject

/** The chat as it is read, which groups what the log keeps apart. */
sealed interface ChatItem {
    val key: String

    data class Said(override val key: String, val text: String, val images: List<ImageRef>) : ChatItem
    data class Answer(override val key: String, val text: String, val reasoning: String, val stopped: Boolean) : ChatItem

    /** What another chat of the project wrote here: a thread its report, or the project's chat a task for this thread. */
    data class Told(override val key: String, val sender: String, val text: String) : ChatItem

    /** A thread that was started here. */
    data class Started(override val key: String, val thread: String, val title: String) : ChatItem

    /** What was done to the project between two pieces of text. */
    data class Steps(override val key: String, val calls: List<CallRecord>) : ChatItem

    /** The end of one request: what it used and the way back. [unchanged] when it left every file as it was, whatever the answer says. */
    data class Summary(
        override val key: String, val turnId: Long, val model: String, val input: Long, val output: Long, val costUsd: Double?,
        val undoable: Boolean, val unchanged: Boolean = false,
    ) : ChatItem
}

/** Calls that work through other chats or subagents. What came of them is said elsewhere than in the count of changed files. */
private val THROUGH_OTHERS = setOf("start_thread", "message_thread", "merge_thread", SubagentTool.NAME)

/** [running] leaves out the summary of the request that is still being worked on. */
fun chatItems(log: ChatLog, running: Boolean): List<ChatItem> {
    val out = mutableListOf<ChatItem>()
    val steps = mutableListOf<CallRecord>()
    val answers = mutableListOf<Turn.Assistant>()
    // An answer to a report is about the thread, not about the files here.
    var told = false

    fun closeSteps() {
        val rest = steps.filter { it.thread == null }
        if (rest.isNotEmpty()) out += ChatItem.Steps("steps-${out.size}", rest)
        steps.forEach { call -> call.thread?.let { out += ChatItem.Started("started-$it-${out.size}", it, ToolCall(call.id, call.name, call.arguments).argumentsObject().at("title").text.orEmpty()) } }
        steps.clear()
    }

    fun closeRequest() {
        closeSteps()
        val last = answers.lastOrNull() ?: return
        val helped = answers.flatMap { it.calls }.filter { it.usage != null }
        val used = answers.mapNotNull { it.usage } + helped.mapNotNull { it.usage }
        val costs = answers.mapNotNull { it.costUsd } + helped.mapNotNull { it.costUsd }
        val version = answers.lastOrNull { it.version != null }
        // A program may write files too, even one that then fails. A request that was stopped or failed has its own explanation.
        val unchanged = version == null && !told && !last.stopped && !log.open &&
            answers.none { answer -> answer.calls.any { it.name == "run_code" || it.name in THROUGH_OTHERS || (it.name in FILE_CHANGES && !it.failed) } }
        if (used.isNotEmpty() || version != null || unchanged) {
            out += ChatItem.Summary(
                "summary-${last.id}", version?.id ?: last.id, last.modelName, used.sumOf { it.input }, used.sumOf { it.output },
                // A sum that leaves out some answers would look like the whole price.
                if (costs.isNotEmpty() && costs.size == used.size) costs.sum() else null, version != null, unchanged,
            )
        }
        answers.clear()
        told = false
    }

    log.turns.forEach { turn ->
        when (turn) {
            is Turn.User -> if (!turn.sender.isNullOrEmpty()) {
                // One that came in between two steps belongs to the request that is being worked on.
                if (answers.lastOrNull()?.calls.isNullOrEmpty()) closeRequest() else closeSteps()
                if (answers.isEmpty()) told = true
                out += ChatItem.Told("told-${turn.id}", turn.sender.orEmpty(), turn.text)
            } else if (!turn.automatic) {
                closeRequest()
                out += ChatItem.Said("said-${turn.id}", turn.text, turn.images)
            }
            is Turn.Assistant -> {
                if (turn.text.isNotBlank()) {
                    closeSteps()
                    out += ChatItem.Answer("answer-${turn.id}", turn.text, turn.reasoning, turn.stopped)
                }
                steps += turn.calls.filter { it.result != null }
                answers += turn
            }
        }
    }
    if (running) closeSteps() else closeRequest()
    return out
}
