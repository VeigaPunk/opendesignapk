package com.opdapk.core.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * The two ways forward when something needs a gateway and the phone works without one. `:app`
 * provides them, because only it knows the pairing screen and the browser.
 */
class StandaloneMode(
    val pairGateway: () -> Unit,
    val openWeb: () -> Unit,
)

/** Set while the phone uses Open Design Cloud with its own key; null while it uses a gateway. */
val LocalStandaloneMode = compositionLocalOf<StandaloneMode?> { null }

/**
 * The name of the saved key with a given fingerprint, or null when that key is no longer saved.
 * `:app` provides it, because names can change after a file was made.
 */
val LocalAccountNames = compositionLocalOf<(fingerprint: String) -> String?> { { null } }

/** Who a file or a job was made with, or null when nothing was recorded, as for a gateway. */
@Composable
@ReadOnlyComposable
fun accountName(fingerprint: String?): String? =
    fingerprint?.let { LocalAccountNames.current(it) ?: "A key that is no longer on this phone" }

/** The wording that is true for the current connection. */
@Composable
@ReadOnlyComposable
fun connectionText(gateway: String, standalone: String): String =
    if (LocalStandaloneMode.current == null) gateway else standalone

/**
 * Stands in for an area that only a gateway can serve, so it never looks like an empty list. It
 * says what is missing and offers both ways forward.
 */
@Composable
fun NeedsGatewayState(
    title: String,
    message: String,
    mode: StandaloneMode,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(OpdSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyState(title = title, message = message, icon = Icons.Outlined.Dns)
        GatewayWaysForward(mode, Modifier.widthIn(max = 420.dp))
    }
}

/**
 * "Pair a gateway" and "Use Open Design on the web", for a place that has its own explanation. With
 * [quiet] neither is filled, for a place whose main action is something else.
 */
@Composable
fun GatewayWaysForward(mode: StandaloneMode, modifier: Modifier = Modifier, quiet: Boolean = false) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        val full = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget)
        if (quiet) {
            FilledTonalButton(onClick = mode.pairGateway, modifier = full) { Text("Pair a gateway") }
        } else {
            Button(onClick = mode.pairGateway, modifier = full) { Text("Pair a gateway") }
        }
        OutlinedButton(
            onClick = mode.openWeb,
            modifier = full,
        ) { Text("Use Open Design on the web") }
    }
}
