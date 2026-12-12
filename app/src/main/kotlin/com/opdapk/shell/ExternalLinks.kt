package com.opdapk.shell

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent

/**
 * Opens [url] in a browser tab, but only when it is a plain http(s) address. Anything else (a
 * `file:`, `tel:`, `intent:` or `javascript:` URI, a malformed string, a link with embedded
 * credentials) is refused and reported as `false`, so the caller can say so instead of handing an
 * untrusted URI to another app.
 *
 * The intent always carries [Intent.CATEGORY_BROWSABLE] and a browser package is never pinned, so
 * the user keeps the choice of browser. The tab is launched with the app's own task so a back
 * gesture returns here.
 */
fun openWebLink(context: Context, url: String): Boolean {
    val uri = runCatching { Uri.parse(url.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return false
    if (uri.host.isNullOrBlank() || uri.userInfo != null) return false
    val intent = CustomTabsIntent.Builder()
        .setShowTitle(true)
        .build()
        .intent
        .apply {
            action = Intent.ACTION_VIEW
            data = uri
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    return try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}

/** True when [url] is a plain http(s) address this app is willing to hand to a browser. */
fun isWebLink(url: String): Boolean {
    val uri = runCatching { Uri.parse(url.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase()
    return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
}
