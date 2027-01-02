package com.opdapk.core.connect

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What came of a transfer. [opens] is what it made in the app, by an id of the app's own. */
class Outcome(val text: String, val link: String? = null, val opens: String? = null)

/** A file on its way to or from a service, as the screens show it. */
sealed interface Transfer {
    /** [share] is how much is done, from 0 to 1, or null when nobody knows. */
    class Running(val what: String, val share: Float? = null) : Transfer
    class Done(val outcome: Outcome) : Transfer
    class Failed(val message: String, val problem: Problem) : Transfer
}

/** Transfers that go on while the person looks at something else. Each has a name that its screen finds it by. */
class Transfers(
    private val scope: CoroutineScope,
    /** Hears what is being done, or null once nothing is, so that the phone keeps the app running until then. */
    private val awake: (String?) -> Unit = {},
) {
    private val states = MutableStateFlow<Map<String, Transfer>>(emptyMap())
    private val jobs = HashMap<String, Job>()
    val state: StateFlow<Map<String, Transfer>> = states.asStateFlow()

    /** Starts [work], unless a transfer of this [name] is still running. */
    @Synchronized
    fun start(name: String, what: String, work: suspend (progress: (Float) -> Unit) -> Outcome) {
        if (states.value[name] is Transfer.Running) return
        set(name, Transfer.Running(what))
        val job = scope.launch {
            val mine = coroutineContext[Job]
            val end = try {
                Transfer.Done(work { share -> moved(name, mine, what, share) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServiceException) {
                Transfer.Failed(e.message, e.problem)
            } catch (e: IOException) {
                Transfer.Failed("The phone could not read or save the file. Check that there is free space." + e.message?.let { " ($it)" }.orEmpty(), Problem.FAILED)
            }
            ended(name, mine, end)
        }
        // A quick one may be over already.
        if (job.isActive) jobs[name] = job
    }

    @Synchronized
    private fun moved(name: String, job: Job?, what: String, share: Float) {
        val before = states.value[name] as? Transfer.Running ?: return
        // Not after a cancel, and not for every packet.
        if (job?.isActive != true || share < 1f && before.share != null && share - before.share in 0f..0.004f) return
        states.value += name to Transfer.Running(what, share)
    }

    @Synchronized
    private fun ended(name: String, job: Job?, end: Transfer) {
        if (job?.isActive != true) return
        jobs -= name
        set(name, end)
    }

    /** Stops the transfer, or takes its result off the screen. */
    @Synchronized
    fun forget(name: String) {
        jobs.remove(name)?.cancel()
        set(name, null)
    }

    private fun set(name: String, transfer: Transfer?) {
        val before = running()
        states.value = if (transfer == null) states.value - name else states.value + (name to transfer)
        val now = running()
        if (now != before) awake(now)
    }

    private fun running(): String? = states.value.values.filterIsInstance<Transfer.Running>().let { all -> if (all.size > 1) "${all.size} transfers" else all.firstOrNull()?.what }
}
