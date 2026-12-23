package com.opdcode.engine.provider

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What the address check decided, with a sentence for the person when the answer is no. */
sealed interface HostCheck {
    data class Allowed(val url: HttpUrl) : HostCheck {
        /** The form that is stored: no trailing slash, so paths can be appended. */
        val text: String get() = url.toString().trimEnd('/')
    }

    data class Refused(val reason: String) : HostCheck
}

/**
 * Which addresses a key may be sent to. `https://` works everywhere; `http://` only where the traffic
 * stays on this phone or the person's own network, because anyone on the way could read the key.
 */
object HostRule {
    private const val CLEARTEXT_REASON =
        "This address is on the internet, so it has to start with https://. " +
            "Plain http:// works only for a server on your own network."

    fun check(typed: String): HostCheck {
        val text = typed.trim()
        if (text.isEmpty()) return HostCheck.Refused("Enter the server address.")
        val url = withScheme(text).toHttpUrlOrNull()
            ?: return HostCheck.Refused("This is not a web address. It should look like https://api.example.com/v1.")
        return when {
            url.username.isNotEmpty() || url.password.isNotEmpty() ->
                HostCheck.Refused("Remove the user name and password from the address. The key goes in its own field.")
            url.query != null || url.fragment != null ->
                HostCheck.Refused("Remove everything from the ? or # on. Only the base address goes here.")
            !url.isHttps && !isPrivateHost(url.host) -> HostCheck.Refused(CLEARTEXT_REASON)
            else -> HostCheck.Allowed(url)
        }
    }

    /** A name that can only mean this phone or the local network. It never asks a DNS server. */
    fun isPrivateHost(host: String): Boolean {
        val name = host.trim('[', ']').lowercase().trimEnd('.')
        if (name.isEmpty()) return false
        literalAddress(name)?.let { return isPrivateAddress(it) }
        return name == "localhost" || '.' !in name || LOCAL_SUFFIXES.any { name.endsWith(it) }
    }

    /** Loopback, link-local, RFC 1918, carrier-grade NAT (used by Tailscale) and IPv6 unique-local. */
    fun isPrivateAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) return true
        val bytes = address.address
        return when (address) {
            is Inet4Address -> bytes[0] == 100.toByte() && (bytes[1].toInt() and 0xC0) == 64
            is Inet6Address -> (bytes[0].toInt() and 0xFE) == 0xFC
            else -> false
        }
    }

    private fun withScheme(text: String): String {
        if ("://" in text) return text
        val host = text.substringBefore('/').let { if (it.startsWith("[")) it.substringBefore(']') else it.substringBefore(':') }
        return if (isPrivateHost(host)) "http://$text" else "https://$text"
    }

    private fun literalAddress(name: String): InetAddress? {
        val looksLikeV4 = IPV4.matches(name) && name.split('.').all { it.toInt() <= 255 }
        val looksLikeV6 = ':' in name
        if (!looksLikeV4 && !looksLikeV6) return null
        return runCatching { InetAddress.getByName(name) }.getOrNull()
    }

    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val LOCAL_SUFFIXES = listOf(".localhost", ".local", ".lan", ".home", ".home.arpa", ".internal")
}

/** The base address as it is stored for [preset]: checked, and completed when `/v1` was left out. */
fun completeBaseUrl(typed: String, preset: Preset): HostCheck {
    val check = HostRule.check(typed)
    if (check !is HostCheck.Allowed || !preset.quirks.addV1 || check.url.encodedPath != "/") return check
    return HostCheck.Allowed(check.url.newBuilder().encodedPath("/v1").build())
}
