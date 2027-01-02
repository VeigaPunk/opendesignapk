package com.opdcode.run

import android.content.Context
import com.opdcode.AppGraph
import com.opdcode.engine.agent.Activity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import opd.jvm.synchronized
import opd.phone.Awake

/** One running project, as the notification shows it. [parent] is set for a thread. */
data class ActiveRun(val projectId: String, val name: String, val doing: String, val waiting: Boolean, val parent: String? = null)

/** All open projects of the app, and the link between their runs and the iPhone's background rules. */
class RunManager(context: Context, private val graph: AppGraph) {
    private val sessions = LinkedHashMap<String, ProjectSession>()
    private val state = MutableStateFlow<List<ActiveRun>>(emptyList())
    private val notices = Notices(context)
    private val awake = Awake { pauseForTimeLimit() }

    val active: StateFlow<List<ActiveRun>> = state.asStateFlow()

    /** True while a screen of the app is visible; finished work is announced only when it is not. */
    @kotlin.concurrent.Volatile
    var appVisible = false

    fun session(projectId: String): ProjectSession = synchronized(this) { sessions.getOrPut(projectId) { ProjectSession(projectId, graph) } }

    fun forget(projectId: String) {
        synchronized(this) { sessions.remove(projectId) }?.stop()
    }

    fun pauseForTimeLimit() = synchronized(this) { sessions.values.toList() }.forEach { it.pauseForTimeLimit() }

    /** Called by a session whenever what it is doing changed. */
    internal fun changed() = synchronized(this) {
        val was = state.value
        val now = sessions.values.filter { it.run.value.running }.map { session ->
            val run = session.run.value
            val project = graph.projects.get(session.projectId)
            ActiveRun(
                session.projectId, project?.name.orEmpty(), if (run.question != null) "Waiting for your answer" else describe(run.live?.activity), run.question != null, project?.thread?.parent,
            )
        }
        state.value = now
        if (was.isEmpty() && now.isNotEmpty()) awake.start()
        now.filter { run -> run.waiting && was.none { it.projectId == run.projectId && it.waiting } }
            .forEach { if (!appVisible) notices.question(it.projectId, it.name) }
        if (now.isEmpty()) awake.stop()
    }

    internal fun finished(projectId: String, pause: Pause?) {
        changed()
        if (!appVisible) notices.finished(projectId, graph.projects.get(projectId)?.name ?: return, pause)
    }

    /** The screen stays on while a project is worked on, which [changed] sees to. */
    internal fun keepAwake() = Unit

    companion object {
        fun describe(activity: Activity?): String = when (activity) {
            null, Activity.Thinking -> "Thinking"
            Activity.Answering -> "Answering"
            is Activity.Drafting -> activity.path?.let { "Writing $it" } ?: "Preparing the next step"
            is Activity.Running -> activity.summary
            is Activity.Waiting -> "Waiting to try again"
        }
    }
}
