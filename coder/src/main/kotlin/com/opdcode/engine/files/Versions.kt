package com.opdcode.engine.files

import com.opdcode.engine.net.AppJson
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable

/** The whole project at one moment. [files] maps each path to the hash of its content. */
@Serializable
data class Version(
    val id: Long,
    val time: Long,
    val label: String,
    val files: Map<String, String>,
)

/** What changed between a version and the one before it. */
data class VersionChange(val added: List<String>, val changed: List<String>, val removed: List<String>) {
    val total: Int get() = added.size + changed.size + removed.size
}

/**
 * Snapshots of a project, stored by content so an unchanged file costs nothing. The newest version is
 * always the last saved state; undo restores the one before it and records that as a new version, so
 * nothing is ever lost by going back.
 */
class Versions(private val folder: File, private val files: ProjectFiles, private val keep: Int = 60) {
    private val blobs = File(folder, "content")
    private val index = File(folder, "versions.json")

    @Synchronized
    fun list(): List<Version> = runCatching { AppJson.decodeFromString<List<Version>>(index.readText()) }.getOrDefault(emptyList())

    /** Saves the current files under [label], or returns null when nothing changed since the last time. */
    @Synchronized
    fun save(label: String, time: Long = System.currentTimeMillis()): Version? {
        val all = list()
        val now = files.list().associate { it.path to store(files.read(it.path)) }
        if (now == (all.lastOrNull()?.files ?: emptyMap<String, String>())) return null
        val version = Version((all.lastOrNull()?.id ?: 0) + 1, time, label, now)
        write((all + version).takeLast(keep))
        return version
    }

    /** Puts the project back to [id], where 0 is the empty project. The state before it stays in the list. */
    @Synchronized
    fun restore(id: Long, time: Long = System.currentTimeMillis()): Version? {
        val target = (listOf(Version(EMPTY, 0, "Empty project", emptyMap())) + list()).firstOrNull { it.id == id }
            ?: throw FileRuleException("That version is no longer stored.")
        save("Before going back", time)
        val contents = target.files.mapValues { (path, hash) ->
            File(blobs, hash).takeIf { it.isFile } ?: throw FileRuleException("$path of that version is damaged, so nothing was changed.")
        }
        files.list().filter { it.path !in contents }.forEach { files.delete(it.path) }
        contents.forEach { (path, blob) -> files.write(path, blob.readBytes()) }
        return save("Back to: ${target.label.removePrefix("Back to: ")}", time)
    }

    fun changes(version: Version): VersionChange {
        val before = list().lastOrNull { it.id < version.id }?.files.orEmpty()
        return VersionChange(
            added = version.files.keys.filter { it !in before },
            changed = version.files.filter { (path, hash) -> before[path].let { it != null && it != hash } }.keys.toList(),
            removed = before.keys.filter { it !in version.files },
        )
    }

    /** The version to go back to when the change that made [id] is undone. */
    fun before(id: Long): Long = list().lastOrNull { it.id < id }?.id ?: EMPTY

    private fun store(bytes: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val blob = File(blobs, hash)
        if (!blob.isFile || blob.length() != bytes.size.toLong()) {
            blobs.mkdirs()
            val temp = File(blobs, "$hash.part")
            temp.writeBytes(bytes)
            temp.renameTo(blob)
        }
        return hash
    }

    private fun write(versions: List<Version>) {
        folder.mkdirs()
        val temp = File(folder, "versions.json.part")
        temp.writeText(AppJson.encodeToString(versions))
        temp.renameTo(index)
        val used = versions.flatMap { it.files.values }.toSet()
        blobs.listFiles()?.filter { it.name !in used }?.forEach { it.delete() }
    }

    private companion object {
        const val EMPTY = 0L
    }
}
