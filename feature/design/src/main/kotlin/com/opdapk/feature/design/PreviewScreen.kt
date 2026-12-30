package com.opdapk.feature.design

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.network.streamingClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream

/** Registers the two preview destinations: a project's scoped files and a fetched HTML body. */
fun androidx.navigation.NavGraphBuilder.previewDestinations(nav: NavHostController) {
    composable<PreviewRoute> { entry ->
        val route = entry.toRoute<PreviewRoute>()
        ProjectPreviewScreen(projectId = route.projectId, entry = route.entry, nav = nav)
    }
    composable<HtmlPreviewRoute> { entry ->
        val route = entry.toRoute<HtmlPreviewRoute>()
        HtmlPreviewScreen(title = route.title, path = route.path, nav = nav)
    }
}

private const val MAX_REMINT = 4

/** What the gateway answers for a capability it no longer honours. */
private val CAPABILITY_GONE_CODES = setOf(401, 403, 404, 410)

/**
 * One project file, rendered through a capability minted for this project alone.
 *
 * The capability URL carries no bearer, is accepted only on the paired gateway's own origin, and is
 * fetched through the paired client rather than by the WebView's TLS stack, so the pin applies and a
 * self-signed gateway renders. The WebView runs scripts (the gateway's sandbox CSP asks for them)
 * but never gets a same-origin document, local file access or storage. Network loads stay on for
 * this scoped document, so requests to other origins, remote images included, go out through the
 * WebView's own stack rather than the pinned client. When the
 * capability runs out — the gateway mints one for thirty minutes — the screen mints another and
 * reloads, up to a bounded number of times.
 */
@Composable
internal fun ProjectPreviewScreen(projectId: String, entry: String?, nav: NavHostController) {
    val api = rememberGatewayApi()
    val context = rememberOdContext()
    val scope = rememberCoroutineScope()
    var mint by remember { mutableStateOf<OdScope?>(null) }
    var mintError by remember { mutableStateOf<String?>(null) }
    var minting by remember { mutableStateOf(api != null) }
    var remints by remember { mutableStateOf(0) }
    var reload by remember { mutableStateOf(0) }
    var expiredNotice by remember { mutableStateOf(false) }

    suspend fun mintNow() {
        val client = api ?: return
        minting = true
        mintError = null
        try {
            val body = if (entry.isNullOrBlank()) JsonObject(emptyMap()) else JsonObject(mapOf("entry" to JsonPrimitive(entry)))
            val minted = parseScope(client.odPost(OdPaths.projectPreviewScope(projectId), body))
            when {
                minted == null -> {
                    mint = null
                    mintError = "The gateway did not return a preview link."
                }

                // The WebView would otherwise trust whatever host the link names; only the paired
                // gateway's own origin is something this device can vouch for.
                !isOnGatewayOrigin(minted.url, client.odUrl("")) -> {
                    mint = null
                    mintError = "The preview link did not point at this gateway."
                }

                else -> mint = minted
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            mintError = describe(e)
        } finally {
            minting = false
        }
    }

    LaunchedEffect(api, projectId, entry, reload) { mintNow() }

    // Capability loads travel over the paired client, so the WebView's own TLS stack never talks to
    // the gateway: the pin (or the loopback cleartext rule) decides, and a self-signed LAN gateway
    // renders instead of failing closed.
    val loader = remember(api) {
        api?.let { CapabilityLoader(it.streamingClient(), it.odUrl("")) }
    }
    DisposableEffect(loader) {
        onDispose { loader?.close() }
    }

    // Re-mint just before the capability's lifetime ends, so a long look at a preview never blanks.
    LaunchedEffect(mint?.expiresAtEpochMillis) {
        val expiry = mint?.expiresAtEpochMillis ?: return@LaunchedEffect
        val wait = expiry - System.currentTimeMillis() - 30_000L
        if (wait > 0) delay(wait)
        if (remints < MAX_REMINT) {
            remints += 1
            expiredNotice = true
            mintNow()
        }
    }

    DesignScaffold(
        title = entry?.takeIf { it.isNotBlank() } ?: "Preview",
        onBack = { nav.popBackStack() },
        actions = {
            IconButton(
                onClick = { reload++ },
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Reload preview")
            }
        },
    ) { contentModifier ->
        Box(modifier = contentModifier.fillMaxSize()) {
            when {
                mintError != null && mint == null -> ErrorState(
                    title = "The preview could not be opened",
                    message = mintError,
                    onRetry = { reload++ },
                    modifier = Modifier.align(Alignment.Center),
                )

                mint != null -> ScopedWebView(
                    url = mint!!.url,
                    scope = mint,
                    loader = loader,
                    modifier = Modifier.fillMaxSize(),
                    onExternal = { link -> openExternal(context, link) },
                    onScopeFailure = {
                        if (remints < MAX_REMINT) {
                            remints += 1
                            expiredNotice = true
                            scope.launch { mintNow() }
                        }
                    },
                )

                else -> Box(modifier = Modifier.fillMaxSize())
            }
            if (minting) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .semantics { contentDescription = "Loading the preview" },
                )
            }
            if (expiredNotice && remints >= MAX_REMINT) {
                Text(
                    text = "This preview link keeps expiring. Reopen the preview to get a fresh one.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(OpdSpacing.lg),
                )
            }
        }
    }
}

