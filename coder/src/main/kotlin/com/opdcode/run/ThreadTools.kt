package com.opdcode.run

import com.opdcode.AppGraph
import com.opdcode.data.Project
import com.opdcode.data.ThreadState
import com.opdcode.engine.agent.Asker
import com.opdcode.engine.agent.ExtraTools
import com.opdcode.engine.agent.ToolOutcome
import com.opdcode.engine.agent.ToolRunner
import com.opdcode.engine.agent.Tools.flag
import com.opdcode.engine.agent.Tools.schema
import com.opdcode.engine.agent.Tools.text
import com.opdcode.engine.agent.Turn
import com.opdcode.engine.files.DiffLine
import com.opdcode.engine.files.FileDiff
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.net.flag
import com.opdcode.engine.net.text
import com.opdcode.engine.protocol.ToolSpec
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject

/** How the chat of a project starts threads, hears about them and brings their work together. */
internal class ThreadTools(private val projectId: String, private val graph: AppGraph, private val asker: Asker) : ExtraTools {
    private val which = text("The thread's id")

    override val specs: List<ToolSpec> = listOf(
        ToolSpec(
            "start_thread",
            "Start a thread: a separate chat that works on one task at the same time as this one, on its own copy of the files and its own branch. Returns at once; the thread reports here when it is done.",
            schema(
                "title" to text("Three to six words that start with a verb, such as Add a contact form"),
                "task" to text("Everything the thread needs, because it does not see this chat: the goal, the person's wishes in their words, the files that matter and what to leave alone"),
                required = listOf("title", "task"),
            ),
        ),
        ToolSpec("list_threads", "List the threads of this project with their state, branch and changed files.", schema()),
        ToolSpec(
            "read_thread", "Read how a thread stands: its state, its last words and the files it changed.",
            schema(
                "thread" to which,
                "changes" to flag("True to see every changed line too"),
                required = listOf("thread"),
            ),
        ),
        ToolSpec(
            "message_thread", "Write to a thread: a correction, an answer or more work. It reads the message at its next step, or starts again when it was done.",
            schema("thread" to which, "message" to text("The message, complete without this chat"), required = listOf("thread", "message")),
        ),
        ToolSpec(
            "merge_thread",
            "Merge a finished thread's changes into the project's files. Only when the person asked for it or told you to merge finished work; otherwise they review and merge it themselves. " +
                "When both sides changed the same lines, nothing is merged and the thread is asked to settle it first.",
            schema("thread" to which, required = listOf("thread")),
        ),
        ToolSpec("resolve_thread", "Mark a thread as resolved when nothing is left to do in it. Stops it when it is still working. Changes that were not merged stay on its branch.", schema("thread" to which, required = listOf("thread"))),
    )

    override suspend fun run(name: String, arguments: JsonObject): ToolOutcome? {
        if (specs.none { it.name == name }) return null
        fun done(text: String, thread: Project? = null, changed: Boolean = false) =
            ToolOutcome(text, false, ToolRunner.summaryOf(name, arguments).let { if (thread == null) it else it.replace("a thread", "“${thread.name}”") }, changed)
        return when (name) {
            "start_thread" -> start(arguments)
            "list_threads" -> done(graph.threads.of(projectId).joinToString("\n") { line(it) }.ifEmpty { "This project has no threads yet." })
            "read_thread" -> thread(arguments).let { done(read(it, arguments["changes"].flag == true), it) }
            "message_thread" -> thread(arguments).let { done(message(it, needed(arguments, "message")), it) }
            "merge_thread" -> merge(arguments, thread(arguments), ::done)
            else -> thread(arguments).let { thread ->
                graph.threads.resolve(thread.id)
                done("“${thread.name}” is resolved.", thread)
            }
        }
    }

    private fun needed(arguments: JsonObject, key: String) = arguments[key].text?.trim()?.takeIf { it.isNotEmpty() } ?: throw FileRuleException("The call needs \"$key\".")

    private fun thread(arguments: JsonObject): Project {
        val said = needed(arguments, "thread")
        val all = graph.threads.of(projectId)
        return all.firstOrNull { it.id == said } ?: all.singleOrNull { it.name.equals(said, ignoreCase = true) } ?: throw FileRuleException("There is no thread $said. list_threads shows them all.")
    }

