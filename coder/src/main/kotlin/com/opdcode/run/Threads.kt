package com.opdcode.run

import com.opdcode.AppGraph
import com.opdcode.data.Project
import com.opdcode.data.ThreadInfo
import com.opdcode.data.ThreadState
import com.opdcode.data.projectName
import com.opdcode.data.threadsOf
import com.opdcode.engine.agent.Asker
import com.opdcode.engine.agent.ExtraTools
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.agent.Turn
import com.opdcode.engine.files.FileDiff
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.VersionChange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** How a merge ended. With [conflicts] nothing was merged. */
class MergeEnd(val text: String, val conflicts: List<String> = emptyList())

/** How a thread stands right now: what was stored, unless a run says it better. */
fun Project.threadState(active: List<ActiveRun>): ThreadState {
    val stored = thread?.state ?: ThreadState.IDLE
    val run = active.firstOrNull { it.projectId == id }
    return if (run != null) (if (run.waiting) ThreadState.WAITING else ThreadState.WORKING) else if (stored == ThreadState.WORKING) ThreadState.WAITING else stored
}

/** Whether work in this project can be split into threads. The app's own source has one branch on GitHub, and a chat has no files. */
val Project.canHaveThreads: Boolean get() = thread == null && !own && kind != ProjectKind.CHAT

/**
 * The threads of the projects. A thread is a project of its own in everything but two things: it is listed inside its
 * project, and its files are a worktree that started from the project's files and goes back into them by a merge.
 */
class Threads(private val graph: AppGraph) {
    private val merging = Mutex()

    fun of(projectId: String): List<Project> = graph.projects.threads(projectId)

    private fun info(id: String): ThreadInfo = graph.projects.get(id)?.thread ?: throw FileRuleException("This thread is gone.")

    private fun set(id: String, change: (ThreadInfo) -> ThreadInfo) = graph.projects.update(id) { project -> project.copy(thread = project.thread?.let(change)) }

    private fun running(id: String) = graph.runs.session(id).run.value.running

    /** Starts a thread of [projectId] on [task]. [byModel] when the project's chat did, which then hears how it ended and goes on. */
    fun start(projectId: String, task: String, title: String? = null, byModel: Boolean = false): Project {
        val project = graph.projects.get(projectId) ?: throw FileRuleException("This project is gone.")
        val name = title?.trim()?.take(60)?.ifEmpty { null } ?: projectName(task)
        val thread = graph.projects.create(
            name, project.designSystem, project.template, project.threadModel ?: project.model, project.kind,
            ThreadInfo(projectId, branchName(name, of(projectId).mapNotNull { it.thread?.branch }), ThreadState.WORKING, worktree = false),
        )
        graph.projects.update(thread.id) { it.copy(allowNetwork = project.allowNetwork, blockNetwork = project.blockNetwork) }
        val session = graph.runs.session(thread.id)
        if (byModel) session.tell(task.trim(), projectId, wake = true) else session.send(task.trim())
        return graph.projects.get(thread.id) ?: thread
    }

    /** Called at the start of a run: gives the thread its copy of the files when it has none. True when that replaced an earlier one. */
    internal fun began(id: String): Boolean {
        val info = graph.projects.get(id)?.thread ?: return false
        val folder = graph.projects.folder(id)
        val again = info.state == ThreadState.RESOLVED && !info.worktree
        if (!info.worktree || !folder.worktree.exists) {
            folder.worktree.start(graph.projects.folder(info.parent).files)
            folder.versions.save("Copied from the project")
            link(id, info)
        }
        set(id) { it.copy(state = ThreadState.WORKING, worktree = true, note = "") }
        return again
    }

    /** A push from a thread goes to a branch of its own in the project's repository. Until the first one, what is known of that branch is what the project knows. */
    private fun link(id: String, info: ThreadInfo) {
        val target = graph.projects.folder(info.parent).links.read().github ?: return
        val own = graph.projects.folder(id).links
        val links = own.read()
        if (links.github?.commit == null) own.write(links.copy(github = target.copy(branch = info.branch, commit = null)))
    }

