package com.opdapk.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.KeyOff
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.opdapk.accounts.AccountLine
import com.opdapk.accounts.AccountRow
import com.opdapk.accounts.AccountSheet
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.JobProgressCard
import com.opdapk.core.designsystem.components.OpdIcons
import com.opdapk.core.designsystem.components.OpdNavigationLabels
import com.opdapk.core.designsystem.components.imeOverlapPadding
import com.opdapk.core.designsystem.components.opdTopBarColors
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.designsystem.components.LocalStandaloneMode
import com.opdapk.core.designsystem.components.connectionText
import com.opdapk.core.model.Job
import com.opdapk.core.model.ShellArea
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * The app frame: an adaptive navigation suite for the four areas, one calm top bar, and a
 * connection line that says plainly what this phone can and cannot reach. Destinations outside
 * the suite (pairing, settings) pass `area = null` and render full-screen.
 *
 * The frame also owns the one activity sheet: running and recent jobs from every area, with the
 * cancel action and the wording that says what cancelling does and does not do.
 *
 * With more than one saved account the connection line names the one in use and opens the switcher.
 *
 * The content slot receives the padding that is left after the frame's own top bar, so a
 * destination never has to know the frame exists.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpdShell(
    area: ShellArea?,
    connection: ConnectionState,
    connectionMessage: String?,
    snackbar: SnackbarHostState,
    onAreaSelected: (ShellArea) -> Unit,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
    onPairAgain: () -> Unit,
    onNewKey: () -> Unit = onPairAgain,
    jobs: Flow<List<Job>> = emptyFlow(),
    onCancelJob: (String) -> Unit = {},
    accounts: List<AccountRow> = emptyList(),
    onUseAccount: (String) -> Unit = {},
    onAddKey: () -> Unit = {},
    onAddGateway: () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val shellJobs by jobs.collectAsState(initial = emptyList())
    var activityOpen by rememberSaveable { mutableStateOf(false) }
    var accountsOpen by rememberSaveable { mutableStateOf(false) }
    var jobToCancel by rememberSaveable { mutableStateOf<String?>(null) }

    if (area == null) {
        Box(modifier = Modifier.fillMaxSize()) {
            content(PaddingValues.Zero)
            SnackbarHost(
                hostState = snackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing),
            )
        }
        return
    }

    val contentScroll = remember { ContentScroll() }
    val direction = LocalLayoutDirection.current
    // The bar's height belongs to the icon, not the label: a label that does not fit one line is
    // cut in half ("Pipelin"/"e" at font scale 2.0). Measure each label against the narrowest
    // suite slot and show labels only where they fit; the icon then carries the spoken name and
    // the top bar still states the open area.
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val labelStyle = MaterialTheme.typography.labelMedium
    val textMeasurer = rememberTextMeasurer()
    val labelSlotPx = with(density) {
        OpdNavigationLabels.slotWidthDp(
            windowWidthDp = configuration.screenWidthDp,
            itemCount = ShellArea.entries.size,
        ).dp.toPx()
    }
    val labelGutterPx = with(density) { OpdNavigationLabels.LABEL_GUTTER_DP.dp.toPx() }
    val labelsFit = remember(labelSlotPx, labelGutterPx, density.fontScale, labelStyle) {
        ShellArea.entries.all { candidate ->
            val measured = textMeasurer.measure(
                text = candidate.label,
                style = labelStyle,
                maxLines = 1,
                softWrap = false,
            )
            OpdNavigationLabels.fits(
                measuredWidthPx = measured.size.width.toFloat(),
                slotWidthPx = labelSlotPx,
                gutterPx = labelGutterPx,
            )
        }
    }
    NavigationSuiteScaffold(
        navigationSuiteItems = {
            ShellArea.entries.forEach { candidate ->
                item(
                    selected = candidate == area,
                    onClick = { onAreaSelected(candidate) },
                    icon = {
                        Icon(
                            imageVector = candidate.icon,
                            contentDescription = if (labelsFit) null else candidate.label,
                        )
                    },
                    label = if (labelsFit) {
                        { Text(candidate.label, maxLines = 1) }
                    } else {
                        null
                    },
                    alwaysShowLabel = labelsFit,
                )
            }
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = area.label,
                            modifier = Modifier.semantics { heading() },
                        )
                    },
                    actions = {
                        val active = shellJobs.count { it.status.isActive }
                        IconButton(onClick = { activityOpen = true }) {
                            BadgedBox(
                                badge = {
                                    if (active > 0) {
                                        // Running work is normal, so not the default alarm red.
                                        Badge(
                                            containerColor = MaterialTheme.colorScheme.primary,
                                            contentColor = MaterialTheme.colorScheme.onPrimary,
                                        ) { Text(active.toString()) }
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = OpdIcons.Activity,
                                    contentDescription = if (active > 0) {
                                        "Activity, $active running"
                                    } else {
                                        "Activity"
                                    },
                                )
                            }
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                        }
                    },
                    colors = opdTopBarColors(scrolled = contentScroll.isScrolled),
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
            contentWindowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
            ),
        ) { padding ->
            // The frame draws the banner directly under the top bar, so the destination only gets
            // the side and bottom insets that the frame did not consume.
            val remaining = PaddingValues(
                start = padding.calculateStartPadding(direction),
                end = padding.calculateEndPadding(direction),
                bottom = padding.calculateBottomPadding(),
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding())
                    // The frame has already cleared the status bar and the side cutouts. A
                    // destination with its own bar or safe-area padding must not clear them again.
                    .consumeWindowInsets(padding),
            ) {
                // With one account there is nothing to choose, so nothing is shown.
                accounts.takeIf { it.size > 1 }?.firstOrNull { it.active }?.let { account ->
                    AccountLine(account, onClick = { accountsOpen = true })
                }
                ConnectionStatus(connection, connectionMessage, onRetry, onPairAgain, onNewKey)
                ContentScrollHost(contentScroll, Modifier.weight(1f).imeOverlapPadding()) {
                    content(remaining)
                }
            }
        }
    }

    if (accountsOpen) {
        AccountSheet(
            accounts = accounts,
            onUse = onUseAccount,
            onAddKey = onAddKey,
            onAddGateway = onAddGateway,
            onDismiss = { accountsOpen = false },
        )
    }

    if (activityOpen) {
        ActivitySheet(
            jobs = jobs,
            initialJobs = shellJobs,
            onDismiss = { activityOpen = false },
            onCancel = { id -> jobToCancel = id },
        )
    }

    val pendingCancel = shellJobs.firstOrNull { it.id == jobToCancel }
    LaunchedEffect(jobToCancel, pendingCancel) {
        // A job that left the list (deleted, or the gateway no longer reports it) has nothing to confirm.
        if (jobToCancel != null && pendingCancel == null) jobToCancel = null
    }
    if (pendingCancel != null) {
        CancelJobDialog(
            onDismiss = { jobToCancel = null },
            onConfirm = {
                jobToCancel = null
                onCancelJob(pendingCancel.id)
            },
        )
    }
}

