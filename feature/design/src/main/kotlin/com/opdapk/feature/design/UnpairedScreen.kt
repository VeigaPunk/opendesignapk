package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.LocalStandaloneMode
import com.opdapk.core.designsystem.components.NeedsGatewayState
import com.opdapk.core.designsystem.components.StandaloneMode
import com.opdapk.core.model.OPEN_DESIGN_CLOUD_URL
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * What every Design destination shows while the device has no paired gateway. The shell already
 * offers pairing from its banner; this keeps a screen from rendering an empty list that looks like
 * an empty catalogue, and offers Open Design's own web app, which needs no gateway.
 */
@Composable
internal fun UnpairedState(modifier: Modifier = Modifier) {
    LocalStandaloneMode.current?.let { mode ->
        DesignNeedsGateway(mode, modifier)
        return
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(OpdSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyState(
            title = "No design service connected",
            message = "Pair this device with a gateway to see projects, runs and previews.",
            icon = Icons.Outlined.LinkOff,
        )
        Text(
            text = "Use the banner at the top of the screen to pair.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        val context = LocalContext.current
        var refused by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { refused = !openExternal(context, OPEN_DESIGN_CLOUD_URL) }) {
            Text("Use Open Design on the web")
        }
        if (refused) {
            Text(
                text = "No browser on this phone can open Open Design.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** The Design area while the phone works with its own Open Design key. */
@Composable
internal fun DesignNeedsGateway(mode: StandaloneMode, modifier: Modifier = Modifier) {
    NeedsGatewayState(
        title = "Design projects need a gateway",
        message = "Your Open Design key makes images, video and audio. Projects, runs and previews " +
            "live on a computer: pair its gateway to open them here, or work on them in your browser.",
        mode = mode,
        modifier = modifier,
    )
}
