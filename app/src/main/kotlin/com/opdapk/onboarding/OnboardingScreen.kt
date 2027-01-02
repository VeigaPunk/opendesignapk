package com.opdapk.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.R
import com.opdapk.core.designsystem.components.ArtStyle
import com.opdapk.core.designsystem.components.ArtStyleScene
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * First run: what this app makes, shown before it is explained, and the ways in. A person's own Open
 * Design key needs nothing but this phone, so it comes first; pairing with a computer follows with what
 * that takes, and Open Design's own web app is there for everyone else.
 *
 * The whole column scrolls, and no child claims the leftover height with `weight`, so a tall headline
 * at font scale 2.0 or a short landscape viewport still reaches every button. Insets are applied before
 * the scroll, so the scrollable area is the safe area.
 */
@Composable
fun OnboardingScreen(
    onScan: () -> Unit,
    onManual: () -> Unit,
    onUseKey: () -> Unit,
    onOpenCloud: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = OpdSpacing.xl, vertical = OpdSpacing.xl),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xl),
            ) {
                Introduction()
                KeyOption(onUseKey, onOpenCloud)
                GatewayOption(onScan, onManual)
            }
        }
    }
}

@Composable
private fun Introduction() {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg)) {
        Icon(
            painter = painterResource(R.drawable.ic_open_design_mark),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = "Describe it. Get a picture, a clip or a sound.",
            style = MaterialTheme.typography.displaySmall,
            modifier = Modifier.semantics { heading() },
        )
        StyleWall()
    }
}

/** One scene in every style the app offers: the quickest way to say what a prompt can change. */
@Composable
private fun StyleWall() {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        ArtStyle.entries.chunked(ArtStyle.entries.size / 2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                row.forEach { style ->
                    ArtStyleScene(
                        style = style,
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(0.92f)
                            .clip(MaterialTheme.shapes.medium),
                    )
                }
            }
        }
    }
}

/** The way in that needs only this phone. */
@Composable
private fun KeyOption(onUseKey: () -> Unit, onOpenCloud: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Works on this phone alone, with the key of your own Open Design account. You see the price of " +
                "everything before you make it.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(bottom = OpdSpacing.xs),
        )
        Button(
            onClick = onUseKey,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp),
        ) {
            Text("Use an Open Design key")
        }
        TextButton(
            onClick = onOpenCloud,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text("Use Open Design on the web")
        }
    }
}

/** Pairing with a computer: what it adds, what must be true before it can succeed, and both ways to do it. */
@Composable
private fun GatewayOption(onScan: () -> Unit, onManual: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Text(
                text = "Have a gateway on your computer?",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Pair with it to run design projects, make covers and fit videos to each platform. Your provider keys stay on " +
                    "that computer.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NeedRow(Icons.Outlined.Key, "Run opdgw pair on that computer to get a pairing code.")
            NeedRow(Icons.Outlined.Usb, "Keep this phone on the same network, or connect it over USB.")
            FilledTonalButton(
                onClick = onScan,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                Text("Scan the pairing code")
            }
            OutlinedButton(
                onClick = onManual,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                Text("Enter the address instead")
            }
        }
    }
}

@Composable
private fun NeedRow(icon: ImageVector, text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}
