package com.opdcode.run

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import com.opdcode.engine.agent.CodeRunner
import com.opdcode.engine.agent.PreviewChecker
import com.opdcode.engine.agent.PreviewReport
import com.opdcode.engine.agent.PreviewWidth
import com.opdcode.engine.agent.RunReport
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.long
import com.opdcode.engine.net.parseJson
import com.opdcode.engine.net.text
import com.opdcode.engine.preview.PreviewServer
import java.util.Base64
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive

/** Opens a page or runs a program of the project in a WebView nobody sees and reports what came of it. */
class WebViewChecker(private val context: Context, private val server: PreviewServer) : PreviewChecker, CodeRunner {

    override suspend fun check(path: String, width: PreviewWidth): PreviewReport = one.withLock {
        withContext(Dispatchers.Main) { load(path, width) }
    }

    override suspend fun run(path: String, input: String, arguments: String): RunReport = one.withLock {
        withContext(Dispatchers.Main) { runProgram(path, input, arguments) }
    }

    private suspend fun runProgram(path: String, input: String, arguments: String): RunReport {
        val loaded = CompletableDeferred<Boolean>()
        val web = try {
            WebView(context)
        } catch (e: RuntimeException) {
            return RunReport(false, "", "this phone's WebView is not available: ${e.message}")
        }
        try {
            secure(web)
            web.webViewClient = object : ProjectWebClient(server) {
                override fun onFailedRequest(description: String) = Unit
                override fun onPageFinished(view: WebView, url: String) {
                    loaded.complete(true)
                }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    loaded.complete(false)
                    crashed = true
                    return true
                }
            }
            crashed = false
            web.loadUrl(server.showUrl(path))
            if (withTimeoutOrNull(LOAD_MILLIS) { loaded.await() } != true) return RunReport(false, "", "the program could not be started on this phone")
            web.evaluate("window.opd.start(${JsonPrimitive(input)}, ${JsonPrimitive(arguments)})")
            var preparing = 0L
            var running = 0L
            while (true) {
                delay(POLL_MILLIS)
                if (crashed) return RunReport(false, "", "it used too much memory and was stopped")
                // evaluateJavascript hands over JSON, so the object arrives as it is.
                val state = parseJson(withTimeoutOrNull(5_000) { web.evaluate("window.opd.state()") }.orEmpty())
                val output = state.at("output").text.orEmpty()
                when (state.at("state").text) {
                    "done" -> return RunReport(true, output, "finished without errors", madeFiles(web), deletedFiles(web))
                    "failed" -> return RunReport(false, output, state.at("message").text.orEmpty().replaceFirstChar(Char::lowercase), madeFiles(web), deletedFiles(web))
                    "running" -> running += POLL_MILLIS
                    else -> preparing += POLL_MILLIS
                }
                if (running > RUN_MILLIS) return RunReport(false, output, "still running after ${RUN_MILLIS / 1000} seconds, so it was stopped")
                if (preparing > PREPARE_MILLIS) {
                    return RunReport(false, output, "could not start. ${state.at("message").text.orEmpty()}. Running needs an internet connection the first time")
                }
            }
        } finally {
            web.stopLoading()
            web.destroy()
        }
    }

    private suspend fun madeFiles(web: WebView): List<RunReport.MadeFile> =
        parseJson(withTimeoutOrNull(10_000) { web.evaluate("window.opd.files()") }.orEmpty()).arr.orEmpty().mapNotNull { file ->
            val content = runCatching { Base64.getDecoder().decode(file.at("base64").text) }.getOrNull() ?: return@mapNotNull null
            RunReport.MadeFile(file.at("path").text ?: return@mapNotNull null, content)
        }

    private suspend fun deletedFiles(web: WebView): List<String> =
        parseJson(withTimeoutOrNull(10_000) { web.evaluate("window.opd.deleted()") }.orEmpty()).arr.orEmpty().mapNotNull { it.text }

    /** Set on the main thread, where the only reader is too. */
    private var crashed = false

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun load(path: String, width: PreviewWidth): PreviewReport {
        val errors = LinkedHashSet<String>()
        val failed = LinkedHashSet<String>()
        val loaded = CompletableDeferred<Boolean>()
        val web = try {
            WebView(context)
        } catch (e: RuntimeException) {
            return PreviewReport(loaded = false, errors = listOf("This phone's WebView is not available: ${e.message}"))
        }
        try {
            secure(web)
            web.webViewClient = object : ProjectWebClient(server) {
                override fun onFailedRequest(description: String) {
                    failed += description
                }
                override fun onPageFinished(view: WebView, url: String) {
                    loaded.complete(true)
                }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    errors += "The page used too much memory or crashed the browser."
                    loaded.complete(false)
                    return true
                }
            }
            web.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) consoleLine(server, message)?.let { errors += it }
                    return true
                }
            }
            val density = context.resources.displayMetrics.density
            val pixelsWide = (width.dp * density).toInt()
            val pixelsHigh = (HEIGHT_DP * density).toInt()
            web.measure(
                View.MeasureSpec.makeMeasureSpec(pixelsWide, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(pixelsHigh, View.MeasureSpec.EXACTLY),
            )
            web.layout(0, 0, pixelsWide, pixelsHigh)
            web.loadUrl(server.url(path))
            val done = withTimeoutOrNull(LOAD_MILLIS) { loaded.await() } == true
            if (!done) return PreviewReport(loaded = false, errors = errors.toList(), failedRequests = failed.toList())
            // Scripts that start on load or shortly after still get to fail.
            delay(SETTLE_MILLIS)
            val page = withTimeoutOrNull(5_000) { web.evaluate(MEASURE) }
                ?: return PreviewReport(loaded = false, errors = errors.toList() + "The page's script never finishes, so the page hangs.", failedRequests = failed.toList())
            val measured = parseJson(page)
            return PreviewReport(
                title = measured.at("title").text.orEmpty(),
                errors = errors.toList(), failedRequests = failed.toList(),
                overflowPx = measured.at("overflow").long?.toInt()?.takeIf { it > 1 } ?: 0,
                visibleTextLength = measured.at("text").long?.toInt() ?: 0,
                elementCount = measured.at("elements").long?.toInt() ?: 0,
            )
        } finally {
            web.stopLoading()
            web.destroy()
        }
    }

    private suspend fun WebView.evaluate(script: String): String = suspendCancellableCoroutine { continuation ->
        evaluateJavascript(script) { if (continuation.isActive) continuation.resume(it.orEmpty()) }
    }

    private companion object {
        /** One hidden page at a time; a phone has no memory for more. */
        val one = Mutex()
        const val HEIGHT_DP = 800
        /** The first page after a start also waits for the browser itself, which takes long on a slow phone. */
        const val LOAD_MILLIS = 40_000L
        const val SETTLE_MILLIS = 800L
        const val POLL_MILLIS = 250L
        const val RUN_MILLIS = 60_000L
        /** Python and its packages are a download the first time. */
        const val PREPARE_MILLIS = 180_000L
        const val MEASURE = """(function () {
            var root = document.documentElement, body = document.body || root;
            return { title: document.title, text: (body.innerText || '').trim().length, elements: body.querySelectorAll('*').length,
                overflow: Math.max(root.scrollWidth, body.scrollWidth) - root.clientWidth };
        })()"""
    }
}
