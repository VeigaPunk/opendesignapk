package com.opdapk.feature.design

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * An absolute http(s) URL that carries no embedded credentials, or null.
 *
 * Parsing goes through [HttpUrl], the same parser the gateway client uses to build its requests: a
 * URL must not pass a check here and then be read differently by the transport that follows it.
 */
private fun absoluteWebUrl(raw: String): HttpUrl? {
    val url = raw.trim().toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return url
}

/**
 * True when [url] sits on the same origin as [baseUrl] — same scheme, host and effective port.
 *
 * A preview capability is minted by the paired gateway alone, so only that origin may be loaded
 * through the device's pinned client; anything else, and any URL carrying a user name or password,
 * is not something the pairing vouched for.
 */
internal fun isOnGatewayOrigin(url: String, baseUrl: String): Boolean {
    val target = absoluteWebUrl(url) ?: return false
    val base = absoluteWebUrl(baseUrl) ?: return false
    // `gw.example.` is the same host as `gw.example`; nothing else is folded here, so a name the
    // pairing never mentioned stays a different origin.
    return target.scheme == base.scheme &&
        target.host.trimEnd('.') == base.host.trimEnd('.') &&
        target.port == base.port
}

/**
 * The canonical form of an http(s) link a browser may be asked to open, or null.
 *
 * The rule is the stricter one the app shell applies to the links it opens itself: a host, and no
 * embedded credentials. The caller hands this returned string to the browser, so the decision and
 * the payload come from one parse — a URL that one parser reads as `host/a` and another as
 * `user@host` cannot slip past the credential check.
 */
internal fun externalWebLink(url: String): String? = absoluteWebUrl(url)?.toString()
