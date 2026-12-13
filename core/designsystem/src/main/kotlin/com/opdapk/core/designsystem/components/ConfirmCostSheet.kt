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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.BudgetStatus
import com.opdapk.core.model.CostConfirmation

/**
 * Paid-call confirmation sheet. It states the model and kind, renders the gateway's published
 * estimate (a fixed amount, a range with both bounds, or an honest "Estimate unavailable"), shows
 * the remaining daily allowance when known, and says plainly that the provider will charge the
 * account. A missing estimate is never shown as zero. Content scrolls while the two 48 dp actions
 * stay pinned, so it stays usable at font scale 2.0 and in landscape. While [enabled] is false
 * (a request is already in flight) Confirm cannot be tapped, so one quote cannot start two jobs.
 */
@Composable
fun ConfirmCostSheet(
    confirmation: CostConfirmation,
    budget: BudgetStatus? = null,
    enabled: Boolean = true,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpdSpacing.xl)
                .padding(bottom = OpdSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Text(
                text = "Confirm generation",
                style = MaterialTheme.typography.headlineSmall,
            )

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = OpdSpacing.md),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                confirmation.model?.takeIf { it.isNotBlank() }?.let { model ->
                    EstimateRow(label = "Model", value = model)
                }
                confirmation.kind?.takeIf { it.isNotBlank() }?.let { kind ->
                    EstimateRow(label = "Kind", value = kind)
                }

                val estimate = confirmation.estimate
                Text(
                    text = "Cost",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = OpdSpacing.sm),
                )
                val amount = CostEstimateText.amount(estimate)
                EstimateRow(
                    label = if (amount != null && estimate?.kind == "range") {
                        "Estimate range"
                    } else {
                        "Estimate"
                    },
                    value = amount ?: CostEstimateText.UNAVAILABLE,
                )
                CostEstimateText.provenance(estimate)?.let { provenance ->
                    Text(
                        text = provenance,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                estimate?.basis?.takeIf { it.isNotBlank() }?.let { basis ->
                    Text(
                        text = basis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                val allowance = budget?.paidPerDay
                val remaining = budget?.remaining
                if (remaining != null && allowance != null) {
                    Text(
                        text = "$remaining of $allowance paid generations left today.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (remaining == 0) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }

                Text(
                    text = "The model provider will charge your account for this generation. " +
                        "Confirming starts the job immediately.",
                    style = MaterialTheme.typography.bodyMedium,
                )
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
                    onClick = onConfirm,
                    enabled = enabled,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Confirm")
                }
            }
        }
    }
}

@Composable
private fun EstimateRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(OpdSpacing.md))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}
