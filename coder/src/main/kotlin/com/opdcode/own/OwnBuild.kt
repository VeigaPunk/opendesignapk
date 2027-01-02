package com.opdcode.own

import com.opdapk.core.connect.GitHub
import com.opdapk.core.connect.Outcome
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.WorkflowRun
import com.opdcode.connect.Cloud
import com.opdcode.connect.PushPlan
import com.opdcode.data.ProjectStore
import com.opdcode.engine.agent.ProjectKind
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

sealed interface BuildEnd {
    /** [link] shows the change on GitHub. */
    class Built(val link: String) : BuildEnd

    /** [problems] is what the build said, for the model to put right. */
    class Broken(val problems: String) : BuildEnd
}

/**
 * Brings this app's source in as a project, and has GitHub build that project. Every copy of the source has a branch of
 * its own, so nothing here touches what others work on. The result is not signed: no key is ever on GitHub.
 */
class OwnBuild(private val github: GitHub, private val cloud: Cloud, private val projects: ProjectStore, private val cache: File, private val pollMillis: Long = 10_000) {

    /** The project with the source that was worked on last. */
    fun project(): String? = projects.projects.value.filter { it.own }.maxByOrNull { it.updated }?.id

    /** Makes a project of the newest source. */
    suspend fun bringIn(progress: (Float) -> Unit = {}): Outcome {
        val repository = github.repository(OwnSource.REPOSITORY)
        if (!repository.canPush) throw ServiceException(Problem.FORBIDDEN, "Only an account that may push to ${OwnSource.REPOSITORY} can build changes of this app, and yours may not.")
        // Made first, so that the files and the branch start from the same commit whatever happens to the main one.
        val branch = OwnSource.BRANCHES + UUID.randomUUID().toString().take(8)
        github.makeBranch(repository.name, branch, repository.branch)
        val outcome = cloud.bringIn(repository, branch, OwnSource::keeps, progress)
        projects.update(outcome.opens.orEmpty()) { it.copy(name = "OPD Code itself", own = true, kind = ProjectKind.CODE) }
        return outcome
    }

    /**
     * Sends what changed in [projectId], waits for the build and puts the app into [target]. [beat] is called while it
     * waits. Called again without a change it takes the build that is there, so a wait that was broken off is not lost.
     */
    suspend fun build(projectId: String, message: String, target: File, beat: () -> Unit = {}): BuildEnd {
        val link = cloud.push(projectId, PushPlan(repository = "", message = message).to(projectId)).link.orEmpty()
        val at = cloud.links(projectId).github ?: throw ServiceException(Problem.FAILED, "The source was not sent.")
        val commit = at.commit ?: throw ServiceException(Problem.FAILED, "The source was not sent.")
        suspend fun run(): WorkflowRun? = github.workflowRun(at.repository, OwnSource.WORKFLOW, at.branch, commit)

        val before = run()
        if (before != null && before.worked && fetch(at.repository, before, target)) return BuildEnd.Built(link)
        // One that is still going is waited for; after any other end a new one starts.
        val old = before?.takeIf { it.result != null }?.id
        if (before == null || old != null) github.startWorkflow(at.repository, OwnSource.WORKFLOW, at.branch)
        val done = wait(old, beat, ::run)
        if (done.worked) {
            if (!fetch(at.repository, done, target)) throw ServiceException(Problem.FAILED, "The build worked but left no app behind: ${done.link}")
            return BuildEnd.Built(link)
        }
        return BuildEnd.Broken(if (done.result == "cancelled") "The build was cancelled on GitHub: ${done.link}" else problems(at.repository, done))
    }

    private fun PushPlan.to(projectId: String): PushPlan {
        val known = cloud.links(projectId).github ?: throw ServiceException(Problem.NOT_FOUND, "This project no longer knows where it came from. Bring in the source again in Settings.")
        return copy(repository = known.repository, branch = known.branch)
    }

    private suspend fun wait(old: Long?, beat: () -> Unit, run: suspend () -> WorkflowRun?): WorkflowRun {
        var misses = 0
        repeat(LONGEST_WAIT) { turn ->
            delay(pollMillis)
            beat()
            val now = try {
                run().also { misses = 0 }
            } catch (e: ServiceException) {
                // A phone that changes networks is offline for a moment; the build goes on without it.
                val passing = e.problem == Problem.OFFLINE || (e.status ?: 0) >= 500
                if (!passing || ++misses > MISSES) throw e
                return@repeat
            }
            if (now == null || now.id == old) {
                if (turn >= SLOWEST_START) throw ServiceException(Problem.FAILED, "GitHub started no build. Check that Actions are on for ${OwnSource.REPOSITORY}.")
            } else if (now.result != null) {
                return now
            }
        }
        throw ServiceException(Problem.STILL_WORKING, "GitHub is still building. Call update_app again later to go on waiting.")
    }

    private suspend fun fetch(repository: String, run: WorkflowRun, target: File): Boolean = inFolder { folder ->
        val zip = File(folder, "app.zip")
        if (!github.artifact(repository, run.id, OwnSource.ARTIFACT, zip, APP_LIMIT)) return@inFolder false
        try {
            ZipInputStream(zip.inputStream().buffered()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    if (!entry.name.endsWith(".apk")) continue
                    target.parentFile?.mkdirs()
                    target.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > APP_LIMIT) throw IOException("The app is larger than it can be.")
                            out.write(buffer, 0, count)
                        }
                    }
                    return@inFolder true
                }
            }
        } catch (e: ZipException) {
            throw ServiceException(Problem.FAILED, "The finished app arrived damaged. Call update_app again.")
        }
        false
    }

    private suspend fun problems(repository: String, run: WorkflowRun): String = inFolder { folder ->
        val log = File(folder, "log.txt")
        if (github.failedLog(repository, run.id, log, LOG_LIMIT)) BuildLog.problems(log.readText()) else "The build ended as ${run.result}: ${run.link}"
    }

    private suspend fun <T> inFolder(work: suspend (File) -> T): T = withContext(Dispatchers.IO) {
        val folder = File(cache, "own/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            work(folder)
        } finally {
            folder.deleteRecursively()
        }
    }

    private companion object {
        /** In turns of [pollMillis]: 50 minutes for a build, two until it shows up. */
        const val LONGEST_WAIT = 300
        const val SLOWEST_START = 12
        const val MISSES = 30
        const val APP_LIMIT = 150_000_000L
        const val LOG_LIMIT = 30_000_000L
    }
}
