package com.opdapk.core.connect

import com.opdapk.core.model.parseObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * The client for the connected services. It follows no redirect, because that could carry a token to
 * another host, and repeats nothing by itself: only the code above knows what may be sent twice.
 */
fun serviceClient(): OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(120, TimeUnit.SECONDS)
    .writeTimeout(120, TimeUnit.SECONDS)
    .build()

/** An answer, read completely. */
class Reply(val status: Int, val headers: Headers, val bytes: ByteArray) {
    val text: String get() = bytes.decodeToString()

    /** The body as an object; an empty one when it is something else. */
    fun json(): JsonObject = runCatching { parseObject(text) }.getOrDefault(JsonObject(emptyMap()))

    fun header(name: String): String? = headers[name]
}

/**
 * Requests to one service, called [name] in every message. [secrets] are taken out of whatever the
 * service says, before anybody reads it.
 */
class Caller(private val client: OkHttpClient, val name: String, private val secrets: () -> List<String> = { emptyList() }) {

    /** One request. A status that [ok] refuses comes back as a [ServiceException] that says [what] failed. */
    suspend fun call(
        method: String,
        url: String,
        what: String,
        headers: Map<String, String> = emptyMap(),
        body: RequestBody? = null,
        ok: (Int) -> Boolean = { it in 200..299 },
    ): Reply {
        val request = request(method, url, headers, body)
        val reply = withContext(Dispatchers.IO) {
            try {
                client.newCall(request).await().use { response ->
                    val source = response.body.source()
                    // An answer that is larger than any documented one is cut off instead of filling the memory.
                    source.request(MAX_ANSWER)
                    Reply(response.code, response.headers, source.readByteArray(minOf(source.buffer.size, MAX_ANSWER)))
                }
            } catch (e: IOException) {
                throw offline(what, e)
            }
        }
        if (!ok(reply.status)) throw refusal(reply, what)
        return reply
    }

    suspend fun json(
        method: String,
        url: String,
        what: String,
        headers: Map<String, String> = emptyMap(),
        body: JsonElement? = null,
        ok: (Int) -> Boolean = { it in 200..299 },
    ): JsonObject = call(method, url, what, headers, body?.toString()?.toRequestBody(JSON), ok).json()

    /** Streams an answer into [target], at most [limit] bytes. Follows redirects without the [headers]. */
    suspend fun download(url: String, what: String, headers: Map<String, String>, target: File, limit: Long, progress: (Long) -> Unit = {}) {
        var address = url
        var sending = headers
        repeat(MAX_HOPS) {
            val next = withContext(Dispatchers.IO) {
                try {
                    client.newCall(request("GET", address, sending, null)).await().use { response ->
                        if (response.isRedirect) {
                            response.header("Location")?.let { address.toHttpUrl().resolve(it) }?.toString()
                        } else {
                            if (!response.isSuccessful) {
                                val source = response.body.source().also { it.request(MAX_ANSWER) }
                                throw refusal(Reply(response.code, response.headers, source.readByteArray(minOf(source.buffer.size, MAX_ANSWER))), what)
                            }
                            save(response, target, limit, progress)
                            null
                        }
                    }
                } catch (e: IOException) {
                    throw offline(what, e)
                }
            } ?: return
            address = next
            sending = emptyMap()
        }
        throw ServiceException(Problem.FAILED, "$name kept sending $what somewhere else.")
    }

