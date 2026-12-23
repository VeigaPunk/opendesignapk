package com.opdapk.core.model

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

    /** A generation the provider accepted and then failed. */
    const val JOB_FAILED = "job_failed"

    /** Never sent by a gateway: Open Design Cloud has no such feature, so only a gateway can do it. */
    const val NEEDS_GATEWAY = "needs_gateway"
}

/** `{"items": [...], "nextCursor": string|null}` */
@Serializable
data class Page<T>(
    val items: List<T> = emptyList(),
    val nextCursor: String? = null,
) {
    val hasMore: Boolean get() = nextCursor != null
}

/**
 * A published price estimate: `{kind:"fixed"|"range"|"unknown", currency, min?, max?, unit?, basis}`.
 * `unknown` means the price could not be read from the model's prose — it must never render as 0.
 */
@Serializable
data class CostEstimate(
    val kind: String = "unknown",
    val currency: String = "USD",
    val min: Double? = null,
    val max: Double? = null,
    val unit: String? = null,
    val basis: String? = null,
) {
    val isKnown: Boolean get() = kind == "fixed" || kind == "range"

    /** `$0.04`, `$0.02–$0.05`, `per call`, or null when nothing can be said honestly. */
    fun label(): String? {
        fun money(value: Double): String {
            val symbol = when (currency.uppercase()) {
                "USD" -> "$"
                "EUR" -> "€"
                "GBP" -> "£"
                else -> ""
            }
            val amount = when {
                value >= 1.0 -> "%.2f".format(value)
                // Three decimals would print a real price of $0.000165 as $0.
                value > 0.0 && value < 0.001 -> value.toBigDecimal().stripTrailingZeros().toPlainString()
                else -> "%.3f".format(value).trimEnd('0').trimEnd('.')
            }
            return if (symbol.isEmpty()) "$amount ${currency.uppercase()}" else "$symbol$amount"
        }
        val suffix = unit?.takeIf { it.isNotBlank() }?.let { " per $it" }.orEmpty()
        return when (kind) {
            "fixed" -> min?.let { money(it) + suffix }
            "range" -> when {
                min != null && max != null -> money(min) + "–" + money(max) + suffix
                min != null -> "from " + money(min) + suffix
                max != null -> "up to " + money(max) + suffix
                else -> null
            }
            else -> null
        }
    }
}

/** `detail` of a 409 `confirmation_required`. */
@Serializable
data class CostConfirmation(
    val model: String? = null,
    val kind: String? = null,
    val estimate: CostEstimate? = null,
) {
    companion object {
        fun from(detail: JsonObject?): CostConfirmation? {
            if (detail == null) return null
            val estimate = detail.obj("estimate")
            return CostConfirmation(
                model = detail.string("model"),
                kind = detail.string("kind"),
                estimate = if (estimate == null) {
                    null
                } else {
                    runCatching { OpdJson.decodeFromJsonElement(CostEstimate.serializer(), estimate) }.getOrNull()
                },
            )
        }
    }
}
