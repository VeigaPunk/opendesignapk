@file:OptIn(ExperimentalForeignApi::class)

package opd.phone

import java.io.IOException
import kotlin.concurrent.Volatile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import platform.AVFoundation.AVAssetResourceLoader
import platform.AVFoundation.AVAssetResourceLoaderDelegateProtocol
import platform.AVFoundation.AVAssetResourceLoadingRequest
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.Foundation.NSURLErrorCannotOpenFile
import platform.Foundation.NSURLErrorDomain
import platform.UniformTypeIdentifiers.UTType
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create

/**
 * Fetches what a player asks for through [client]. The player gets an address of a scheme that nobody
 * else answers for, so that it has to ask here for every byte.
 */
class MediaLoader(private val client: OkHttpClient, private val headers: Map<String, String>, private val address: String, private val mime: String?) : NSObject(), AVAssetResourceLoaderDelegateProtocol {
    val url: NSURL = NSURL(string = "opdmedia://media/" + java.util.UUID.randomUUID())
    val queue = dispatch_queue_create("opd.media", null)

    /** Why the bytes did not come, in words for the person. */
    @Volatile
    var problem: String? = null
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val calls = mutableMapOf<AVAssetResourceLoadingRequest, Call>()

    @ObjCSignatureOverride
    override fun resourceLoader(resourceLoader: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource: AVAssetResourceLoadingRequest): Boolean {
        val asked = shouldWaitForLoadingOfRequestedResource
        val data = asked.dataRequest
        val from = data?.requestedOffset ?: 0
        val to = if (data == null) 1L else if (data.requestsAllDataToEndOfResource) null else from + data.requestedLength - 1
        val request = Request.Builder().url(address).header("Range", "bytes=$from-${to ?: ""}").apply { headers.forEach { (name, value) -> header(name, value) } }.build()
        val call = client.newCall(request)
        opd.jvm.synchronized(calls) { calls[asked] = call }
        scope.launch {
            try {
                serve(asked, call, from, to)
                dispatch_async(queue) { if (!asked.cancelled) asked.finishLoading() }
            } catch (e: Exception) {
                if (e is IOException && !call.isCanceled()) problem = e.message
                dispatch_async(queue) { if (!asked.cancelled) asked.finishLoadingWithError(NSError(NSURLErrorDomain, NSURLErrorCannotOpenFile, null)) }
            } finally {
                opd.jvm.synchronized(calls) { calls -= asked }
            }
        }
        return true
    }

    @ObjCSignatureOverride
    override fun resourceLoader(resourceLoader: AVAssetResourceLoader, didCancelLoadingRequest: AVAssetResourceLoadingRequest) {
        opd.jvm.synchronized(calls) { calls.remove(didCancelLoadingRequest) }?.cancel()
    }

    private fun serve(asked: AVAssetResourceLoadingRequest, call: Call, from: Long, to: Long?) = call.execute().use { response ->
        if (!response.isSuccessful) throw IOException("The file could not be read (${response.code}).")
        val partial = response.code == 206
        val length = response.body.contentLength()
        val total = if (partial) response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() else length.takeIf { it >= 0 }
        asked.contentInformationRequest?.let { info ->
            val type = (response.header("Content-Type") ?: mime)?.substringBefore(';')?.trim()?.takeIf { it != "application/octet-stream" } ?: mime
            info.contentType = type?.let { UTType.typeWithMIMEType(it) }?.identifier
            total?.let { info.contentLength = it }
            info.byteRangeAccessSupported = partial
        }
        val data = asked.dataRequest ?: return@use
        val input = response.body.byteStream()
        if (!partial && from > 0) input.skip(from)
        var left = if (to == null) Long.MAX_VALUE else to - from + 1
        val buffer = ByteArray(128 * 1024)
        while (left > 0 && !asked.cancelled) {
            val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (count < 0) break
            left -= count
            data.respondWithData((if (count == buffer.size) buffer else buffer.copyOf(count)).toData())
        }
    }

    fun close() {
        opd.jvm.synchronized(calls) { calls.values.toList().also { calls.clear() } }.forEach { it.cancel() }
        scope.cancel()
    }
}