/**
 * Everything between the top bar and the content: a thin line while the gateway is being checked,
 * and a banner with one action when this phone cannot reach it.
 */
@Composable
private fun ConnectionStatus(
    state: ConnectionState,
    message: String?,
    onRetry: () -> Unit,
    onPairAgain: () -> Unit,
    onNewKey: () -> Unit,
) {
    val checking = connectionText("Checking the gateway connection", "Checking the Open Design connection")
    AnimatedVisibility(
        visible = state == ConnectionState.CONNECTING,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = checking },
        )
    }
    val visible = state == ConnectionState.OFFLINE ||
        state == ConnectionState.UNAUTHORIZED ||
        state == ConnectionState.UNPAIRED
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        ConnectionBanner(state, message, onRetry, onPairAgain, onNewKey)
    }
}

@Composable
private fun ConnectionBanner(
    state: ConnectionState,
    message: String?,
    onRetry: () -> Unit,
    onPairAgain: () -> Unit,
    onNewKey: () -> Unit,
) {
    val headline = when (state) {
        ConnectionState.OFFLINE -> connectionText(
            gateway = "Offline — showing what was last loaded",
            standalone = "Offline — showing what is on this phone",
        )
        ConnectionState.UNAUTHORIZED -> connectionText(
            gateway = "This device lost access — pair it again",
            standalone = "Open Design did not accept your key",
        )
        ConnectionState.UNPAIRED -> "Not paired with a gateway"
        else -> ""
    }
    val lostAccess = state == ConnectionState.UNAUTHORIZED
    val standalone = LocalStandaloneMode.current != null
    val (action, onAction) = when {
        lostAccess && standalone -> "New key" to onNewKey
        lostAccess || state == ConnectionState.UNPAIRED -> "Pair" to onPairAgain
        else -> "Reconnect" to onRetry
    }
    val icon = if (lostAccess) Icons.Outlined.KeyOff else Icons.Outlined.CloudOff
    Surface(
        color = if (lostAccess) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = if (lostAccess) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.xs)
                .heightIn(min = OpdSpacing.touchTarget)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = OpdSpacing.sm)
                    .semantics(mergeDescendants = true) {},
            ) {
                Text(text = headline, style = MaterialTheme.typography.labelLarge)
                if (!message.isNullOrBlank()) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (lostAccess) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            TextButton(onClick = onAction) { Text(action) }
        }
    }
}

