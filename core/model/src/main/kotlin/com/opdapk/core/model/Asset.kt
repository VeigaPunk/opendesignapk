package com.opdapk.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class AssetKind {
    @SerialName("image") IMAGE,
    @SerialName("video") VIDEO,
    @SerialName("audio") AUDIO,
    @SerialName("document") DOCUMENT,
    @SerialName("other") OTHER,
    @SerialName("unknown") UNKNOWN,
    ;

    val mimeHint: String
        get() = when (this) {
            IMAGE -> "image/*"
            VIDEO -> "video/*"
            AUDIO -> "audio/*"
            DOCUMENT -> "application/*"
            OTHER, UNKNOWN -> "*/*"
        }
}

@Serializable
enum class AssetOrigin {
    @SerialName("upload") UPLOAD,
    @SerialName("amr") AMR,
    @SerialName("compose") COMPOSE,
    @SerialName("render") RENDER,
    @SerialName("metadata") METADATA,
    @SerialName("od-export") OD_EXPORT,
    @SerialName("od-media") OD_MEDIA,
    @SerialName("unknown") UNKNOWN,
    ;

    val label: String
        get() = when (this) {
            UPLOAD -> "Uploaded"
            AMR -> "AI generated"
            COMPOSE -> "Composed"
            RENDER -> "Rendered"
            METADATA -> "Metadata"
            OD_EXPORT -> "Design export"
            OD_MEDIA -> "Design media"
            UNKNOWN -> "Other"
        }
}

@Serializable
data class Asset(
    val id: String,
    val kind: AssetKind = AssetKind.UNKNOWN,
    val mime: String = "application/octet-stream",
    val bytes: Long = 0,
    val sha256: String = "",
    val name: String = "",
    val width: Int? = null,
    val height: Int? = null,
    val durationSec: Double? = null,
    val createdAt: String? = null,
    val origin: AssetOrigin = AssetOrigin.UNKNOWN,
    val synthetic: Boolean = false,
    val provenance: JsonObject? = null,
    val jobId: String? = null,
    /**
     * Which saved Open Design key made this: the short fingerprint of the key, never the key. Only set
     * for work this phone did itself; a gateway does not send it.
     */
    val account: String? = null,
) {
    val aspectRatio: Float?
        get() {
            val w = width ?: return null
            val h = height ?: return null
            if (w <= 0 || h <= 0) return null
            return w.toFloat() / h
        }

    val sizeLabel: String
        get() = when {
            bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1_000_000_000.0)
            bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
            bytes >= 1_000 -> "%.0f KB".format(bytes / 1_000.0)
            else -> "$bytes B"
        }

    val durationLabel: String?
        get() {
            val total = durationSec?.toLong() ?: return null
            val minutes = total / 60
            val seconds = total % 60
            return "%d:%02d".format(minutes, seconds)
        }

    /** Disclosure rule: a synthetic asset needs an acknowledgement before upload or share. */
    val requiresDisclosure: Boolean
        get() = synthetic || origin == AssetOrigin.AMR || origin == AssetOrigin.COMPOSE ||
            origin == AssetOrigin.OD_MEDIA
}
