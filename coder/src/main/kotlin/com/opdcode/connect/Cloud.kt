package com.opdcode.connect

import com.opdapk.core.connect.Connections
import com.opdapk.core.connect.DriveFile
import com.opdapk.core.connect.GitHub
import com.opdapk.core.connect.Media
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.PushTarget
import com.opdapk.core.connect.Repository
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.Upload
import com.opdcode.data.ProjectLinks
import com.opdcode.data.ProjectStore
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectPath
import com.opdcode.engine.files.ProjectZip
import com.opdcode.engine.preview.PreviewServer
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the person chose for a push. */
data class PushPlan(
    /** `owner/name`, or only a name when [create] is set. */
    val repository: String,
    val create: Boolean = false,
    val private: Boolean = true,
    /** Empty for the repository's own first branch. */
    val branch: String = "",
    val message: String = "",
    val pullRequest: Boolean = false,
    val overwrite: Boolean = false,
)

/** What came of a transfer. */
class Outcome(val text: String, val link: String? = null, val projectId: String? = null)

/** A transfer as the screens show it. */
sealed interface Transfer {
    class Running(val what: String, val share: Float? = null) : Transfer
    class Done(val outcome: Outcome) : Transfer

    /** [replaceable] when the only thing in the way is something newer or different on the other side. */
    class Failed(val message: String, val replaceable: Boolean) : Transfer
}

/** Moves projects between this phone, GitHub and Google Drive. The screens and the model's tools both work through it. */
class Cloud(private val connections: Connections, private val projects: ProjectStore, private val cache: File, private val scope: CoroutineScope) {
    private val states = MutableStateFlow<Map<String, Transfer>>(emptyMap())

    /** By the name a screen gave its transfer. */
    val transfers: StateFlow<Map<String, Transfer>> = states.asStateFlow()

    /** Does [work] for as long as the app lives, also when the screen is closed. One at a time per [name]. */
    fun start(name: String, what: String, work: suspend (progress: (Float) -> Unit) -> Outcome) {
        if (states.value[name] is Transfer.Running) return
        states.update { it + (name to Transfer.Running(what)) }
        scope.launch(Dispatchers.IO) {
            val end = try {
                Transfer.Done(work { share -> states.update { it + (name to Transfer.Running(what, share)) } })
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServiceException) {
                Transfer.Failed(e.message, e.problem == Problem.CONFLICT)
            } catch (e: FileRuleException) {
                Transfer.Failed(e.message.orEmpty(), false)
            } catch (e: IOException) {
                Transfer.Failed("The phone could not read or save the files: ${e.message}", false)
            }
            states.update { it + (name to end) }
        }
    }

    fun forget(name: String) = states.update { it - name }

    fun links(projectId: String): ProjectLinks = projects.folder(projectId).links.read()

    private fun keep(projectId: String, change: (ProjectLinks) -> ProjectLinks) {
        // A project that was deleted in the meantime must not come back as an empty folder.
        if (projects.get(projectId) != null) projects.folder(projectId).links.run { write(change(read())) }
    }

    suspend fun push(projectId: String, plan: PushPlan): Outcome = withContext(Dispatchers.IO) {
        val files = projects.folder(projectId).files
        val uploads = files.list().mapNotNull { entry -> files.find(entry.path)?.let { Upload(entry.path, it) } }
        if (uploads.isEmpty()) throw FileRuleException("There are no files to push yet.")
        val github = connections.github
        val repository = if (plan.create) {
            github.create(GitHub.repositoryName(plan.repository), plan.private).also { made ->
                // Kept at once: if the push breaks off, the next try goes into this repository instead of making another.
                keep(projectId) { it.copy(github = PushTarget(made.name, plan.branch.ifBlank { made.branch })) }
            }
        } else {
            github.repository(plan.repository)
        }
        if (!repository.canPush) throw ServiceException(Problem.FORBIDDEN, "You may look at ${repository.name}, but not change it.")
        val branch = plan.branch.trim().ifEmpty { repository.branch }
        val target = links(projectId).github?.takeIf { it.repository.equals(repository.name, ignoreCase = true) && it.branch == branch } ?: PushTarget(repository.name, branch)
        val pushed = github.push(target, repository.branch, plan.message, uploads, overwrite = plan.overwrite || plan.create)
        keep(projectId) { it.copy(github = pushed.target) }
        val pull = if (plan.pullRequest && branch != repository.branch) {
            github.pullRequest(repository.name, branch, repository.branch, plan.message.lineSequence().first().ifBlank { "Update from OPD Code" }, "")
        } else {
            null
        }
        val count = if (pushed.changed == 0) "Everything was up to date" else "Pushed ${pushed.changed} file${if (pushed.changed == 1) "" else "s"}"
        Outcome("$count in ${repository.name}, branch $branch." + if (pull != null) " The pull request is open." else "", pull ?: pushed.link)
    }

