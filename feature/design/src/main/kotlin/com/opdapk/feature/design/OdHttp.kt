package com.opdapk.feature.design

import com.opdapk.core.model.ErrorEnvelope
import com.opdapk.core.model.OpdJson
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream

/**
 * The Open Design calls that are not JSON documents: the raw ZIP import and the HTML bodies a
 * WebView must not fetch with a bearer. Both travel over the paired client's pinned,
 * redirect-free connection and carry the device token, and both cap what they read.
 */
internal object OdHttp {

    /** One HTML preview document; the gateway itself answers well below this. */
    const val MAX_HTML_BYTES = 4L * 1024 * 1024

    /** The import limit the gateway enforces on a Claude Design ZIP. */
    const val MAX_ZIP_BYTES = 100L * 1024 * 1024

    private const val BUFFER = 16 * 1024

    /** `GET /v1/od/{path}` as text. Throws [GatewayException] for any non-2xx answer. */
    suspend fun getText(api: GatewayApi, path: String, maxBytes: Long = MAX_HTML_BYTES): String =
        textAt(api, api.odUrl(path), maxBytes)

    /**
     * `GET /v1/od/{path}?{query}` as text.
     *
     * The client builds a URL from `/` segments, so a `?` inside [path] would be encoded into the
     * path and never reach the gateway as a query. Callers that need a query pass it here as an
     * already-encoded `name=value&…` string.
     */
    suspend fun getTextQuery(
        api: GatewayApi,
        path: String,
        query: String,
        maxBytes: Long = MAX_HTML_BYTES,
    ): String = textAt(api, api.odUrl(path) + "?" + query, maxBytes)

    private suspend fun textAt(api: GatewayApi, url: String, maxBytes: Long): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.5")
                .apply { api.authHeaders().forEach { (name, value) -> header(name, value) } }
                .build()
            api.httpClient().newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw failure(response.code, response)
                readCapped(response.body.byteStream(), maxBytes).decodeToString()
            }
        }

    /**
     * `POST /v1/od/{path}?{query}` with no body, for the few writes whose project scope travels
     * in the query string (a live-artifact refresh). [api.odPost] takes no query, and the client
     * builds a path from `/` segments, so the query has to be attached to the URL here.
     */
    suspend fun postQuery(api: GatewayApi, path: String, query: Map<String, String>): JsonElement =
        withContext(Dispatchers.IO) {
            val url = api.odUrl(path) + query.entries.joinToString("&", prefix = "?") { (name, value) ->
                java.net.URLEncoder.encode(name, "UTF-8") + "=" + java.net.URLEncoder.encode(value, "UTF-8")
            }
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .apply { api.authHeaders().forEach { (name, value) -> header(name, value) } }
                .post(ByteArray(0).toRequestBody(null))
                .build()
            api.httpClient().newCall(request).execute().use { response ->
                val text = readCapped(response.body.byteStream(), MAX_HTML_BYTES).decodeToString()
                if (!response.isSuccessful) throw failure(response.code, response, text)
                if (text.isBlank()) kotlinx.serialization.json.JsonNull
                else runCatching { OpdJson.parseToJsonElement(text) }.getOrElse {
                    throw GatewayException.transport(
                        GatewayException.BAD_RESPONSE,
                        "The gateway returned an answer this app could not read.",
                        retryable = false,
                    )
                }
            }
        }

    /** `POST /v1/od/{path}` with raw bytes and an explicit content type. */
    suspend fun postBytes(
        api: GatewayApi,
        path: String,
        bytes: ByteArray,
        contentType: String,
    ): JsonElement = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(api.odUrl(path))
            .header("Accept", "application/json")
            .apply { api.authHeaders().forEach { (name, value) -> header(name, value) } }
            .post(bytes.toRequestBody(contentType.toMediaType()))
            .build()
        api.httpClient().newCall(request).execute().use { response ->
            val text = readCapped(response.body.byteStream(), MAX_HTML_BYTES).decodeToString()
            if (!response.isSuccessful) throw failure(response.code, response, text)
            if (text.isBlank()) JsonElement.serializer().let { kotlinx.serialization.json.JsonNull }
            else runCatching { OpdJson.parseToJsonElement(text) }.getOrElse {
                throw GatewayException.transport(
                    GatewayException.BAD_RESPONSE,
                    "The gateway returned an answer this app could not read.",
                    retryable = false,
                )
            }
        }
    }

    private fun failure(code: Int, response: okhttp3.Response, text: String? = null): GatewayException {
        val body = text ?: runCatching {
            response.body.byteStream().use { readCapped(it, 64 * 1024) }.decodeToString()
        }.getOrNull()
        val envelope = body
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { OpdJson.decodeFromString<ErrorEnvelope>(it) }.getOrNull() }
        return if (envelope != null) {
            GatewayException.fromErrorBody(envelope.error, code)
        } else {
            GatewayException.http(code, "The gateway answered HTTP $code.")
        }
    }

    private fun readCapped(input: java.io.InputStream, cap: Long): ByteArray {
        val out = ByteArrayOutputStream(BUFFER)
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > cap) {
                throw GatewayException.transport(
                    GatewayException.PAYLOAD_TOO_LARGE,
                    "That answer is larger than this app can load.",
                    retryable = false,
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
