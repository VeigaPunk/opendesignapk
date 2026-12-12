package com.opdapk.nav

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import kotlinx.serialization.Serializable

/** The fields a pairing QR or `opdapk://pair` deep link carries. */
data class PairingLink(
    val url: String?,
    val code: String?,
    val fingerprint: String?,
) {
    companion object {
        private const val SCHEME = "opdapk"
        private const val HOST = "pair"

        /** Accepts the full pairing URI; anything else parses to null. */
        fun parse(raw: String?): PairingLink? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            val uri = runCatching { Uri.parse(text) }.getOrNull() ?: return null
            if (!uri.scheme.equals(SCHEME, ignoreCase = true) || !uri.host.equals(HOST, ignoreCase = true)) return null
            return fromUri(uri)
        }

        fun fromUri(uri: Uri): PairingLink = PairingLink(
            url = uri.getQueryParameter("url"),
            code = uri.getQueryParameter("code"),
            fingerprint = uri.getQueryParameter("fp"),
        )
    }
}

/** What the user sent to the app from outside: a deep link, a shared link, or shared media. */
sealed interface LaunchRequest {
    data class PairWith(val link: PairingLink) : LaunchRequest

    /** A URL shared from another app: clipped into a design project. */
    data class SharedLink(val url: String, val title: String?) : LaunchRequest

    /** Media shared from another app: uploaded into the library. */
    data class SharedMedia(val uris: List<Uri>, val mimeType: String?) : LaunchRequest

    companion object {
        private const val MAX_SHARED_ITEMS = 10
        private val urlPattern = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

        fun from(intent: Intent?): LaunchRequest? {
            if (intent == null) return null
            return when (intent.action) {
                Intent.ACTION_VIEW -> intent.data?.let { uri ->
                    if (uri.scheme.equals("opdapk", ignoreCase = true) && uri.host.equals("pair", ignoreCase = true)) {
                        PairWith(PairingLink.fromUri(uri))
                    } else {
                        null
                    }
                }

                Intent.ACTION_SEND -> single(intent)
                Intent.ACTION_SEND_MULTIPLE -> multiple(intent)

                // Launcher, recents and everything else.
                else -> null
            }
        }

        private fun single(intent: Intent): LaunchRequest? {
            val mimeType = intent.type
            val stream = intent.streamUri()
            if (stream != null && mimeType != null && !mimeType.startsWith("text/")) {
                return SharedMedia(listOf(stream), mimeType)
            }
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                ?: intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()
            val title = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()
            val url = text?.let { urlPattern.find(it)?.value }
            return if (url != null) SharedLink(url, title) else null
        }

        private fun multiple(intent: Intent): LaunchRequest? {
            val uris = buildList {
                intent.clipData?.let { clip ->
                    for (index in 0 until minOf(clip.itemCount, MAX_SHARED_ITEMS)) {
                        clip.getItemAt(index)?.uri?.let(::add)
                    }
                }
                if (isEmpty()) streamUriList(intent).forEach { add(it) }
            }.distinct().take(MAX_SHARED_ITEMS)
            if (uris.isEmpty()) return null
            return SharedMedia(uris, intent.type)
        }

        @Suppress("DEPRECATION")
        private fun Intent.streamUri(): Uri? =
            (getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)

        @Suppress("DEPRECATION")
        private fun streamUriList(intent: Intent): List<Uri> {
            val extras: Bundle = intent.extras ?: return emptyList()
            return extras.getParcelableArrayList<Uri>(Intent.EXTRA_STREAM)
                ?.filterIsInstance<Uri>()
                .orEmpty()
        }
    }
}

@Serializable
data object StartRoute

@Serializable
data object OnboardingRoute

@Serializable
data class PairingRoute(
    val url: String? = null,
    val code: String? = null,
    val fingerprint: String? = null,
    val scan: Boolean = false,
    /** True when a `opdapk://pair` link opened the screen, so an empty link can be told apart from a scan. */
    val fromLink: Boolean = false,
)

@Serializable
data object SettingsAppRoute

@Serializable
data object DevicesRoute

@Serializable
data object LicensesRoute
