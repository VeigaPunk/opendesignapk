package com.opdcode.ui.workspace

import android.content.Context
import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TabletAndroid
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.viewinterop.AndroidView
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.theme.OpdFontFamily
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.engine.agent.PreviewWidth
import com.opdcode.engine.files.FileEntry
import com.opdcode.engine.files.ProjectPath
import com.opdcode.engine.preview.PreviewServer
import com.opdcode.run.ProjectWebClient
import com.opdcode.run.consoleLine
import com.opdcode.run.secure
import com.opdcode.ui.common.ConfirmDialog
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.openInBrowser
import kotlinx.coroutines.delay

data class ConsoleEntry(val text: String, val error: Boolean, val count: Int = 1)

/** The preview's one WebView. It outlives the tab, so going to Code and back keeps the page as it was. */
class PreviewController(private val context: Context, private val server: PreviewServer) {
    val console = mutableStateListOf<ConsoleEntry>()
    var page by mutableStateOf<String?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var crashed by mutableStateOf(false)
        private set

    /** False until the WebView has something of the page to draw; before that it is a black or white block. */
    var drawn by mutableStateOf(false)
        private set
    var leavingTo by mutableStateOf<Uri?>(null)

    /** The state of the project the page shows; -1 before the first page. */
    var shownRevision by mutableIntStateOf(-1)
        private set
    private var view: WebView? = null

    val errors: List<String> get() = console.filter { it.error }.map { it.text }

    fun view(): WebView = view ?: create().also { view = it }

    /** Loads [path], or the page that is open, or the start page. */
    fun load(revision: Int, path: String? = null) {
        shownRevision = revision
        console.clear()
        crashed = false
        val url = when {
            path != null -> server.url(path)
            view?.url?.let(server::isOwn) == true -> view?.url.orEmpty()
            else -> server.origin + "/"
        }
        view().loadUrl(url)
    }

    fun goBack(): Boolean = view?.takeIf { it.canGoBack() }?.goBack() != null

    fun destroy() {
        view?.apply {
            (parent as? ViewGroup)?.removeView(this)
            destroy()
        }
        view = null
        drawn = false
    }

    private fun log(text: String, error: Boolean) {
        val same = console.indexOfLast { it.text == text }
        if (same >= 0) console[same] = console[same].copy(count = console[same].count + 1) else console += ConsoleEntry(text, error)
        if (console.size > 200) console.removeAt(0)
    }

    private fun create() = WebView(context).apply {
        secure(this)
        webViewClient = object : ProjectWebClient(server) {
            override fun onFailedRequest(description: String) = log(description, error = true)
            override fun onLeave(url: Uri) {
                leavingTo = url
            }
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                loading = true
                page = server.pathOf(url)
            }
            override fun onPageCommitVisible(view: WebView, url: String) {
                drawn = true
            }
            override fun onPageFinished(view: WebView, url: String) {
                loading = false
                page = server.pathOf(url)
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                this@PreviewController.destroy()
                loading = false
                crashed = true
                return true
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                consoleLine(server, message)?.let { log(it, message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) }
                return true
            }
        }
    }
}

