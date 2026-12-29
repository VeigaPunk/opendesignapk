@file:OptIn(ExperimentalForeignApi::class)

package android.webkit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.View
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import opd.phone.toBytes
import opd.phone.toData
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.HTTPMethod
import platform.UIKit.UIAlertAction
import platform.UIKit.UIAlertActionStyleCancel
import platform.UIKit.UIAlertActionStyleDefault
import platform.UIKit.UIAlertController
import platform.UIKit.UIAlertControllerStyleAlert
import platform.UIKit.UIColor
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UITextField
import platform.UIKit.UIView
import platform.UIKit.setAccessibilityElementsHidden
import platform.WebKit.WKAudiovisualMediaTypeAll
import platform.WebKit.WKContentRuleListStore
import platform.WebKit.WKFrameInfo
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKSnapshotConfiguration
import platform.WebKit.WKUIDelegateProtocol
import platform.WebKit.WKURLSchemeHandlerProtocol
import platform.WebKit.WKURLSchemeTaskProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWindowFeatures
import platform.darwin.NSObject

/**
 * A WKWebView that answers like Android's WebView. Pages live under [opd.jvm.pageScheme], a scheme of
 * the app's own, because WebKit lets no app answer for `https`; what a page may fetch elsewhere is up to
 * the `Content-Security-Policy` that its files are sent with. Homes and offices are closed to it either way.
 */
class WebView(@Suppress("UNUSED_PARAMETER") context: Context) : View() {
    var webViewClient = WebViewClient()
    var webChromeClient: WebChromeClient? = null
    val settings = WebSettings()
    var isVerticalScrollBarEnabled: Boolean
        get() = web.scrollView.showsVerticalScrollIndicator
        set(value) {
            web.scrollView.showsVerticalScrollIndicator = value
        }
    private val bridge = Bridge(this)
    internal val web: WKWebView
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var gone = false

    init {
        val setup = WKWebViewConfiguration()
        setup.setURLSchemeHandler(bridge, opd.jvm.pageScheme)
        setup.allowsInlineMediaPlayback = true
        setup.mediaTypesRequiringUserActionForPlayback = WKAudiovisualMediaTypeAll
        setup.preferences.javaScriptCanOpenWindowsAutomatically = false
        setup.userContentController.addScriptMessageHandler(bridge, "opdPage")
        setup.userContentController.addUserScript(WKUserScript(WATCH, WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart, false))
        web = WKWebView(CGRectMake(0.0, 0.0, 390.0, 800.0), setup)
        web.navigationDelegate = bridge
        web.UIDelegate = bridge
        web.allowsLinkPreview = false
        // A page that sets no colour is white, as in a browser.
        web.backgroundColor = UIColor.whiteColor
    }

    override val native: UIView get() = web
    val url: String? get() = web.URL?.absoluteString
    val scrollY: Int get() = web.scrollView.contentOffset.useContents { y.toInt() }

    fun loadUrl(address: String) {
        val url = NSURL.URLWithString(address) ?: return
        private { if (!gone) web.loadRequest(NSURLRequest.requestWithURL(url)) }
    }

    /** A page of its own, without an address and without access to the app's scheme. */
    @Suppress("UNUSED_PARAMETER")
    fun loadDataWithBaseURL(base: String?, html: String, type: String?, charset: String?, history: String?) = private { if (!gone) web.loadHTMLString(html, null) }

    /** Calls [next] once the rules against private addresses are in place. */
    private fun private(next: () -> Unit) {
        if (ruled) return next()
        val store = WKContentRuleListStore.defaultStore() ?: return next()
        val (name, rules) = if (settings.blockNetworkLoads) "no-network" to CLOSED else "private-hosts" to PRIVATE
        store.compileContentRuleListForIdentifier(name, rules) { rules, _ ->
            opd.phone.onMain {
                rules?.let(web.configuration.userContentController::addContentRuleList)
                ruled = true
                next()
            }
        }
    }
    private var ruled = false

