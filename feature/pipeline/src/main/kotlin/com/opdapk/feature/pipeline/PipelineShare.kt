package com.opdapk.feature.pipeline

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import com.opdapk.core.model.Asset
import com.opdapk.core.model.Platform
import com.opdapk.core.network.GatewayApi
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the platform app situation looks like on this device, probed at runtime. */
data class ShareTargets(
    val mimeType: String,
    val handlerPackages: List<String>,      // packages with a matching exported SEND activity
    val preferredPackages: List<String>,    // platform's preferred packages that are actually present in handlerPackages
    val multiplePreferred: Boolean,          // more than one preferred package is present
)

/** A share intent that is ready to start, plus what the UI must say about it. */
data class SharePlan(
    val intent: Intent,
    val chooser: Boolean,        // true → start through Intent.createChooser
    val pinnedPackage: String?,  // non-null → the intent already targets this package
    val explanation: String,     // one sentence the UI shows before/after launching
)

/** What the UI shows when a share cannot start. */
data class ShareBlocked(
    val title: String,
    val message: String,
    val webUrl: String?,         // http(s) entry URL the user may open instead, or null
)

/** The pure decision, free of Android types. */
sealed interface ShareDecision {
    data class Pinned(val packageName: String, val explanation: String) : ShareDecision
    data class Chooser(val explanation: String) : ShareDecision
    data class Blocked(val title: String, val message: String, val webUrl: String?) : ShareDecision
}

/** The seam: everything that needs a real device. */
interface ShareGateway {
    /** Packages that can handle this exact SEND intent, from PackageManager. */
    fun handlers(intent: Intent): List<String>

    /** A content:// URI for the asset bytes, or null when they cannot be materialised. */
    suspend fun contentUri(asset: Asset): Uri?

    fun mimeType(uri: Uri, asset: Asset): String
    fun start(intent: Intent)

    /** This app's own activities that match the share, so a chooser never offers the app its own file. */
    fun selfComponents(intent: Intent): List<ComponentName> = emptyList()
}

sealed interface ShareOutcome {
    data class Ready(val plan: SharePlan) : ShareOutcome
    data class Blocked(val blocked: ShareBlocked) : ShareOutcome
    data class Failed(val blocked: ShareBlocked) : ShareOutcome
}

object PipelineShare {
    /** Packages documented or reported to accept a shared video, per platform id. */
    val preferredPackages: Map<String, List<String>> = mapOf(
        "youtube" to listOf("com.google.android.youtube"),
        "tiktok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        "x" to listOf("com.twitter.android"),
        "vimeo" to listOf("com.vimeo.android.videoapp"),
        // "pornhub" is deliberately absent: web-only, no Android share target.
    )

    /** Platforms with no Android share target at all; the UI offers the web uploader instead. */
    val webOnly: Set<String> = setOf("pornhub")

    /** Decision from already-probed targets. Pure: no Android types at runtime. */
    fun decide(platform: Platform, targets: ShareTargets, webUrl: String?): ShareDecision {
        val preferred = preferredPackages[platform.id]
        val webOnlyPlatform = platform.id in webOnly
        if (webOnlyPlatform || (preferred == null && targets.handlerPackages.isEmpty())) {
            val message = if (webOnlyPlatform) {
                "Upload in the signed-in web uploader instead; this app does not push the file anywhere."
            } else {
                "No app on this device can take this video. Open the platform's uploader yourself, or use another transport."
            }
            return ShareDecision.Blocked(
                title = "${platform.name} has no share target on this device",
                message = message,
                webUrl = webUrl,
            )
        }
        if (targets.preferredPackages.size == 1) {
            return ShareDecision.Pinned(
                packageName = targets.preferredPackages.single(),
                explanation = "Opening ${platform.name}. The app owns the upload; this app cannot verify its AI label.",
            )
        }
        if (targets.multiplePreferred) {
            return ShareDecision.Chooser(
                "${targets.preferredPackages.size} ${platform.name} apps can take this video; choose one in the share sheet.",
            )
        }
        val base = "${platform.name} does not expose a share target here; " +
            "the share sheet shows what can take this video."
        val absentPreferred = preferred.orEmpty().any { it !in targets.handlerPackages }
        val explanation = if (absentPreferred) {
            base + " This app cannot tell whether ${platform.name} is installed; " +
                "only a share target can be proven."
        } else {
            base
        }
        return ShareDecision.Chooser(explanation)
    }

    /** An https entry URL from the platform's available transports, or null. */
    fun webEntryUrl(platform: Platform): String? =
        platform.transports
            .firstOrNull { it.available && it.entryUrl?.startsWith("https://") == true }
            ?.entryUrl

    fun buildSendIntent(uri: Uri, mimeType: String, label: String): Intent {
        val intent = Intent(Intent.ACTION_SEND)
        intent.type = mimeType
        intent.putExtra(Intent.EXTRA_STREAM, uri)
        intent.clipData = ClipData.newRawUri(label, uri)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return intent
    }

    /** This app's own SEND targets are not share destinations: a chooser must never offer it its own file. */
    internal fun handlersExcludingSelf(packageName: String, handlerPackages: List<String>): List<String> =
        handlerPackages.filter { it != packageName }

    /** The pure part of [probeTargets]: preferred packages are only believed when a handler proves them. */
    internal fun targetsFor(
        platform: Platform,
        mimeType: String,
        handlerPackages: List<String>,
    ): ShareTargets {
        val present = preferredPackages[platform.id]
            .orEmpty()
            .filter { it in handlerPackages }
        return ShareTargets(
            mimeType = mimeType,
            handlerPackages = handlerPackages,
            preferredPackages = present,
            multiplePreferred = present.size > 1,
        )
    }