/**
 * An HTML body the gateway serves with the device token: a design-system preview or showcase, a
 * skill example, a template example. It is fetched through the paired client and then shown with
 * no base URL, so the document has an opaque origin and cannot reach the gateway or the device.
 */
@Composable
internal fun HtmlPreviewScreen(title: String, path: String, nav: NavHostController) {
    val context = rememberOdContext()
    // A route may carry a query (`/live-artifacts/{id}/preview?projectId=…`); the client encodes a
    // path segment, so the query has to be split off and attached to the URL instead.
    val route = remember(path) { path.substringBefore('?') }
    val query = remember(path) { path.substringAfter('?', missingDelimiterValue = "") }
    // Fetched per visit rather than kept in OdScreenCache, which would retain every HTML body.
    val load = rememberOdLoad(path) { api ->
        if (query.isBlank()) {
            OdHttp.getText(api, route)
        } else {
            OdHttp.getTextQuery(api, route, query)
        }
    }
    DesignScaffold(title = title, onBack = { nav.popBackStack() }) { contentModifier ->
        Box(modifier = contentModifier.fillMaxSize()) {
            OdLoadBox(
                load = load,
                modifier = Modifier.fillMaxSize(),
                emptyTitle = "This preview is empty",
                skeletonRows = 2,
                isEmpty = { it.isBlank() },
            ) { html ->
                ScopedWebView(
                    url = null,
                    html = html,
                    scope = null,
                    modifier = Modifier.fillMaxSize(),
                    onExternal = { link -> openExternal(context, link) },
                    onScopeFailure = {},
                )
            }
        }
    }
}

/**
 * The one WebView of this feature. [url] goes through [loader] when one is given; [html] is loaded
 * without a base URL. Both run with scripts and nothing else.
 *
 * A capability document is a project's own page, and a multi-file preview is exactly a page plus its
 * sibling images, so image and script loads stay on there; the gateway's own origin is served by the
 * paired client. A fetched body has an opaque origin and no trusted siblings, so it cannot load
 * anything from the network: otherwise any catalogue text could pull remote trackers.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ScopedWebView(
    url: String?,
    html: String? = null,
    scope: OdScope?,
    loader: CapabilityLoader? = null,
    modifier: Modifier = Modifier,
    onExternal: (String) -> Unit,
    onScopeFailure: () -> Unit,
) {
    val context = LocalContext.current
    var loading by remember(url, html) { mutableStateOf(true) }
    val scopedDocument = url != null
    val webView = remember(context, scopedDocument) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            settings.blockNetworkImage = !scopedDocument
            settings.blockNetworkLoads = !scopedDocument
            settings.mediaPlaybackRequiresUserGesture = true
            settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            isVerticalScrollBarEnabled = true
            webChromeClient = WebChromeClient()
        }
    }

    val currentLoader by rememberUpdatedState(loader)
    DisposableEffect(webView) {
        onDispose {
            currentLoader?.close()
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.destroy()
        }
    }

    LaunchedEffect(url, html, scope) {
        loading = true
        when {
            url != null -> webView.loadUrl(url)
            html != null -> webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        }
    }

    AndroidView(
        factory = { webView },
        modifier = modifier.semantics { contentDescription = "Design preview" },
        update = { view ->
            view.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? = loader?.intercept(request)

                override fun onPageStarted(view: WebView, requested: String?, favicon: Bitmap?) {
                    loading = true
                }

                override fun onPageFinished(view: WebView, finished: String?) {
                    loading = false
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                    val target = request.url?.toString().orEmpty()
                    return when (previewNavigation(target, scope)) {
                        PreviewNavigation.SCOPED -> false
                        PreviewNavigation.EXTERNAL -> {
                            onExternal(target)
                            true
                        }

                        PreviewNavigation.BLOCKED -> true
                    }
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                ) {
                    if (request.isForMainFrame) {
                        loading = false
                        onScopeFailure()
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceResponse,
                ) {
                    if (!request.isForMainFrame) return
                    loading = false
                    // The gateway answers 404 for a capability it no longer honours; ask the screen
                    // for a fresh one instead of leaving that body on screen.
                    if (error.statusCode in CAPABILITY_GONE_CODES) onScopeFailure()
                }
            }
        },
    )

    if (loading) {
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Loading the preview" },
        )
    }
}

/**
 * Serves a preview capability through the paired client.
 *
 * The capability URL used to go straight to `WebView.loadUrl`, so the WebView's own TLS stack
 * decided whether to trust the gateway and the certificate pin never applied: a self-signed LAN
 * gateway failed closed, and a gateway with a publicly trusted certificate would have been reached
 * without the pin. Every request for the gateway's origin is fetched here instead, headers and
 * status included, so the gateway's sandbox CSP still reaches the document.
 *
 * A request for any other origin is left to the WebView: it is not the gateway, the pairing says
 * nothing about it, and the document is already sandboxed. A failed pinned fetch is answered in
 * place — returning null would let the WebView retry the same URL over its own stack.
 */