@Composable
fun PreviewPane(controller: PreviewController, files: List<FileEntry>, revision: Int, running: Boolean, onFix: (String) -> Unit, modifier: Modifier = Modifier) {
    val pages = remember(files) { files.map { it.path }.filter { ProjectPath.extension(it) in setOf("html", "htm") } }
    var width by rememberSaveable { mutableStateOf(PreviewWidth.PHONE) }
    var showConsole by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val messages = LocalMessages.current

    if (pages.isEmpty()) {
        EmptyState(
            "Nothing to show yet", if (running) "The page appears here as soon as its first file is written." else "Ask for a page in Chat, or add index.html in Code.",
            Icons.Outlined.Language, modifier = modifier.fillMaxSize(),
        )
        return
    }
    LaunchedEffect(controller, revision, files) {
        if (controller.shownRevision == revision) return@LaunchedEffect
        // Several files usually change together; the page is loaded once they are all there.
        if (controller.shownRevision >= 0) delay(500)
        controller.load(revision, controller.page?.takeIf { it !in pages }?.let { PreviewServer.entryPage(pages) })
    }

    Column(modifier.fillMaxSize()) {
        PreviewBar(controller, pages, width, { width = it }, showConsole, { showConsole = it }, onReload = { controller.load(revision) }) { controller.load(revision, it) }
        Box(Modifier.fillMaxWidth().heightIn(min = 2.dp)) { if (controller.loading) LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (controller.crashed) {
            ErrorState("The page crashed", "It used too much memory or got stuck in a loop.", { controller.load(revision) }, Modifier.weight(1f))
        } else {
            ScaledPage(controller, width, Modifier.weight(1f))
        }
        if (showConsole) ConsolePanel(controller, running, onFix)
    }

    controller.leavingTo?.let { url ->
        ConfirmDialog(
            "Open this in your browser?", url.toString().take(300), "Open", onDismiss = { controller.leavingTo = null },
            onConfirm = { if (!openInBrowser(context, url.toString())) messages("Only web links can be opened from the preview") },
        )
    }
}

@Composable
private fun PreviewBar(
    controller: PreviewController, pages: List<String>, width: PreviewWidth, onWidth: (PreviewWidth) -> Unit,
    showConsole: Boolean, onConsole: (Boolean) -> Unit, onReload: () -> Unit, onPage: (String) -> Unit,
) {
    var choosing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = OpdSpacing.xs), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            TextButton(onClick = { choosing = true }, enabled = pages.size > 1, contentPadding = PaddingValues(horizontal = OpdSpacing.sm)) {
                Text(controller.page ?: pages.first(), maxLines = 1, overflow = TextOverflow.StartEllipsis)
            }
            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                pages.forEach { path ->
                    DropdownMenuItem(text = { Text(path) }, onClick = {
                        choosing = false
                        onPage(path)
                    })
                }
            }
        }
        WidthButton(Icons.Outlined.PhoneAndroid, PreviewWidth.PHONE, width, onWidth)
        WidthButton(Icons.Outlined.TabletAndroid, PreviewWidth.TABLET, width, onWidth)
        WidthButton(Icons.Outlined.Computer, PreviewWidth.DESKTOP, width, onWidth)
        IconButton(onClick = onReload) { Icon(Icons.Outlined.Refresh, contentDescription = "Load the page again") }
        val errors = controller.errors.size
        IconToggleButton(checked = showConsole, onCheckedChange = onConsole) {
            BadgedBox(badge = { if (errors > 0) Badge { Text(errors.toString()) } }) {
                Icon(Icons.Outlined.Terminal, contentDescription = if (errors > 0) "Messages from the page, $errors ${if (errors == 1) "problem" else "problems"}" else "Messages from the page")
            }
        }
    }
}

@Composable
private fun WidthButton(icon: ImageVector, width: PreviewWidth, selected: PreviewWidth, onSelect: (PreviewWidth) -> Unit) {
    IconToggleButton(checked = width == selected, onCheckedChange = { onSelect(width) }) {
        Icon(icon, contentDescription = "Show at ${width.label} width", tint = if (width == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Lays the page out at the chosen width and shrinks the result when the screen is narrower. */
@Composable
private fun ScaledPage(controller: PreviewController, width: PreviewWidth, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth().clipToBounds().background(MaterialTheme.colorScheme.surfaceContainerLowest), contentAlignment = Alignment.TopCenter) {
        // A phone previews at its own width; that is the most honest phone there is.
        val pageWidth = if (width == PreviewWidth.PHONE) min(maxWidth, PreviewWidth.PHONE.dp.dp) else if (width == PreviewWidth.DESKTOP) max(maxWidth, width.dp.dp) else width.dp.dp
        val scale = min(maxWidth / pageWidth, 1f)
        AndroidView(
            modifier = Modifier.requiredSize(pageWidth, maxHeight / scale).align(Alignment.Center).graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin.Center
            },
            factory = { controller.view().also { view -> (view.parent as? ViewGroup)?.removeView(view) } },
        )
        if (!controller.drawn) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest))
    }
}

private fun min(a: Float, b: Float): Float = minOf(a, b)

@Composable
private fun ConsolePanel(controller: PreviewController, running: Boolean, onFix: (String) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column {
            if (controller.console.isEmpty()) {
                Quiet("The page has reported nothing.", Modifier.padding(OpdSpacing.lg))
            } else {
                LazyColumn(Modifier.heightIn(max = 180.dp).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                    items(controller.console) { entry ->
                        Text(
                            entry.text + if (entry.count > 1) " (${entry.count} times)" else "",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily),
                            color = if (entry.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val errors = controller.errors
            if (errors.isNotEmpty() && !running) {
                TextButton(
                    onClick = { onFix("The preview of ${controller.page ?: "the page"} reports these problems. Please fix them:\n" + errors.take(12).joinToString("\n") { "- $it" }) },
                    modifier = Modifier.padding(horizontal = OpdSpacing.sm),
                ) { Text("Ask the model to fix this") }
            }
        }
    }
}
