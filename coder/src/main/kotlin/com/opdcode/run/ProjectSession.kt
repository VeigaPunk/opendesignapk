package com.opdcode.run

import com.opdcode.AppGraph
import com.opdcode.data.ModelRef
import com.opdcode.data.OpenedKey
import com.opdcode.data.Project
import com.opdcode.connect.ConnectTools
import com.opdcode.engine.agent.AgentLoop
import com.opdcode.engine.agent.AllExtraTools
import com.opdcode.engine.agent.Asker
import com.opdcode.engine.agent.ChatLog
import com.opdcode.engine.agent.CodeRunner
import com.opdcode.engine.agent.ImageRef
import com.opdcode.engine.agent.LiveAnswer
import com.opdcode.engine.agent.LoopEnd
import com.opdcode.engine.agent.LoopHost
import com.opdcode.engine.agent.LoopSetup
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.agent.RunReport
import com.opdcode.engine.agent.SystemPrompt
import com.opdcode.engine.agent.ToolRunner
import com.opdcode.engine.agent.Tools
import com.opdcode.engine.agent.Turn
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.net.ErrorFix
import com.opdcode.engine.net.explain
import com.opdcode.engine.preview.PreviewServer
import com.opdcode.engine.protocol.ImageData
import com.opdcode.engine.protocol.TokenUsage
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.search.SearchTool
import com.opdcode.engine.skills.SkillTool
import com.opdcode.engine.skills.SlashCommands
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Why work stopped before it was done, with the one thing to do about it. */
data class Pause(val title: String, val message: String, val fix: ErrorFix)

data class Question(val text: String, val choices: List<String>)

data class RunState(
    val running: Boolean = false,
    val live: LiveAnswer? = null,
    val question: Question? = null,
    val pause: Pause? = null,
)

/**
 * One open project: its chat, its files and at most one run. It belongs to the app rather than to a
 * screen, so turning the phone or leaving the app does not touch the work.
 */
class ProjectSession(val projectId: String, private val graph: AppGraph) {
    private val folder = graph.projects.folder(projectId)
    private val log = MutableStateFlow<ChatLog?>(null)
    private val state = MutableStateFlow(RunState())
    private val revision = MutableStateFlow(0)
    private val changes = Mutex()
    private var job: Job? = null
    private var answer: CompletableDeferred<String>? = null

    val files get() = folder.files
    val versions get() = folder.versions
    val server = PreviewServer(projectId, folder.files) { project()?.mayUseNetwork(graph.settings.settings.value) == true }

    /** Null until it has been read from the phone. */
    val chat: StateFlow<ChatLog?> = log.asStateFlow()
    val run: StateFlow<RunState> = state.asStateFlow()

    /** Goes up whenever a file changed, so lists and the preview can follow. */
    val filesRevision: StateFlow<Int> = revision.asStateFlow()

    init {
        graph.scope.launch(Dispatchers.IO) {
            val stored = folder.readChat()
            if (stored.open) {
                state.value = RunState(pause = Pause("This was interrupted", "The app was closed before the work was done. Everything up to then is saved.", ErrorFix.RETRY))
            }
            log.value = stored
        }
    }

    fun image(ref: ImageRef) = folder.image(ref)
    fun addImage(jpeg: ByteArray) = folder.addImage(jpeg)

    fun send(text: String, images: List<ImageRef> = emptyList()) = start(text, images)

    /** Goes on with a request that was stopped, failed or interrupted. */
    fun resume() = start(null, emptyList())

    fun stop() {
        job?.cancel(StoppedByPerson())
    }

    /** The system allows background work only for so long; the work is kept and can go on. */
    fun pauseForTimeLimit() {
        job?.cancel(TimeLimit())
    }

    fun answer(text: String) {
        answer?.complete(text)
    }

    /** Clears the conversation. Files and versions stay. */
    fun newChat() = whenIdle {
        write(ChatLog())
        state.value = RunState()
        folder.deleteImages()
    }

    /** Puts the files back to how they were before the answer [turnId] changed them. */
    fun undo(turnId: Long, onDone: (String) -> Unit) = whenIdle(onDone) {
        val turn = log.value?.turns?.firstOrNull { it.id == turnId } as? Turn.Assistant ?: return@whenIdle
        val version = turn.version ?: return@whenIdle
        goBack(folder.versions.before(version), "Undone. Versions still has these changes.", onDone)
        write(current().let { chat -> chat.copy(turns = chat.turns.map { if (it.id == turnId && it is Turn.Assistant) it.copy(version = null) else it }) })
    }

    fun restore(versionId: Long, onDone: (String) -> Unit) = whenIdle(onDone) { goBack(versionId, "The files are back to that version", onDone) }

