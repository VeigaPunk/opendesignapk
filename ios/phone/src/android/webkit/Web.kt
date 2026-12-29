package android.webkit

import android.graphics.Bitmap
import android.net.Uri
import java.io.InputStream

/** The parts of Android's WebView API that the apps use, on top of WKWebView; see [WebView]. */
interface WebResourceRequest {
    val url: Uri
    val method: String
    val isForMainFrame: Boolean
}

class WebResourceResponse(mimeType: String?, val encoding: String?, val statusCode: Int, val reasonPhrase: String, val responseHeaders: Map<String, String>, val data: InputStream?) {
    val mimeType: String = mimeType ?: "application/octet-stream"
}

class WebResourceError internal constructor(val description: String)
class RenderProcessGoneDetail internal constructor()

class ConsoleMessage internal constructor(private val text: String, private val source: String?, private val line: Int, private val level: MessageLevel) {
    enum class MessageLevel { TIP, LOG, WARNING, ERROR, DEBUG }

    fun message(): String? = text
    fun sourceId(): String? = source
    fun lineNumber(): Int = line
    fun messageLevel(): MessageLevel = level
}

open class WebViewClient {
    /** Asked on a background thread for addresses under the app's own scheme, and for those a page's policy has blocked. */
    open fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = null
    open fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false
    open fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) = Unit
    open fun onPageCommitVisible(view: WebView, url: String) = Unit
    open fun onPageFinished(view: WebView, url: String) = Unit
    open fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) = Unit
    open fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) = Unit
    open fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean = false
}

open class WebChromeClient {
    open fun onConsoleMessage(message: ConsoleMessage): Boolean = false
}

/** What the apps may switch at a page. Files and other apps' content are never open to one here. */
class WebSettings internal constructor() {
    var javaScriptEnabled = true
    var domStorageEnabled = true
    var allowFileAccess = false
    var allowContentAccess = false
    var allowFileAccessFromFileURLs = false
    var allowUniversalAccessFromFileURLs = false
    var javaScriptCanOpenWindowsAutomatically = false
    var blockNetworkImage = false

    /** Closes the whole network to the page. Set it before the first page. */
    var blockNetworkLoads = false
    var mediaPlaybackRequiresUserGesture = true
    var cacheMode = LOAD_NO_CACHE
    fun setSupportMultipleWindows(@Suppress("UNUSED_PARAMETER") value: Boolean) = Unit

    companion object {
        const val LOAD_NO_CACHE = 2
    }
}
