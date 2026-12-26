package com.opdcode.ui.workspace

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TabletAndroid
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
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
import com.opdcode.engine.preview.PreviewServer
import com.opdcode.engine.preview.Runner
import com.opdcode.engine.preview.Showing
import com.opdcode.run.ProjectWebClient
import com.opdcode.run.consoleLine
import com.opdcode.run.secure
import com.opdcode.ui.common.ConfirmDialog
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.MarkdownBlock
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.openInBrowser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

data class ConsoleEntry(val text: String, val error: Boolean, val count: Int = 1)

/** The preview's one WebView. It outlives the tab, so going to Code and back keeps the page as it was. */
class PreviewController(private val context: Context, private val server: PreviewServer, private val onPicture: (Bitmap) -> Unit = {}) {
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

    /** A Markdown file shown by the app itself instead of the WebView. */
    var document by mutableStateOf<String?>(null)
        private set

    /** What is on screen now, page or not. */
    val shown: String? get() = document ?: page

    val errors: List<String> get() = console.filter { it.error }.map { it.text }

    fun view(): WebView = view ?: create().also { view = it }

    /** Loads [path], or the page that is open, or the start page. */
    fun load(revision: Int, path: String? = null) {
        shownRevision = revision
        console.clear()
        crashed = false
        val url = when {
            path != null -> server.showUrl(path)
            view?.url?.let(server::isOwn) == true -> view?.url.orEmpty()
            else -> server.origin + "/"
        }
        view().loadUrl(url)
    }

    /** Shows any file the Preview tab knows how to show. */
    fun open(revision: Int, path: String) {
        if (Runner.showing(path) == Showing.DOCUMENT) {
            document = path
            shownRevision = revision
        } else {
            document = null
            page = path
            load(revision, path)
        }
    }

    /** Takes note of a change that the open file does not need to be loaded again for. */
    fun keep(revision: Int) {
        shownRevision = revision
    }

    fun goBack(): Boolean = document == null && view?.takeIf { it.canGoBack() && page?.let(Runner::canRun) != true }?.goBack() != null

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

    /** Takes the project's picture once the start page has settled and is on screen. */
    private val photograph = Runnable {
        val web = view ?: return@Runnable
        val shown = page ?: return@Runnable
        if (Runner.showing(shown) != Showing.PAGE || '/' in shown || !drawn || loading || !web.isShown || web.scrollY != 0 || web.width == 0) return@Runnable
        val scale = PICTURE_WIDTH / web.width.toFloat()
        val picture = Bitmap.createBitmap(PICTURE_WIDTH, (web.height * scale).toInt().coerceIn(1, PICTURE_WIDTH), Bitmap.Config.ARGB_8888)
        web.draw(Canvas(picture).apply { scale(scale, scale) })
        // A page that paints with the graphics chip alone comes out as one flat colour, which says nothing.
        if (isFlat(picture)) return@Runnable
        onPicture(picture)
    }

    private fun isFlat(picture: Bitmap): Boolean {
        val first = picture.getPixel(0, 0)
        for (y in 0 until picture.height step 6) for (x in 0 until picture.width step 6) if (picture.getPixel(x, y) != first) return false
        return true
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
                view.removeCallbacks(photograph)
                view.postDelayed(photograph, SETTLE_MILLIS)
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

private const val PICTURE_WIDTH = 480
private const val SETTLE_MILLIS = 900L

/** The page alone, edge to edge, the way its visitors see it. */
@Composable
fun FullScreenPage(controller: PreviewController, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest).windowInsetsPadding(WindowInsets.safeDrawing)) {
        ScaledPage(controller, null, Modifier.fillMaxSize())
        FilledTonalIconButton(onClick = onClose, modifier = Modifier.align(Alignment.BottomEnd).padding(OpdSpacing.lg).size(OpdSpacing.touchTarget)) {
            Icon(Icons.Outlined.FullscreenExit, contentDescription = "Leave full screen")
        }
    }
}

