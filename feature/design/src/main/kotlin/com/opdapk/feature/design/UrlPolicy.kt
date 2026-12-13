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
    return target.scheme == base.scheme && target.host == base.host && target.port == base.port
}

/**
 * True for an http(s) link a browser may be asked to open: a host, and no embedded credentials.
 *
 * This is the stricter rule the app shell applies to the links it opens itself; an address with a
 * user name or password in it is refused instead of being handed to another app.
 */
internal fun isExternalWebLink(url: String): Boolean = absoluteWebUrl(url) != null
