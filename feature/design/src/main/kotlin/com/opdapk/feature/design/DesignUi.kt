package com.opdapk.feature.design

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.components.opdTopBarExpandedHeight
import com.opdapk.core.designsystem.text.readableTime
import com.opdapk.core.designsystem.theme.OpdFontFamily
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException

/**
 * Shared chrome for every Design destination outside the app shell's four areas: a top bar with a
 * back action that cannot fire twice, safe-drawing insets applied before any scrolling content,
 * and an optional snackbar. A destination directly under the shell's own top bar passes no [title]
 * and gets no second bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DesignScaffold(
    title: String?,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    actions: @Composable () -> Unit = {},
    snackbar: SnackbarHostState? = null,
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (Modifier) -> Unit,
) {
    val back = onBack?.let { action ->
        val owner = LocalLifecycleOwner.current
        dropUnlessResumed { action() }
    }
    // At font scale 2.0 a two-line title is 112 dp; the default 64 dp bar would draw it over the
    // first card. The bar grows with the text instead, and the title stays inside its surface.
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            if (title != null) TopAppBar(
                expandedHeight = opdTopBarExpandedHeight(),
                title = {
                    Text(
                        text = title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    if (back != null) {
                        IconButton(
                            onClick = back,
                            modifier = Modifier.size(OpdSpacing.touchTarget),
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                actions = { actions() },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        bottomBar = bottomBar,
        snackbarHost = { snackbar?.let { SnackbarHost(it) } },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        // Consumed, so a screen that adds imePadding() is not lifted over the keyboard twice.
        content(Modifier.padding(padding).consumeWindowInsets(padding))
    }
}

/**
 * The bottom padding a scrolling list needs so its last row clears the shell's navigation bar.
 * The shell passes no bottom inset to a destination, so each scrolling container reserves it.
 */
@Composable
internal fun rememberBottomBarPadding(): Dp =
    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + OpdSpacing.xl

/**
 * The paired gateway client, or null while the device has no pairing. Open Design Cloud counts as
 * none here: its key makes media, it has no projects, runs or catalogues.
 */
@Composable
internal fun rememberGatewayApi(): GatewayApi? {
    val graph = LocalAppGraph.current
    val snapshot by graph.gateway.state.collectAsStateWithLifecycle()
    return remember(snapshot.pairing, snapshot.state) { graph.gateway.api.takeUnless { snapshot.isCloud } }
}

/** One asynchronous read: what it returned, what failed, and a way to ask again. */
internal class OdLoad<T>(
    val value: T?,
    val error: String?,
    val loading: Boolean,
    val reload: () -> Unit,
)

/**
 * Loads [load] whenever [keys] or the gateway change. A failed read keeps its message and offers
 * [OdLoad.reload]; a new key starts a fresh read. Cancellation is never reported as an error.
 */
@Composable
internal fun <T> rememberOdLoad(
    vararg keys: Any?,
    load: suspend (GatewayApi) -> T,
): OdLoad<T> {
    val api = rememberGatewayApi()
    var value by remember { mutableStateOf<T?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(api != null) }
    var token by remember { mutableIntStateOf(0) }
    LaunchedEffect(api, token, *keys) {
        if (api == null) {
            loading = false
            error = null
            value = null
            return@LaunchedEffect
        }
        loading = true
        error = null
        try {
            value = load(api)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = describe(e)
        } finally {
            loading = false
        }
    }
    return OdLoad(
        value = value,
        error = error,
        loading = loading,
        reload = { token++ },
    )
}

/**
 * The three states every list shares: skeletons while loading, a failure with a retry, an empty
 * state, or the content. [isEmpty] decides whether an answer is an empty catalog.
 */