    /** Called at the end of a run: notes how the thread stands and tells the project's chat. True when that goes on by itself now. */
    internal fun ended(id: String, pause: Pause?, turns: List<Turn>): Boolean {
        val project = graph.projects.get(id) ?: return false
        val info = project.thread ?: return false
        val changes = runCatching { graph.projects.folder(id).worktree.changes() }.getOrDefault(NOTHING)
        val answer = turns.filterIsInstance<Turn.Assistant>().lastOrNull { it.text.isNotBlank() }?.text.orEmpty()
        set(id) {
            it.copy(
                state = if (pause != null && !pause.byPerson) ThreadState.WAITING else settled(id, it, changes), changed = changes.total,
                note = pause?.title ?: answer.lineSequence().firstOrNull { line -> line.isNotBlank() }.orEmpty().replace("**", "").trim(' ', '#').take(160),
            )
        }
        if (graph.projects.get(info.parent) == null) return false
        graph.projects.touch(info.parent)
        // Only what the project's chat asked for makes it go on by itself. What the person wrote here, they follow here.
        val asked = turns.lastOrNull { it is Turn.User && (!it.automatic || it.sender == info.parent) } as? Turn.User
        // A chat that the person stopped, or that cannot go on, stays as it is and only gets the note.
        val wake = pause == null && asked?.sender == info.parent && graph.runs.session(info.parent).run.value.pause == null
        val end = if (pause == null) "is done" else "stopped: ${pause.title}"
        val files = if (changes.total == 0) "No files were changed." else "${listed(changes)} They are on its branch ${info.branch} and not in the project's files yet."
        graph.runs.session(info.parent).tell("[Thread ${project.id} “${project.name}” $end. $files]\n${answer.take(REPORT_LIMIT)}", id, wake)
        return wake
    }

    /** The files changed outside a run, by hand or by going back to a version. */
    internal fun look(id: String) {
        val info = graph.projects.get(id)?.thread ?: return
        if (!info.worktree || info.state == ThreadState.WORKING) return
        runCatching {
            val changes = graph.projects.folder(id).worktree.changes()
            set(id) { it.copy(changed = changes.total, state = if (it.state in OPEN) settled(id, it, changes) else it.state) }
        }
    }

    private fun settled(id: String, info: ThreadInfo, changes: VersionChange): ThreadState = when {
        changes.total == 0 -> ThreadState.IDLE
        info.pull != null && info.pulled == graph.projects.folder(id).worktree.fingerprint() -> ThreadState.LANDING
        else -> ThreadState.READY
    }

    suspend fun changes(id: String): List<FileDiff> = withContext(Dispatchers.IO) { graph.projects.folder(id).worktree.diff() }

    /** Brings a thread's changes into the project's files and puts its worktree away. [byModel] when the project's own chat does it in the middle of its run. */
    suspend fun merge(id: String, byModel: Boolean = false): MergeEnd = merging.withLock {
        withContext(Dispatchers.IO) {
            val info = info(id)
            val name = graph.projects.get(id)?.name.orEmpty()
            if (running(id)) throw FileRuleException("This thread is still working. Wait for it, or stop it first.")
            if (!byModel && running(info.parent)) throw FileRuleException("The project's chat is working on the files right now. Merge when it is done.")
            val main = graph.projects.folder(info.parent)
            val worktree = graph.projects.folder(id).worktree
            if (!info.worktree || worktree.changes().total == 0) throw FileRuleException("This thread has no changes to merge.")
            // What was there before the merge becomes a version, so that going back takes back only the merge.
            if (!byModel) main.versions.save("Your edits")
            val result = worktree.mergeInto(main.files, info.branch)
            if (result.conflicts.isNotEmpty()) return@withContext MergeEnd("The project's files and this thread changed the same place in ${result.conflicts.joinToString()}, so nothing was merged.", result.conflicts)
            if (!byModel) main.versions.save("Merged: $name")
            putAway(id, "Merged")
            val files = if (result.changed.isEmpty()) "Everything in it was there already." else "Changed: ${result.changed.joinToString()}."
            graph.runs.session(info.parent).filesMoved(if (byModel) null else "[The person merged the thread $id “$name” into the project's files. $files Read a file again before editing it.]")
            MergeEnd("Merged “$name”. $files")
        }
    }

