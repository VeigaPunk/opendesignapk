package com.opdapk.core.network

import java.net.URI

/**
 * A gateway the device is paired with. [pinSha256] is the lowercase hex SHA-256 of the gateway's
 * leaf certificate DER, exactly as the pairing QR carries it (`none` for a loopback HTTP gateway).
 */
data class GatewayEndpoint(
    val baseUrl: String,
    val pinSha256: String? = null,
) {
    val uri: URI get() = URI(baseUrl)

    val host: String get() = uri.host.orEmpty()

    val port: Int get() = if (uri.port > 0) uri.port else if (isHttps) 443 else 80

    val isHttps: Boolean get() = uri.scheme.equals("https", ignoreCase = true)

    /**
     * Loopback or the emulator's host alias — the only cleartext allowed. The set matches
     * `network_security_config.xml` exactly; an address the platform would refuse cleartext for
     * must not be labelled loopback here.
     *
     * `10.0.2.2` is not loopback in the networking sense: it is the alias an emulator gives to the
     * machine running it. It stays in this set because it reaches the same trusted local gateway,
     * and [isEmulatorHost] lets a surface say so instead of calling it loopback.
     */
    val isLoopback: Boolean
        get() = host == "127.0.0.1" || host == "localhost" || host == "10.0.2.2"

    /** The emulator's alias for the host machine: local, reachable without TLS, but not loopback. */
    val isEmulatorHost: Boolean get() = host == "10.0.2.2"

    val hasPin: Boolean get() = !pinSha256.isNullOrBlank()

    /**
     * Plain `http://` to anything but [isLoopback]: whatever is sent, the pairing code or the
     * device token, would cross the network unencrypted. Nothing may be sent to such an endpoint.
     */
    val isCleartextOverNetwork: Boolean get() = !isHttps && !isLoopback

    val displayName: String get() = if (uri.port > 0) "$host:${uri.port}" else host

    companion object {
        private const val MAX_URL_LENGTH = 2048

        /**
         * Parses a pairing URL. Only http(s) is accepted; a plain `host:port` is assumed to be
         * `https://`, and anything else is rejected instead of silently corrected.
         */
        fun parse(rawUrl: String, fingerprint: String? = null): GatewayEndpoint {
            val trimmed = rawUrl.trim().trimEnd('/')
            require(trimmed.isNotEmpty()) { "Enter the gateway address from the pairing screen." }
            require(trimmed.length <= MAX_URL_LENGTH) { "That address is too long." }
            val withScheme = when {
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
                trimmed.contains("://") -> throw IllegalArgumentException("The gateway address must use http or https.")
                else -> "https://$trimmed"
            }
            val uri = runCatching { URI(withScheme) }.getOrNull()
                ?: throw IllegalArgumentException("That is not a valid gateway address.")
            require(uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)) {
                "The gateway address must use http or https."
            }
            require(!uri.host.isNullOrBlank()) { "That is not a valid gateway address." }
            require(uri.userInfo == null) { "The gateway address must not carry a username or password." }
            require(uri.query == null && uri.fragment == null) { "The gateway address must not carry a query or fragment." }
            val normalizedPin = fingerprint?.trim()?.lowercase()?.takeUnless { it.isEmpty() || it == "none" }
            if (normalizedPin != null) {
                require(normalizedPin.length == 64 && normalizedPin.all { it in "0123456789abcdef" }) {
                    "The pairing fingerprint is not a SHA-256 hex digest."
                }
            }
            val base = if (uri.port > 0) {
                "${uri.scheme.lowercase()}://${uri.host}:${uri.port}"
            } else {
                "${uri.scheme.lowercase()}://${uri.host}"
            }
            return GatewayEndpoint(baseUrl = base, pinSha256 = normalizedPin)
        }
    }
}