    /** A new project with everything in [branch], or in the repository's first branch. */
    suspend fun bringIn(repository: Repository, branch: String = "", progress: (Float) -> Unit = {}): Outcome = inFolder { folder ->
        val from = branch.trim().ifEmpty { repository.branch }
        val zip = File(folder, "repository.zip")
        connections.github.zip(repository.name, from, zip, DOWNLOAD_LIMIT) { progress((it.toFloat() / DOWNLOAD_LIMIT).coerceAtMost(1f)) }
        unpack(repository.name.substringAfter('/'), zip, "Imported from GitHub") { id ->
            val files = projects.folder(id).files
            val known = files.list().mapNotNull { entry -> files.find(entry.path)?.let { entry.path to GitHub.blobId(it) } }.toMap()
            keep(id) { it.copy(github = PushTarget(repository.name, from, known)) }
        }
    }

    /** A zip from Drive as a new project. */
    suspend fun bringIn(file: DriveFile, progress: (Float) -> Unit = {}): Outcome = inFolder { folder ->
        val zip = File(folder, "project.zip")
        connections.drive.download(file, zip, DOWNLOAD_LIMIT) { progress(share(it, file.size)) }
        unpack(file.name.substringBeforeLast('.'), zip, "Imported from Google Drive") {}
    }

    private fun unpack(name: String, zip: File, version: String, then: (String) -> Unit): Outcome {
        val project = projects.create(name, null, null, null, ProjectKind.CODE)
        try {
            val folder = projects.folder(project.id)
            val result = zip.inputStream().use { ProjectZip.import(it, folder.files) }
            if (PreviewServer.entryPage(folder.files.list().map { it.path }) != null) projects.update(project.id) { it.copy(kind = ProjectKind.WEB) }
            folder.versions.save(version)
            then(project.id)
            val skipped = if (result.skipped.isEmpty()) "" else " ${result.skipped.size} with names this app cannot use were left out."
            return Outcome("Brought in ${result.imported} files.$skipped", projectId = project.id)
        } catch (e: Exception) {
            projects.delete(project.id)
            throw e
        }
    }

    /** Puts a file from Drive into the project at [path], or under its own name. */
    suspend fun bringInto(projectId: String, file: DriveFile, path: String? = null, progress: (Float) -> Unit = {}): Outcome = inFolder { folder ->
        val files = projects.folder(projectId).files
        val copy = File(folder, "file")
        val name = connections.drive.download(file, copy, files.limits.file) { progress(share(it, file.size)) }
        val target = ProjectPath.normalise(path?.takeIf { it.isNotBlank() } ?: name.replace(Regex("[\\u0000-\\u001f\\u007f<>:\"|?*\\\\/]"), "-").trim(' ', '.').takeLast(100))
        copy.inputStream().use { files.write(target, it) }
        Outcome("$target is in the project.", projectId = projectId)
    }

    /** Saves the project as a zip in the app's own folder in Drive; the next time as a new version of it. */
    suspend fun saveToDrive(projectId: String, progress: (Float) -> Unit = {}): Outcome = inFolder { folder ->
        val project = projects.get(projectId) ?: throw FileRuleException("This project was deleted.")
        val files = projects.folder(projectId).files
        if (files.list().isEmpty()) throw FileRuleException("There are no files to save yet.")
        val zip = File(folder, "project.zip")
        zip.outputStream().use { ProjectZip.export(files, it) }
        val media = Media(zip, project.name.replace('/', '-').take(100) + ".zip", "application/zip")
        val drive = connections.drive
        val saved = try {
            links(projectId).driveFile?.let { drive.save(media, null, replace = it, progress = progress) }
        } catch (e: ServiceException) {
            // Deleted in Drive since.
            if (e.problem == Problem.NOT_FOUND) null else throw e
        } ?: drive.save(media, drive.folder(connections.appName), progress = progress)
        keep(projectId) { it.copy(driveFile = saved.id) }
        Outcome("Saved to the folder ${connections.appName} in your Drive.", saved.link)
    }

    /** Saves one file of the project in the same folder. */
    suspend fun saveToDrive(projectId: String, path: String): Outcome = withContext(Dispatchers.IO) {
        val file = projects.folder(projectId).files.find(path) ?: throw FileRuleException("There is no file $path.")
        val drive = connections.drive
        val saved = drive.save(Media(file, path.substringAfterLast('/'), PreviewServer.mimeOf(path).substringBefore(';')), drive.folder(connections.appName))
        Outcome("Saved $path to the folder ${connections.appName} in Drive.", saved.link)
    }

    private fun share(done: Long, size: Long?): Float = if (size == null || size <= 0) 0f else (done.toFloat() / size).coerceIn(0f, 1f)

    private suspend fun <T> inFolder(work: suspend (File) -> T): T = withContext(Dispatchers.IO) {
        val folder = File(cache, "connect/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            work(folder)
        } finally {
            folder.deleteRecursively()
        }
    }

    private companion object {
        /** Packed, so less than what a project may hold unpacked. */
        const val DOWNLOAD_LIMIT = 100_000_000L
    }
}