@Composable
fun PreviewPane(controller: PreviewController, files: List<FileEntry>, revision: Int, running: Boolean, readText: (String) -> String, onFix: (String) -> Unit, onFull: () -> Unit, modifier: Modifier = Modifier) {
    val pages = remember(files) { Runner.offers(files.map { it.path }) }
    var width by rememberSaveable { mutableStateOf(PreviewWidth.PHONE) }
    var showConsole by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val messages = LocalMessages.current

    if (pages.isEmpty()) {
        EmptyState(
            "Nothing to show yet",
            when {
                running -> "It appears here as soon as there is something to open."
                files.isEmpty() -> "Ask for something in Chat, or add a file in Code."
                else -> "Pages, Python, JavaScript, SVG and Markdown open here. Save the project as a zip to run these files on a computer."
            },
            Icons.Outlined.Language, modifier = modifier.fillMaxSize(),
        )
        return
    }
    LaunchedEffect(controller, revision, files) {
        if (controller.shownRevision == revision) return@LaunchedEffect
        // Several files usually change together; the page is loaded once they are all there.
        if (controller.shownRevision >= 0) delay(500)
        val shown = controller.shown
        when {
            shown == null || shown !in files.map { it.path } -> controller.open(revision, pages.first())
            // A program reads the files when it starts, and what it printed should stay on screen.
            controller.document != null || Runner.canRun(shown) -> controller.keep(revision)
            else -> controller.load(revision)
        }
    }

    Column(modifier.fillMaxSize()) {
        PreviewBar(controller, pages, width, { width = it }, showConsole, { showConsole = it }, onReload = { controller.load(revision) }, onFull) { controller.open(revision, it) }
        Box(Modifier.fillMaxWidth().heightIn(min = 2.dp)) { if (controller.loading) LinearProgressIndicator(Modifier.fillMaxWidth()) }
        val document = controller.document
        if (document != null) {
            Document(document, revision, readText, Modifier.weight(1f))
        } else if (controller.crashed) {
            ErrorState("This crashed", "It used too much memory or got stuck in a loop.", { controller.load(revision, controller.page) }, Modifier.weight(1f))
        } else {
            ScaledPage(controller, width.takeIf { controller.page?.let(Runner::showing) == Showing.PAGE }, Modifier.weight(1f))
        }
        if (showConsole && document == null && controller.page?.let(Runner::canRun) != true) ConsolePanel(controller, running, onFix)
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
    showConsole: Boolean, onConsole: (Boolean) -> Unit, onReload: () -> Unit, onFull: () -> Unit, onPage: (String) -> Unit,
) {
    var choosing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = OpdSpacing.xs), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            TextButton(onClick = { choosing = true }, enabled = pages.size > 1, contentPadding = PaddingValues(horizontal = OpdSpacing.sm)) {
                Text(controller.shown ?: pages.first(), maxLines = 1, overflow = TextOverflow.StartEllipsis)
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
        val showing = (controller.shown ?: pages.first()).let(Runner::showing)
        if (showing == Showing.PAGE) {
            WidthMenu(width, onWidth)
        }
        if (showing != Showing.PAGE && showing != Showing.PICTURE) return@Row
        IconButton(onClick = onFull) { Icon(Icons.Outlined.Fullscreen, contentDescription = "Full screen") }
        IconButton(onClick = onReload) { Icon(Icons.Outlined.Refresh, contentDescription = "Load the page again") }
        val errors = controller.errors.size
        IconToggleButton(checked = showConsole, onCheckedChange = onConsole) {
            BadgedBox(badge = { if (errors > 0) Badge { Text(errors.toString()) } }) {
                Icon(Icons.Outlined.Terminal, contentDescription = if (errors > 0) "Messages from the page, $errors ${if (errors == 1) "problem" else "problems"}" else "Messages from the page")
            }
        }
    }
}

private val WIDTHS = listOf(PreviewWidth.PHONE to Icons.Outlined.PhoneAndroid, PreviewWidth.TABLET to Icons.Outlined.TabletAndroid, PreviewWidth.DESKTOP to Icons.Outlined.Computer)

@Composable
private fun WidthMenu(width: PreviewWidth, onWidth: (PreviewWidth) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(WIDTHS.first { it.first == width }.second, contentDescription = "Shown at ${width.label} width. Change it") }
        DropdownMenu(open, { open = false }) {
            WIDTHS.forEach { (choice, icon) ->
                DropdownMenuItem(
                    text = { Text(choice.label.replaceFirstChar(Char::uppercase)) }, leadingIcon = { Icon(icon, contentDescription = null) },
                    trailingIcon = if (choice == width) ({ Icon(Icons.Outlined.Check, contentDescription = "Chosen") }) else null,
                    onClick = {
                        open = false
                        onWidth(choice)
                    },
                )
            }
        }
    }
}

@Composable
private fun Document(path: String, revision: Int, readText: (String) -> String, modifier: Modifier) {
    val text by produceState("", path, revision) { value = withContext(Dispatchers.IO) { runCatching { readText(path) }.getOrDefault("") } }
    MarkdownBlock(text, modifier.verticalScroll(rememberScrollState()).padding(OpdSpacing.lg))
}

/** Lays the page out at the chosen width, or as wide as the screen, and shrinks the result when the screen is narrower. */
@Composable
private fun ScaledPage(controller: PreviewController, width: PreviewWidth?, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth().clipToBounds().background(MaterialTheme.colorScheme.surfaceContainerLowest), contentAlignment = Alignment.TopCenter) {
        // A phone previews at its own width; that is the most honest phone there is.
        val pageWidth = if (width == null) maxWidth else if (width == PreviewWidth.PHONE) min(maxWidth, PreviewWidth.PHONE.dp.dp) else if (width == PreviewWidth.DESKTOP) max(maxWidth, width.dp.dp) else width.dp.dp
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