    private suspend fun goBack(versionId: Long, done: String, onDone: (String) -> Unit) {
        val message = try {
            folder.versions.restore(versionId)
            tellModel("[The person went back to an earlier version, so the files changed. Read them again before editing.]")
            done
        } catch (e: FileRuleException) {
            e.message.orEmpty()
        } catch (e: IOException) {
            "The phone could not save this: ${e.message}"
        }
        filesChanged()
        withContext(Dispatchers.Main) { onDone(message) }
    }

    /** Runs [change] on the files off the main thread. [onDone] gets the reason when it is not allowed. */
    fun editFiles(change: () -> Unit, onDone: (String?) -> Unit) {
        graph.scope.launch(Dispatchers.IO) {
            val problem = try {
                change()
                null
            } catch (e: FileRuleException) {
                e.message
            } catch (e: IOException) {
                "The phone could not save this: ${e.message}"
            }
            filesChanged()
            withContext(Dispatchers.Main) { onDone(problem) }
        }
    }

    private fun filesChanged() {
        revision.update { it + 1 }
        try {
            // A chat in which something was made is a project from here on.
            val made = if (project()?.kind == ProjectKind.CHAT) files.list().map { it.path } else emptyList()
            if (made.isNotEmpty()) {
                val kind = if (PreviewServer.entryPage(made) != null) ProjectKind.WEB else ProjectKind.CODE
                graph.projects.update(projectId) { it.copy(kind = kind) }
            }
            graph.projects.touch(projectId)
        } catch (e: IOException) {
            // A full phone must not stop undo or a finished run from updating what is on screen.
        }
    }

    private fun project(): Project? = graph.projects.get(projectId)

