package com.opdcode.data

import com.opdcode.engine.agent.ChatLog
import com.opdcode.engine.agent.ImageRef
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.files.ProjectFiles
import com.opdcode.engine.files.Versions
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable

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
    val kind: ProjectKind = ProjectKind.WEB,
)

/** Everything one project keeps on disk. */
class ProjectFolder(private val folder: File) {
    val files = ProjectFiles(File(folder, "files"))
    val versions = Versions(File(folder, "versions"), files)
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
        root.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { read(it) }.sortedByDescending { it.updated },
    )
    private val folders = HashMap<String, ProjectFolder>()

    /** Most recently changed first. */
    val projects: StateFlow<List<Project>> = state.asStateFlow()

    fun get(id: String): Project? = state.value.firstOrNull { it.id == id }

    @Synchronized
    fun folder(id: String): ProjectFolder = folders.getOrPut(id) { ProjectFolder(File(root, id)) }

    @Synchronized
    fun create(name: String, designSystem: String?, template: String?, model: ModelRef?, kind: ProjectKind = ProjectKind.WEB): Project {
        val now = System.currentTimeMillis()
        // Short and lower case, because it becomes part of the preview's host name.
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val project = Project(id, name.trim().take(80).ifEmpty { "New project" }, now, now, designSystem, template, model, kind = kind)
        store(project)
        return project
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

    private fun store(project: Project) {
        file(File(root, project.id)).write(project)
        state.value = (state.value.filter { it.id != project.id } + project).sortedByDescending { it.updated }
    }

    private fun read(folder: File): Project? =
        file(folder).read()?.takeIf { it.id == folder.name }

    private fun file(folder: File) = JsonFile(File(folder, "project.json"), Project.serializer().nullable) { null }
}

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