/**
 * Running and recent jobs from every area. Cancelling is offered only while a job is queued or
 * running, and always through the confirmation that states what cancelling does not do.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActivitySheet(
    jobs: Flow<List<Job>>,
    initialJobs: List<Job>,
    onDismiss: () -> Unit,
    onCancel: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        // Collect the same jobs flow the top bar uses, inside the sheet's own composition. A list
        // captured in [OpdShell] is only refreshed when that composition recomposes, which a modal
        // window does not guarantee; a collector here makes the sheet a direct observer, so a job
        // inserted while the sheet is open appears without closing it.
        val liveJobs by jobs.collectAsState(initial = initialJobs)
        val ordered = remember(liveJobs) { activityRows(liveJobs) }
        val listState = rememberLazyListState()
        // A keyed lazy list keeps the first visible row anchored when a job is inserted above it,
        // so a row added while the sheet is open would land just outside the viewport. Follow the
        // newest row while the reader is at the top; once they scroll down, leave their position
        // alone. Only a real drag counts as scrolling, never the list's own anchor shift.
        var followNewest by remember { mutableStateOf(true) }
        LaunchedEffect(listState) {
            snapshotFlow { listState.isScrollInProgress to listState.firstVisibleItemIndex }
                .collect { (scrolling, index) ->
                    if (scrolling) followNewest = index <= 1
                }
        }
        LaunchedEffect(ordered.firstOrNull()?.id) {
            if (followNewest) listState.scrollToItem(0)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpdSpacing.lg)
                .padding(bottom = OpdSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Text(
                text = "Activity",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            if (ordered.any { it.status.isActive }) {
                Text(
                    text = connectionText(
                        gateway = "Cancelling stops the gateway's work and its status checks. " +
                            "The provider may still finish a cancelled job and charge for it.",
                        standalone = CANCEL_ON_THIS_PHONE,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (ordered.isEmpty()) {
                EmptyState(
                    icon = OpdIcons.Activity,
                    title = "Nothing running",
                    message = "Generations, renders and uploads started from any area appear here.",
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = ACTIVITY_SHEET_MAX_HEIGHT),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    items(ordered, key = { it.id }) { job ->
                        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                            JobProgressCard(job = job, time = readableTimestamp(job.createdAt))
                            if (job.status.isActive) {
                                TextButton(
                                    onClick = { onCancel(job.id) },
                                    modifier = Modifier
                                        .align(Alignment.End)
                                        .heightIn(min = OpdSpacing.touchTarget),
                                ) { Text("Cancel…") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CancelJobDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cancel this job?") },
        text = {
            Text(
                text = connectionText(
                    gateway = "The gateway stops working on this job and stops checking its status. " +
                        "The provider may still finish it and charge for it.",
                    standalone = CANCEL_ON_THIS_PHONE,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Cancel job") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Keep running") }
        },
    )
}

/**
 * The sheet's rows: running jobs first, then the newest first inside each group, capped at
 * [ACTIVITY_LIMIT]. Inserting a new active job only adds a row at the head: the rows already on
 * screen keep their identity through the lazy list's `key = { it.id }`.
 */
internal fun activityRows(jobs: List<Job>): List<Job> = jobs
    .sortedWith(compareByDescending<Job> { it.status.isActive }.thenByDescending { it.createdAt.orEmpty() })
    .take(ACTIVITY_LIMIT)

/** What cancelling does without a gateway: Open Design decides, and only while the job still waits. */
private const val CANCEL_ON_THIS_PHONE =
    "An image or a video can be cancelled only while it is still waiting. Once Open Design has " +
        "started it, it runs to the end and is charged. Audio cannot be cancelled."

internal const val ACTIVITY_LIMIT = 25
private val ACTIVITY_SHEET_MAX_HEIGHT = 480.dp

private val ShellArea.icon: ImageVector
    get() = when (this) {
        ShellArea.STUDIO -> Icons.Outlined.AutoAwesome
        ShellArea.DESIGN -> Icons.Outlined.Dashboard
        ShellArea.PIPELINE -> Icons.Outlined.RocketLaunch
        ShellArea.LIBRARY -> Icons.Outlined.PhotoLibrary
    }
