package com.opdcode.engine.files

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class FileEntry(val path: String, val size: Long, val modified: Long)

/** Limits that keep one project inside what a phone can hold, show and export. */
data class FileLimits(
    val file: Long = 10L * 1024 * 1024,
    val project: Long = 100L * 1024 * 1024,
    val count: Int = 1_000,
)

/**
 * The files of one project, below [root]. Every read and write goes through [ProjectPath] and then
 * checks the real location, so neither `..` nor a symbolic link can reach the app's other data.
 */
class ProjectFiles(internal val root: File, val limits: FileLimits = FileLimits()) {
    init {
        root.mkdirs()
    }

    private val realRoot: File = root.canonicalFile

    /** Every file, folders first within a level and then by name, the way the tree shows them. */
    fun list(): List<FileEntry> = root.walkTopDown()
        .onEnter { !Files.isSymbolicLink(it.toPath()) || it == root }
        .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) && !it.name.endsWith(TEMP_SUFFIX) }
        .map { FileEntry(it.relativeTo(root).invariantSeparatorsPath, it.length(), it.lastModified()) }
        .sortedWith(TREE_ORDER)
        .toList()

    fun exists(path: String): Boolean = runCatching { locate(path).isFile }.getOrDefault(false)

    /** The file behind [path] for reading, or null when there is none. */
    fun find(path: String): File? = runCatching { locate(path) }.getOrNull()?.takeIf { it.isFile }

    fun read(path: String): ByteArray = existing(path).readBytes()

    fun readText(path: String): String {
        val file = existing(path)
        if (!ProjectPath.isText(path)) throw FileRuleException("$path is not a text file (${file.length()} bytes).")
        return file.readText()
    }

    fun write(path: String, text: String) = write(path, text.toByteArray())

    fun write(path: String, bytes: ByteArray) = store(path, bytes.size.toLong()) { it.writeBytes(bytes) }

    /** Copies [input] in, refusing it as soon as it passes the limit instead of trusting a stated size. */
    fun write(path: String, input: InputStream) = store(path, 0) { file ->
        file.outputStream().use { out ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > limits.file) throw tooLarge(path)
                out.write(buffer, 0, count)
            }
        }
    }

    fun delete(path: String) {
        val file = existing(path)
        if (!file.delete()) throw FileRuleException("$path could not be deleted.")
        pruneEmptyFolders(file.parentFile)
    }

    fun rename(from: String, to: String) {
        val source = existing(from)
        val target = locate(to)
        if (target.exists() && target != source) throw FileRuleException("$to already exists. Delete it first or pick another name.")
        target.parentFile?.mkdirs()
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        pruneEmptyFolders(source.parentFile)
    }

    private fun store(path: String, size: Long, fill: (File) -> Unit) {
        val file = locate(path)
        if (size > limits.file) throw tooLarge(path)
        if (file.isDirectory) throw FileRuleException("$path is a folder.")
        val others = list().filter { it.path != file.relativeTo(realRoot).invariantSeparatorsPath }
        if (others.size >= limits.count) throw FileRuleException("A project can hold ${limits.count} files.")
        val parent = file.parentFile ?: realRoot
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw FileRuleException("$path cannot be created: part of the path is already a file.")
        }
        val temp = File(parent, file.name.take(40) + TEMP_SUFFIX)
        try {
            fill(temp)
            if (others.sumOf { it.size } + temp.length() > limits.project) {
                throw FileRuleException("The project would pass ${limits.project / MEGABYTE} MB. Remove some files first.")
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }

    private fun tooLarge(path: String) = FileRuleException("$path is larger than ${limits.file / MEGABYTE} MB.")

    private fun existing(path: String): File {
        val file = locate(path)
        if (file.isFile) return file
        val near = list().firstOrNull { it.path.substringAfterLast('/') == path.substringAfterLast('/') }?.path
        throw FileRuleException("There is no file $path." + near?.let { " Did you mean $it?" }.orEmpty())
    }

    private fun locate(path: String): File {
        val file = File(realRoot, ProjectPath.normalise(path))
        val real = file.canonicalFile
        if (real != file || !real.path.startsWith(realRoot.path + File.separator)) {
            throw FileRuleException("$path leads outside the project.")
        }
        return file
    }

    private fun pruneEmptyFolders(from: File?) {
        var folder = from
        while (folder != null && folder != realRoot && folder.list()?.isEmpty() == true) {
            folder.delete()
            folder = folder.parentFile
        }
    }

    private companion object {
        const val TEMP_SUFFIX = ".opd-part"
        const val MEGABYTE = 1024L * 1024
        val TREE_ORDER = Comparator<FileEntry> { a, b -> compareInTree(a.path, b.path) }
    }
}

/** Folders before files at every level, then by name. */
internal fun compareInTree(a: String, b: String): Int {
    val left = a.split('/')
    val right = b.split('/')
    for (level in 0 until minOf(left.size, right.size)) {
        val leftIsFile = level == left.lastIndex
        val rightIsFile = level == right.lastIndex
        if (leftIsFile != rightIsFile) return if (leftIsFile) 1 else -1
        val byName = left[level].compareTo(right[level], ignoreCase = true).takeIf { it != 0 } ?: left[level].compareTo(right[level])
        if (byName != 0) return byName
    }
    return left.size - right.size
}