    @Synchronized
    private fun start(text: String?, images: List<ImageRef>) {
        if (job?.isActive == true) return
        state.value = RunState(running = true, live = LiveAnswer())
        // Lazily, so that `job` is set before a run that ends at once clears it.
        val run = graph.scope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) { execute(text, images) }
        job = run
        run.start()
        graph.runs.changed()
    }

    private suspend fun execute(text: String?, images: List<ImageRef>) {
        var pause: Pause? = null
        try {
            log.filterNotNull().first()
            // Hand edits become a version of their own, so undoing the answer leaves them alone.
            withContext(Dispatchers.IO) {
                if (folder.versions.save("Your edits") != null && current().turns.isNotEmpty()) {
                    tellModel("[The person changed files by hand. Read a file again before editing it.]")
                }
            }
            if (text != null) {
                val called = withContext(Dispatchers.IO) { SlashCommands.read(text, graph.skills.load()) }
                write(current().let { it.copy(turns = it.turns + Turn.User(it.nextId, System.currentTimeMillis(), text, images, skills = SlashCommands.forModel(called))) })
            }
            write(current().copy(open = true))
            pause = work()
        } catch (e: StoppedByPerson) {
            pause = Pause("Stopped", "Everything finished so far is saved.", ErrorFix.RETRY)
        } catch (e: TimeLimit) {
            pause = Pause("Android paused this", "Background work has a daily time limit. Everything so far is saved; continue while the app is open.", ErrorFix.RETRY)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A bug or a full disk must not take the app and the other projects down with it.
            pause = Pause("Something went wrong", e.message ?: e.javaClass.simpleName, ErrorFix.RETRY)
        } finally {
            withContext(NonCancellable) { finish(pause) }
        }
    }

    private suspend fun finish(pause: Pause?) {
        if (project() == null) {
            // Deleted while it was running: the last write must not bring the folder back.
            state.value = RunState()
            graph.projects.delete(projectId)
            graph.runs.changed()
            return
        }
        val request = current().turns.filterIsInstance<Turn.User>().lastOrNull { !it.automatic }?.text.orEmpty()
        runCatching {
            withContext(Dispatchers.IO) {
                val version = folder.versions.save(request.lineSequence().firstOrNull().orEmpty().take(80).ifEmpty { "Changes" })
                val chat = current()
                val last = chat.turns.indexOfLast { it is Turn.Assistant }
                val turns = if (version == null || last < 0) chat.turns else chat.turns.toMutableList().also {
                    it[last] = (it[last] as Turn.Assistant).copy(version = version.id)
                }
                write(chat.copy(turns = turns, open = pause != null))
            }
        }
        answer = null
        job = null
        state.value = RunState(pause = pause)
        filesChanged()
        graph.runs.finished(projectId, pause)
    }

    /** Returns null when the request was finished. */
    private suspend fun work(): Pause? {
        val project = project() ?: return Pause("This project is gone", "It was deleted.", ErrorFix.RETRY)
        val ref = project.model ?: return Pause("No model yet", "Pick a model to start.", ErrorFix.PICK_MODEL)
        val target = when (val opened = graph.keys.open(ref.keyId)) {
            is OpenedKey.Ready -> opened.target
            OpenedKey.Missing -> return Pause("The key for this model was deleted", "Pick a model from another key.", ErrorFix.PICK_MODEL)
            OpenedKey.Unreadable -> return Pause("The saved key can no longer be read", "This happens when the phone's secure storage was reset. Enter the key again.", ErrorFix.OPEN_KEYS)
        }
        val model = graph.models.find(ref)
        val useTools = model.tools != false && ref !in graph.settings.settings.value.withoutTools
        fun prompt(tools: Boolean) = SystemPrompt.build(graph.catalogue, project.designSystem, project.template, tools, project.mayUseNetwork(graph.settings.settings.value), project.kind, project.own)
        val checker = graph.previewChecker(server)
        val references = graph.catalogue.referenceFiles(project.designSystem, project.template)
        val runner = checker as? CodeRunner ?: CodeRunner { _, _, _ -> RunReport(false, "", "programs cannot run on this phone") }
        val asker = Asker { question, choices -> ask(question, choices) }
        val connected = ConnectTools(graph.connections, graph.cloud, projectId, asker, graph.cache, graph.connections.load()) {
            graph.settings.settings.value.allowEverything
        }
        val extra = AllExtraTools(listOfNotNull(connected, SearchTool(graph.search, graph.settings.settings.value.webSearch), SkillTool(withContext(Dispatchers.IO) { graph.skills.load() }), graph.own.tools(project, asker)))
        val tools = ToolRunner(files, references, checker, asker, runner, extra)
        val loop = AgentLoop(graph.client, files, tools, checker)
        loop.onToolsUnsupported = { graph.settings.update { it.copy(withoutTools = it.withoutTools + ref) } }
        graph.settings.used(ref)

        usingKey = ref.keyId
        val end = try {
            withContext(Dispatchers.IO) { loop.run(LoopSetup(target.forModel(model), model, prompt(true), prompt(false), useTools, graph.settings.settings.value.effort(ref), Tools.all + extra.specs), host) }
        } finally {
            // A stopped run has cost something too.
            graph.refreshUsage(ref.keyId)
        }
        return when (end) {
            LoopEnd.Finished -> null
            is LoopEnd.Failed -> end.error.explain(target.label, model.name).let { Pause(it.title, it.message, it.fix) }
            LoopEnd.Refused -> Pause("${model.name} declined this request", "Say it differently, or pick another model.", ErrorFix.PICK_MODEL)
            LoopEnd.StepLimit -> Pause("Still working", "This is a long job, so it paused to let you look. Continue if it is going the right way.", ErrorFix.RETRY)
        }
    }

    private suspend fun ask(question: String, choices: List<String>): String {
        val reply = CompletableDeferred<String>()
        answer = reply
        state.update { it.copy(question = Question(question, choices)) }
        graph.runs.changed()
        try {
            return reply.await()
        } finally {
            answer = null
            state.update { it.copy(question = null) }
            graph.runs.changed()
        }
    }

    /** The key of the run that is going on. */
    @Volatile
    private var usingKey: String? = null

    private val host = object : LoopHost {
        override val log: ChatLog get() = current()
        override suspend fun update(log: ChatLog) {
            val before = current().turns.lastOrNull()
            write(log)
            if (before != log.turns.lastOrNull()) revision.update { it + 1 }
            graph.runs.keepAwake()
        }
        override fun live(answer: LiveAnswer?) {
            state.update { it.copy(live = answer) }
            graph.runs.changed()
        }
        override fun loadImage(ref: ImageRef): ImageData? =
            folder.image(ref)?.let { ImageData(ref.mediaType, Base64.getEncoder().encodeToString(it.readBytes())) }
        override fun now(): Long = System.currentTimeMillis()
        override fun used(model: ModelInfo, usage: TokenUsage?, costUsd: Double?) {
            usingKey?.let { graph.ledger.add(it, model.id, usage, costUsd) }
        }
    }

    private fun current(): ChatLog = log.value ?: ChatLog()

    private suspend fun tellModel(note: String) {
        val chat = current()
        if (chat.turns.isEmpty()) return
        write(chat.copy(turns = chat.turns + Turn.User(chat.nextId, System.currentTimeMillis(), note, automatic = true)))
    }

    private suspend fun write(chat: ChatLog) = changes.withLock {
        withContext(Dispatchers.IO) { folder.writeChat(chat) }
        log.value = chat
    }

    private fun whenIdle(onDone: ((String) -> Unit)? = null, action: suspend () -> Unit) {
        if (job?.isActive == true) return
        graph.scope.launch {
            try {
                log.filterNotNull().first()
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                idleFailed(e.message, onDone)
            } catch (e: FileRuleException) {
                idleFailed(e.message, onDone)
            }
        }
    }

    private suspend fun idleFailed(detail: String?, onDone: ((String) -> Unit)?) {
        val message = detail.orEmpty().ifBlank { "The phone could not make this change." }
        if (onDone != null) {
            withContext(Dispatchers.Main) { onDone(message) }
        } else {
            state.update { it.copy(pause = Pause("Something went wrong", message, ErrorFix.RETRY)) }
        }
    }

    private class StoppedByPerson : CancellationException("stopped")
    private class TimeLimit : CancellationException("time limit")
}
