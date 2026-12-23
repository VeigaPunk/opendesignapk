package com.opdcode.ui.workspace

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectZip
import com.opdcode.engine.preview.PreviewServer
import com.opdcode.run.ProjectSession
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The ways a project leaves the app. Every one of them starts with a tap of the person. */
class Sharing(
    private val context: Context, private val session: ProjectSession, name: String, private val scope: CoroutineScope, private val say: (String) -> Unit,
) {
    val zipName: String = name.replace(Regex("""[^\p{L}\p{N} ._-]"""), "").trim(' ', '.').take(60).ifEmpty { "project" } + ".zip"

    /** Opens the system's file picker; set by the screen that owns it. */
    var pickPlace: (String) -> Unit = {}

    fun saveZip(to: Uri) = work("Saved") {
        val out = context.contentResolver.openOutputStream(to, "wt") ?: throw IOException("the place could not be opened")
        out.use { ProjectZip.export(session.files, it) }
    }

    fun shareZip() = share(zipName, "application/zip") { file -> file.outputStream().use { ProjectZip.export(session.files, it) } }

    fun shareFile(path: String) = share(path.substringAfterLast('/'), PreviewServer.mimeOf(path)) { it.writeBytes(session.files.read(path)) }

    private fun share(name: String, type: String, write: (File) -> Unit) {
        val folder = File(context.cacheDir, "shared")
        val file = File(folder, name)
        work(null, then = {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(name, uri)
            try {
                context.startActivity(Intent.createChooser(send, null))
            } catch (e: ActivityNotFoundException) {
                say("No app on this phone can take it")
            }
        }) {
            // Copies of earlier shares are not needed again.
            folder.deleteRecursively()
            folder.mkdirs()
            write(file)
        }
    }

    private fun work(done: String?, then: () -> Unit = {}, action: () -> Unit) {
        scope.launch {
            val problem = withContext(Dispatchers.IO) {
                try {
                    action()
                    null
                } catch (e: IOException) {
                    "That did not work: ${e.message}"
                } catch (e: FileRuleException) {
                    e.message
                } catch (e: SecurityException) {
                    "That place cannot be written to"
                }
            }
            if (problem == null) then()
            (problem ?: done)?.let(say)
        }
    }
}
