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
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The ways a project leaves the app. Every one of them starts with a tap of the person. */
class Sharing(
    private val context: Context, private val session: ProjectSession, name: String, private val scope: CoroutineScope, private val say: (String) -> Unit,
) {
    val zipName: String = name.replace(Regex("""[^\p{L}\p{N} ._-]"""), "").trim(' ', '.').take(60).ifEmpty { "project" } + ".zip"

    /** Opens the system's file picker; set by the screen that owns it. */
    var pickPlace: (String) -> Unit = {}

    /** The zip is finished before the chosen file is touched, so a failure never destroys an earlier backup. */
    fun saveZip(to: Uri) = work("Saved") { folder ->
        val zip = File(folder, zipName)
        zip.outputStream().use { ProjectZip.export(session.files, it) }
        val out = context.contentResolver.openOutputStream(to, "wt") ?: throw IOException("the place could not be opened")
        out.use { sink -> zip.inputStream().use { it.copyTo(sink) } }
    }

    fun shareZip() = share(zipName, "application/zip") { file -> file.outputStream().use { ProjectZip.export(session.files, it) } }

    fun shareFile(path: String) = share(path.substringAfterLast('/'), PreviewServer.mimeOf(path)) { it.writeBytes(session.files.read(path)) }

    private fun share(name: String, type: String, write: (File) -> Unit) = work(null, then = { folder ->
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(folder, name))
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(name, uri)
        try {
            context.startActivity(Intent.createChooser(send, null))
        } catch (e: ActivityNotFoundException) {
            say("No app on this phone can take it")
        }
    }) { folder -> write(File(folder, name)) }

    /** Runs [action] with a folder of its own, so an earlier share that is still open keeps its file. */
    private fun work(done: String?, then: (File) -> Unit = {}, action: (File) -> Unit) {
        scope.launch {
            val folder = File(context.cacheDir, "shared/${UUID.randomUUID()}")
            val problem = withContext(Dispatchers.IO) {
                mutex.withLock {
                    try {
                        forgetOldShared()
                        folder.mkdirs()
                        action(folder)
                        null
                    } catch (e: IOException) {
                        "That did not work: ${e.message}"
                    } catch (e: FileRuleException) {
                        e.message
                    } catch (e: SecurityException) {
                        "That place cannot be written to"
                    } finally {
                        if (done != null) folder.deleteRecursively()
                    }
                }
            }
            if (problem == null) then(folder)
            (problem ?: done)?.let(say)
        }
    }

    /** Drops the copies of earlier shares, except the last minutes' for a share that is still open. */
    private fun forgetOldShared() {
        val oldest = System.currentTimeMillis() - SHARE_KEEP_MS
        File(context.cacheDir, "shared").listFiles().orEmpty().filter { it.lastModified() < oldest }.forEach { it.deleteRecursively() }
    }

    private companion object {
        const val SHARE_KEEP_MS = 10 * 60 * 1000L
        val mutex = Mutex()
    }
}
