package com.opdcode.run

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.opdcode.AppGraph
import com.opdcode.engine.agent.Activity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One running project, as the notification shows it. [parent] is set for a thread. */
data class ActiveRun(val projectId: String, val name: String, val doing: String, val waiting: Boolean, val parent: String? = null)

/** All open projects of the app, and the link between their runs and Android's background rules. */
class RunManager(private val context: Context, private val graph: AppGraph) {
    private val sessions = LinkedHashMap<String, ProjectSession>()
    private val state = MutableStateFlow<List<ActiveRun>>(emptyList())
    private val notices = Notices(context)
    private val awake = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "opdcode:build").apply { setReferenceCounted(false) }

    val active: StateFlow<List<ActiveRun>> = state.asStateFlow()

    /** True while a screen of the app is visible; finished work is announced only when it is not. */
    @Volatile
    var appVisible = false

    @Synchronized
    fun session(projectId: String): ProjectSession = sessions.getOrPut(projectId) { ProjectSession(projectId, graph) }

    @Synchronized
    fun forget(projectId: String) {
        sessions.remove(projectId)?.stop()
    }

    @Synchronized
    fun pauseForTimeLimit() = sessions.values.forEach { it.pauseForTimeLimit() }

    @Synchronized
    fun stopAll() = sessions.values.forEach { it.stop() }

    /** Called by a session whenever what it is doing changed. */
    @Synchronized
    internal fun changed() {
        val was = state.value
        val now = sessions.values.filter { it.run.value.running }.map { session ->
            val run = session.run.value
            val project = graph.projects.get(session.projectId)
            ActiveRun(
                session.projectId, project?.name.orEmpty(), if (run.question != null) "Waiting for your answer" else describe(run.live?.activity), run.question != null, project?.thread?.parent,
            )
        }
        state.value = now
        if (was.isEmpty() && now.isNotEmpty()) startService()
        now.filter { run -> run.waiting && was.none { it.projectId == run.projectId && it.waiting } }
            .forEach { if (!appVisible) notices.question(it.projectId, it.name) }
        if (now.isEmpty() && awake.isHeld) awake.release()
    }

    internal fun finished(projectId: String, pause: Pause?) {
        changed()
        if (!appVisible) notices.finished(projectId, graph.projects.get(projectId)?.name ?: return, pause)
    }

    /** Keeps the processor on for the next step. The limit covers a step that never comes back. */
    internal fun keepAwake() {
        awake.acquire(AWAKE_MILLIS)
    }

    private fun startService() {
        keepAwake()
        val intent = Intent(context, BuildService::class.java)
        try {
            // From a visible app this is enough, and unlike startForegroundService it sets no deadline that
            // ends the app when the phone is too busy to create the service in time.
            context.startService(intent)
        } catch (e: IllegalStateException) {
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: IllegalStateException) {
                // Not allowed from the background. The work still runs for as long as Android leaves it alone.
            }
        }
    }

    companion object {
        private const val AWAKE_MILLIS = 10L * 60 * 1000

        fun describe(activity: Activity?): String = when (activity) {
            null, Activity.Thinking -> "Thinking"
            Activity.Answering -> "Answering"
            is Activity.Drafting -> activity.path?.let { "Writing $it" } ?: "Preparing the next step"
            is Activity.Running -> activity.summary
            is Activity.Waiting -> "Waiting to try again"
        }
    }
}
