package com.opdapk.nav

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.os.BundleCompat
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

    /** Media shared from another app: uploaded into the library. Only `content://` URIs survive intake. */
    data class SharedMedia(val uris: List<Uri>, val mimeType: String?) : LaunchRequest

    companion object {
        private const val MAX_SHARED_ITEMS = 10
        private const val CONTENT_SCHEME = "content"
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
            val stream = intent.sharedUriCandidates().firstOrNull()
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
            val uris = intent.sharedUriCandidates().take(MAX_SHARED_ITEMS)
            if (uris.isEmpty()) return null
            return SharedMedia(uris, intent.type)
        }

        /**
         * Every URI the intent offers for upload, in sender order.
         *
         * Senders disagree about where the payload lives: some set [Intent.clipData] (which makes the
         * platform drop `EXTRA_STREAM` from the extras handed to us), some send one parcelable or a list
         * there, and `am --esa`/`--esal` arrive as plain strings. All forms are merged instead of trusting
         * one. Only `content://` URIs survive, because a `file://` path from another app is not ours to
         * read. Duplicates are removed keeping the first occurrence, and [MAX_SHARED_ITEMS] is applied
         * afterwards by the caller.
         */
        private fun Intent.sharedUriCandidates(): List<Uri> {
            val candidates = buildList {
                clipData?.let { clip ->
                    for (index in 0 until clip.itemCount) clip.getItemAt(index)?.uri?.let(::add)
                }
                addAll(streamUris())
            }
            return candidates
                .filter { it.scheme.equals(CONTENT_SCHEME, ignoreCase = true) }
                .distinct()
        }

        private fun Intent.streamUris(): List<Uri> {
            val extras = extras ?: return emptyList()
            typedStreamUris(extras)?.takeIf { it.isNotEmpty() }?.let { return it }
            return extras.rawStreamUris()
        }

        /**
         * The typed read is only on API 33+, and only the compat helpers may look at parcelables.
         * Strings, arrays and iterables return null here and are handled by [rawStreamUris].
         */
        private fun typedStreamUris(extras: Bundle): List<Uri>? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
            val single = runCatching {
                BundleCompat.getParcelable(extras, Intent.EXTRA_STREAM, Uri::class.java)
            }.getOrNull()
            if (single != null) return listOf(single)
            val list = runCatching {
                BundleCompat.getParcelableArrayList(extras, Intent.EXTRA_STREAM, Uri::class.java)
            }.getOrNull()
            return list?.filterIsInstance<Uri>()
        }

        // The untyped read is deprecated on API 33+, but it is the only accessor that returns
        // whatever the sender actually put there: a Uri, a String, an array or a list. The typed
        // helpers above have already had their turn.
        @Suppress("DEPRECATION")
        private fun Bundle.rawStreamUris(): List<Uri> = when (val raw = get(Intent.EXTRA_STREAM)) {
            is Uri -> listOf(raw)
            is String -> listOf(Uri.parse(raw))
            is Array<*> -> raw.uriElements()
            is Iterable<*> -> raw.uriElements()
            else -> emptyList()
        }

        private fun Array<*>.uriElements(): List<Uri> = mapNotNull { it.uriOrNull() }

        private fun Iterable<*>.uriElements(): List<Uri> = mapNotNull { it.uriOrNull() }

        private fun Any?.uriOrNull(): Uri? = when (this) {
            is Uri -> this
            is String -> Uri.parse(this)
            else -> null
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

/** Pasting an Open Design key. [replacing] is the id of a saved key that is refused and makes way for it. */
@Serializable
data class CloudKeyRoute(val replacing: String? = null)

@Serializable
data object SettingsAppRoute

@Serializable
data object DevicesRoute

@Serializable
data object ConnectionsRoute

@Serializable
data object VoiceRoute

/** One service, by its id. */
@Serializable
data class ConnectionRoute(val service: String)

@Serializable
data object LicensesRoute
