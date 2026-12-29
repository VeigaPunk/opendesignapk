package com.opdapk

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.network.NetworkClient
import coil3.network.NetworkFetcher
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import coil3.request.crossfade
import coil3.toBitmap
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import opd.phone.Recording
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image

/**
 * Thumbnails travel the same pinned, redirect-free client as every API call. It is looked up for each one:
 * a new pairing brings a new pin.
 */
internal fun pictures(context: PlatformContext, client: () -> OkHttpClient?): ImageLoader {
    val unpaired by lazy { OkHttpClient() }
    return ImageLoader.Builder(context)
        .components {
            add(NetworkFetcher.Factory(networkClient = { Pinned { client() ?: unpaired } }))
            add(firstFrames)
        }
        .crossfade(true)
        .build()
}

private class Pinned(private val client: () -> OkHttpClient) : NetworkClient {
    override suspend fun <T> executeRequest(request: NetworkRequest, block: suspend (NetworkResponse) -> T): T = coroutineScope {
        val ask = Request.Builder().url(request.url).method(request.method, null)
        request.headers.asMap().forEach { (name, values) -> values.forEach { ask.addHeader(name, it) } }
        val call = client().newCall(ask.build())
        // A picture that has scrolled away is not waited for.
        val watch = launch { try { awaitCancellation() } finally { call.cancel() } }
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    val headers = NetworkHeaders.Builder().apply { response.headers.forEach { (name, value) -> add(name, value) } }.build()
                    block(NetworkResponse(code = response.code, headers = headers, body = NetworkResponseBody(response.body.source()), delegate = response))
                }
            }
        } finally {
            watch.cancel()
        }
    }
}

/** A film stands for itself with its first picture. */
private val firstFrames = Decoder.Factory { result, _, _ ->
    val mime = result.mimeType
    if (mime == null || !mime.startsWith("video/")) return@Factory null
    Decoder {
        withContext(Dispatchers.IO) {
            result.source.use { source ->
                val frame = Recording.read(File(source.file().toString()), mime) { it.still(640) } ?: error("This video has no picture to show.")
                DecodeResult(Bitmap.makeFromImage(Image.makeFromEncoded(frame)).apply { setImmutable() }.asImage(), isSampled = true)
            }
        }
    }
}
