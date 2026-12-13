package com.opdapk.feature.design

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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

/**
 * One project file, rendered through a capability minted for this project alone.
 *
 * The capability URL carries no bearer and is loaded as-is; the WebView runs scripts (the gateway's
 * sandbox CSP asks for them) but never gets a same-origin document, local file access, storage or
 * remote images. When the capability runs out — the gateway mints one for thirty minutes — the
 * screen mints another and reloads, up to a bounded number of times.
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
            mint = parseScope(client.odPost(OdPaths.projectPreviewScope(projectId), body))
                ?: error("The gateway did not return a preview link.")
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            mintError = describe(e)
        } finally {
            minting = false
        }
    }

    LaunchedEffect(api, projectId, entry, reload) { mintNow() }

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
    val load = rememberOdCachedLoad("html:$path", path) { api ->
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
 * The one WebView of this feature. [url] is loaded directly; [html] is loaded without a base URL.
 * Both run with scripts and nothing else.
 *
 * A capability document is a project's own page, and a multi-file preview is exactly a page plus its
 * sibling images, so images load there. A fetched body has an opaque origin and no trusted siblings,
 * so it stays image-blocked: otherwise any catalogue text could pull remote trackers.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ScopedWebView(
    url: String?,
    html: String? = null,
    scope: OdScope?,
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
            settings.mediaPlaybackRequiresUserGesture = true
            settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            isVerticalScrollBarEnabled = true
            webChromeClient = WebChromeClient()
        }
    }

    DisposableEffect(webView) {
        onDispose {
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
