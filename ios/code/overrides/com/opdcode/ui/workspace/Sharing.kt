package com.opdcode.ui.workspace

import android.content.Context
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectZip
import com.opdcode.run.ProjectSession
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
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
        val folder = File(context.cacheDir, "shared")
        val file = File(folder, name)
        scope.launch {
            val problem = withContext(Dispatchers.IO) {
                try {
                    // Copies of earlier shares are not needed again.
                    folder.deleteRecursively()
                    folder.mkdirs()
                    write(file)
                    null
                } catch (e: IOException) {
                    "That did not work: ${e.message}"
                } catch (e: FileRuleException) {
                    e.message
                }
            }
            if (problem == null) then(file) else say(problem)
        }
    }
}