@Composable
internal fun <T> OdLoadBox(
    load: OdLoad<T>,
    modifier: Modifier = Modifier,
    emptyTitle: String = "Nothing here yet",
    emptyMessage: String? = null,
    skeletonRows: Int = 4,
    isEmpty: (T) -> Boolean = { false },
    content: @Composable (T) -> Unit,
) {
    val value = load.value
    when {
        load.loading && value == null -> SkeletonCardList(count = skeletonRows, modifier = modifier)
        load.error != null && value == null -> ErrorState(
            title = "That did not load",
            message = load.error,
            onRetry = load.reload,
            modifier = modifier,
        )

        value == null -> Box(modifier = modifier)
        isEmpty(value) -> EmptyState(
            title = emptyTitle,
            message = emptyMessage,
            modifier = modifier,
        )

        else -> content(value)
    }
}

/**
 * A titled paper card. The title is a heading for screen readers, and a [count] of what the card
 * lists sits beside it.
 */
@Composable
internal fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    count: Int? = null,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    OpdCard(modifier = modifier) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = buildAnnotatedString {
                            append(title)
                            if (count != null) {
                                withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) {
                                    append(" $count")
                                }
                            }
                        },
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                trailing?.invoke()
            }
            content()
        }
    }
}

/** A search box with a clear action; the field label is what a screen reader announces. */
@Composable
internal fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = {
            if (value.isNotEmpty()) {
                IconButton(
                    onClick = { onValueChange("") },
                    modifier = Modifier.size(OpdSpacing.touchTarget),
                ) {
                    Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        // The list filters while typing, so Search only has to put the keyboard away.
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget),
    )
}

/** A row of colour swatches; each one is described for a screen reader. */
@Composable
internal fun SwatchRow(colors: List<String>, modifier: Modifier = Modifier) {
    if (colors.isEmpty()) return
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        colors.take(8).forEach { hex ->
            val parsed = swatchColor(hex)
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .semantics { contentDescription = hex }
                    .then(if (parsed != null) Modifier.background(parsed) else Modifier)
                    // Without an edge, a swatch close to the card's own colour disappears.
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            ) {
                if (parsed == null) {
                    Text(
                        text = hex,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }
    }
}

/**
 * A palette entry as the design system writes it: `#RRGGBB` is opaque and `#RRGGBBAA` carries its
 * own alpha. Anything that is not exactly six or eight hex digits has no colour.
 */
internal fun swatchColor(hex: String): Color? {
    val text = hex.trim().removePrefix("#")
    if (text.length != 6 && text.length != 8) return null
    if (text.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
    val value = text.toLong(16)
    return when (text.length) {
        6 -> Color(0xFF000000L or value)
        else -> Color(
            red = ((value shr 24) and 0xFFL) / 255f,
            green = ((value shr 16) and 0xFFL) / 255f,
            blue = ((value shr 8) and 0xFFL) / 255f,
            alpha = (value and 0xFFL) / 255f,
        )
    }
}

/** Fits "Authentication", so the values of neighbouring rows start at the same edge. */
private val KEY_COLUMN_WIDTH = 124.sp

/** A label and its value on one line, stacked instead of squeezed at large font scales. */
@Composable
internal fun KeyValue(label: String, value: String?, modifier: Modifier = Modifier) {
    if (value.isNullOrBlank()) return
    // At 2.0 font scale a label next to its value leaves too little width and words break mid-word.
    if (LocalDensity.current.fontScale > 1.3f) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(text = value, style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .widthIn(min = with(LocalDensity.current) { KEY_COLUMN_WIDTH.toDp() })
                .alignByBaseline(),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .weight(1f)
                .alignByBaseline(),
        )
    }
}

/** An explicit confirmation for an action that cannot be undone. */
@Composable
internal fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(
                    text = confirmLabel,
                    color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Cancel")
            }
        },
    )
}

/**
 * A small Markdown reader for catalogue bodies: headings, bullet and numbered
 * lists, fenced code and paragraphs.
 * It never fetches anything, so a body can only show its own text.
 */
