package com.opdapk.core.network

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * Where an upload's bytes come from. The client streams [openStream] into the multipart body once;
 * [sizeBytes] lets it send a Content-Length so progress is meaningful (-1 when unknown).
 */
interface UploadSource {
    val fileName: String
    val mimeType: String
    val sizeBytes: Long

    fun openStream(): InputStream
}

/**
 * A local upload source could not be read. It is an [IOException] so OkHttp reports it as a request
 * failure instead of rethrowing it on its dispatcher thread, and the client maps it to
 * [GatewayException.SOURCE_UNREADABLE].
 */
class UploadSourceException(message: String, cause: Throwable? = null) : IOException(message, cause)

class BytesUploadSource(
    private val bytes: ByteArray,
    override val fileName: String,
    override val mimeType: String = "application/octet-stream",
) : UploadSource {
    override val sizeBytes: Long get() = bytes.size.toLong()
    override fun openStream(): InputStream = ByteArrayInputStream(bytes)
}

class FileUploadSource(
    private val file: File,
    override val fileName: String = file.name,
    override val mimeType: String = "application/octet-stream",
) : UploadSource {
    override val sizeBytes: Long get() = file.length()
    override fun openStream(): InputStream = try {
        file.inputStream()
    } catch (e: FileNotFoundException) {
        throw UploadSourceException("That file could not be read.", e)
    }
}

/**
 * A `content://` or `file://` URI picked by the user. The display name and size are resolved once
 * at construction (a content provider may not be queryable later while the app is backgrounded).
 */
class UriUploadSource private constructor(
    private val context: Context,
    private val uri: Uri,
    override val fileName: String,
    override val mimeType: String,
    override val sizeBytes: Long,
) : UploadSource {

    override fun openStream(): InputStream = try {
        context.contentResolver.openInputStream(uri)
            ?: throw UploadSourceException("That file could not be read.")
    } catch (e: UploadSourceException) {
        throw e
    } catch (e: Exception) {
        throw UploadSourceException("That file could not be read.", e)
    }

    companion object {
        fun from(context: Context, uri: Uri, fallbackName: String = "upload"): UriUploadSource {
            val resolver = context.contentResolver
            var name: String? = null
            var size = -1L
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                        }
                    }
            }
            val mime = runCatching { resolver.getType(uri) }.getOrNull() ?: "application/octet-stream"
            return UriUploadSource(
                context = context.applicationContext,
                uri = uri,
                fileName = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: fallbackName,
                mimeType = mime,
                sizeBytes = size,
            )
        }
    }
}