    private suspend fun save(response: Response, target: File, limit: Long, progress: (Long) -> Unit) = withContext(Dispatchers.IO) {
        target.parentFile?.mkdirs()
        var done = 0L
        try {
            FileOutputStream(target).use { out ->
                val input = response.body.byteStream()
                val buffer = ByteArray(BLOCK)
                while (true) {
                    ensureActive()
                    val count = input.read(buffer, 0, buffer.size)
                    if (count < 0) break
                    done += count
                    if (done > limit) throw invalid("The file is larger than ${sizeText(limit)}, which is as much as this app takes.")
                    out.write(buffer, 0, count)
                    progress(done)
                }
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    private fun request(method: String, url: String, headers: Map<String, String>, body: RequestBody?): Request {
        val address = url.toHttpUrlOrNull()
        if (address == null || !address.isHttps) throw ServiceException(Problem.FAILED, "$name gave an address that is not secure, so nothing was sent.", sent = false)
        val sending = body ?: if (method in NEEDS_BODY) ByteArray(0).toRequestBody() else null
        return try {
            Request.Builder().url(address).apply { headers.forEach { (key, value) -> header(key, value) } }.method(method, sending).build()
        } catch (_: IllegalArgumentException) {
            // OkHttp refuses a header with a character that does not belong there; its message may quote it.
            throw ServiceException(Problem.SIGNED_OUT, "The saved $name sign-in contains characters that do not belong there. Sign in again.", sent = false)
        }
    }

    private fun offline(what: String, e: IOException): ServiceException {
        val unsent = e is UnknownHostException || e is ConnectException || e is NoRouteToHostException || e is SSLException
        val reason = if (e is SSLException) "$name could not be reached safely" else "The connection to $name broke off"
        return ServiceException(Problem.OFFLINE, "$reason during $what. Check the connection and try again.", sent = !unsent)
    }

    /** Turns an answer into words, with the service's own reason when it gives one. */
    fun refusal(reply: Reply, what: String): ServiceException {
        val reason = reasonIn(reply.jsonElement())?.let(::clean)
        val said = if (reason.isNullOrBlank()) "" else " $name says: $reason"
        val status = reply.status
        // Google calls a used-up allowance forbidden.
        if (status == 403 && reason != null && QUOTA.containsMatchIn(reason)) return ServiceException(Problem.LIMITED, "$name takes no more for now.$said", status)
        return when (status) {
            401 -> ServiceException(Problem.SIGNED_OUT, "$name did not accept the sign-in during $what. Sign in again.$said", status)
            403 -> ServiceException(Problem.FORBIDDEN, "$name does not allow $what with this account.$said", status)
            404 -> ServiceException(Problem.NOT_FOUND, "$name found nothing there during $what.$said", status)
            409 -> ServiceException(Problem.CONFLICT, "$name reports a conflict during $what.$said", status)
            429 -> ServiceException(Problem.LIMITED, "$name asks for a pause before $what. Try again later.$said", status)
            in 500..599 -> ServiceException(Problem.FAILED, "$name has a problem of its own during $what (HTTP $status). Try again later.$said", status)
            else -> ServiceException(Problem.FAILED, "$name refused $what (HTTP $status).$said", status)
        }
    }

    fun clean(text: String): String {
        var out = text
        secrets().filter { it.length >= 6 }.forEach { out = out.replace(it, "…") }
        return if (out.length > 300) out.take(300) + "…" else out
    }

    /** An upload address the service handed out, refused unless it stays with the service. */
    fun trusted(url: String?, vararg domains: String): String {
        val host = url?.toHttpUrlOrNull()?.takeIf { it.isHttps }?.host.orEmpty()
        if (domains.none { host == it || host.endsWith(".$it") }) {
            throw ServiceException(Problem.FAILED, "$name gave an upload address outside its own servers, so nothing was sent there.")
        }
        return url!!
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val QUOTA = Regex("quota|rate limit|too many", RegexOption.IGNORE_CASE)
        val NEEDS_BODY = setOf("POST", "PUT", "PATCH")
        const val MAX_ANSWER = 16L * 1024 * 1024
        const val MAX_HOPS = 4
        const val BLOCK = 64 * 1024
    }
}

private fun Reply.jsonElement(): JsonElement? = runCatching { com.opdapk.core.model.OpdJson.parseToJsonElement(text) }.getOrNull()

/** The readable reason in the shapes these services use for an error. */
private fun reasonIn(payload: JsonElement?): String? = when (payload) {
    is JsonArray -> payload.firstOrNull()?.let(::reasonIn)
    is JsonObject -> {
        val found = listOf("detail", "description", "developer_message", "message", "error_description", "error").firstNotNullOfOrNull { key ->
            when (val value = payload[key]) {
                is JsonObject -> reasonIn(value)
                is JsonPrimitive -> value.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
                else -> null
            }
        }
        val more = payload["errors"]?.let(::reasonIn)
        if (found != null && more != null && more != found) "$found ($more)" else found ?: more
    }
    else -> null
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (waiting.isActive) waiting.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (waiting.isActive) waiting.resume(response) else response.close()
        }
    })
}

/** [fields] the way a web form sends them. */
internal fun form(vararg fields: Pair<String, String?>): RequestBody =
    fields.mapNotNull { (key, value) -> value?.let { "${escaped(key)}=${escaped(it)}" } }.joinToString("&")
        .toRequestBody("application/x-www-form-urlencoded".toMediaType())

private fun escaped(text: String): String = URLEncoder.encode(text, "UTF-8")

/** [url] with [query] added, every part escaped. */
internal fun address(url: String, vararg query: Pair<String, String?>): String {
    val builder: HttpUrl.Builder = url.toHttpUrl().newBuilder()
    query.forEach { (key, value) -> if (value != null) builder.addQueryParameter(key, value) }
    return builder.build().toString()
}

/** One piece of a path, escaped, so that a name with a slash or a question mark stays one piece. */
internal fun segment(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

internal fun bearer(token: String): Map<String, String> = mapOf("Authorization" to "Bearer $token")

internal fun sizeText(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "${(bytes / 100_000_000) / 10.0} GB"
    bytes >= 1_000_000 -> "${bytes / 1_000_000} MB"
    bytes >= 1_000 -> "${bytes / 1_000} KB"
    else -> "$bytes bytes"
}
