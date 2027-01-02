package com.opdcode.data

import com.opdapk.core.connect.PushTarget
import com.opdcode.engine.agent.ChatLog
import com.opdcode.engine.agent.ImageRef
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectFiles
import com.opdcode.engine.files.Versions
import com.opdcode.engine.files.Worktree
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable

/** How a thread stands, as its project lists it. */
@Serializable
enum class ThreadState {
    /** A run is going on. Found at the start of the app it means that the run was cut off. */
    WORKING,

    /** It has a question, or hit something only the person can settle. */
    WAITING,

    /** It is done and has changes nobody has merged yet. */
    READY,

    /** Its changes are in a pull request. */
    LANDING,
    IDLE,
    RESOLVED,
}

/** What makes a project a thread: a chat of another project that works on a copy of its files, on a branch. */
@Serializable
data class ThreadInfo(
    val parent: String,
    val branch: String,
    val state: ThreadState = ThreadState.IDLE,
    /** How many files differ from where the branch started. */
    val changed: Int = 0,
    /** One line on how it ended. */
    val note: String = "",
    val pull: String? = null,
    /** Which files the pull request has; once the thread changes more, it is ready for a look again. */
    val pulled: String? = null,
    /** True while it has files of its own. They go when it is merged and come back, up to date, with the next message. */
    val worktree: Boolean = true,
)

@Serializable
data class Project(
    val id: String,
    val name: String,
    val created: Long,
    val updated: Long,
    val designSystem: String? = null,
    val template: String? = null,
    val model: ModelRef? = null,
    /** Pages of this project may load anything over https, not only the short list of script hosts. */
    val allowNetwork: Boolean = false,
    /** The person blocked the network for this project, which also holds while everything is allowed. */
    val blockNetwork: Boolean = false,
    val kind: ProjectKind = ProjectKind.WEB,
    val pinned: Boolean = false,
    /** When the picture of the project's page was taken, or null when there is none yet. */
    val cover: Long? = null,
    /** The source of this app itself, which the model can build and offer as an update. */
    val own: Boolean = false,
    /** Set when this is a thread of another project. */
    val thread: ThreadInfo? = null,
    /** What new threads of this project work with; null for the project's own [model]. */
    val threadModel: ModelRef? = null,
) {
    fun mayUseNetwork(settings: Settings): Boolean = allowNetwork || (settings.allowEverything && !blockNetwork)
}

/** Where a project was sent or came from, so that the next time goes to the same place. */
@Serializable
data class ProjectLinks(val github: PushTarget? = null, val driveFile: String? = null)

/** Everything one project keeps on disk. */
class ProjectFolder(private val folder: File) {
    val files = ProjectFiles(File(folder, "files"))
    val links = JsonFile(File(folder, "links.json"), ProjectLinks.serializer()) { ProjectLinks() }
    val versions = Versions(File(folder, "versions"), files)
    val worktree = Worktree(files, versions)
    /** A picture of the start page, taken from the preview. */
    val cover = File(folder, "cover.jpg")
    private val images = File(folder, "images")
    private val chat = JsonFile(File(folder, "chat.json"), ChatLog.serializer()) { ChatLog() }

    fun readChat(): ChatLog = chat.read()
    fun writeChat(log: ChatLog) = chat.write(log)

    fun addImage(jpeg: ByteArray): ImageRef {
        val name = MessageDigest.getInstance("SHA-256").digest(jpeg).joinToString("") { "%02x".format(it) }.take(32) + ".jpg"
        images.mkdirs()
        File(images, name).takeIf { !it.isFile }?.writeBytes(jpeg)
        return ImageRef(name, "image/jpeg")
    }

    fun image(ref: ImageRef): File? = File(images, File(ref.name).name).takeIf { it.isFile }

    fun deleteImages() {
        images.deleteRecursively()
    }
}

