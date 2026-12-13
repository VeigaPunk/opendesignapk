package com.opdapk.core.model

/** One decoded `GET /v1/events` frame. */
sealed interface GatewayEvent {
    /** A job was created or changed. */
    data class JobChanged(val job: Job) : GatewayEvent

    /** An asset was created or changed. */
    data class AssetChanged(val asset: Asset) : GatewayEvent

    /** Keep-alive, every 15 s. */
    data object Ping : GatewayEvent

    /** The stream dropped; the next connection refetches every list first. */
    data class Disconnected(val reason: String? = null) : GatewayEvent

    /** The stream is live. Emitted after each (re)connect. */
    data object Connected : GatewayEvent
}

/** One frame of an Open Design SSE answer (`event:`, `data:`, optional `id:`). */
data class OdEvent(
    val event: String? = null,
    val data: String = "",
    val id: String? = null,
)