@Composable
internal fun MarkdownBlock(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { markdownBlocks(text) }
    val cut = remember(text) { text.trimEnd().lineSequence().drop(MAX_MARKDOWN_LINES).any() }
    val codeBackground = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownPart.Heading -> Text(
                    text = inlineMarkdownStyle(block.text, codeBackground),
                    style = if (block.level <= 1) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )

                is MarkdownPart.ListItem -> Row(
                    // Deeper levels stop indenting before a phone runs out of width for the text.
                    modifier = Modifier
                        .padding(start = OpdSpacing.lg * minOf(block.depth, MAX_LIST_INDENT))
                        .semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    Text(text = block.marker, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = inlineMarkdownStyle(block.text, codeBackground),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                }

                MarkdownPart.Rule -> HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                is MarkdownPart.Code -> Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = MaterialTheme.shapes.small,
                ) {
                    // No scroll inside this block: a detail screen is itself a vertical scroll, and
                    // a nested one is measured with an unbounded height and crashes the screen.
                    Text(
                        text = block.text,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily),
                        modifier = Modifier.padding(OpdSpacing.sm),
                    )
                }

                is MarkdownPart.Paragraph -> Text(
                    text = inlineMarkdownStyle(block.text, codeBackground),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (cut) {
            Text(
                text = "Only the first $MAX_MARKDOWN_LINES lines are shown.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Styling for the inline markers a catalogue body or an answer can carry: `**bold**`, `*italic*`,
 * `` `code` ``, `[text](url)` and image alt text. It only annotates the string: a link is words on
 * screen, never a click target, and an image is never fetched.
 */
@Composable
private fun inlineMarkdownStyle(text: String, codeBackground: Color): AnnotatedString {
    val codeStyle = SpanStyle(fontFamily = OpdFontFamily, background = codeBackground)
    return buildAnnotatedString {
        text.split('\n').forEachIndexed { index, line ->
            if (index > 0) append('\n')
            appendInlineMarkdown(line, SpanStyle(), codeStyle)
        }
    }
}

private const val INLINE_ESCAPABLE = "*_`[]()\\"
private const val INLINE_MARKERS = "*`![\\"

/** Writes one line with its inline markers applied; a marker never spans two lines. */
private fun AnnotatedString.Builder.appendInlineMarkdown(
    line: String,
    style: SpanStyle,
    codeStyle: SpanStyle,
) {
    var index = 0
    while (index < line.length) {
        val char = line[index]
        when {
            char == '\\' && index + 1 < line.length && line[index + 1] in INLINE_ESCAPABLE -> {
                withStyle(style) { append(line[index + 1]) }
                index += 2
            }

            char == '`' -> {
                val close = line.indexOf('`', index + 1)
                if (close < 0) {
                    withStyle(style) { append(char) }
                    index++
                } else {
                    withStyle(style + codeStyle) { append(line.substring(index + 1, close)) }
                    index = close + 1
                }
            }

            line.startsWith("![", index) -> {
                val labelEnd = line.indexOf("](", index + 2)
                val urlEnd = if (labelEnd < 0) -1 else line.indexOf(')', labelEnd + 2)
                if (labelEnd < 0 || urlEnd < 0) {
                    withStyle(style) { append("![") }
                    index += 2
                } else {
                    // A picture is never loaded: only its alt text reaches the reader.
                    val alt = line.substring(index + 2, labelEnd)
                    if (alt.isNotBlank()) {
                        withStyle(style) {
                            append('[')
                            append(alt)
                            append(']')
                        }
                    }
                    index = urlEnd + 1
                }
            }

            char == '[' -> {
                val labelEnd = line.indexOf("](", index + 1)
                val urlEnd = if (labelEnd < 0) -1 else line.indexOf(')', labelEnd + 2)
                if (labelEnd < 0 || urlEnd < 0) {
                    withStyle(style) { append(char) }
                    index++
                } else {
                    appendMarkdownLink(
                        label = line.substring(index + 1, labelEnd),
                        url = line.substring(labelEnd + 2, urlEnd),
                        style = style,
                    )
                    index = urlEnd + 1
                }
            }

            line.startsWith("**", index) -> {
                val close = line.indexOf("**", index + 2)
                if (close < 0) {
                    withStyle(style) { append("**") }
                    index += 2
                } else {
                    appendInlineMarkdown(
                        line = line.substring(index + 2, close),
                        style = style + SpanStyle(fontWeight = FontWeight.Bold),
                        codeStyle = codeStyle,
                    )
                    index = close + 2
                }
            }

            char == '*' -> {
                val close = findItalicClose(line, index + 1)
                if (close < 0) {
                    withStyle(style) { append(char) }
                    index++
                } else {
                    appendInlineMarkdown(
                        line = line.substring(index + 1, close),
                        style = style + SpanStyle(fontStyle = FontStyle.Italic),
                        codeStyle = codeStyle,
                    )
                    index = close + 1
                }
            }

            else -> {
                var end = index
                while (end < line.length && line[end] !in INLINE_MARKERS) end++
                if (end == index) end++
                withStyle(style) { append(line, index, end) }
                index = end
            }
        }
    }
}

/** The visible words of a link, plus the address only when a browser could open it. */
private fun AnnotatedString.Builder.appendMarkdownLink(label: String, url: String, style: SpanStyle) {
    val trimmedUrl = url.trim()
    val scheme = trimmedUrl.substringBefore(':', missingDelimiterValue = "").lowercase()
    withStyle(style) {
        append(label)
        if (scheme == "http" || scheme == "https") {
            if (label.isNotBlank()) append(' ')
            append('(')
            append(trimmedUrl)
            append(')')
        }
    }
}

/** The closing `*` of a single-asterisk span on this line, or -1 when the marker is unmatched. */
private fun findItalicClose(line: String, start: Int): Int {
    var index = start
    while (index < line.length) {
        if (line[index] == '*') {
            val partOfDouble = (index > 0 && line[index - 1] == '*') ||
                (index + 1 < line.length && line[index + 1] == '*')
            if (!partOfDouble) return index
        }
        index++
    }
    return -1
}

private const val MAX_LIST_INDENT = 3

/** A message a person can act on, from any failure a gateway call can produce. */
internal fun describe(error: Throwable): String {
    val gateway = error as? GatewayException ?: return error.message ?: "Something went wrong."
    val base = when {
        gateway.isUnauthorized -> "This device's token was refused. Pair with the gateway again."
        gateway.code == GatewayException.TLS_REJECTED -> gateway.message
        gateway.code == GatewayException.PAYLOAD_TOO_LARGE -> "That answer is larger than this app can load."
        gateway.isTransport -> gateway.message
        gateway.message.isBlank() -> "The gateway could not complete that."
        else -> gateway.message
    }
    val nextStep = gateway.detail?.string("nextStep")?.takeIf { it.isNotBlank() }
    return if (nextStep == null) base else "$base Next step: $nextStep."
}

/** True when a failure means "this item does not exist", which some screens treat as a state. */
internal fun Throwable.isNotFound(): Boolean =
    this is GatewayException && (httpStatus == 404 || code == "not_found")

/** Hands an http(s) link to the browser; anything else is refused. */
internal fun openExternal(context: Context, url: String): Boolean {
    val target = externalWebLink(url) ?: return false
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).addCategory(Intent.CATEGORY_BROWSABLE)
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

/** `1.2 MB`, `840 B` — one decimal for anything a person reads at a glance. */
internal fun formatBytes(bytes: Long?): String? {
    if (bytes == null || bytes < 0) return null
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.1f GB", mb / 1024.0)
}

private val dateFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.getDefault())

/** An epoch-millisecond timestamp in the device's zone, or null when there is none. */
internal fun formatTime(epochMillis: Long?): String? {
    if (epochMillis == null || epochMillis <= 0L) return null
    return runCatching {
        Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).format(dateFormat)
    }.getOrNull()
}

/** The short time a list row shows ("3 h ago"), or null when the service sent none. */
internal fun listTime(epochMillis: Long?): String? = epochMillis?.takeIf { it > 0L }?.let { readableTime(it) }

/** The context a screen needs for links and pickers. */
@Composable
internal fun rememberOdContext(): Context = LocalContext.current
