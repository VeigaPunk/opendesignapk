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

    companion object {
        /** Both map a path to the hash of its content. */
        fun between(before: Map<String, String>, after: Map<String, String>) = VersionChange(
            added = after.keys.filter { it !in before },
            changed = after.filter { (path, hash) -> before[path].let { it != null && it != hash } }.keys.toList(),
            removed = before.keys.filter { it !in after },
        )
    }
}

/**
 * Snapshots of a project, stored by content so an unchanged file costs nothing. The newest version is
 * always the last saved state; undo restores the one before it and records that as a new version, so
 * nothing is ever lost by going back.
 */
class Versions(private val folder: File, private val files: ProjectFiles, private val keep: Int = 60) {
    private val blobs = File(folder, "content")
    private val index = File(folder, "versions.json")
    private val unreadable = File(folder, "versions.json.unreadable")
    private val start = File(folder, "base.json")

    @Synchronized
    fun list(): List<Version> {
        if (!index.exists()) return emptyList()
        return try {
            AppJson.decodeFromString<List<Version>>(index.readText())
        } catch (e: Exception) {
            // Kept in place and copied, never renamed away: a missing index would look empty to the next save.
            runCatching { index.copyTo(unreadable, overwrite = true) }
            throw FileRuleException("The saved versions could not be read. A copy is in versions.json.unreadable, and new versions still save.")
        }
    }

    /** Saves the current files under [label], or returns null when nothing changed since the last time. */
    @Synchronized
    fun save(label: String, time: Long = System.currentTimeMillis()): Version? {
        var readable = true
        val all = try {
            list()
        } catch (e: FileRuleException) {
            readable = false
            emptyList()
        }
        val now = files.list().associate { it.path to store(files.read(it.path)) }
        if (readable && now == (all.lastOrNull()?.files ?: emptyMap<String, String>())) return null
        // The chat still names versions of an unreadable list, so the new ones never take their numbers.
        val last = all.lastOrNull()?.id ?: if (readable) 0 else time
        val version = Version(last + 1, time, label, now)
        write((all + version).takeLast(keep), prune = readable)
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

    fun changes(version: Version): VersionChange = VersionChange.between(list().lastOrNull { it.id < version.id }?.files.orEmpty(), version.files)

    /**
     * What a worktree started from, path to hash, or null for files that are no worktree. A merge needs the content
     * of every one of them, so unlike a version it is never thrown away.
     */
    @Synchronized
    fun base(): Map<String, String>? {
        if (!start.isFile) return null
        return try {
            AppJson.decodeFromString<Map<String, String>>(start.readText())
        } catch (e: IllegalArgumentException) {
            throw FileRuleException("The start of this thread could not be read.")
        }
    }

    /** Stores the content of [from] as it is now and gives its hashes, for [setBase]. */
    @Synchronized
    fun snapshot(from: ProjectFiles): Map<String, String> = from.list().associate { it.path to store(from.read(it.path)) }

    /** Makes a [snapshot] what this worktree started from. */
    @Synchronized
    fun setBase(files: Map<String, String>) {
        folder.mkdirs()
        val temp = File(folder, "base.json.part")
        temp.writeText(AppJson.encodeToString(files))
        if (!temp.renameTo(start)) {
            temp.delete()
            throw FileRuleException("The start of this thread could not be saved.")
        }
    }

    /** The stored content with [hash]. */
    fun content(hash: String): ByteArray = File(blobs, hash).takeIf { it.isFile }?.readBytes() ?: throw FileRuleException("A stored file is damaged, so nothing was changed.")

    /** Forgets every version and the base. */
    @Synchronized
    fun clear() {
        folder.deleteRecursively()
    }

    /** The version to go back to when the change that made [id] is undone. */
    fun before(id: Long): Long {
        val all = list()
        val at = all.indexOfFirst { it.id == id }
        if (at > 0) return all[at - 1].id
        if (at == 0 && id == 1L) return EMPTY
        throw FileRuleException("The version before that is no longer stored.")
    }

    private fun store(bytes: ByteArray): String {
        val hash = hashOf(bytes)
        val blob = File(blobs, hash)
        if (!blob.isFile || blob.length() != bytes.size.toLong()) {
            blobs.mkdirs()
            val temp = File(blobs, "$hash.part")
            temp.writeBytes(bytes)
            temp.renameTo(blob)
        }
        return hash
    }

    private fun write(versions: List<Version>, prune: Boolean = true) {
        folder.mkdirs()
        val temp = File(folder, "versions.json.part")
        temp.writeText(AppJson.encodeToString(versions))
        if (!temp.renameTo(index)) {
            temp.delete()
            throw FileRuleException("The versions index could not be saved.")
        }
        if (!prune) return
        val used = versions.flatMap { it.files.values }.toMutableSet()
        // Without knowing what a merge needs, nothing is thrown away.
        used += (runCatching { base() }.getOrElse { return }).orEmpty().values
        // What an unreadable list pointed at stays, so its copy can still bring the old versions back.
        if (unreadable.isFile) HASH.findAll(unreadable.readText()).mapTo(used) { it.value }
        blobs.listFiles()?.filter { it.name !in used }?.forEach { it.delete() }
    }

    private companion object {
        const val EMPTY = 0L
        val HASH = Regex("[0-9a-f]{64}")
    }
}

internal fun hashOf(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
