package java.nio.file

import java.io.File
import java.io.IOException

class Path internal constructor(internal val file: File) {
    fun toFile() = file
    override fun toString() = file.path
}

enum class StandardCopyOption { REPLACE_EXISTING, ATOMIC_MOVE, COPY_ATTRIBUTES }

object Files {
    fun isSymbolicLink(path: Path): Boolean = path.file.isLink

    fun move(from: Path, to: Path, @Suppress("UNUSED_PARAMETER") vararg options: StandardCopyOption): Path {
        if (!from.file.renameTo(to.file)) throw IOException("${from.file.path} could not be moved to ${to.file.path}")
        return to
    }

    fun createSymbolicLink(link: Path, target: Path): Path {
        if (platform.posix.symlink(target.file.path, link.file.path) != 0) throw IOException("${link.file.path} could not be made")
        return link
    }

    fun createTempDirectory(name: String): Path = File.createTempFile(name, "").also { it.delete(); it.mkdirs() }.toPath()
    fun deleteIfExists(path: Path): Boolean = path.file.delete()
    fun size(path: Path): Long = path.file.length()
}
