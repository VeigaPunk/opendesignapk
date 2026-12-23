@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.opdapk.core.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import com.opdapk.core.designsystem.theme.OpdFontFamily
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.model.Platform

/**
 * Disclosure acknowledgement for a synthetic asset. It says plainly that the asset is AI-generated,
 * names the platform when there is one, and shows the operator step the platform requires — or, when the platform
 * exposes a machine-checkable field instead, the exact field path the upload sets. Without a
 * [platform], for a file handed to Android's share sheet, it asks for the label in general. The checkbox
 * starts unchecked and gates the acknowledge button; content scrolls, and every action keeps a
 * 48 dp target.
 */
@Composable
fun DisclosureAckSheet(
    platform: Platform?,
    asset: Asset? = null,
    onAcknowledge: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var acknowledged by remember(platform?.id, asset?.id) { mutableStateOf(false) }
    val assetName = asset?.name?.takeIf { it.isNotBlank() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpdSpacing.xl)
                .padding(bottom = OpdSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Text(
                text = "AI-generated content",
                style = MaterialTheme.typography.headlineSmall,
            )

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = OpdSpacing.md),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                Text(
                    text = "${assetName ?: "This asset"} is AI-generated. " + if (platform == null) {
                        "Most platforms require you to say so when you publish it."
                    } else {
                        "${platform.name} requires synthetic-media disclosure before it is published."
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )

                val operatorStep = platform?.disclosure?.operatorStep?.takeIf { it.isNotBlank() }
                val field = platform?.disclosure?.field?.takeIf { it.isNotBlank() }
                when {
                    operatorStep != null -> {
                        Text(
                            text = "Disclosure step",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = operatorStep,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    field != null -> {
                        Text(
                            text = "This upload sets this disclosure field:",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = field,
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = OpdFontFamily,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    else -> {
                        Text(
                            text = if (platform == null) {
                                "This app cannot set the label in the app you share it to. Mark the post " +
                                    "as AI-generated there before publishing."
                            } else {
                                "${platform.name} has no automated disclosure field. Mark the " +
                                    "post as AI-generated in the app before publishing."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget)
                        .toggleable(
                            value = acknowledged,
                            role = Role.Checkbox,
                        ) { checked -> acknowledged = checked },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = acknowledged, onCheckedChange = null)
                    Spacer(Modifier.width(OpdSpacing.sm))
                    Text(
                        text = "I acknowledge this asset is AI-generated and will disclose it.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = OpdSpacing.sm),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = OpdSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Dismiss")
                }
                Button(
                    onClick = onAcknowledge,
                    enabled = acknowledged,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Acknowledge")
                }
            }
        }
    }
}
