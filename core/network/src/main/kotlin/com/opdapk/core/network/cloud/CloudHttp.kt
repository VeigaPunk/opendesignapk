package com.opdapk.core.network.cloud

import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.readCapped
import com.opdapk.core.network.readPrefix
import com.opdapk.core.network.readSseFrames
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Every request of the cloud mode. The key is read per call and put in one header of requests to the
 * service itself; signed file addresses are fetched without it, and no redirect is ever followed by
 * the client on its own. Nothing here puts an address or a key into a message.
 */
internal class CloudHttp(
    private val endpoints: CloudEndpoints,
    private val key: () -> String?,
) : java.io.Closeable {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()

    /** The same pool without a whole-call deadline: a long video may take longer than two minutes. */
    private val transfers: OkHttpClient = client.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).build()

    /** Text arrives for as long as it takes, but a model that says nothing for minutes is given up. */
    private val talks: OkHttpClient = transfers.newBuilder().readTimeout(3, TimeUnit.MINUTES).build()

    /** The data of every event of one streamed answer. The request goes out once and is never repeated. */
    fun stream(url: HttpUrl, body: JsonObject): Flow<String> = callbackFlow {
        val call = talks.newCall(
            authorized(url).header("Accept", "text/event-stream").post(body.toString().toRequestBody(JSON)).build(),
        )
        val worker = launch(Dispatchers.IO) {
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw failure(response)
                    readSseFrames(response.body.byteStream(), MAX_EVENT_CHARS) { frame -> trySendBlocking(frame.data).isSuccess }
                }
                close()
            } catch (e: GatewayException) {
                close(e)
            } catch (e: IOException) {
                close(transport(e))
            }
        }
        awaitClose {
            call.cancel()
            worker.cancel()
        }
    }

    suspend fun get(url: HttpUrl): JsonElement = json(authorized(url).get().build())

    suspend fun delete(url: HttpUrl): JsonElement = json(authorized(url).delete().build())

    suspend fun post(url: HttpUrl, body: JsonObject, idempotencyKey: String? = null): JsonElement = json(
        authorized(url)
            .apply { idempotencyKey?.let { header("Idempotency-Key", it) } }
            .post(body.toString().toRequestBody(JSON))
            .build(),
    )

    /** The public catalogue, read without the key. */
    suspend fun catalogue(): JsonElement = json(Request.Builder().url(endpoints.catalogue).get().build())

    /** Puts a reference image at the signed address the service handed out. */
    suspend fun upload(address: String, file: File, mime: String) {
        val request = Request.Builder().url(signed(address)).put(file.asRequestBody(mime.toMediaTypeOrNull())).build()
        withContext(Dispatchers.IO) { execute(transfers, request).use { if (!it.isSuccessful) throw failure(it) } }
    }

    /** Streams a signed address into [target] and returns the declared content type. */
    suspend fun download(address: String, target: File): String? = fetch(Request.Builder().url(signed(address)).build(), target)

    /**
     * Streams a file route of the service into [target]. The route may answer with the bytes or with
     * a redirect to a signed address, which is then fetched without the key.
     */
    suspend fun downloadContent(url: HttpUrl, target: File): String? {
        val request = authorized(url).get().build()
        val location = withContext(Dispatchers.IO) {
            execute(transfers, request).use { response ->
                if (response.code !in REDIRECTS) return@withContext Received(save(response, target))
                val next = response.header("Location")?.let(request.url::resolve)
                    ?: throw badAnswer()
                next
            }
        }
        return when (location) {
            is Received -> location.contentType
            else -> download(location.toString(), target)
        }
    }

    private class Received(val contentType: String?)

    /**
     * Safe on the main thread, where a key is checked and an account is dropped. Closing a pooled
     * TLS connection writes its goodbye to the socket, and Android ends the app when that happens on
     * the main thread, so the pool is emptied on one of the client's own threads.
     */
    override fun close() {
        client.dispatcher.cancelAll()
        client.dispatcher.executorService.execute { client.connectionPool.evictAll() }
    }

    private fun signed(address: String): HttpUrl =
        address.toHttpUrlOrNull()?.takeIf(endpoints::mayFetch) ?: throw badAnswer()

    private fun authorized(url: HttpUrl): Request.Builder {
        check(endpoints.isApi(url)) { "The key only goes to the service itself." }
        val value = key() ?: throw GatewayException(
            code = ErrorCodes.UNAUTHORIZED,
            message = NO_KEY,
            httpStatus = 401,
        )
        return Request.Builder().url(url).header("Authorization", "Bearer $value").header("Accept", "application/json")
    }

    private suspend fun json(request: Request): JsonElement = withContext(Dispatchers.IO) {
        execute(client, request).use { response ->
            if (!response.isSuccessful) throw failure(response)
            val text = try {
                response.readCapped(MAX_JSON_BYTES).decodeToString()
            } catch (e: IOException) {
                throw transport(e)
            }
            if (text.isBlank()) return@use JsonNull
            try {
                OpdJson.parseToJsonElement(text)
            } catch (e: SerializationException) {
                throw badAnswer()
            }
        }
    }

    private suspend fun fetch(request: Request, target: File): String? = withContext(Dispatchers.IO) {
        execute(transfers, request).use { save(it, target) }
    }

    private fun save(response: Response, target: File): String? {
        if (!response.isSuccessful) throw failure(response)
        try {
            target.outputStream().use { out ->
                val input = response.body.byteStream()
                val buffer = ByteArray(64 * 1024)
                var copied = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    try {
                        out.write(buffer, 0, read)
                    } catch (e: IOException) {
                        throw noSpace()
                    }
                    copied += read
                }
                if (copied == 0L) throw badAnswer()
            }
        } catch (e: IOException) {
            target.delete()
            throw transport(e)
        }
        return response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
    }

    private suspend fun execute(client: OkHttpClient, request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(transport(e))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        continuation.resume(response) { _, value, _ -> value.close() }
                    }
                },
            )
        }

    /** The cause is left out on purpose: its text can name a signed address. */
    private fun transport(e: IOException): GatewayException = when (e) {
        is SSLException -> GatewayException.transport(
            GatewayException.TLS_REJECTED,
            "This phone could not make a secure connection to Open Design Cloud.",
            retryable = false,
        )
        is SocketTimeoutException -> GatewayException.transport(
            GatewayException.TIMEOUT,
            "Open Design Cloud did not answer in time.",
        )
        else -> GatewayException.transport(
            GatewayException.UNREACHABLE,
            "Open Design Cloud could not be reached. Check this phone's internet connection.",
        )
    }

    private fun failure(response: Response): GatewayException {
        val text = runCatching { response.readPrefix(MAX_ERROR_BYTES).decodeToString() }.getOrNull()
        val body = text?.let { runCatching { OpdJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        return CloudErrors.fromHttp(response.code, body, key())
    }

    /** Not a transport failure: the link is fine, so the app must not call itself offline. */
    private fun noSpace() = GatewayException(
        code = ErrorCodes.INTERNAL,
        message = "The file could not be saved. Check that the phone has free space.",
        httpStatus = 507,
    )

    private fun badAnswer() = GatewayException(
        code = GatewayException.BAD_RESPONSE,
        message = "Open Design Cloud returned an answer this app could not read.",
        httpStatus = 502,
    )

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
        const val MAX_JSON_BYTES = 8L * 1024 * 1024
        const val MAX_EVENT_CHARS = 1024 * 1024
        const val MAX_ERROR_BYTES = 64L * 1024
        const val NO_KEY = "There is no Open Design key on this phone."
    }
}