    fun canGoBack(): Boolean = web.canGoBack
    fun goBack() {
        web.goBack()
    }

    fun stopLoading() = web.stopLoading()

    /** Lays a page out that nobody sees. It goes behind everything on screen, since WebKit slows a page without a window down. */
    fun hide(width: Int, height: Int) {
        web.setFrame(CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()))
        web.userInteractionEnabled = false
        web.setAccessibilityElementsHidden(true)
        opd.phone.window?.insertSubview(web, 0)
    }

    fun destroy() {
        if (gone) return
        gone = true
        scope.cancel()
        web.stopLoading()
        web.navigationDelegate = null
        web.UIDelegate = null
        web.configuration.userContentController.removeAllUserScripts()
        web.configuration.userContentController.removeScriptMessageHandlerForName("opdPage")
        web.removeFromSuperview()
    }

    /** The value of the expression [script] as JSON. */
    fun evaluateJavascript(script: String, done: (String?) -> Unit) =
        web.evaluateJavaScript("JSON.stringify(($script) ?? null)") { value, _ -> done(value as? String) }

    /** The top of the page as it is now, [width] pixels wide and at most as high. */
    fun picture(width: Int, done: (Bitmap) -> Unit) {
        val wanted = WKSnapshotConfiguration()
        val (across, down) = web.bounds.useContents { size.width to size.height }
        wanted.rect = CGRectMake(0.0, 0.0, across, minOf(across, down))
        wanted.snapshotWidth = NSNumber(width / density)
        web.takeSnapshotWithConfiguration(wanted) { image, _ ->
            val bytes = image?.let { UIImageJPEGRepresentation(it, 0.95) }?.toBytes() ?: return@takeSnapshotWithConfiguration
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let(done)
        }
    }

    private class Asked(address: String, override val method: String, override val isForMainFrame: Boolean) : WebResourceRequest {
        override val url = Uri.parse(address)
    }

    private inner class Heard(val kind: String, val text: String, val source: String, val line: Int)

    private fun hear(what: Heard) {
        val level = when (what.kind) {
            "error" -> ConsoleMessage.MessageLevel.ERROR
            "warn" -> ConsoleMessage.MessageLevel.WARNING
            "debug" -> ConsoleMessage.MessageLevel.DEBUG
            "blocked" -> {
                // The policy has stopped it already; this is so that the client can say so.
                if ("://" in what.text) scope.launch { withContext(Dispatchers.IO) { webViewClient.shouldInterceptRequest(this@WebView, Asked(what.text, "GET", false)) } }
                return
            }
            "failed" -> return webViewClient.onReceivedError(this, Asked(what.text, "GET", false), WebResourceError("it could not be loaded"))
            else -> ConsoleMessage.MessageLevel.LOG
        }
        webChromeClient?.onConsoleMessage(ConsoleMessage(what.text, what.source.ifEmpty { null }, what.line, level))
    }

    private class Bridge(private val owner: WebView) : NSObject(), WKNavigationDelegateProtocol, WKUIDelegateProtocol, WKScriptMessageHandlerProtocol, WKURLSchemeHandlerProtocol {
        private val open = mutableSetOf<WKURLSchemeTaskProtocol>()

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, startURLSchemeTask: WKURLSchemeTaskProtocol) {
            val task = startURLSchemeTask
            val url = task.request.URL ?: return
            open += task
            val main = task.request.mainDocumentURL?.absoluteString == url.absoluteString
            owner.scope.launch {
                val asked = Asked(url.absoluteString.orEmpty(), task.request.HTTPMethod ?: "GET", main)
                val answer = withContext(Dispatchers.IO) {
                    owner.webViewClient.shouldInterceptRequest(owner, asked)?.let { it to (it.data?.use { body -> body.readBytes() } ?: ByteArray(0)) }
                }
                if (task !in open) return@launch
                open -= task
                val (head, body) = answer ?: (WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), null) to ByteArray(0))
                val type = if (head.encoding != null && (head.mimeType.startsWith("text/") || head.mimeType.endsWith("json") || head.mimeType.endsWith("xml"))) "${head.mimeType}; charset=${head.encoding}" else head.mimeType
                val fields = head.responseHeaders + mapOf("Content-Type" to type, "Content-Length" to body.size.toString())
                task.didReceiveResponse(NSHTTPURLResponse(url, head.statusCode.toLong(), "HTTP/1.1", fields.mapKeys { it.key as Any? }))
                task.didReceiveData(body.toData())
                task.didFinish()
            }
        }

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, stopURLSchemeTask: WKURLSchemeTaskProtocol) {
            open -= stopURLSchemeTask
        }

        override fun userContentController(userContentController: WKUserContentController, didReceiveScriptMessage: WKScriptMessage) {
            val said = didReceiveScriptMessage.body as? Map<*, *> ?: return
            owner.hear(owner.Heard(said["k"].toString(), said["t"].toString(), said["s"]?.toString().orEmpty(), (said["l"] as? Number)?.toInt() ?: 0))
        }

        override fun webView(webView: WKWebView, decidePolicyForNavigationAction: WKNavigationAction, decisionHandler: (WKNavigationActionPolicy) -> Unit) {
            val action = decidePolicyForNavigationAction
            val address = action.request.URL?.absoluteString.orEmpty()
            val frame = action.targetFrame
            val asked = Asked(address, action.request.HTTPMethod ?: "GET", frame?.isMainFrame() ?: true)
            // A frame's own page is up to the policy of the page around it.
            val refused = asked.isForMainFrame && owner.webViewClient.shouldOverrideUrlLoading(owner, asked)
            // There is one window: what wants a new one opens in this one.
            if (!refused && frame == null) webView.loadRequest(action.request)
            decisionHandler(if (refused || frame == null) WKNavigationActionPolicy.WKNavigationActionPolicyCancel else WKNavigationActionPolicy.WKNavigationActionPolicyAllow)
        }

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didStartProvisionalNavigation: WKNavigation?) = owner.webViewClient.onPageStarted(owner, owner.url.orEmpty(), null)

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didCommitNavigation: WKNavigation?) = owner.webViewClient.onPageCommitVisible(owner, owner.url.orEmpty())

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) = owner.webViewClient.onPageFinished(owner, owner.url.orEmpty())

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didFailProvisionalNavigation: WKNavigation?, withError: NSError) = failed(withError)

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didFailNavigation: WKNavigation?, withError: NSError) = failed(withError)

        private fun failed(error: NSError) {
            // -999 is a load that made way for the next one.
            if (error.code != -999L) owner.webViewClient.onPageFinished(owner, owner.url.orEmpty())
        }

        override fun webViewWebContentProcessDidTerminate(webView: WKWebView) {
            owner.webViewClient.onRenderProcessGone(owner, RenderProcessGoneDetail())
        }

        private val seen: Boolean get() = owner.web.window != null && owner.web.userInteractionEnabled

        override fun webView(webView: WKWebView, runJavaScriptAlertPanelWithMessage: String, initiatedByFrame: WKFrameInfo, completionHandler: () -> Unit) {
            val over = opd.phone.top.takeIf { seen } ?: return completionHandler()
            val box = UIAlertController.alertControllerWithTitle(null, runJavaScriptAlertPanelWithMessage, UIAlertControllerStyleAlert)
            box.addAction(UIAlertAction.actionWithTitle("OK", UIAlertActionStyleDefault) { completionHandler() })
            over.presentViewController(box, true, null)
        }

        override fun webView(webView: WKWebView, runJavaScriptConfirmPanelWithMessage: String, initiatedByFrame: WKFrameInfo, completionHandler: (Boolean) -> Unit) {
            val over = opd.phone.top.takeIf { seen } ?: return completionHandler(false)
            val box = UIAlertController.alertControllerWithTitle(null, runJavaScriptConfirmPanelWithMessage, UIAlertControllerStyleAlert)
            box.addAction(UIAlertAction.actionWithTitle("Cancel", UIAlertActionStyleCancel) { completionHandler(false) })
            box.addAction(UIAlertAction.actionWithTitle("OK", UIAlertActionStyleDefault) { completionHandler(true) })
            over.presentViewController(box, true, null)
        }

        override fun webView(webView: WKWebView, runJavaScriptTextInputPanelWithPrompt: String, defaultText: String?, initiatedByFrame: WKFrameInfo, completionHandler: (String?) -> Unit) {
            val over = opd.phone.top.takeIf { seen } ?: return completionHandler(null)
            val box = UIAlertController.alertControllerWithTitle(null, runJavaScriptTextInputPanelWithPrompt, UIAlertControllerStyleAlert)
            box.addTextFieldWithConfigurationHandler { it?.text = defaultText }
            box.addAction(UIAlertAction.actionWithTitle("Cancel", UIAlertActionStyleCancel) { completionHandler(null) })
            box.addAction(UIAlertAction.actionWithTitle("OK", UIAlertActionStyleDefault) { completionHandler((box.textFields?.firstOrNull() as? UITextField)?.text.orEmpty()) })
            over.presentViewController(box, true, null)
        }
    }

    private companion object {
        /** Tells the app what a browser would write to its console. */
        const val WATCH = """(() => {
            const port = webkit.messageHandlers.opdPage, blocked = new Set();
            const send = (k, t, s, l) => { try { port.postMessage({ k, t: String(t).slice(0, 2000), s: s || '', l: l || 0 }); } catch (e) {} };
            const word = (x) => { if (typeof x === 'string') return x; if (x instanceof Error) return String(x); try { return JSON.stringify(x) ?? String(x); } catch (e) { return String(x); } };
            for (const n of ['log', 'info', 'debug', 'warn', 'error']) {
                const old = console[n].bind(console);
                console[n] = (...all) => { old(...all); send(n, all.map(word).join(' ')); };
            }
            addEventListener('error', (e) => {
                const from = e.target && e.target !== window ? e.target.src || e.target.href : null;
                if (typeof from === 'string') { if (!blocked.has(from)) send('failed', from); }
                else send('error', 'Uncaught ' + (e.error ? word(e.error) : e.message), e.filename, e.lineno);
            }, true);
            addEventListener('unhandledrejection', (e) => send('error', 'Uncaught (in promise) ' + word(e.reason)));
            addEventListener('securitypolicyviolation', (e) => { blocked.add(e.blockedURI); send('blocked', e.blockedURI); });
        })()"""

        const val CLOSED = """[{"trigger":{"url-filter":"^(http|ws|ftp)"},"action":{"type":"block"}}]"""

        /** This device, the network it is in, and names that only exist there. */
        val PRIVATE = listOf(
            "localhost[:/]", "[^/]*\\\\.localhost[:/]", "0\\\\.", "127\\\\.", "10\\\\.", "192\\\\.168\\\\.", "169\\\\.254\\\\.", "\\\\[", "172\\\\.1[6-9]\\\\.", "172\\\\.2[0-9]\\\\.", "172\\\\.3[01]\\\\.",
            "100\\\\.6[4-9]\\\\.", "100\\\\.[7-9][0-9]\\\\.", "100\\\\.1[01][0-9]\\\\.", "100\\\\.12[0-7]\\\\.",
            "[^/]*\\\\.local[:/]", "[^/]*\\\\.lan[:/]", "[^/]*\\\\.internal[:/]", "[^/]*\\\\.home\\\\.arpa[:/]",
        ).flatMap { host -> listOf("https?://", "wss?://").map { """{"trigger":{"url-filter":"^$it$host"},"action":{"type":"block"}}""" } }.joinToString(",", "[", "]")
    }
}
