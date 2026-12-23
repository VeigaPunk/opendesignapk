package com.opdapk.feature.studio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.opdapk.core.designsystem.components.connectionText
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.feature.studio.state.ProvenanceSummary

/**
 * Where an asset came from: model, provider task id, content hash, dimensions or duration, and
 * whether it is synthetic. [account] names the key that paid for it. Rows the manifest does not publish are left out rather than guessed.
 */
@Composable
fun ProvenanceCard(summary: ProvenanceSummary, modifier: Modifier = Modifier, account: String? = null) {
    StudioSection(
        title = "Where this came from",
        modifier = modifier,
        subtitle = connectionText(
            gateway = "Recorded by the gateway when the asset was stored.",
            standalone = "Recorded on this phone when the file was saved.",
        ),
    ) {
        if (summary.synthetic) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "AI-generated content" },
            ) {
                Row(
                    modifier = Modifier.padding(OpdSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null)
                    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                        Text("AI-generated", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "Publishing this needs the platform's synthetic-media disclosure.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        summary.model?.let { InfoRow("Model", it) }
        summary.provider?.let { InfoRow("Provider", it) }
        account?.let { InfoRow("Account", it) }
        summary.providerTaskId?.let { InfoRow("Provider task", it) }
        summary.backgroundName?.let { InfoRow("Background", it) }
        summary.dimensions?.let { InfoRow("Dimensions", it) }
        summary.duration?.let { InfoRow("Duration", it) }
        summary.finishedAt?.let { InfoRow("Finished", localTime(it)) }
        summary.sha256?.let { InfoRow("SHA-256", it.take(16) + "…") }
        summary.prompt?.let { prompt ->
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                Text(
                    text = "Prompt",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(text = prompt, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (!summary.hasAnything) {
            Text(
                text = "No provenance was stored for this asset.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
