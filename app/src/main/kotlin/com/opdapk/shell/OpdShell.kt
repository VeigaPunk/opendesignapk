package com.opdapk.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.KeyOff
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.ShellArea

/**
 * The app frame: an adaptive navigation suite for the four areas, one calm top bar, and a
 * connection banner that says plainly what this phone can and cannot reach. Destinations outside
 * the suite (pairing, settings) pass `area = null` and render full-screen.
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
    content: @Composable (PaddingValues) -> Unit,
) {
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

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    NavigationSuiteScaffold(
        navigationSuiteItems = {
            ShellArea.entries.forEach { candidate ->
                item(
                    selected = candidate == area,
                    onClick = { onAreaSelected(candidate) },
                    icon = { Icon(candidate.icon, contentDescription = null) },
                    label = { Text(candidate.label) },
                    alwaysShowLabel = true,
                )
            }
        },
    ) {
        Scaffold(
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = area.label,
                            modifier = Modifier.semantics { heading() },
                        )
                    },
                    actions = {
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                        }
                    },
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
            contentWindowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
            ),
        ) { padding ->
            Column(modifier = Modifier.fillMaxSize()) {
                ConnectionBanner(connection, connectionMessage, onRetry)
                content(padding)
            }
        }
    }
}

private val ShellArea.icon: ImageVector
    get() = when (this) {
        ShellArea.STUDIO -> Icons.Outlined.AutoAwesome
        ShellArea.DESIGN -> Icons.Outlined.Dashboard
        ShellArea.PIPELINE -> Icons.Outlined.RocketLaunch
        ShellArea.LIBRARY -> Icons.Outlined.PhotoLibrary
    }

@Composable
private fun ConnectionBanner(state: ConnectionState, message: String?, onRetry: () -> Unit) {
    AnimatedVisibility(
        visible = state != ConnectionState.ONLINE,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        val headline = when (state) {
            ConnectionState.CONNECTING -> "Reaching the gateway…"
            ConnectionState.OFFLINE -> "Offline — showing what was last loaded"
            ConnectionState.UNAUTHORIZED -> "This device lost access — pair again"
            ConnectionState.UNPAIRED -> "Not paired with a gateway"
            ConnectionState.ONLINE, ConnectionState.UNKNOWN -> ""
        }
        val action = when (state) {
            ConnectionState.UNAUTHORIZED, ConnectionState.UNPAIRED -> "Pair"
            ConnectionState.CONNECTING -> "Wait"
            else -> "Reconnect"
        }
        val icon = when (state) {
            ConnectionState.UNAUTHORIZED -> Icons.Outlined.KeyOff
            ConnectionState.OFFLINE, ConnectionState.UNPAIRED -> Icons.Outlined.CloudOff
            else -> Icons.Outlined.Sync
        }
        Row(
            modifier = Modifier
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.xs)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
            }
            TextButton(onClick = onRetry) { Text(action) }
        }
    }
}
