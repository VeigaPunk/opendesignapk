package com.opdcode.engine.net

import com.opdcode.engine.protocol.ChatEvent
import com.opdcode.engine.protocol.ChatProtocol
import com.opdcode.engine.protocol.ChatRequest
import com.opdcode.engine.protocol.bearer
import com.opdcode.engine.protocol.errorFromResponse
import com.opdcode.engine.protocol.url
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.provider.ModelPage
import com.opdcode.engine.provider.Target
import com.opdcode.engine.usage.LimitHeaders
import com.opdcode.engine.usage.UsageWindow
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody

/** The one place that talks to providers. Every failure comes out as an [ApiError]. */
class ProviderClient(private val http: OkHttpClient = providerHttpClient()) {

    /** Told what an answer's headers say about the limits of its key. Called on a background thread. */
    @Volatile
    var onLimits: (keyId: String, limits: List<UsageWindow>) -> Unit = { _, _ -> }

    /** Streams one answer. Cancelling the collector closes the connection. */
    fun chat(target: Target, request: ChatRequest): Flow<ChatEvent> = callbackFlow {
        val protocol = ChatProtocol.of(target.protocol)
        val call = http.newCall(protocol.chat(target, request))
        launch(Dispatchers.IO) {
            var ended = false
            fun emit(event: ChatEvent) {
                if (ended) return
                ended = event is ChatEvent.Finished || event is ChatEvent.Failed
                trySendBlocking(event)
            }
            try {
                call.execute().use { response ->
                    target.keyId?.let { id -> LimitHeaders.read(response.headers).takeIf { it.isNotEmpty() }?.let { onLimits(id, it) } }
                    if (!response.isSuccessful) {
                        emit(ChatEvent.Failed(failure(response, target.secret)))
                    } else {
                        val reader = protocol.reader(target)
                        val source = response.body.source()
                        if (response.header("Content-Type").orEmpty().startsWith("application/json")) {
                            reader.read(SseEvent("", source.readUtf8())).forEach(::emit)
                        } else {
                            source.sseEvents().takeWhile { !ended }.forEach { reader.read(it).forEach(::emit) }
                        }
                        reader.close().forEach(::emit)
                    }
                }
            } catch (e: IOException) {
                emit(ChatEvent.Failed(errorFrom(e)))
            }
            close()
        }
        awaitClose { call.cancel() }
    }

    /** Every page of the provider's model list. */
    suspend fun models(target: Target): List<ModelInfo> {
        val protocol = ChatProtocol.of(target.protocol)
        val models = mutableListOf<ModelInfo>()
        var page: String? = null
        for (step in 0 until MAX_PAGES) {
            val body = json(protocol.models(target, page), target)
            val read: ModelPage = protocol.readModels(target, body)
            models += read.models
            page = read.next ?: break
        }
        val unique = models.distinctBy { it.id }
        return if (target.preset.quirks.ollamaDetails) ollamaDetails(target, unique) else unique
    }

    /** Fails when the key is wrong. Some model lists are public, so listing alone proves nothing there. */
    suspend fun checkKey(target: Target) {
        val path = target.preset.quirks.keyCheckPath ?: return
        try {
            json(Request.Builder().url(target.url(path)).bearer(target.secret).build(), target)
        } catch (e: ApiException) {
            // Only a refusal says anything about the key; the path itself may move.
            if (e.error.kind == ErrorKind.KEY_REJECTED || e.error.kind == ErrorKind.FORBIDDEN) throw e
        }
    }