    private fun state(thread: Project): String = when (thread.threadState(graph.runs.active.value)) {
        ThreadState.WORKING -> "working"
        ThreadState.WAITING -> "waits for the person" + thread.thread?.note.orEmpty().let { if (it.isEmpty()) "" else " ($it)" }
        ThreadState.READY -> "done, not merged"
        ThreadState.LANDING -> "in a pull request ${thread.thread?.pull.orEmpty()}"
        ThreadState.IDLE -> "done, nothing to merge"
        ThreadState.RESOLVED -> "resolved" + thread.thread?.note.orEmpty().let { if (it == "Merged" || it == "Discarded") " (${it.lowercase()})" else "" }
    }

    private fun line(thread: Project) = "${thread.id} “${thread.name}”: ${state(thread)}, branch ${thread.thread?.branch}, ${thread.thread?.changed ?: 0} changed files"

    private fun start(arguments: JsonObject): ToolOutcome {
        val task = needed(arguments, "task")
        val title = needed(arguments, "title")
        if (graph.threads.of(projectId).count { it.threadState(graph.runs.active.value) == ThreadState.WORKING } >= MOST) {
            throw FileRuleException("$MOST threads are working already. Wait until one reports, or give this task to one of them with message_thread.")
        }
        val thread = graph.threads.start(projectId, task, title, byModel = true)
        return ToolOutcome(
            "Started thread ${thread.id} “${thread.name}” on branch ${thread.thread?.branch}. It reports here when it is done. Do not wait for it and do not do its work here.",
            false, ToolRunner.summaryOf("start_thread", arguments), thread = thread.id,
        )
    }

    private suspend fun read(thread: Project, lines: Boolean): String {
        val session = graph.runs.session(thread.id)
        val turns = session.chat.filterNotNull().first().turns
        val said = turns.filterIsInstance<Turn.Assistant>().filter { it.text.isNotBlank() }.takeLast(2).joinToString("\n\n") { it.text.take(6_000) }
        val files = graph.threads.changes(thread.id)
        return buildString {
            appendLine(line(thread))
            session.run.value.question?.let { appendLine("It asks the person: ${it.text}") }
            files.forEach { appendLine("${it.kind.name.lowercase()} ${it.path} (+${it.added} -${it.removed})") }
            if (said.isNotEmpty()) appendLine("\nIts last words:\n$said")
            if (lines) append("\n" + patch(files))
        }.trim()
    }

    private fun message(thread: Project, message: String): String {
        val session = graph.runs.session(thread.id)
        val asking = session.run.value.question != null
        session.tell(message, projectId, wake = true)
        // A question may be one about permission, which only the person can give.
        return if (asking) "The thread is waiting for the person's answer to a question and reads this after that." else "“${thread.name}” has the message and reports here when it is done."
    }

    private suspend fun merge(arguments: JsonObject, thread: Project, done: (String, Project?, Boolean) -> ToolOutcome): ToolOutcome {
        if (!graph.settings.settings.value.allowEverything) {
            val answer = asker.ask("Merge the thread “${thread.name}” into the project's files?", listOf(YES, NO))
            if (answer != YES) return ToolOutcome("The person did not allow this${if (answer == NO) "." else " and said: $answer"}", true, ToolRunner.summaryOf("merge_thread", arguments, failed = true))
        }
        val end = graph.threads.merge(thread.id, byModel = true)
        if (end.conflicts.isEmpty()) return done(end.text, thread, true)
        graph.threads.update(thread.id, byModel = true)
        return ToolOutcome("${end.text} The thread has the project's newest files now and settles this. It reports here when that is done; merge it then.", true, "Could not merge “${thread.name}” yet")
    }

    private companion object {
        const val MOST = 6
        const val YES = "Merge"
        const val NO = "Not now"
    }
}

/** Comparisons as one text, in the usual form. */
internal fun patch(files: List<FileDiff>, limit: Int = 30_000): String {
    val text = files.joinToString("\n\n") { file ->
        val lines = file.lines ?: return@joinToString "${file.path}: no text to compare"
        "--- ${file.path}\n" + lines.joinToString("\n") { line ->
            when (line.kind) {
                DiffLine.Kind.SAME -> "  ${line.text}"
                DiffLine.Kind.ADDED -> "+ ${line.text}"
                DiffLine.Kind.REMOVED -> "- ${line.text}"
                DiffLine.Kind.GAP -> "…"
            }
        }
    }
    return if (text.length <= limit) text else text.take(limit) + "\n[… ${text.length - limit} characters left out. Ask the thread about the rest.]"
}
