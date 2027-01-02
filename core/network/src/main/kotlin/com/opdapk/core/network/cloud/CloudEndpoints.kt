package com.opdapk.core.network.cloud

import com.opdapk.core.network.GatewayEndpoint
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The two fixed addresses of the Open Design Cloud API. The key goes to [api] only; the public
 * catalogue is read without it.
 */
class CloudEndpoints private constructor(
    val api: HttpUrl,
    val catalogue: HttpUrl,
    /** True only for a pretend cloud on loopback: the one case where plain http is accepted. */
    private val loopback: Boolean,
) {
    /** The address the connection is remembered under. */
    val endpoint: GatewayEndpoint
        get() = GatewayEndpoint.parse("${api.scheme}://${api.host}:${api.port}".removeSuffix(":443"))

    fun media(vararg segments: String): HttpUrl =
        api.newBuilder().addPathSegments("api/v1/media").apply { segments.forEach { addPathSegment(it) } }.build()

    /** An address of the OpenAI-shaped part of the service, which answers in text. */
    fun text(path: String): HttpUrl = api.newBuilder().addPathSegment("v1").addPathSegments(path).build()

    /**
     * True for an address the service may hand out for a file: https, or the pretend cloud itself.
     * Anything else would let an answer steer the phone to an unencrypted or local address.
     */
    fun mayFetch(url: HttpUrl): Boolean = url.isHttps || (loopback && url.host == api.host && url.port == api.port)

    /** True when [url] is the service itself, the only place the key may go. */
    fun isApi(url: HttpUrl): Boolean = url.scheme == api.scheme && url.host == api.host && url.port == api.port

    companion object {
        val Production = CloudEndpoints(
            api = "https://amr-link.open-design.ai".toHttpUrl(),
            catalogue = "https://amr-api.open-design.ai/api/v1/public/media/catalog".toHttpUrl(),
            loopback = false,
        )

        /**
         * A pretend cloud on this machine (`tools/mock-cloud.py`, or a test server). Only loopback is
         * accepted, so this can never become a way to send a real key somewhere else.
         */
        fun loopback(baseUrl: String): CloudEndpoints {
            val base = requireNotNull(baseUrl.toHttpUrlOrNull()) { "The pretend cloud needs a valid address." }
            require(base.host == "127.0.0.1" || base.host == "localhost") { "The pretend cloud must be on loopback." }
            return CloudEndpoints(
                api = base,
                catalogue = base.newBuilder().addPathSegments("api/v1/public/media/catalog").build(),
                loopback = true,
            )
        }
    }
}