    /** What the provider says this key has used. [path] is absolute on the same server the key belongs to. */
    internal suspend fun account(target: Target, path: String, bearer: Boolean = true, query: Map<String, String> = emptyMap()): JsonElement {
        val url = target.url("").newBuilder().encodedPath(path).apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }.build()
        val request = Request.Builder().url(url).header("Accept", "application/json")
        if (bearer) request.bearer(target.secret) else request.header("Authorization", target.secret)
        return json(request.build(), target)
    }

    private suspend fun ollamaDetails(target: Target, models: List<ModelInfo>): List<ModelInfo> = coroutineScope {
        models.mapIndexed { index, model ->
            async { if (index < MAX_OLLAMA_DETAILS) runCatching { ollamaDetail(target, model) }.getOrDefault(model) else model }
        }.awaitAll()
    }

    private suspend fun ollamaDetail(target: Target, model: ModelInfo): ModelInfo {
        val url = target.url("").newBuilder().encodedPath("/api/show").build()
        val request = Request.Builder().url(url).bearer(target.secret)
            .post(buildJsonObject { put("model", model.id) }.toString().toRequestBody()).build()
        val body = json(request, target)
        val abilities = body.at("capabilities").arr?.mapNotNull { it.text } ?: return model
        val trained = body.at("model_info").obj?.entries?.firstOrNull { it.key.endsWith(".context_length") }?.value.long
        return model.copy(
            contextTokens = trained,
            tools = "tools" in abilities, vision = "vision" in abilities, reasoning = "thinking" in abilities,
            // A model that can only be switched on and off lists true and false here.
            efforts = body.at("thinking", "values").arr?.mapNotNull { it.text?.takeIf { name -> name != "true" && name != "false" } },
        )
    }

    private suspend fun json(request: Request, target: Target): JsonElement =
        parseJson(text(request, target.secret)) ?: throw ApiException(ApiError(ErrorKind.UNEXPECTED, status = 200))

    /** The body of a successful answer. [secret] is what the request carries, to keep it out of an error's words. */
    internal suspend fun text(request: Request, secret: String): String = body(request, secret) { it.body.string() }

    /** The body of a successful answer as it came, or null when it is longer than [limit]. */
    internal suspend fun bytes(request: Request, limit: Long): ByteArray? = body(request, "") {
        val source = it.body.source()
        if (source.request(limit + 1)) null else source.readByteArray()
    }

    private suspend fun <T> body(request: Request, secret: String, read: (Response) -> T): T {
        val response = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw ApiException(errorFrom(e))
        }
        return withContext(Dispatchers.IO) {
            response.use {
                if (!it.isSuccessful) throw ApiException(failure(it, secret))
                try {
                    read(it)
                } catch (e: IOException) {
                    throw ApiException(errorFrom(e))
                }
            }
        }
    }

    private fun failure(response: Response, secret: String): ApiError {
        if (response.isRedirect) {
            val host = response.header("Location")?.let { response.request.url.resolve(it)?.host }
            return ApiError(ErrorKind.REDIRECT, host?.let { "it redirects to $it" }.orEmpty(), response.code)
        }
        val body = runCatching { response.peekBody(MAX_ERROR_BYTES).string() }.getOrDefault("")
        return errorFromResponse(response.code, body, response.header("Retry-After"), secret)
    }

    companion object {
        private const val MAX_PAGES = 20
        private const val MAX_OLLAMA_DETAILS = 40
        private const val MAX_ERROR_BYTES = 64L * 1024

        fun errorFrom(e: IOException): ApiError = when (e) {
            is BlockedAddressException -> ApiError(ErrorKind.BLOCKED_ADDRESS, e.message.orEmpty())
            is UnknownHostException, is ConnectException, is NoRouteToHostException -> ApiError(ErrorKind.OFFLINE)
            is SSLHandshakeException, is SSLPeerUnverifiedException -> ApiError(ErrorKind.INSECURE)
            is InterruptedIOException -> ApiError(ErrorKind.TIMEOUT)
            is SSLException -> ApiError(ErrorKind.BROKEN_STREAM)
            else -> ApiError(ErrorKind.BROKEN_STREAM)
        }
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) =
            continuation.resume(response) { _, value, _ -> value.close() }

        override fun onFailure(call: Call, e: IOException) {
            if (!continuation.isCancelled) continuation.resumeWithException(e)
        }
    })
}