    /** Probe the device, then decide. */
    fun probeTargets(platform: Platform, mimeType: String, gateway: ShareGateway): ShareTargets {
        val probe = buildSendIntent(Uri.EMPTY, mimeType, "Share video")
        return targetsFor(platform, mimeType, gateway.handlers(probe))
    }

    /** Materialise the bytes, probe, decide and start. Never throws for an expected failure. */
    suspend fun share(platform: Platform, asset: Asset, gateway: ShareGateway): ShareOutcome {
        val uri = gateway.contentUri(asset)
            ?: return ShareOutcome.Failed(
                ShareBlocked(
                    title = "The file could not be prepared",
                    message = "The bytes could not be read from the gateway, so nothing was shared.",
                    webUrl = null,
                ),
            )
        val mime = gateway.mimeType(uri, asset)
        if (!mime.startsWith("video/") && !mime.startsWith("image/")) {
            return ShareOutcome.Blocked(
                ShareBlocked(
                    title = "This asset cannot be shared",
                    message = "A $mime file has no share target for ${platform.name}.",
                    webUrl = webEntryUrl(platform),
                ),
            )
        }
        val targets = probeTargets(platform, mime, gateway)
        return when (val decision = decide(platform, targets, webEntryUrl(platform))) {
            is ShareDecision.Blocked -> ShareOutcome.Blocked(
                ShareBlocked(decision.title, decision.message, decision.webUrl),
            )
            is ShareDecision.Pinned -> {
                val send = buildSendIntent(uri, mime, asset.name.ifBlank { "Shared video" })
                val pinned = Intent(send).setPackage(decision.packageName)
                try {
                    gateway.start(pinned)
                    ShareOutcome.Ready(
                        SharePlan(
                            intent = pinned,
                            chooser = false,
                            pinnedPackage = decision.packageName,
                            explanation = decision.explanation,
                        ),
                    )
                } catch (e: ActivityNotFoundException) {
                    fallbackChooser(platform, send, gateway)
                } catch (e: SecurityException) {
                    fallbackChooser(platform, send, gateway)
                }
            }
            is ShareDecision.Chooser -> {
                val chooserIntent = chooserFor(
                    send = buildSendIntent(uri, mime, asset.name.ifBlank { "Shared video" }),
                    gateway = gateway,
                )
                gateway.start(chooserIntent)
                ShareOutcome.Ready(
                    SharePlan(
                        intent = chooserIntent,
                        chooser = true,
                        pinnedPackage = null,
                        explanation = decision.explanation,
                    ),
                )
            }
        }
    }

    /** The chooser the pinned start falls back to; the receiving app owns the upload. */
    private fun fallbackChooser(platform: Platform, send: Intent, gateway: ShareGateway): ShareOutcome {
        val chooserIntent = chooserFor(send, gateway)
        gateway.start(chooserIntent)
        return ShareOutcome.Ready(
            SharePlan(
                intent = chooserIntent,
                chooser = true,
                pinnedPackage = null,
                explanation = "The app for ${platform.name} did not open, so the share sheet was opened " +
                    "instead. The receiving app owns the upload.",
            ),
        )
    }

    /**
     * The system chooser, without this app's own share targets: the app declares `ACTION_SEND`
     * filters for files it receives, so a chooser would otherwise offer it the file it just made.
     */
    private fun chooserFor(send: Intent, gateway: ShareGateway): Intent {
        val chooser = Intent.createChooser(send, "Share video")
            .putExtra(Intent.EXTRA_TITLE, "Share video")
        val own = gateway.selfComponents(send)
        if (own.isNotEmpty()) {
            chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, own.toTypedArray())
        }
        return chooser
    }
}

/** The production gateway over a real device. */
class AndroidShareGateway(
    private val context: Context,
    private val api: GatewayApi,
) : ShareGateway {

    override fun handlers(intent: Intent): List<String> {
        val packages = context.packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo?.packageName }
            .distinct()
        return PipelineShare.handlersExcludingSelf(context.packageName, packages)
    }

    override fun selfComponents(intent: Intent): List<ComponentName> =
        context.packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo }
            .filter { it.packageName == context.packageName }
            .map { ComponentName(it.packageName, it.name) }
            .distinct()

    override suspend fun contentUri(asset: Asset): Uri? {
        return try {
            val content = api.assetContent(asset.id)
            withContext(Dispatchers.IO) {
                val directory = File(context.cacheDir, "shared")
                if (!directory.exists() && !directory.mkdirs()) return@withContext null
                val file = File(directory, sharedFileName(asset))
                // The fresh bytes always replace whatever a previous share left under this name, so a
                // stale file can never be handed out; an open handle from an earlier share must not
                // block the new one.
                file.writeBytes(content.bytes)
                FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("PipelineShare", "could not prepare the share file: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    override fun mimeType(uri: Uri, asset: Asset): String =
        context.contentResolver.getType(uri) ?: asset.mime.ifBlank { "video/mp4" }

    override fun start(intent: Intent) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** A provider-safe file name: letters, digits, `.`, `-` and `_` only, at most 80 characters. */
    private fun sharedFileName(asset: Asset): String {
        val extension = asset.mime.substringAfter('/', "").substringBefore(';').trim().ifBlank { "bin" }
        val fallback = "asset.$extension"
        val safe = asset.name.ifBlank { fallback }
            .map { character ->
                if (character.isLetterOrDigit() || character == '.' || character == '-' || character == '_') {
                    character
                } else {
                    '_'
                }
            }
            .joinToString("")
            .take(80)
        return safe.takeUnless { it.isEmpty() || it == "." || it == ".." } ?: fallback
    }
}