private class CapabilityLoader(
    private val client: OkHttpClient,
    private val gatewayBaseUrl: String,
) {
    private val lock = Any()
    private val calls = mutableSetOf<Call>()

    /** Counts closes, so a load that started before a close cannot begin after it. */
    private var generation = 0L

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val target = request.url?.toString() ?: return null
        if (!isOnGatewayOrigin(target, gatewayBaseUrl)) return null
        if (!request.method.equals("GET", ignoreCase = true)) {
            return failure(405, "A preview cannot submit this kind of request.")
        }
        return try {
            fetch(target)
        } catch (_: Exception) {
            // Answer in place: a null would be the WebView's cue to fetch the same URL itself, and
            // an exception escaping this callback can end the same way.
            failure(502, "The preview could not be loaded.")
        }
    }

    /** Cancels every load in flight; loads started afterwards still run. */
    fun close() {
        val toCancel: List<Call>
        synchronized(lock) {
            generation++
            toCancel = calls.toList()
            calls.clear()
        }
        toCancel.forEach { it.cancel() }
    }

    private fun fetch(url: String): WebResourceResponse {
        val startedIn = synchronized(lock) { generation }
        val call = client.newCall(Request.Builder().url(url).header("Accept", "*/*").build())
        val registered = synchronized(lock) {
            if (generation == startedIn) {
                calls += call
                true
            } else {
                false
            }
        }
        if (!registered) {
            call.cancel()
            throw IOException("The preview was closed.")
        }
        var handedOff = false
        try {
            val response = call.execute()
            try {
                // A WebResourceResponse cannot express a redirect — it would make the WebView follow the
                // location over its own stack — so an unexpected one is reported instead of followed.
                if (response.code in 300..399) {
                    return failure(502, "The preview could not be loaded.")
                }
                if (!synchronized(lock) { calls.contains(call) }) {
                    throw IOException("The preview request was cancelled.")
                }
                val headers = buildMap {
                    for (index in 0 until response.headers.size) {
                        val name = response.headers.name(index)
                        if (name.lowercase() in RESOLVED_HEADERS) continue
                        put(name, response.headers.value(index))
                    }
                }
                val contentType = response.header("Content-Type")
                val mime = contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() }
                val charset = contentType?.let(::charsetOf) ?: if (mime != null && isTextual(mime)) "utf-8" else null
                val body = response.body.byteStream()
                val stream = object : InputStream() {
                    private var closed = false

                    override fun read(): Int = body.read()

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                        body.read(buffer, offset, length)

                    override fun available(): Int = body.available()

                    override fun close() {
                        val first = synchronized(lock) {
                            if (closed) {
                                false
                            } else {
                                closed = true
                                calls.remove(call)
                                true
                            }
                        }
                        if (first) {
                            try {
                                response.close()
                            } finally {
                                call.cancel()
                            }
                        }
                    }
                }
                val result = WebResourceResponse(
                    mime,
                    charset,
                    response.code,
                    statusPhrase(response.code),
                    headers,
                    stream,
                )
                handedOff = true
                return result
            } finally {
                if (!handedOff) response.close()
            }
        } finally {
            if (!handedOff) {
                synchronized(lock) { calls.remove(call) }
                call.cancel()
            }
        }
    }

    /** An answer the WebView renders itself; [message] is what a person would see. */
    private fun failure(status: Int, message: String): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "utf-8",
            status,
            statusPhrase(status),
            emptyMap(),
            message.toByteArray().inputStream(),
        )

    /** A reason phrase of its own: the platform refuses an empty one and any 3xx status. */
    private fun statusPhrase(status: Int): String = when {
        status in 200..299 -> "OK"
        status in 400..499 -> "Request failed"
        status in 500..599 -> "Gateway error"
        else -> "Error"
    }

    private fun charsetOf(contentType: String): String? =
        contentType.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("charset=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.trim()
            ?.trim('"')
            ?.takeIf { it.isNotEmpty() }

    private fun isTextual(mime: String): Boolean =
        mime.startsWith("text/", ignoreCase = true) ||
            mime.equals("application/json", ignoreCase = true) ||
            mime.endsWith("+json") ||
            mime.endsWith("xml") ||
            mime.endsWith("javascript")

    private companion object {
        /** Headers OkHttp already resolved, or that belong to the connection it kept. */
        val RESOLVED_HEADERS = setOf(
            "content-length",
            "content-encoding",
            "transfer-encoding",
            "connection",
            "keep-alive",
            "upgrade",
            "te",
            "trailer",
        )
    }
}
