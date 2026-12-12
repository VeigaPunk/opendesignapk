package com.opdapk.feature.design

import com.opdapk.core.model.string
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * A minted preview capability, read straight from the gateway's JSON.
 *
 * The route answers `{scope, url, expiresAt}` where `expiresAt` is an ISO-8601 instant on the
 * current gateway and epoch milliseconds on an older one; both are accepted, and a value that is
 * neither leaves the expiry unknown so the screen re-mints on the first failure instead of
 * trusting a wrong clock.
 */
internal data class OdScope(
    val scope: String,
    val url: String,
    val expiresAtEpochMillis: Long?,
) {
    /** True when the capability is past its lifetime (with a small clock margin). */
    fun isExpired(nowMillis: Long, marginMillis: Long = 30_000L): Boolean {
        val expiry = expiresAtEpochMillis ?: return false
        return nowMillis + marginMillis >= expiry
    }

    /** Everything a scoped file under this capability must start with. */
    val prefix: String
        get() = url.substringBeforeLast('/', missingDelimiterValue = url) + "/"
}

internal fun parseScope(element: JsonElement?): OdScope? {
    val raw = element as? JsonObject ?: return null
    val url = raw.string("url")?.takeIf { it.isNotBlank() } ?: return null
    return OdScope(
        scope = raw.string("scope").orEmpty(),
        url = url,
        expiresAtEpochMillis = parseExpiry(raw["expiresAt"]),
    )
}

internal fun parseExpiry(value: JsonElement?): Long? {
    val primitive = value as? JsonPrimitive ?: return null
    if (!primitive.isString) return primitive.content.toLongOrNull()
    val text = primitive.content.trim()
    text.toLongOrNull()?.let { return it }
    return runCatching { Instant.from(DateTimeFormatter.ISO_OFFSET_DATE_TIME.parse(text)).toEpochMilli() }
        .recoverCatching { Instant.parse(text).toEpochMilli() }
        .getOrNull()
}

/** What a WebView should do with a URL it is asked to load inside a preview. */
internal enum class PreviewNavigation {
    /** A file of the same capability: load it in place. */
    SCOPED,

    /** An http(s) link that leaves the preview: hand it to the browser. */
    EXTERNAL,

    /** Anything else (a script scheme, a local file, an intent): refuse. */
    BLOCKED,
}

/**
 * Decides what a preview may load.
 *
 * Only URLs under the minted capability stay in the WebView. Every other http(s) link goes to the
 * browser, and no other scheme is followed at all, so a previewed page cannot reach a local file,
 * an app intent or a script URL through a link.
 */
internal fun previewNavigation(target: String, scope: OdScope?): PreviewNavigation {
    val url = target.trim()
    if (url.isEmpty()) return PreviewNavigation.BLOCKED
    val scheme = url.substringBefore(':', missingDelimiterValue = "").lowercase()
    if (scheme != "http" && scheme != "https") return PreviewNavigation.BLOCKED
    val prefix = scope?.prefix
    if (prefix != null && url.startsWith(prefix)) return PreviewNavigation.SCOPED
    // A relative URL the page resolved against its own base is inside the scope as well.
    if (scope != null && !url.contains("://")) return PreviewNavigation.SCOPED
    return PreviewNavigation.EXTERNAL
}
