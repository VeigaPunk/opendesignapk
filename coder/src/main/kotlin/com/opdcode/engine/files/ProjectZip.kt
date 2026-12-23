package com.opdcode.engine.files

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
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
                zip.putNextEntry(ZipEntry(entry.path).apply { time = entry.modified })
                zip.write(files.read(entry.path))
                zip.closeEntry()
            }
        }
    }

    /**
     * Unpacks [input] into [files]. Unsafe or unwanted entries are skipped and named; passing a size or
     * count limit stops the import, because the rest of such an archive cannot be trusted either.
     */
    fun import(input: InputStream, files: ProjectFiles): ImportResult {
        val unpacked = LinkedHashMap<String, ByteArray>()
        val skipped = mutableListOf<String>()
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
                    val bytes = zip.readLimited(files.limits.file) ?: throw FileRuleException("$path in this zip is larger than ${files.limits.file / (1024 * 1024)} MB.")
                    total += bytes.size
                    if (total > files.limits.project) throw FileRuleException("This zip unpacks to more than ${files.limits.project / (1024 * 1024)} MB.")
                    if (unpacked.size >= files.limits.count) throw FileRuleException("A project can hold ${files.limits.count} files.")
                    unpacked[path] = bytes
                }
            }
        } catch (e: ZipException) {
            throw FileRuleException("This zip is damaged and could not be read.")
        } catch (e: IllegalArgumentException) {
            throw FileRuleException("This zip uses file names that could not be read.")
        }
        if (unpacked.isEmpty()) throw FileRuleException("There are no usable files in this zip.")
        val top = commonFolder(unpacked.keys)
        unpacked.forEach { (path, bytes) -> files.write(path.removePrefix(top), bytes) }
        return ImportResult(unpacked.size, skipped)
    }

    /** `site/index.html, site/a.css` is one folder that was zipped, so its own name is dropped. */
    private fun commonFolder(paths: Set<String>): String {
        val first = paths.first().substringBefore('/', "")
        return if (first.isNotEmpty() && paths.all { it.startsWith("$first/") }) "$first/" else ""
    }

    private fun InputStream.readLimited(limit: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = read(buffer)
            if (count < 0) return out.toByteArray()
            if (out.size() + count > limit) return null
            out.write(buffer, 0, count)
        }
    }
}
