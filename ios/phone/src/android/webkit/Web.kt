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

class WebResourceResponse(val mimeType: String, val encoding: String?, val statusCode: Int, val reasonPhrase: String, val responseHeaders: Map<String, String>, val data: InputStream?)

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
