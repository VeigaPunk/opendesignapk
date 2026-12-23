package com.opdapk.core.network.cloud

import com.opdapk.core.model.ErrorBody
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.ErrorEnvelope
import com.opdapk.core.model.OpdJson
import com.opdapk.core.network.GatewayException
import java.io.File
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import okio.source

/**
 * Serves the phone's own files to the image loader, the player and downloads, which all take an
 * address and an OkHttp client. The address is on a reserved name that no network resolves, and the
 * client answers every request itself: nothing asked of it can leave the phone, whatever the address.
 */
internal class LocalAssets(private val store: CloudStore) : Interceptor {

    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(this).build()

    fun contentUrl(id: String): String = "$BASE/assets/$id/content"

    fun thumbnailUrl(id: String): String = "$BASE/assets/$id/thumbnail"

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.pathSegments
        if (request.url.host != HOST || path.size != 3 || path[0] != "assets") return needsGateway(request)
        val id = path[1]
        val asset = store.asset(id) ?: return notFound(request)
        val still = if (path[2] == "thumbnail") store.thumbnailFile(id) else null
        val file = still ?: store.contentFile(id) ?: return notFound(request)
        return serve(request, file, if (still != null) "image/jpeg" else asset.mime)
    }

    private fun serve(request: Request, file: File, mime: String): Response {
        val length = file.length()
        val range = request.header("Range")?.let { RANGE.matchEntire(it.trim()) }
        val from = range?.groupValues?.get(1)?.toLongOrNull()
        val base = answer(request).header("Accept-Ranges", "bytes").header("Content-Type", mime)
        if (range == null || from == null) return base.code(200).message("OK").body(body(file, mime, 0, length)).build()
        if (from >= length) {
            return base.code(416).message("Range Not Satisfiable").header("Content-Range", "bytes */$length")
                .body("".toResponseBody()).build()
        }
        val to = minOf(range.groupValues[2].toLongOrNull() ?: (length - 1), length - 1)
        val count = to - from + 1
        return base.code(206).message("Partial Content")
            .header("Content-Range", "bytes $from-$to/$length")
            .body(body(file, mime, from, count))
            .build()
    }

    private fun body(file: File, mime: String, from: Long, count: Long): ResponseBody {
        val source = file.source().buffer().apply { skip(from) }
        val limited = object : okio.ForwardingSource(source) {
            private var left = count
            override fun read(sink: okio.Buffer, byteCount: Long): Long {
                if (left == 0L) return -1
                val read = super.read(sink, minOf(byteCount, left))
                if (read > 0) left -= read
                return read
            }
        }
        return limited.buffer().asResponseBody(mime.toMediaTypeOrNull(), count)
    }

    private fun notFound(request: Request): Response =
        error(request, 404, ErrorBody(ErrorCodes.NOT_FOUND, "That file is no longer on this phone."))

    /** Every other address belongs to a gateway feature: the same answer its typed calls give. */
    private fun needsGateway(request: Request): Response {
        val reason = GatewayException.needsGateway()
        return error(request, reason.httpStatus, ErrorBody(reason.code, reason.message))
    }

    private fun error(request: Request, status: Int, body: ErrorBody): Response = answer(request)
        .code(status)
        .message("Error")
        .body(OpdJson.encodeToString(ErrorEnvelope.serializer(), ErrorEnvelope(body)).toResponseBody("application/json".toMediaType()))
        .build()

    private fun answer(request: Request) = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)

    companion object {
        /** `.invalid` is reserved (RFC 2606): no name server ever answers for it. */
        private const val HOST = "phone.invalid"
        const val BASE = "https://$HOST"
        private val RANGE = Regex("""bytes=(\d+)-(\d*)""")
    }
}