    /**
     * Brings what changed in the project into the thread. Where both changed the same lines, the thread is asked to
     * settle it, by the person or [byModel]. Gives the files with conflicts.
     */
    suspend fun update(id: String, byModel: Boolean = false): List<String> = merging.withLock {
        withContext(Dispatchers.IO) {
            val info = info(id)
            if (running(id)) throw FileRuleException("This thread is still working. Wait for it, or stop it first.")
            if (!info.worktree) throw FileRuleException("This thread has no files of its own right now.")
            val folder = graph.projects.folder(id)
            folder.versions.save("Your edits")
            val result = folder.worktree.updateFrom(graph.projects.folder(info.parent).files, info.branch)
            folder.versions.save("Updated from the project")
            link(id, info)
            val session = graph.runs.session(id)
            session.filesMoved(if (result.changed.isEmpty()) null else "[The newest files of the project were merged into this branch. Changed here: ${result.changed.joinToString()}. Read a file again before editing it.]")
            if (result.conflicts.isNotEmpty()) {
                val request = "The project and this thread changed the same place in ${result.conflicts.joinToString()}. Settle it so that both changes work together. " +
                    "Text files hold both sides between lines that start with <<<<<<<, ======= and >>>>>>>; leave none of these lines behind. In any other file this thread's side was kept; say so in your report."
                if (byModel) session.tell(request, info.parent, wake = true) else session.send(request)
            }
            result.conflicts
        }
    }

    /** Nothing is left to do here. Changes that were not merged stay on the branch. */
    suspend fun resolve(id: String) = withContext(Dispatchers.IO) {
        graph.runs.session(id).stopAndWait()
        val info = info(id)
        if (info.worktree && graph.projects.folder(id).worktree.changes().total == 0) putAway(id, info.note) else set(id) { it.copy(state = ThreadState.RESOLVED) }
    }

    suspend fun reopen(id: String) = withContext(Dispatchers.IO) {
        set(id) { it.copy(state = ThreadState.IDLE) }
        look(id)
    }

    /** Throws the changes away and keeps the chat. */
    suspend fun discard(id: String) = withContext(Dispatchers.IO) {
        graph.runs.session(id).stopAndWait()
        putAway(id, "Discarded")
    }

    private fun putAway(id: String, note: String) {
        graph.projects.folder(id).worktree.remove()
        set(id) { it.copy(state = ThreadState.RESOLVED, worktree = false, changed = 0, note = note) }
        graph.runs.session(id).filesMoved(null)
    }

    /** The tools with which the chat of [project] leads its threads, or null where there are none to lead. */
    internal fun tools(project: Project, asker: Asker): ExtraTools? =
        if (project.canHaveThreads && graph.settings.settings.value.helpers) ThreadTools(project.id, graph, asker) else null

    companion object {
        private const val REPORT_LIMIT = 6_000
        private val NOTHING = VersionChange(emptyList(), emptyList(), emptyList())
        private val OPEN = setOf(ThreadState.READY, ThreadState.LANDING, ThreadState.IDLE)

        /** A branch that no other thread has, in characters every git server takes. */
        internal fun branchName(title: String, taken: List<String>): String {
            val words = title.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }.joinToString("").replace(Regex("-{2,}"), "-").trim('-').take(40).trim('-').ifEmpty { "work" }
            return generateSequence(1) { it + 1 }.map { "thread/$words" + if (it == 1) "" else "-$it" }.first { it !in taken }
        }

        internal fun listed(changes: VersionChange): String = (changes.added.map { "$it (new)" } + changes.changed + changes.removed.map { "$it (deleted)" }).let { all ->
            "Changed files: ${all.take(20).joinToString()}${if (all.size > 20) " and ${all.size - 20} more" else ""}."
        }
    }
}

/** The run of a thread of [projectId], for a place that shows the project as one. */
fun List<ActiveRun>.ofProject(projectId: String): ActiveRun? {
    firstOrNull { it.projectId == projectId }?.let { return it }
    val threads = filter { it.parent == projectId }
    if (threads.isEmpty()) return null
    val waiting = threads.any { it.waiting }
    return ActiveRun(projectId, "", if (waiting) "A thread waits for your answer" else if (threads.size == 1) "1 thread is working" else "${threads.size} threads are working", waiting)
}
