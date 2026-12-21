package com.opdapk.feature.library

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import com.opdapk.core.model.Asset
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.streamingClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

private const val DOWNLOAD_BUFFER_BYTES = 64 * 1024

/**
 * Copies an asset's bytes into the device's Downloads collection through the authenticated,
 * streaming client. [onProgress] gets 0..1 while the total size is known, and null otherwise.
 * Returns the name the file was saved under.
 *
 * Bytes go through a cache file in 64 KiB chunks, so a multi-gigabyte video never sits in memory.
 * The gateway's own `AssetContent` reader caps a body at 64 MiB, which is why this uses the raw
 * streaming client instead.
 */
internal suspend fun downloadAssetToDevice(
    context: Context,
    api: GatewayApi,
    asset: Asset,
    onProgress: (Float?) -> Unit,
): Result<String> = withContext(Dispatchers.IO) {
    try {
        val request = Request.Builder()
            .url(api.assetContentUrl(asset.id))
            .apply { api.authHeaders().forEach { (name, value) -> header(name, value) } }
            .build()
        api.streamingClient().newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val reason = response.message.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                return@withContext Result.failure(
                    GatewayException.http(
                        response.code,
                        "The gateway could not send the file$reason.",
                    ),
                )
            }
            val total = response.body.contentLength()
            val directory = File(context.cacheDir, "shared").apply { mkdirs() }
            val cacheFile = File.createTempFile("asset-", ".download", directory)
            try {
                response.body.byteStream().use { input ->
                    FileOutputStream(cacheFile).use { output ->
                        val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                        var bytesRead = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            bytesRead += count
                            onProgress(
                                if (total > 0L) {
                                    (bytesRead.toDouble() / total).coerceIn(0.0, 1.0).toFloat()
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
                val displayName = uniqueDownloadName(context, sanitisedDownloadName(asset))
                try {
                    publishToDownloads(context, cacheFile, displayName, asset.mime)
                } catch (e: IOException) {
                    return@withContext Result.failure(
                        GatewayException.transport(
                            GatewayException.UNREACHABLE,
                            "The file was downloaded but could not be saved to Downloads.",
                            cause = e,
                        ),
                    )
                }
                onProgress(1f)
                Result.success(displayName)
            } finally {
                cacheFile.delete()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: GatewayException) {
        Result.failure(e)
    } catch (e: IOException) {
        Result.failure(
            GatewayException.transport(
                GatewayException.UNREACHABLE,
                "The download stopped before the file was complete.",
                cause = e,
            ),
        )
    } catch (e: Exception) {
        Result.failure(
            GatewayException.transport(
                GatewayException.UNREACHABLE,
                "The download could not be completed.",
                cause = e,
            ),
        )
    }
}

/**
 * A safe stored name: separators become underscores, control characters disappear, and an empty
 * result falls back to "download". The gateway's `content-disposition` is not used; the device
 * decides what the Downloads entry is called.
 */
private fun sanitisedDownloadName(asset: Asset): String {
    val raw = asset.name.ifBlank { "download" }
    val cleaned = buildString(raw.length) {
        raw.forEach { character ->
            when {
                character == '/' || character == '\\' -> append('_')
                character.isISOControl() -> Unit
                else -> append(character)
            }
        }
    }.trim()
    return when {
        cleaned.isEmpty() -> "download"
        cleaned.all { it == '.' } -> "download"
        else -> cleaned
    }
}

/**
 * Appends " (1)", " (2)", … before the extension until no Downloads entry carries the name.
 * The probe runs before the insert, so the published file keeps the name it was shown.
 */
private fun uniqueDownloadName(context: Context, name: String): String {
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val extension = if (dot > 0) name.substring(dot) else ""
    var candidate = name
    var index = 1
    while (downloadNameExists(context, candidate)) {
        candidate = "$base ($index)$extension"
        index += 1
    }
    return candidate
}

private fun downloadNameExists(context: Context, displayName: String): Boolean {
    val projection = arrayOf(MediaStore.Downloads._ID)
    val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ?"
    return context.contentResolver
        .query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            arrayOf(displayName),
            null,
        )
        ?.use { cursor -> cursor.moveToFirst() }
        ?: false
}

/**
 * Writes [file] into the Downloads collection, keeping the row pending until every byte is
 * there; a failure removes the row so no truncated entry is left behind. Returns after the row
 * is no longer pending.
 */
private fun publishToDownloads(context: Context, file: File, displayName: String, mime: String) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, displayName)
        put(
            MediaStore.Downloads.MIME_TYPE,
            mime.takeIf { it.isNotBlank() } ?: "application/octet-stream",
        )
        put(MediaStore.Downloads.IS_PENDING, 1)
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("The Downloads collection refused the file.")
    try {
        val output = resolver.openOutputStream(uri)
            ?: throw IOException("The Downloads collection refused the file.")
        output.use { destination ->
            file.inputStream().use { source ->
                val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                while (true) {
                    val count = source.read(buffer)
                    if (count < 0) break
                    destination.write(buffer, 0, count)
                }
            }
        }
        val done = ContentValues().apply {
            put(MediaStore.Downloads.IS_PENDING, 0)
        }
        resolver.update(uri, done, null, null)
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
}
