package com.opdapk.feature.studio.state

import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayException
import kotlinx.serialization.json.JsonPrimitive

/** What a failed call means for the person in front of the screen. */
data class StudioMessage(
    val title: String,
    val body: String,
    val retryable: Boolean = false,
    /** Fields the gateway named, so the form can disable them with the reason. */
    val unsupported: List<String> = emptyList(),
    /** The gateway's own words, kept for the detail line; never shown instead of [body]. */
    val detail: String? = null,
    /** Nothing failed; the host still has to be set up. Shown calmly instead of in red. */
    val needsSetup: Boolean = false,
)

/**
 * Turns gateway failures into honest sentences.
 *
 * The gateway's `message` is provider wording in several places (for example "video submit failed
 * (HTTP 429)"), which says nothing a person can act on. Each code that has a known cause gets a
 * sentence that names it; anything else keeps the gateway's own message.
 */
object StudioErrors {

    /** [standalone]: the failure came from Open Design Cloud itself, so no sentence may name a gateway. */
    fun from(error: Throwable, kind: GenerationKind? = null, standalone: Boolean = false): StudioMessage {
        val gateway = error as? GatewayException ?: return StudioMessage(
            title = "That did not work",
            body = error.message?.takeIf { it.isNotBlank() } ?: "The app could not finish that request.",
        )
        if (gateway.isNeedsGateway) {
            return StudioMessage(title = "This needs a gateway", body = gateway.message, needsSetup = true)
        }
        if (standalone) return fromCloud(gateway)
        if (gateway.isTransport) return transport(gateway)
        val detail = gateway.detail
        return when (gateway.code) {
            ErrorCodes.CONFIRMATION_REQUIRED -> StudioMessage(
                title = "Confirm the cost",
                body = "The gateway asks for a cost confirmation before this paid generation.",
            )

            ErrorCodes.BUDGET_EXCEEDED -> StudioMessage(
                title = "Today's paid budget is used up",
                body = "The gateway's daily paid-generation allowance is exhausted. " +
                    "It resets tomorrow, and nothing was charged for this request.",
                detail = gateway.message,
            )

            ErrorCodes.QUOTA_EXCEEDED -> StudioMessage(
                title = quotaTitle(kind),
                body = quotaBody(kind),
                detail = gateway.message,
            )

            ErrorCodes.RATE_LIMITED -> StudioMessage(
                title = "The provider is rate limiting",
                body = "The model provider refused the request for now. Nothing was generated; " +
                    "try again in a minute.",
                retryable = true,
                detail = gateway.message,
            )

            ErrorCodes.MODEL_NOT_FOUND -> StudioMessage(
                title = "That model cannot be used here",
                body = "The gateway has no usable entry for this model" +
                    (kind?.let { " for ${it.label.lowercase()} generation" } ?: "") +
                    ". Refresh the catalogue and pick another one.",
                detail = gateway.message,
            )

            ErrorCodes.INVALID_REQUEST -> invalid(gateway)

            ErrorCodes.NOT_CONFIGURED -> notConfigured(gateway)

            ErrorCodes.UNAUTHORIZED -> StudioMessage(
                title = "This device is no longer paired",
                body = "The gateway rejected the device token. Pair this phone again in Settings.",
                detail = gateway.message,
            )

            ErrorCodes.UPSTREAM_UNREACHABLE -> StudioMessage(
                title = "The model provider did not answer",
                body = "The gateway could not reach the provider. Nothing was generated; try again " +
                    "when the host is back online.",
                retryable = true,
                detail = gateway.message,
            )

            ErrorCodes.AUTH_FAILED -> StudioMessage(
                title = "The provider rejected the account",
                body = "The model provider refused the gateway's credentials. Nothing was generated; " +
                    "the host account needs attention.",
                detail = gateway.message,
            )

            ErrorCodes.PAYLOAD_TOO_LARGE -> StudioMessage(
                title = "That upload is too large",
                body = "The file is over the limit the gateway accepts, so nothing was stored.",
                detail = gateway.message,
            )

            ErrorCodes.FORBIDDEN -> StudioMessage(
                title = "The gateway refused that",
                body = gateway.message,
            )

            ErrorCodes.NOT_FOUND -> StudioMessage(
                title = "That is no longer there",
                body = gateway.message,
            )

            ErrorCodes.CONFLICT -> StudioMessage(
                title = "That job has already finished",
                body = gateway.message,
            )

            else -> StudioMessage(
                title = "The gateway could not do that",
                body = gateway.message,
                retryable = gateway.retryable,
            )
        }
    }

    /** The cloud client already words its failures for this screen; only the title and advice are added. */
    private fun fromCloud(failure: GatewayException): StudioMessage {
        val title = when {
            failure.isTransport -> "Open Design is out of reach"
            else -> when (failure.code) {
                ErrorCodes.UNAUTHORIZED -> return StudioMessage(
                    title = "Your key was not accepted",
                    body = "Enter a new Open Design key in Settings to go on. Nothing was generated.",
                    needsSetup = true,
                )

                ErrorCodes.QUOTA_EXCEEDED -> return StudioMessage(
                    title = "Your Open Design account does not cover this",
                    body = "Nothing was generated. Check the balance and the plan in the Cloud Console, then try again.",
                    detail = failure.message,
                )

                ErrorCodes.RATE_LIMITED -> "Open Design is limiting requests"
                ErrorCodes.INVALID_REQUEST -> "That request cannot be sent"
                ErrorCodes.MODEL_NOT_FOUND -> "That model cannot be used"
                ErrorCodes.NOT_FOUND -> "That is no longer there"
                ErrorCodes.CONFLICT -> "It is too late to cancel"
                else -> "Open Design could not do that"
            }
        }
        return StudioMessage(title = title, body = failure.message, retryable = failure.retryable)
    }

