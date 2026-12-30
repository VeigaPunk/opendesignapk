package com.opdcode.ui.workspace

import android.content.Context
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectZip
import com.opdcode.run.ProjectSession
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import opd.jvm.*
import opd.phone.Pickers

/** The ways a project leaves the app. Every one of them starts with a tap of the person. */
class Sharing(
    private val context: Context, private val session: ProjectSession, name: String, private val scope: CoroutineScope, private val say: (String) -> Unit,
) {
    val zipName: String = name.replace(Regex("""[^\p{L}\p{N} ._-]"""), "").trim(' ', '.').take(60).ifEmpty { "project" } + ".zip"

    /** Lets the person choose a place in Files for the finished zip. */
    val pickPlace: (String) -> Unit = { name -> make(name, { file -> Pickers.save(file) { if (it) say("Saved") } }, ::zip) }

    fun shareZip() = make(zipName, { Pickers.share(it) }, ::zip)

    fun shareFile(path: String) = make(path.substringAfterLast('/'), { Pickers.share(it) }) { it.writeBytes(session.files.read(path)) }

    private fun zip(file: File) = file.outputStream().use { ProjectZip.export(session.files, it) }

    private fun make(name: String, then: (File) -> Unit, write: (File) -> Unit) {
        scope.launch {
            val (problem, file) = withContext(Dispatchers.IO) {
                mutex.withLock {
                    val folder = File(context.cacheDir, "shared/${UUID.randomUUID()}")
                    try {
                        // Each share gets its own folder so an earlier share still open is not pulled away.
                        forgetOldShared()
                        folder.mkdirs()
                        val target = File(folder, name)
                        write(target)
                        null to target
                    } catch (e: IOException) {
                        folder.deleteRecursively()
                        "That did not work: ${e.message}" to null
                    } catch (e: FileRuleException) {
                        folder.deleteRecursively()
                        (e.message ?: "That did not work.") to null
                    }
                }
            }
            if (file != null) then(file) else say(problem ?: "That did not work.")
        }
    }

    private fun forgetOldShared() {
        val oldest = System.currentTimeMillis() - SHARE_KEEP_MS
        File(context.cacheDir, "shared").listFiles().orEmpty()
            .filter { it.isDirectory && it.lastModified() < oldest }
            .forEach { it.deleteRecursively() }
    }

    private companion object {
        const val SHARE_KEEP_MS = 10 * 60 * 1000L
        val mutex = Mutex()
    }
}
