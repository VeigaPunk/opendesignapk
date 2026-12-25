package com.opdcode.run

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.opdcode.BuildConfig
import com.opdcode.engine.preview.PreviewDecision
import com.opdcode.engine.preview.PreviewServer
import java.io.ByteArrayInputStream

/**
 * The settings every WebView of this app gets. Generated pages are untrusted: they run scripts, but
 * reach no files, no content providers, no cookies, no app code and no other window.
 */
@SuppressLint("SetJavaScriptEnabled")
fun secure(web: WebView) {
    // Without a fixed size WebView lays the page out as tall as its content, and height: 100% or 100vh becomes 0.
    web.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    web.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        @Suppress("DEPRECATION")
        allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        allowUniversalAccessFromFileURLs = false
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        setGeolocationEnabled(false)
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        mediaPlaybackRequiresUserGesture = true
        // The project itself is served with no-store; what a script host sends may be kept.
        cacheMode = WebSettings.LOAD_DEFAULT
        useWideViewPort = true
        loadWithOverviewMode = true
        // The page is shown as built; the person's font scale applies to the app around it.
        textZoom = 100
        setSupportZoom(true)
        builtInZoomControls = true
        displayZoomControls = false
    }
    CookieManager.getInstance().apply {
        setAcceptCookie(false)
        setAcceptThirdPartyCookies(web, false)
    }
    WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
    blockServiceWorkers()
}

/** A service worker loads outside the page's client, where nothing would decide what it may reach. */
private fun blockServiceWorkers() {
    ServiceWorkerController.getInstance().apply {
        serviceWorkerWebSettings.blockNetworkLoads = true
        serviceWorkerWebSettings.allowContentAccess = false
        serviceWorkerWebSettings.allowFileAccess = false
        setServiceWorkerClient(object : ServiceWorkerClient() {
            override fun shouldInterceptRequest(request: WebResourceRequest) =
                WebResourceResponse("text/plain", "utf-8", 403, "Service workers are off in the preview", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        })
    }
}

/** Answers a page's requests from [server]. Called on WebView's own threads unless noted. */
abstract class ProjectWebClient(private val server: PreviewServer) : WebViewClient() {

    /** On the main thread: a request of the page that got nothing, in words for the person or the model. */
    abstract fun onFailedRequest(description: String)

    /** The page wants to leave the project. Nothing opens unless this asks for it. */
    open fun onLeave(url: Uri) = Unit

    /** A page that crashes its renderer must not take the app with it, which is what the default does. */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean = true

    final override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val decision = server.decide(request.url.toString(), request.method, request.isForMainFrame)
        if (decision !is PreviewDecision.Serve) return null
        val answer = decision.response
        if (answer.status >= 400 && !request.url.path.orEmpty().endsWith("/favicon.ico")) {
            val path = server.pathOf(request.url.toString())
            val description = if (path != null) "$path is not in the project" else "${request.url} was blocked by the preview"
            view.post { onFailedRequest(description) }
        }
        return WebResourceResponse(answer.mime, "utf-8", answer.status, answer.reason, answer.headers, answer.body)
    }

    final override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (server.isOwn(request.url.toString())) return false
        if (request.isForMainFrame) onLeave(request.url)
        return true
    }

    final override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (!server.isOwn(request.url.toString())) onFailedRequest("${request.url} did not load: ${error.description}")
    }

    final override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        if (!server.isOwn(request.url.toString()) && response.reasonPhrase != "Blocked by the preview") {
            onFailedRequest("${request.url} answered ${response.statusCode}")
        }
    }
}

/** A console message as one line, or null for the browser's echo of a request already reported. */
fun consoleLine(server: PreviewServer, message: ConsoleMessage): String? {
    val text = message.message().orEmpty().trim()
    if (text.isEmpty() || text.startsWith("Failed to load resource")) return null
    val source = message.sourceId()?.let { server.pathOf(it) }
    return text.take(400) + if (source != null) " ($source:${message.lineNumber()})" else ""
}