    /**
     * The gateway reads the AMR settings from its own environment, so each case names the variable
     * to set and the restart that makes it count (see "Environment variables" in its README).
     */
    private fun notConfigured(gateway: GatewayException): StudioMessage {
        val message = gateway.message
        return when {
            message.contains("AMR base URL", ignoreCase = true) -> StudioMessage(
                title = "The AMR address on the host is wrong",
                body = "On the computer that runs the gateway, correct AMR_BASE_URL or remove it to " +
                    "use the default, then restart opdgw.",
                detail = message,
                needsSetup = true,
            )

            message.contains("AMR", ignoreCase = true) -> StudioMessage(
                title = "AMR needs a key on the host",
                body = "On the computer that runs the gateway, set AMR_API_KEY to your AMR key and " +
                    "restart opdgw. The key stays there; this phone never sees it.",
                detail = message,
                needsSetup = true,
            )

            else -> StudioMessage(
                title = "The host is not set up for this",
                body = "The gateway is missing a tool this step needs, so nothing was sent. Install " +
                    "it on the computer that runs the gateway, then try again.",
                detail = message,
                needsSetup = true,
            )
        }
    }

    private fun transport(gateway: GatewayException): StudioMessage = when (gateway.code) {
        // The client words this for both cases: a pinned certificate that no longer matches, and
        // an unpinned one the phone does not trust.
        GatewayException.TLS_REJECTED -> StudioMessage(
            title = "The gateway's certificate was not accepted",
            body = gateway.message?.takeIf { it.isNotBlank() }
                ?: "Pair with the gateway again to trust its certificate.",
        )

        GatewayException.TIMEOUT -> StudioMessage(
            title = "The gateway took too long to answer",
            body = "The request timed out before the gateway replied. A paid generation may still " +
                "be running on the host; check Jobs before sending it again.",
            retryable = true,
            detail = gateway.message,
        )

        GatewayException.PAYLOAD_TOO_LARGE -> StudioMessage(
            title = "That response was too large",
            body = "The gateway sent more data than this app will read, so the request was dropped.",
            detail = gateway.message,
        )

        GatewayException.BAD_RESPONSE -> StudioMessage(
            title = "The gateway sent something unreadable",
            body = "The answer was not the JSON this app expects. Nothing was changed.",
            retryable = true,
            detail = gateway.message,
        )

        else -> StudioMessage(
            title = "The gateway is out of reach",
            body = "This phone cannot reach the gateway. Check that the host service is running " +
                "and that the address in Settings is still right.",
            retryable = true,
            detail = gateway.message,
        )
    }

    private fun invalid(gateway: GatewayException): StudioMessage {
        val unsupported = gateway.unsupportedFields
        if (unsupported.isNotEmpty()) {
            return StudioMessage(
                title = "The gateway cannot forward some parameters",
                body = "It has no request path for ${unsupported.joinToString(", ")}, so the " +
                    "generation was not sent. Those fields are now disabled.",
                unsupported = unsupported,
                detail = gateway.message,
            )
        }
        val limit = gateway.detail?.let { it["limit"] as? JsonPrimitive }?.content?.toIntOrNull()
        if (limit != null && gateway.message.contains("too long", ignoreCase = true)) {
            return StudioMessage(
                title = "The text is too long",
                body = "The gateway allows $limit characters here and received more.",
                detail = gateway.message,
            )
        }
        val field = gateway.detail?.string("field")
        if (field == "voice") {
            return StudioMessage(
                title = "This model needs a voice",
                body = "Speech generation was not sent because no voice was chosen.",
                detail = gateway.message,
            )
        }
        val maxSeconds = gateway.detail?.let { it["maxSeconds"] as? JsonPrimitive }?.content?.toIntOrNull()
        if (maxSeconds != null) {
            return StudioMessage(
                title = "The clip is too long for this platform",
                body = "The platform allows at most $maxSeconds seconds, so nothing was submitted.",
                detail = gateway.message,
            )
        }
        return StudioMessage(
            title = "The gateway rejected that request",
            body = gateway.message,
            detail = gateway.detail?.entries?.joinToString(", ") { (key, value) -> "$key: $value" }
                ?.takeIf { it.isNotBlank() },
        )
    }

    private fun quotaTitle(kind: GenerationKind?): String = when (kind) {
        GenerationKind.VIDEO -> "This account cannot generate video"
        GenerationKind.AUDIO -> "This account cannot generate audio"
        GenerationKind.IMAGE -> "This account cannot generate images"
        null -> "The account has no allowance for this"
    }

    private fun quotaBody(kind: GenerationKind?): String = when (kind) {
        GenerationKind.VIDEO ->
            "The model provider refused the video request because the account's plan does not " +
                "include it (tier limit exceeded). Nothing was generated and nothing was charged. " +
                "An upgraded plan or another model is needed."

        GenerationKind.AUDIO ->
            "The model provider refused the audio request because the account has no allowance " +
                "or credit left for it. Nothing was generated and nothing was charged."

        GenerationKind.IMAGE ->
            "The model provider refused the image request because the account has no allowance or " +
                "credit left for it. Nothing was generated and nothing was charged."

        null ->
            "The model provider refused the request because the account has no allowance left for " +
                "it. Nothing was generated and nothing was charged."
    }
}
