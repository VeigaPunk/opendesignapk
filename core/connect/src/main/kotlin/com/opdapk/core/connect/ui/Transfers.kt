package com.opdapk.core.connect.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.opdapk.core.connect.Connections
import com.opdapk.core.connect.Phone
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.Transfer
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.theme.OpdSpacing

/** Whether [service] is connected; null until the phone has looked. */
@Composable
fun isConnected(connections: Connections, service: Service): Boolean? {
    val connected by connections.state.collectAsState()
    LaunchedEffect(Unit) { connections.load() }
    return connected?.let { it.account(service) != null }
}

/** How a transfer goes, and what came of it. */
@Composable
fun TransferProgress(transfer: Transfer?, phone: Phone, onCancel: (() -> Unit)?) {
    when (transfer) {
        null -> Unit
        is Transfer.Running -> Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(transfer.what, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                if (onCancel != null) TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Cancel") }
            }
            val share = transfer.share
            if (share == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ share }, Modifier.fillMaxWidth())
        }
        is Transfer.Failed -> Problem(transfer.message)
        is Transfer.Done -> OpdCard {
            Column(Modifier.padding(OpdSpacing.lg).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
                Text(transfer.outcome.text, style = MaterialTheme.typography.titleMedium)
                transfer.outcome.link?.let { link -> OutlinedButton(onClick = { phone.open(link) }, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Open it in the browser") } }
            }
        }
    }
}
