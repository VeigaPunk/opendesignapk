package com.opdcode.engine.agent

import com.opdcode.engine.agent.Tools.flag
import com.opdcode.engine.agent.Tools.schema
import com.opdcode.engine.agent.Tools.text
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectFiles
import com.opdcode.engine.files.Versions
import com.opdcode.engine.files.Worktree
import com.opdcode.engine.net.ProviderClient
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.explain
import com.opdcode.engine.net.flag
import com.opdcode.engine.net.text
import com.opdcode.engine.protocol.ImageData
import com.opdcode.engine.protocol.TokenUsage
import com.opdcode.engine.protocol.ToolSpec
import com.opdcode.engine.provider.ModelInfo
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What one subagent works with, built by the app around the files it gets. */
class SubagentKit(val tools: ToolRunner, val preview: PreviewChecker, val setup: LoopSetup)

/**
 * `run_subagents`: gives parts of a request to fresh copies of the model that work side by side. Each sees only its
 * own task, and only its last answer comes back, so the chat is not filled with everything that was read on the way.
 *
 * One that may change files does so in a worktree of its own, whose changes are merged when all are done. So two of
 * them can touch the same file without undoing each other. They get no subagents themselves.
 */
class SubagentTool(
    private val client: ProviderClient,
    private val files: ProjectFiles,
    /** An empty place for the worktrees. */
    private val scratch: File,
    private val kit: (files: ProjectFiles, title: String, edits: Boolean) -> SubagentKit,
    private val onUsed: (ModelInfo, TokenUsage?, Double?) -> Unit = { _, _, _ -> },
    private val onProgress: (List<Helper>) -> Unit = {},
    private val describe: (Activity) -> String = { "" },
    private val limits: AgentLoop.Limits = AgentLoop.Limits(steps = 30),
) : ExtraTools {
    private class Task(val title: String, val task: String, val edits: Boolean)

    private class Done(val text: String, val failed: Boolean, val worktree: Worktree?, val usage: List<TokenUsage>, val costs: List<Double?>)

    override val specs: List<ToolSpec> = listOf(
        ToolSpec(
            NAME,
            "Give parts of your work to subagents: fresh copies of you that work at the same time, up to $AT_ONCE at once. Use it to look through many files or sources without filling this chat, for parts that do " +
                "not depend on each other, and for a second look at finished work. Do small things yourself. A subagent sees the project's files but nothing of this chat, and you get only its last answer. " +
                "Files that subagents changed are merged into the project when all of them are done.",
            schema(
                "tasks" to buildJsonObject {
                    put("type", "array")
                    put("description", "One to $MOST tasks")
                    put(
                        "items",
                        schema(
                            "title" to text("Two to five words, shown to the person"),
                            "task" to text("Everything the subagent needs: the goal, the files that matter, what to leave alone, and what its answer must contain"),
                            "can_edit" to flag("True when it has to change files. Left out, it can only look, which is faster"),
                            required = listOf("title", "task"),
                        ),
                    )
                },
                required = listOf("tasks"),
            ),
        ),
    )

    override suspend fun run(name: String, arguments: JsonObject): ToolOutcome? {
        if (name != NAME) return null
        val tasks = tasksOf(arguments)
        if (tasks.isEmpty()) throw FileRuleException("The call needs \"tasks\", each with a title and a task.")
        if (tasks.size > MOST) throw FileRuleException("At most $MOST subagents fit into one call. Join some of the tasks.")
        val progress = Progress(tasks)
        val folder = File(scratch, UUID.randomUUID().toString())
        try {
            val gate = Semaphore(AT_ONCE)
            val done = coroutineScope {
                tasks.mapIndexed { index, task -> async { gate.withPermit { one(task, File(folder, "$index")) { doing, over -> progress.set(index, doing, over) } } } }.awaitAll()
            }
            return report(arguments, tasks, done)
        } finally {
            folder.deleteRecursively()
        }
    }

    private inner class Progress(tasks: List<Task>) {
        private val rows = tasks.map { Helper(it.title, "Waiting for its turn") }.toMutableList()

        init {
            onProgress(rows.toList())
        }

        @Synchronized
        fun set(index: Int, doing: String, done: Boolean) {
            val next = Helper(rows[index].title, doing, done)
            if (rows[index] == next) return
            rows[index] = next
            onProgress(rows.toList())
        }
    }

    private suspend fun one(task: Task, folder: File, onDoing: (String, Boolean) -> Unit): Done {
        onDoing("Starting", false)
        val host = Host(task.task) { onDoing(describe(it), false) }
        val worktree = if (task.edits) Worktree(ProjectFiles(File(folder, "files")), Versions(File(folder, "versions"), ProjectFiles(File(folder, "files")))) else null
        fun done(text: String, failed: Boolean) = Done(text, failed, worktree, host.usage, host.costs).also { onDoing(if (failed) "Stopped early" else "Done", true) }
        return try {
            worktree?.start(files)
            val own = worktree?.files ?: files
            val kit = kit(own, task.title, task.edits)
            val end = AgentLoop(client, own, kit.tools, kit.preview, limits).run(kit.setup, host)
            val answer = host.log.turns.filterIsInstance<Turn.Assistant>().lastOrNull { it.text.isNotBlank() }?.text.orEmpty()
            when (end) {
                LoopEnd.Finished -> done(answer.ifEmpty { "It finished without an answer." }, false)
                LoopEnd.Refused -> done("The model declined this task.\n$answer", true)
                LoopEnd.StepLimit -> done("It ran out of steps before it was done. Its last words: $answer", true)
                is LoopEnd.Failed -> done(end.error.explain(kit.setup.target.label, kit.setup.model.name).let { "It stopped: ${it.title}. ${it.message}" } + if (answer.isEmpty()) "" else "\nIts last words: $answer", true)
            }
        } catch (e: FileRuleException) {
            done("It stopped: ${e.message}", true)
        } catch (e: IOException) {
            done("The phone could not complete this: ${e.message}", true)
        }
    }

    private fun report(arguments: JsonObject, tasks: List<Task>, done: List<Done>): ToolOutcome {
        var changed = false
        val conflicts = mutableSetOf<String>()
        val parts = tasks.zip(done).mapIndexed { index, (task, end) ->
            val merged = try {
                end.worktree?.takeIf { it.exists && it.changes().total > 0 }?.mergeInto(files, task.title, mark = true)
            } catch (e: FileRuleException) {
                return@mapIndexed "## ${index + 1}. ${task.title}\n${end.text.take(ANSWER_LIMIT)}\n[Its changes to files are lost: ${e.message}]"
            }
            if (merged != null) {
                changed = changed || merged.changed.isNotEmpty()
                conflicts += merged.conflicts
            }
            "## ${index + 1}. ${task.title}\n${end.text.take(ANSWER_LIMIT)}" + if (merged == null || merged.changed.isEmpty()) "" else "\n[Files it changed, now in the project: ${merged.changed.joinToString()}]"
        }
        val settle = if (conflicts.isEmpty()) "" else {
            "\n\n[Several sides changed the same place in ${conflicts.joinToString()}. Text files there hold both sides between lines that start with <<<<<<<, ======= and >>>>>>>. " +
                "Settle each one now with edit_file, so that both changes work and no marker is left.]"
        }
        val usage = done.flatMap { it.usage }
        val costs = done.flatMap { it.costs }
        val failed = done.all { it.failed }
        return ToolOutcome(
            parts.joinToString("\n\n") + settle, failed, ToolRunner.summaryOf(NAME, arguments, failed = failed), changed,
            usage = usage.reduceOrNull(TokenUsage::plus), costUsd = if (costs.isEmpty() || costs.any { it == null }) null else costs.sumOf { it ?: 0.0 },
        )
    }

    private inner class Host(task: String, private val onActivity: (Activity) -> Unit) : LoopHost {
        val usage = mutableListOf<TokenUsage>()
        val costs = mutableListOf<Double?>()
        override var log = ChatLog(listOf(Turn.User(1, now(), task, automatic = true)))
        override suspend fun update(log: ChatLog) {
            this.log = log
        }
        override fun live(answer: LiveAnswer?) {
            answer?.let { onActivity(it.activity) }
        }
        override fun loadImage(ref: ImageRef): ImageData? = null
        override fun now(): Long = System.currentTimeMillis()
        override fun used(model: ModelInfo, usage: TokenUsage?, costUsd: Double?) {
            usage?.let { this.usage += it }
            costs += costUsd
            onUsed(model, usage, costUsd)
        }
    }

    companion object {
        const val NAME = "run_subagents"
        private const val MOST = 8
        private const val AT_ONCE = 4
        private const val ANSWER_LIMIT = 12_000

        /** The tools of every project that change nothing. */
        private val LOOKING = setOf("list_files", "read_file", "search_files", "check_preview")

        fun basicTools(edits: Boolean): List<ToolSpec> = if (edits) Tools.all else Tools.all.filter { it.name in LOOKING }

        private fun tasksOf(arguments: JsonObject?): List<Task> = arguments?.get("tasks").arr.orEmpty().mapNotNull { row ->
            val task = row.at("task").text?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Task(row.at("title").text?.trim()?.take(60)?.ifEmpty { null } ?: task.lineSequence().first().take(40), task, row.at("can_edit").flag == true)
        }

        internal fun countOf(arguments: JsonObject?): String = tasksOf(arguments).size.let { if (it == 1) "a subagent" else "$it subagents" }
    }
}
