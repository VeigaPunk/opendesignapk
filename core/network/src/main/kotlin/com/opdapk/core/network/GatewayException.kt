package com.opdapk.core.network

import com.opdapk.core.model.CostConfirmation
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.ErrorBody
import com.opdapk.core.model.array
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Every failed gateway call throws this. [code] is the envelope's snake_case code, or one of the
 * transport codes below when the envelope never arrived.
 */
class GatewayException(
    val code: String,
    override val message: String,
    val retryable: Boolean = false,
    val httpStatus: Int = 0,
    val detail: JsonObject? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {

    /** The cost gate of a paid call: `confirmation_required` carries model, kind and estimate. */
    val confirmation: CostConfirmation?
        get() = if (code == ErrorCodes.CONFIRMATION_REQUIRED) CostConfirmation.from(detail) else null

    val isUnauthorized: Boolean get() = httpStatus == 401 || code == ErrorCodes.UNAUTHORIZED

    val isDisclosureUnacknowledged: Boolean get() = code == ErrorCodes.DISCLOSURE_UNACKNOWLEDGED

    val isConfirmationRequired: Boolean get() = code == ErrorCodes.CONFIRMATION_REQUIRED

    val isBudgetExceeded: Boolean get() = code == ErrorCodes.BUDGET_EXCEEDED

    /** Open Design Cloud cannot do this; a paired gateway can. Nothing broke, so it is never retried. */
    val isNeedsGateway: Boolean get() = code == ErrorCodes.NEEDS_GATEWAY

    /** Fields the gateway refused to forward because it has no request path for them. */
    val unsupportedFields: List<String>
        get() = detail?.array("unsupported")?.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }.orEmpty()

    /** Local codes: the request never produced a gateway envelope. */
    val isTransport: Boolean get() = httpStatus == 0

    companion object {
        const val UNREACHABLE = "network_unreachable"

        /** Local code: the bytes never left the phone, so it never travels to the gateway. */
        const val SOURCE_UNREADABLE = "source_unreadable"
        const val TIMEOUT = "network_timeout"
        const val TLS_REJECTED = "tls_rejected"
        const val BAD_RESPONSE = "bad_response"
        const val PAYLOAD_TOO_LARGE = "payload_too_large"
        const val STREAM_ENDED = "stream_ended"

        /** Local code: the address is plain http on the network, so nothing was sent to it. */
        const val CLEARTEXT_REFUSED = "cleartext_refused"

        fun transport(code: String, message: String, retryable: Boolean = true, cause: Throwable? = null) =
            GatewayException(code = code, message = message, retryable = retryable, httpStatus = 0, cause = cause)

        /** Not a transport failure: the status keeps a missing feature from looking like a lost link. */
        fun needsGateway() = GatewayException(
            code = ErrorCodes.NEEDS_GATEWAY,
            message = "This needs a gateway on your computer. Open Design Cloud cannot do it.",
            retryable = false,
            httpStatus = 501,
        )

        fun fromErrorBody(body: ErrorBody, httpStatus: Int) = GatewayException(
            code = body.code,
            message = body.message.ifBlank { body.code },
            retryable = body.retryable,
            httpStatus = httpStatus,
            detail = body.detail,
        )

        fun http(httpStatus: Int, message: String, retryable: Boolean = httpStatus >= 500) = GatewayException(
            code = when (httpStatus) {
                401 -> ErrorCodes.UNAUTHORIZED
                403 -> ErrorCodes.FORBIDDEN
                404 -> ErrorCodes.NOT_FOUND
                409 -> ErrorCodes.CONFLICT
                413 -> ErrorCodes.PAYLOAD_TOO_LARGE
                429 -> ErrorCodes.RATE_LIMITED
                else -> if (httpStatus >= 500) ErrorCodes.INTERNAL else ErrorCodes.INVALID_REQUEST
            },
            message = message,
            retryable = retryable,
            httpStatus = httpStatus,
        )
    }
}