class ProjectStore(private val root: File) {
    private val state = MutableStateFlow(
        root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(TRASH_PREFIX) }.mapNotNull { read(it) }.sortedWith(ORDER),
    )
    private val folders = HashMap<String, ProjectFolder>()

    /** Pinned projects first, then the most recently changed. Threads are among them; [Project.thread] tells them apart. */
    val projects: StateFlow<List<Project>> = state.asStateFlow()

    fun get(id: String): Project? = state.value.firstOrNull { it.id == id }

    /** The threads of a project, the newest first. */
    fun threads(id: String): List<Project> = state.value.threadsOf(id)

    @Synchronized
    fun folder(id: String): ProjectFolder = folders.getOrPut(id) { ProjectFolder(File(root, id)) }

    @Synchronized
    fun create(name: String, designSystem: String?, template: String?, model: ModelRef?, kind: ProjectKind = ProjectKind.WEB, thread: ThreadInfo? = null): Project {
        val now = System.currentTimeMillis()
        // Short and lower case, because it becomes part of the preview's host name.
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val project = Project(id, name.trim().take(80).ifEmpty { if (kind == ProjectKind.CHAT) "New chat" else "New project" }, now, now, designSystem, template, model, kind = kind, thread = thread)
        store(project)
        return project
    }

    /** A copy with the same files and choices. The chat and the old versions stay with the original. */
    @Synchronized
    fun duplicate(id: String): Project? {
        val old = get(id) ?: return null
        val copy = create("${old.name.take(75)} copy", old.designSystem, old.template, old.model, old.kind)
        val from = folder(id)
        val to = folder(copy.id)
        from.files.list().forEach { to.files.write(it.path, from.files.read(it.path)) }
        try {
            to.versions.save("Copied from ${old.name}")
        } catch (e: FileRuleException) {
            // The copied files stand on their own if the first version could not be kept.
        } catch (e: IOException) {
            // Same when the phone is full.
        }
        val pictured = old.cover != null && from.cover.isFile && runCatching { from.cover.copyTo(to.cover, overwrite = true) }.isSuccess
        // Network access was allowed for one project, so its copy asks again.
        update(copy.id) { it.copy(cover = old.cover.takeIf { pictured }) }
        return get(copy.id)
    }

    /** Keeps [jpeg] as the project's picture. */
    @Synchronized
    fun setCover(id: String, jpeg: ByteArray) {
        if (get(id) == null) return
        folder(id).cover.writeBytes(jpeg)
        update(id) { it.copy(cover = System.currentTimeMillis()) }
    }

    @Synchronized
    fun update(id: String, change: (Project) -> Project) {
        val old = get(id) ?: return
        val next = change(old)
        if (next != old) store(next)
    }

    fun touch(id: String) = update(id) { it.copy(updated = System.currentTimeMillis()) }

    @Synchronized
    fun delete(id: String) {
        folders.remove(id)
        state.value = state.value.filter { it.id != id }
        File(root, id).deleteRecursively()
    }

    /** Takes [id] out of the list at once and moves its folder aside, so its files can be deleted off the main thread. */
    @Synchronized
    fun forget(id: String): File? {
        folders.remove(id)
        state.value = state.value.filter { it.id != id }
        val folder = File(root, id)
        if (!folder.exists()) return null
        val trash = File(root, "$TRASH_PREFIX$id")
        if (trash.exists()) trash.deleteRecursively()
        return if (folder.renameTo(trash)) trash else folder
    }

    /** Removes folders moved aside by [forget] that the app did not live to delete. */
    fun removeTrash() {
        root.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith(TRASH_PREFIX) }.forEach { it.deleteRecursively() }
    }

    private fun store(project: Project) {
        file(File(root, project.id)).write(project)
        state.value = (state.value.filter { it.id != project.id } + project).sortedWith(ORDER)
    }

    private fun read(folder: File): Project? =
        file(folder).read()?.takeIf { it.id == folder.name }

    private fun file(folder: File) = JsonFile(File(folder, "project.json"), Project.serializer().nullable) { null }

    private companion object {
        const val TRASH_PREFIX = ".trash-"
        val ORDER = compareByDescending<Project> { it.pinned }.thenByDescending { it.updated }
    }
}

fun List<Project>.threadsOf(id: String): List<Project> = filter { it.thread?.parent == id }.sortedByDescending { it.created }

/** A project name from the first words of a request. */
fun projectName(request: String): String {
    val words = request.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().split(Regex("\\s+"))
    val name = StringBuilder()
    for (word in words) {
        if (name.length + word.length > 36 && name.isNotEmpty()) break
        if (name.isNotEmpty()) name.append(' ')
        name.append(word)
    }
    return name.toString().take(60).trimEnd('.', ',', ':', ';').replaceFirstChar { it.uppercase() }
}
