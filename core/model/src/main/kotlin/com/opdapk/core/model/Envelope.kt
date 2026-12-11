package com.opdapk.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Error envelope of every non-2xx response: `{"error": {...}}`. */
@Serializable
data class ErrorBody(
    val code: String,
    val message: String,
    val retryable: Boolean = false,
    val detail: JsonObject? = null,
)

@Serializable
data class ErrorEnvelope(val error: ErrorBody)

/** Gateway error codes from the contract; anything else is surfaced verbatim. */
object ErrorCodes {
    const val UNAUTHORIZED = "unauthorized"
    const val FORBIDDEN = "forbidden"
    const val NOT_FOUND = "not_found"
    const val INVALID_REQUEST = "invalid_request"
    const val CONFIRMATION_REQUIRED = "confirmation_required"
    const val BUDGET_EXCEEDED = "budget_exceeded"
    const val CONFLICT = "conflict"
    const val PAYLOAD_TOO_LARGE = "payload_too_large"
    const val NOT_CONFIGURED = "not_configured"
    const val UPSTREAM_UNREACHABLE = "upstream_unreachable"
    const val UPSTREAM_ERROR = "upstream_error"
    const val AUTH_FAILED = "auth_failed"
    const val QUOTA_EXCEEDED = "quota_exceeded"
    const val RATE_LIMITED = "rate_limited"
    const val MODEL_NOT_FOUND = "model_not_found"
    const val DISCLOSURE_UNACKNOWLEDGED = "disclosure_unacknowledged"
    const val INTERNAL = "internal"
}

/** `{"items": [...], "nextCursor": string|null}` */
@Serializable
data class Page<T>(
    val items: List<T> = emptyList(),
    val nextCursor: String? = null,
) {
    val hasMore: Boolean get() = nextCursor != null
}

/** `detail` of a 409 `confirmation_required`. */
@Serializable
data class CostConfirmation(
    val model: String? = null,
    val kind: String? = null,
    val estimate: JsonObject? = null,
) {
    companion object {
        fun from(detail: JsonObject?): CostConfirmation? {
            if (detail == null) return null
            return CostConfirmation(
                model = detail.string("model"),
                kind = detail.string("kind"),
                estimate = detail.obj("estimate"),
            )
        }
    }
}
