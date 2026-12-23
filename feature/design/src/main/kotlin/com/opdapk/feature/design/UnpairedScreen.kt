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
import com.opdapk.core.model.OPEN_DESIGN_CLOUD_URL
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * What every Design destination shows while the device has no paired gateway. The shell already
 * offers pairing from its banner; this keeps a screen from rendering an empty list that looks like
 * an empty catalogue, and offers Open Design's own web app, which needs no gateway.
 */
@Composable
internal fun UnpairedState(modifier: Modifier = Modifier) {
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
