package com.opdapk.core.connect

import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody

/** A file or folder in Drive. */
class DriveFile(val id: String, val name: String, val mime: String, val size: Long?, val changed: String?, val link: String?) {
    val isFolder: Boolean get() = mime == Drive.FOLDER

    /** A Google document has no bytes of its own and comes down as another format. */
    val isGoogleDocument: Boolean get() = mime.startsWith("application/vnd.google-apps.") && !isFolder
}

class DrivePage(val files: List<DriveFile>, val next: String?)

/** Google Drive's REST interface: look around, bring a file in, save a file. */
class Drive(http: OkHttpClient, private val token: suspend () -> String) {
    private var current = ""
    private val api = Caller(http, "Google Drive") { listOf(current) }

    private suspend fun auth(): Map<String, String> {
        current = token()
        return bearer(current)
    }

    /** Whose Drive it is. */
    suspend fun owner(): String {
        val user = api.json("GET", "$API/about?fields=user(displayName,emailAddress)", "the look at your account", auth()).obj("user")
        return user?.string("emailAddress") ?: user?.string("displayName") ?: "Google Drive"
    }

    /** What is in [folder], or everywhere what has [words] in its name or text; the newest first. */
    suspend fun list(words: String = "", folder: String? = null, page: String? = null): DrivePage {
        val query = buildList {
            add("trashed = false")
            if (words.isNotBlank()) add("(name contains '${quoted(words)}' or fullText contains '${quoted(words)}')") else add("'${quoted(folder ?: "root")}' in parents")
        }.joinToString(" and ")
        // Google refuses an order of its own for a search in the text.
        val order = if (words.isBlank()) "folder,modifiedTime desc" else null
        val answer = api.json(
            "GET",
            address("$API/files", "q" to query, "orderBy" to order, "pageSize" to "50", "pageToken" to page, "fields" to "nextPageToken,files($FIELDS)", "supportsAllDrives" to "true", "includeItemsFromAllDrives" to "true"),
            "the look at your files", auth(),
        )
        return DrivePage(answer.objects("files").map(::file), answer.string("nextPageToken"))
    }

    suspend fun file(id: String): DriveFile =
        file(api.json("GET", address("$API/files/${segment(id)}", "fields" to FIELDS, "supportsAllDrives" to "true"), "the look at the file", auth()))

    private fun file(row: JsonObject) = DriveFile(
        row.string("id").orEmpty(), row.string("name").orEmpty(), row.string("mimeType").orEmpty(), row.string("size")?.toLongOrNull(), row.string("modifiedTime"), row.string("webViewLink"),
    )

    /** Saves [file] in [target] and gives the name it should have, with the ending of the format it came in. */
    suspend fun download(file: DriveFile, target: File, limit: Long, progress: (Long) -> Unit = {}): String {
        val url = "$API/files/${segment(file.id)}"
        if (!file.isGoogleDocument) {
            if (file.size != null && file.size > limit) throw invalid("${file.name} is larger than ${sizeText(limit)}, which is as much as this app takes.")
            api.download(address(url, "alt" to "media", "supportsAllDrives" to "true"), "the download of ${file.name}", auth(), target, limit, progress)
            return file.name
        }
        val (mime, ending) = EXPORTS[file.mime] ?: throw invalid("${file.name} is of a kind that Google does not give out as a file.")
        api.download(address("$url/export", "mimeType" to mime), "the download of ${file.name}", auth(), target, limit, progress)
        return if (file.name.endsWith(ending, ignoreCase = true)) file.name else file.name + ending
    }

    /**
     * The app's own folder in Drive, made when it is not there yet. The mark can only be seen by this app,
     * so a folder of the same name that somebody else made is never mistaken for it.
     */
    suspend fun folder(name: String): String {
        val query = "appProperties has { key='opd' and value='${quoted(name)}' } and mimeType = '$FOLDER' and trashed = false"
        val found = api.json("GET", address("$API/files", "q" to query, "fields" to "files(id)", "pageSize" to "1"), "the look for the folder", auth())
        found.objects("files").firstOrNull()?.string("id")?.let { return it }
        val made = api.json("POST", "$API/files?fields=id", "the new folder", auth(), buildJsonObject {
            put("name", name)
            put("mimeType", FOLDER)
            putJsonObject("appProperties") { put("opd", name) }
        })
        return made.string("id") ?: throw ServiceException(Problem.FAILED, "Google Drive answered without the folder's ID.")
    }

    /**
     * Saves [media] in [folder], or as a new version of [replace]. Large files go in pieces, and a piece
     * whose connection breaks is sent again from where Drive has the file.
     */
    suspend fun save(media: Media, folder: String?, replace: String? = null, progress: (Float) -> Unit = {}): DriveFile {
        val size = media.size
        val about = buildJsonObject {
            put("name", media.name)
            if (replace == null && folder != null) put("parents", buildJsonArray { add(JsonPrimitive(folder)) })
            // A new version of a file in the bin would stay in there unseen.
            if (replace != null) put("trashed", false)
        }
        val url = if (replace == null) "$UPLOAD/files" else "$UPLOAD/files/${segment(replace)}"
        val opened = api.call(
            if (replace == null) "POST" else "PATCH", address(url, "uploadType" to "resumable", "fields" to FIELDS), "the start of the upload",
            auth() + mapOf("X-Upload-Content-Type" to media.mime, "X-Upload-Content-Length" to "$size"), about.toString().toRequestBody("application/json; charset=utf-8".toMediaType()),
        )
        val session = api.trusted(opened.header("Location"), "googleapis.com")
        var at = 0L
        var broken = 0
        while (true) {
            val last = minOf(at + PIECE, size) - 1
            val reply = try {
                if (size == 0L || at >= size) {
                    api.call("PUT", session, "the upload", mapOf("Content-Range" to "bytes */$size"), ok = ::fine)
                } else {
                    api.call(
                        "PUT", session, "the upload", mapOf("Content-Range" to "bytes $at-$last/$size"),
                        PartOfFile(media.file, media.mime, at, last - at + 1) { progress((it.toDouble() / size).toFloat()) }, ::fine,
                    )
                }
            } catch (e: ServiceException) {
                if (e.problem != Problem.OFFLINE || ++broken > 3) throw e
                delay(2_000L * broken)
                api.call("PUT", session, "the upload", mapOf("Content-Range" to "bytes */$size"), ok = ::fine)
            }
            if (reply.status != MORE) return file(reply.json())
            at = reply.header("Range")?.substringAfterLast('-')?.trim()?.toLongOrNull()?.plus(1) ?: 0
        }
    }

    private fun fine(status: Int) = status in 200..299 || status == MORE

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
        private const val FIELDS = "id,name,mimeType,size,modifiedTime,webViewLink"
        private const val MORE = 308
        private const val PIECE = 8L * 1024 * 1024

        /** The format each kind of Google document comes down in. */
        private val EXPORTS = mapOf(
            "application/vnd.google-apps.document" to ("text/markdown" to ".md"),
            "application/vnd.google-apps.spreadsheet" to ("text/csv" to ".csv"),
            "application/vnd.google-apps.presentation" to ("application/pdf" to ".pdf"),
            "application/vnd.google-apps.drawing" to ("image/png" to ".png"),
            "application/vnd.google-apps.script" to ("application/vnd.google-apps.script+json" to ".json"),
        )

        /** Text inside the quotes of a Drive search. */
        internal fun quoted(text: String): String = text.replace("\\", "\\\\").replace("'", "\\'")
    }
}
