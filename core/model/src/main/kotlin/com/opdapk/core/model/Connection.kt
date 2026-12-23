package com.opdapk.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** `GET /v1/health` — the only unauthenticated read. */
@Serializable
data class Health(
    val ok: Boolean = false,
    val name: String = "",
    val version: String = "",
    val tls: Boolean = false,
)

@Serializable
data class GatewayInfo(
    val name: String = "",
    val version: String = "",
)

@Serializable
data class PairRequest(
    val code: String,
    val deviceName: String,
)

@Serializable
data class PairResponse(
    val token: String,
    val deviceId: String,
    val gateway: GatewayInfo = GatewayInfo(),
)

/**
 * Paired-device row. The contract fixes the route but not the field names; every field is optional
 * so a differently shaped gateway still lists.
 */
@Serializable
data class Device(
    val id: String = "",
    val name: String = "",
    val createdAt: String? = null,
    val lastSeenAt: String? = null,
    val current: Boolean? = null,
    val revoked: Boolean? = null,
)

/** `GET /v1/status`. */
@Serializable
data class Status(
    val gateway: GatewayInfo = GatewayInfo(),
    val amr: AmrStatus = AmrStatus(),
    val openDesign: OpenDesignStatus = OpenDesignStatus(),
    val pipeline: PipelineStatus = PipelineStatus(),
    val budget: BudgetStatus = BudgetStatus(),
)

@Serializable
data class AmrStatus(
    val configured: Boolean = false,
    val baseUrl: String? = null,
)

@Serializable
data class OpenDesignStatus(
    val reachable: Boolean = false,
    val daemonUrl: String? = null,
    val version: String? = null,
    /** `desktop`, `headless` or `none`; decides which export formats work. */
    val renderer: String? = null,
)

@Serializable
data class PipelineStatus(
    val ffmpeg: Boolean = false,
    val ffprobe: Boolean = false,
    val chromium: Boolean = false,
    val mediaVersion: String? = null,
)

@Serializable
data class BudgetStatus(
    val paidPerDay: Int? = null,
    val usedToday: Int = 0,
) {
    val remaining: Int? get() = paidPerDay?.let { (it - usedToday).coerceAtLeast(0) }
}

/** What the app is connected to: a gateway on the person's computer, or Open Design Cloud directly. */
@Serializable
enum class ConnectionMode {
    @SerialName("gateway") GATEWAY,
    @SerialName("cloud") CLOUD,
}

/** Where the app is with its gateway. `UNAUTHORIZED` means the token was rejected: re-pair. */
@Serializable
enum class ConnectionState {
    @SerialName("unpaired") UNPAIRED,
    @SerialName("connecting") CONNECTING,
    @SerialName("online") ONLINE,
    @SerialName("offline") OFFLINE,
    @SerialName("unauthorized") UNAUTHORIZED,
    @SerialName("unknown") UNKNOWN,
}
