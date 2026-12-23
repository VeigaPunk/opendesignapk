package com.opdapk.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opdapk.R
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * First run: what this app is, what it needs from the host, the two ways to pair with one, and the
 * two ways in that need no host at all: an Open Design key on this phone, or Open Design's own web app.
 *
 * The whole column scrolls, and no child claims the leftover height with `weight`, so a tall
 * headline at font scale 2.0 or a short landscape viewport still reaches both buttons. Insets are
 * applied before the scroll, so the scrollable area is the safe area.
 */
@Composable
fun OnboardingScreen(
    onScan: () -> Unit,
    onManual: () -> Unit,
    onUseKey: () -> Unit,
    onOpenCloud: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.TopCenter,
        ) {
            // On a tall phone the buttons sit at the bottom, near the thumb; on a tablet they stay with
            // the text instead of drifting to the far edge.
            val fillHeight = minOf(maxHeight, BUTTONS_AT_BOTTOM_MAX_HEIGHT)
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = fillHeight)
                    .padding(horizontal = OpdSpacing.xl)
                    .padding(top = OpdSpacing.xxl, bottom = OpdSpacing.xl),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Introduction()
                Column(
                    modifier = Modifier.padding(top = OpdSpacing.xl),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    Button(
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
                    CloudOption(onUseKey, onOpenCloud)
                }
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
            modifier = Modifier.padding(bottom = OpdSpacing.sm),
        )
        Text(
            text = "Your studio, on your desk",
            style = MaterialTheme.typography.displaySmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = "Make images and videos, run design projects and publish the results, all through " +
                "a gateway on your own computer.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "With a gateway your provider keys stay on that computer. This phone only sends it your requests.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        WhatYouNeed()
    }
}

/** For someone with no gateway to pair with: their own key in this app, or Open Design in a browser tab. */
@Composable
private fun CloudOption(onUseKey: () -> Unit, onOpenCloud: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "No computer nearby? Make images, video and audio with your own Open Design account.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        OutlinedButton(
            onClick = onUseKey,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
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

private val BUTTONS_AT_BOTTOM_MAX_HEIGHT = 880.dp

/** The three things that must be true before a pairing can succeed. */
@Composable
private fun WhatYouNeed() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Text(
                text = "What a gateway needs",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            NeedRow(Icons.Outlined.Dns, "The gateway running on your computer.")
            NeedRow(Icons.Outlined.Key, "A pairing code: run opdgw pair on that computer.")
            NeedRow(Icons.Outlined.Usb, "This phone on the same network, or connected over USB.")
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
