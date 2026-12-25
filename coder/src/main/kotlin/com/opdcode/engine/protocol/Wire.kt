package com.opdcode.engine.protocol

import com.opdcode.engine.net.ApiError
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.Redactor
import com.opdcode.engine.net.at
import com.opdcode.engine.net.number
import com.opdcode.engine.net.obj
import com.opdcode.engine.net.parseJson
import com.opdcode.engine.net.text
import com.opdcode.engine.provider.Target
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val JSON = "application/json; charset=utf-8".toMediaType()

/** [path] below the target's own base address: a key can only ever be sent there. */
internal fun Target.url(path: String, build: HttpUrl.Builder.() -> Unit = {}): HttpUrl =
    baseUrl.toHttpUrl().newBuilder().addPathSegments(path).apply(build).build()

internal fun Request.Builder.json(body: JsonObject): Request.Builder =
    post(body.toString().toRequestBody(JSON)).header("Accept", "text/event-stream")

internal fun Request.Builder.bearer(secret: String): Request.Builder =
    if (secret.isEmpty()) this else header("Authorization", "Bearer $secret")

/** The object a tool call's arguments must be, or null when the model wrote something else. */
fun ToolCall.argumentsObject(): JsonObject? =
    if (arguments.isBlank()) JsonObject(emptyMap()) else parseJson(arguments).obj

/** The price in a provider's usage object: a plain number, or an object with a total. */
internal fun Target.reportedCost(usage: JsonObject): Double? =
    if (!preset.quirks.reportsCost) null else (usage["cost"].number ?: usage.at("cost", "total_cost").number)?.takeIf { it >= 0 }

/** What a server's error means. Status first; the words only separate cases that share a status. */
fun errorFromResponse(status: Int, body: String, retryAfter: String?, secret: String): ApiError {
    val message = errorMessage(parseJson(body)) ?: body.takeIf { it.length < 300 && '<' !in it }.orEmpty()
    val detail = Redactor.clean(message, secret)
    val kind = when (status) {
        in 300..399 -> ErrorKind.REDIRECT
        401 -> ErrorKind.KEY_REJECTED
        402 -> ErrorKind.BILLING
        403 -> ErrorKind.FORBIDDEN
        404 -> if (refusesTools(message)) ErrorKind.TOOLS_UNSUPPORTED else ErrorKind.NOT_FOUND
        408, 504 -> ErrorKind.TIMEOUT
        413 -> ErrorKind.TOO_LONG
        429 -> if (OUT_OF_CREDIT.containsMatchIn(message)) ErrorKind.BILLING else ErrorKind.RATE_LIMITED
        in 500..599 -> ErrorKind.OVERLOADED
        400, 422 -> badRequestKind(message)
        else -> ErrorKind.UNEXPECTED
    }
    return ApiError(kind, detail, status, retryAfterMillis(retryAfter))
}

/** An error object that arrived inside a stream whose status was already 200. */
fun errorFromStream(error: JsonElement?, secret: String = ""): ApiError {
    val message = errorMessage(error) ?: "The provider reported an error."
    val code = error.obj?.get("code").text ?: error.at("error", "code").text
    val type = error.obj?.get("type").text.orEmpty() + " " + error.at("error", "type").text.orEmpty() + " " + code.orEmpty()
    val status = code?.toIntOrNull()
    val kind = when {
        status != null -> errorFromResponse(status, "", null, secret).kind.takeUnless { it == ErrorKind.BAD_REQUEST }
            ?: badRequestKind(message)
        "overloaded" in type || "server_error" in type || "api_error" in type || "network_error" in type -> ErrorKind.OVERLOADED
        "rate_limit" in type -> ErrorKind.RATE_LIMITED
        "insufficient_quota" in type || "billing" in type -> ErrorKind.BILLING
        "authentication" in type -> ErrorKind.KEY_REJECTED
        "context_length" in type -> ErrorKind.TOO_LONG
        else -> badRequestKind(message)
    }
    return ApiError(kind, Redactor.clean(message, secret), status)
}

private fun badRequestKind(message: String): ErrorKind = when {
    TOO_LONG.containsMatchIn(message) -> ErrorKind.TOO_LONG
    refusesTools(message) -> ErrorKind.TOOLS_UNSUPPORTED
    BAD_KEY.containsMatchIn(message) -> ErrorKind.KEY_REJECTED
    OUT_OF_CREDIT.containsMatchIn(message) -> ErrorKind.BILLING
    else -> ErrorKind.BAD_REQUEST
}

private fun refusesTools(message: String) = NO_TOOLS.containsMatchIn(message)

private val TOO_LONG = Regex(
    "context.{0,20}(length|window|limit)|prompt is too long|too many tokens|maximum.{0,20}tokens|exceeds.{0,40}token",
    RegexOption.IGNORE_CASE,
)
private val NO_TOOLS = Regex(
    "(not|n't) support.{0,20}(tool|function)|support tool use|(tool|function).{0,24}(not supported|unsupported|not enabled)",
    RegexOption.IGNORE_CASE,
)
// Gemini answers 400, not 401, for a wrong key.
private val BAD_KEY = Regex("api.?key not valid|invalid api.?key|api.?key.{0,20}(invalid|expired)", RegexOption.IGNORE_CASE)
private val OUT_OF_CREDIT = Regex(
    "insufficient.{0,12}(quota|balance|credit|funds)|credit balance|exceeded your current quota|billing",
    RegexOption.IGNORE_CASE,
)

private fun errorMessage(body: JsonElement?): String? {
    val root = body.obj ?: return null
    return root["error"].at("message").text
        ?: root["error"].text
        ?: root["message"].text
        ?: root["detail"].text
        ?: root["msg"].text
}

private fun retryAfterMillis(header: String?): Long? {
    val value = header?.trim() ?: return null
    value.toDoubleOrNull()?.let { return (it * 1000).toLong().coerceAtLeast(0) }
    return runCatching {
        val at = java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        (at.toInstant().toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(0)
    }.getOrNull()
}
