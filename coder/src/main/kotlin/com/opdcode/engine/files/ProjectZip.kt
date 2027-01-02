package com.opdcode.engine.files

import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ImportResult(val imported: Int, val skipped: List<String>)

/** Reads and writes a project as a zip. An imported archive is untrusted: every name and size is checked. */
object ProjectZip {
    private val IGNORED = setOf("__MACOSX", ".git", "node_modules", ".DS_Store", "Thumbs.db", ".svn", ".idea", ".vscode")

    fun export(files: ProjectFiles, out: OutputStream) {
        ZipOutputStream(out).use { zip ->
            files.list().forEach { entry ->
                val bytes = try {
                    files.read(entry.path)
                } catch (e: FileRuleException) {
                    // Renamed or removed while the archive was being written.
                    return@forEach
                } catch (e: IOException) {
                    return@forEach
                }
                zip.putNextEntry(ZipEntry(entry.path).apply { time = entry.modified })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    /**
     * Unpacks [input] into [files]. Unsafe or unwanted entries are skipped and named; passing a size or
     * count limit stops the import, because the rest of such an archive cannot be trusted either. [keep] gets each
     * path as the archive has it and can leave it out.
     */
    fun import(input: InputStream, files: ProjectFiles, keep: (String) -> Boolean = { true }): ImportResult {
        // Streamed to a folder beside the project's so a large archive never sits in memory as byte arrays,
        // and half-read entries never show up in the project's file list.
        val temp = File(files.root.parentFile ?: files.root, ".opd-import-${UUID.randomUUID()}")
        val paths = LinkedHashSet<String>()
        val skipped = mutableListOf<String>()
        try {
            if (!temp.mkdirs()) throw IOException("A temporary folder for the import could not be made.")
            var total = 0L
            var entries = 0
            try {
                ZipInputStream(BufferedInputStream(input)).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (++entries > files.limits.count * 4) throw FileRuleException("This zip holds too many files.")
                        if (entry.isDirectory) continue
                        if (entry.name.split('/', '\\').any { it in IGNORED }) continue
                        val path = runCatching { ProjectPath.normalise(entry.name) }.getOrNull()
                        if (path == null) {
                            skipped += entry.name.take(80)
                            continue
                        }
                        if (!keep(path)) continue
                        if (path !in paths && paths.size >= files.limits.count) throw FileRuleException("A project can hold ${files.limits.count} files.")
                        val target = File(temp, path)
                        target.parentFile?.mkdirs()
                        var entrySize = 0L
                        target.outputStream().use { out ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                entrySize += count
                                total += count
                                if (entrySize > files.limits.file) {
                                    throw FileRuleException("$path in this zip is larger than ${files.limits.file / (1024 * 1024)} MB.")
                                }
                                if (total > files.limits.project) {
                                    throw FileRuleException("This zip unpacks to more than ${files.limits.project / (1024 * 1024)} MB.")
                                }
                                out.write(buffer, 0, count)
                            }
                        }
                        paths += path
                    }
                }
            } catch (e: ZipException) {
                throw FileRuleException("This zip is damaged and could not be read.")
            } catch (e: IllegalArgumentException) {
                throw FileRuleException("This zip uses file names that could not be read.")
            }
            if (paths.isEmpty()) throw FileRuleException("There are no usable files in this zip.")
            val top = commonFolder(paths)
            paths.forEach { path -> File(temp, path).inputStream().use { source -> files.write(path.removePrefix(top), source) } }
            return ImportResult(paths.size, skipped)
        } finally {
            temp.deleteRecursively()
        }
    }

    /** `site/index.html, site/a.css` is one folder that was zipped, so its own name is dropped. */
    private fun commonFolder(paths: Set<String>): String {
        val first = paths.first().substringBefore('/', "")
        return if (first.isNotEmpty() && paths.all { it.startsWith("$first/") }) "$first/" else ""
    }
}
