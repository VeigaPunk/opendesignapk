package com.opdcode.ui.workspace

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.connect.ui.rememberPhone
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.ui.common.LocalMessages
import kotlinx.coroutines.delay

/** Puts a text on the clipboard and says whether it fitted; a text that does not fit is explained here. */
@Composable
fun rememberCopy(): (String) -> Boolean {
    val phone = rememberPhone()
    val messages = LocalMessages.current
    return remember(phone, messages) {
        { text ->
            val fits = text.encodeToByteArray().size <= MOST_COPIED
            if (fits) phone.copy(text) else messages("That is too long for the clipboard. Select fewer messages.")
            fits
        }
    }
}

/** Copies on one tap and shows a tick for a moment. [text] is only put together when it is tapped. */
@Composable
fun CopyButton(what: String, modifier: Modifier = Modifier, text: () -> String) {
    val copy = rememberCopy()
    var copied by remember { mutableStateOf(false) }
    if (copied) {
        LaunchedEffect(Unit) {
            delay(1_500)
            copied = false
        }
    }
    IconButton(onClick = { copied = copy(text()) }, modifier = modifier) {
        Icon(
            if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, contentDescription = if (copied) "Copied" else "Copy $what",
            modifier = Modifier.size(18.dp), tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Takes the place of the message field while parts of the chat are being selected. */
@Composable
fun SelectionBar(selected: Int, all: Int, onAll: (Boolean) -> Unit, onCopy: () -> Unit, onClose: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "Stop selecting") }
            Text(
                "$selected of $all", style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f).padding(start = OpdSpacing.xs).semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(onClick = { onAll(selected < all) }) { Text(if (selected < all) "Select all" else "Select none") }
            Button(onClick = onCopy, enabled = selected > 0, modifier = Modifier.padding(horizontal = OpdSpacing.sm)) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.padding(end = OpdSpacing.sm).size(18.dp))
                Text("Copy")
            }
        }
    }
}
