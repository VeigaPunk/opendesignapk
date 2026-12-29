package com.opdapk.core.network

import android.content.Context
import android.net.Uri
import java.io.InputStream

/** A file that a picker, or another app, handed over. The pickers copy what they hand over into the app. */
class UriUploadSource private constructor(
    private val context: Context,
    private val uri: Uri,
    override val fileName: String,
    override val mimeType: String,
    override val sizeBytes: Long,
) : UploadSource {

    override fun openStream(): InputStream = try {
        context.contentResolver.openInputStream(uri) ?: throw UploadSourceException("That file could not be read.")
    } catch (e: UploadSourceException) {
        throw e
    } catch (e: Exception) {
        throw UploadSourceException("That file could not be read.", e)
    }

    companion object {
        fun from(context: Context, uri: Uri, fallbackName: String = "upload"): UriUploadSource {
            val resolver = context.contentResolver
            return UriUploadSource(
                context = context,
                uri = uri,
                fileName = uri.lastPathSegment ?: fallbackName,
                mimeType = resolver.getType(uri) ?: "application/octet-stream",
                sizeBytes = resolver.openAssetFileDescriptor(uri, "r")?.length ?: -1L,
            )
        }
    }
}
