package com.opdapk.core.connect.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.theme.OpdSpacing
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The licences of GitHub's tool and of all it is made of, in pieces a list can show. Empty in a build without the tool. */
@Composable
fun rememberToolLicences(): List<String> {
    val assets = LocalContext.current.assets
    val pieces by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) {
            try {
                assets.open("gh-licences.txt").bufferedReader().use { it.readText() }.split(Regex("\n{2,}")).filter { it.isNotBlank() }.chunked(6) { it.joinToString("\n\n") }
            } catch (_: FileNotFoundException) {
                emptyList()
            }
        }
    }
    return pieces
}

/** The card for [pieces], and the pieces under it while it is [open]. One text of that length would stop the screen. */
fun LazyListScope.toolLicences(pieces: List<String>, open: Boolean, onToggle: () -> Unit) {
    if (pieces.isEmpty()) return
    item(key = "tool-licences") {
        OpdCard {
            Column(Modifier.padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                Text("GitHub CLI and the Go libraries in it", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
                TextButton(onClick = onToggle, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text(if (open) "Hide full text" else "Show full text") }
            }
        }
    }
    if (open) items(pieces) { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = OpdSpacing.lg)) }
}
