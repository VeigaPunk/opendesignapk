package com.opdapk.feature.design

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
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material3.Button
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.GatewayWaysForward
import com.opdapk.core.designsystem.components.LocalStandaloneMode
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.StandaloneMode
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.OPEN_DESIGN_CLOUD_URL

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

/**
 * The Design area while the phone works with its own Open Design key. Designing on the phone itself is
 * what the sister app OPD Code does, so that comes first; the projects on a computer come after it.
 */
@Composable
internal fun DesignNeedsGateway(mode: StandaloneMode, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val openCode = remember(context) { context.packageManager.getLaunchIntentForPackage(OPD_CODE_PACKAGE) }
    var refused by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(OpdSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xl, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OpdCard(modifier = Modifier.widthIn(max = 420.dp)) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(OpdSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                Text(
                    text = "Design pages and apps on this phone",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "OPD Code builds them from a description, with Open Design's templates and design " +
                        "systems, and works with the same Open Design key.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        if (openCode != null) context.startActivity(openCode) else refused = !openExternal(context, OPD_CODE_PAGE)
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = OpdSpacing.xs).heightIn(min = 52.dp),
                ) { Text(if (openCode != null) "Open OPD Code" else "Get OPD Code") }
                if (refused) {
                    Text(
                        text = "No browser on this phone can open the download page.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        Column(
            modifier = Modifier.widthIn(max = 420.dp).padding(horizontal = OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Text(
                text = "Projects on your computer",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Pair the gateway of that computer to open its projects, runs and previews here, or work on " +
                    "them in your browser.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            GatewayWaysForward(mode, Modifier.padding(top = OpdSpacing.xs), quiet = true)
        }
    }
}

private const val OPD_CODE_PACKAGE = "com.opdcode"

/** The page with the current APK and how to install it; a link to one file would go out of date. */
private const val OPD_CODE_PAGE = "https://github.com/VeigaPunk/opendesignapk#opd-code"