/** Reads the service's failures into the codes the app already has words for. */
internal object CloudErrors {

    private val QUOTA = setOf(
        "insufficient_balance", "insufficient_quota", "quota_exceeded", "tier_limit_exceeded",
        "payment_required", "signup_grant_restricted",
    )
    private val KEY_REFUSED = setOf("missing_api_key", "invalid_api_key")
    private val REQUIRED_CREDITS = Regex("""required credits:\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private const val MAX_MESSAGE = 500

    /** The provider asks for the usage page to be checked before the same work is sent again. */
    const val OUTCOME_UNKNOWN = "audio_outcome_unknown"

    fun fromHttp(status: Int, body: JsonObject?, key: String?): GatewayException {
        val (providerCode, providerMessage) = read(body, key)
        val code = when {
            status == 401 || providerCode in KEY_REFUSED -> ErrorCodes.UNAUTHORIZED
            status == 402 || providerCode in QUOTA -> ErrorCodes.QUOTA_EXCEEDED
            status == 403 -> ErrorCodes.FORBIDDEN
            providerCode == "model_not_found" -> ErrorCodes.MODEL_NOT_FOUND
            status == 404 -> ErrorCodes.NOT_FOUND
            status == 409 -> ErrorCodes.CONFLICT
            status == 413 -> ErrorCodes.PAYLOAD_TOO_LARGE
            status == 429 -> ErrorCodes.RATE_LIMITED
            status >= 500 || status in 300..399 -> ErrorCodes.UPSTREAM_ERROR
            else -> ErrorCodes.INVALID_REQUEST
        }
        val said = listOfNotNull(providerCode, providerMessage).joinToString(": ")
        return GatewayException(
            code = code,
            message = when {
                code == ErrorCodes.UNAUTHORIZED -> KEY_NOT_ACCEPTED
                said.isNotEmpty() -> said
                else -> "Open Design Cloud answered HTTP $status."
            },
            retryable = status == 429 || status >= 500,
            httpStatus = if (code == ErrorCodes.UNAUTHORIZED) 401 else status,
            detail = detail(providerCode, providerMessage),
        )
    }

    /** A task the service accepted and then failed. */
    fun fromTask(task: JsonObject, key: String?): GatewayException {
        val (providerCode, providerMessage) = read(task, key)
        val said = listOfNotNull(providerCode, providerMessage).joinToString(": ")
        val advice = if (providerCode == OUTCOME_UNKNOWN) " $CHECK_USAGE" else ""
        return GatewayException(
            code = if (providerCode in QUOTA) ErrorCodes.QUOTA_EXCEEDED else ErrorCodes.JOB_FAILED,
            message = said.ifEmpty { "The provider could not finish this generation." } + advice,
            httpStatus = 502,
            detail = detail(providerCode, providerMessage),
        )
    }

    /** `{"error":{code,message}}`, or the flat `{"error":"code"}` some routes answer with. */
    private fun read(body: JsonObject?, key: String?): Pair<String?, String?> {
        val nested = body?.obj("error")
        val code = nested?.string("code") ?: body?.string("error") ?: body?.string("error_code")
        val message = nested?.string("message") ?: body?.string("message") ?: body?.string("error_message")
        return clean(code, key) to clean(message, key)
    }

    /** Provider words are shown to the person, so an echoed key must not travel with them. */
    private fun clean(text: String?, key: String?): String? = text?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { if (key.isNullOrEmpty()) it else it.replace(key, "[key]") }
        ?.take(MAX_MESSAGE)

    private fun detail(code: String?, message: String?): JsonObject? {
        val credits = message?.let { REQUIRED_CREDITS.find(it)?.groupValues?.get(1)?.toDoubleOrNull() }
        return objectOf(
            "providerCode" to code?.let(::JsonPrimitive),
            "providerMessage" to message?.let(::JsonPrimitive),
            "requiredCredits" to credits?.let(::JsonPrimitive),
        ).takeIf { it.isNotEmpty() }
    }

    const val KEY_NOT_ACCEPTED = "That key was not accepted."
    const val CHECK_USAGE = "Check the usage in the Cloud Console before you try again: it may have been charged."
}
