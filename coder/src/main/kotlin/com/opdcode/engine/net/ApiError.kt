package com.opdcode.engine.net

enum class ErrorKind {
    KEY_REJECTED, BILLING, FORBIDDEN, NOT_FOUND, RATE_LIMITED, OVERLOADED, BAD_REQUEST, TOO_LONG,
    TOOLS_UNSUPPORTED, OFFLINE, TIMEOUT, INSECURE, REDIRECT, BLOCKED_ADDRESS, BROKEN_STREAM, UNEXPECTED,
}

/** A failed provider call. [detail] is what the provider said, already stripped of anything like a key. */
data class ApiError(
    val kind: ErrorKind,
    val detail: String = "",
    val status: Int? = null,
    val retryAfterMillis: Long? = null,
) {
    /** Failures that often pass on their own, so the loop may try again without asking. */
    val transient: Boolean
        get() = kind == ErrorKind.RATE_LIMITED || kind == ErrorKind.OVERLOADED ||
            kind == ErrorKind.TIMEOUT || kind == ErrorKind.BROKEN_STREAM
}

class ApiException(val error: ApiError) : java.io.IOException("${error.kind} ${error.status ?: ""} ${error.detail}")

/** What to offer next to an error. */
enum class ErrorFix { OPEN_KEYS, PICK_MODEL, NEW_CHAT, RETRY }

data class ErrorText(val title: String, val message: String, val fix: ErrorFix)

/** Says what went wrong and what to do about it, in the words of the person's own setup. */
fun ApiError.explain(provider: String, model: String? = null): ErrorText {
    val named = model ?: "this model"
    val said = detail.takeIf { it.isNotBlank() }?.let { "\n\n${provider.replaceFirstChar(Char::uppercase)} said: $it" }.orEmpty()
    return when (kind) {
        ErrorKind.KEY_REJECTED -> ErrorText(
            "Key rejected by $provider",
            "It may be mistyped, expired or deleted.$said", ErrorFix.OPEN_KEYS,
        )
        ErrorKind.BILLING -> ErrorText(
            "$provider needs payment",
            "The account behind this key is out of credit. Add credit on the provider's site, or pick a model from another key.$said",
            ErrorFix.PICK_MODEL,
        )
        ErrorKind.FORBIDDEN -> ErrorText(
            "This key may not use $named",
            "The key works, but it has no access to this model or region. Pick another model.$said", ErrorFix.PICK_MODEL,
        )
        ErrorKind.NOT_FOUND -> ErrorText(
            "$provider does not know $named",
            "The model may be retired, or the address in Keys may be wrong. Pick another model first.$said", ErrorFix.PICK_MODEL,
        )
        ErrorKind.RATE_LIMITED -> ErrorText(
            "Too many requests",
            "$provider is limiting this key. Wait a minute and continue, or pick a model from another key.$said", ErrorFix.RETRY,
        )
        ErrorKind.OVERLOADED -> ErrorText(
            "$provider is having trouble",
            "The problem is on their side. Try again in a moment, or pick another model.$said", ErrorFix.RETRY,
        )
        ErrorKind.TOO_LONG -> ErrorText(
            "This chat no longer fits in $named",
            "Start a new chat. Your files stay as they are, and the model reads them again.$said", ErrorFix.NEW_CHAT,
        )
        ErrorKind.TOOLS_UNSUPPORTED -> ErrorText(
            "$named cannot edit files by itself",
            "Continue and the app will ask it to write whole files instead, or pick a model with the Tools badge.$said",
            ErrorFix.RETRY,
        )
        ErrorKind.BAD_REQUEST -> ErrorText(
            "$provider refused the request",
            "Another model may accept it.$said", ErrorFix.PICK_MODEL,
        )
        ErrorKind.OFFLINE -> ErrorText(
            "Cannot reach $provider",
            "Check the internet connection. For a server on your own network, check that it is running and that the phone is on the same Wi-Fi.",
            ErrorFix.RETRY,
        )
        ErrorKind.TIMEOUT -> ErrorText(
            "$provider took too long",
            "Nothing arrived for several minutes. Try again, or pick a faster model.", ErrorFix.RETRY,
        )
        ErrorKind.INSECURE -> ErrorText(
            "The connection to $provider is not secure",
            "Its certificate could not be checked, so the key was not sent. Check the address in Keys, and the phone's date and time.",
            ErrorFix.OPEN_KEYS,
        )
        ErrorKind.REDIRECT -> ErrorText(
            "This address points somewhere else",
            "Keys are never sent along a redirect. Put the final address in Keys.$said", ErrorFix.OPEN_KEYS,
        )
        ErrorKind.BLOCKED_ADDRESS -> ErrorText(
            "This address is not allowed",
            detail.ifBlank { "Plain http:// works only on your own network. Use https:// in Keys." }, ErrorFix.OPEN_KEYS,
        )
        ErrorKind.BROKEN_STREAM -> ErrorText(
            "The answer stopped halfway",
            "The connection to $provider dropped. Continue to pick up where it stopped.$said", ErrorFix.RETRY,
        )
        ErrorKind.UNEXPECTED -> ErrorText(
            "Unexpected answer from $provider",
            "The server answered in a way this app does not understand. Check the address in Keys.$said", ErrorFix.OPEN_KEYS,
        )
    }
}
