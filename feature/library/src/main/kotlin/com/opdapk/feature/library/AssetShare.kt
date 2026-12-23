package com.opdapk.feature.library

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import com.opdapk.core.model.Asset
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.streamingClient
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/** How long a file handed to another app stays in the cache; that app may read it a while later. */
private const val SHARED_FILE_KEPT_MS = 24 * 60 * 60 * 1000L
private const val MAX_NAME_CHARS = 80

/**
 * Copies [asset] into the app's share folder and opens Android's share sheet for it. The other app
 * gets a read grant for this one file and never a path. Returns what went wrong, or null.
 */
internal suspend fun shareAsset(context: Context, api: GatewayApi, asset: Asset): String? = try {
    val uri = withContext(Dispatchers.IO) {
        val file = copyForSharing(File(context.cacheDir, "shared"), api, asset)
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }
    context.startActivity(shareChooser(context, uri, asset))
    null
} catch (e: CancellationException) {
    throw e
} catch (e: ActivityNotFoundException) {
    "No app on this phone can take this file."
} catch (e: Exception) {
    "The file could not be prepared, so nothing was shared."
}

/** Streams the bytes, so a long video never sits in memory. Each asset has a folder of its own. */
private fun copyForSharing(shared: File, api: GatewayApi, asset: Asset): File {
    val now = System.currentTimeMillis()
    shared.listFiles { file -> file.isDirectory && now - file.lastModified() > SHARED_FILE_KEPT_MS }
        ?.forEach { it.deleteRecursively() }
    val directory = File(shared, safeName(asset.id, "asset"))
    if (!directory.isDirectory && !directory.mkdirs()) throw IOException("The share folder could not be made.")
    val request = Request.Builder()
        .url(api.assetContentUrl(asset.id))
        .apply { api.authHeaders().forEach { (name, value) -> header(name, value) } }
        .build()
    val file = File(directory, sharedFileName(asset))
    api.streamingClient().newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IOException("The file could not be read.")
        response.body.byteStream().use { input -> file.outputStream().use { output -> input.copyTo(output) } }
    }
    return file
}

private fun shareChooser(context: Context, uri: Uri, asset: Asset): Intent {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = asset.mime.substringBefore(';').trim().ifBlank { "application/octet-stream" }
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(asset.name.ifBlank { "Shared file" }, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    // This app takes shared media itself, so the sheet would offer it its own file.
    val own = context.packageManager.queryIntentActivities(send, PackageManager.MATCH_DEFAULT_ONLY)
        .mapNotNull { it.activityInfo }
        .filter { it.packageName == context.packageName }
        .map { ComponentName(it.packageName, it.name) }
    return Intent.createChooser(send, "Share ${asset.name.ifBlank { "this file" }}")
        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, own.toTypedArray())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** The stored name reduced to letters, digits, `.`, `-` and `_`, with the extension of its type. */
internal fun sharedFileName(asset: Asset): String {
    val extension = asset.mime.substringAfter('/', "").substringBefore(';').trim().ifBlank { "bin" }
    val name = safeName(asset.name, "asset")
    return if ('.' in name) name else "$name.${safeName(extension, "bin")}"
}

private fun safeName(text: String, fallback: String): String = text
    .map { if (it.isLetterOrDigit() || it in ".-_") it else '_' }
    .joinToString("")
    .takeLast(MAX_NAME_CHARS)
    .trimStart('.')
    .ifEmpty { fallback }
