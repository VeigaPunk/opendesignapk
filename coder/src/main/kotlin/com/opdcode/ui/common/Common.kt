package com.opdcode.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.opdTopBarColors
import com.opdapk.core.designsystem.components.opdTopBarExpandedHeight
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.AppGraph

val LocalGraph = staticCompositionLocalOf<AppGraph> { error("No AppGraph") }

/** One message line for the whole app, so a message survives the screen that sent it. */
val LocalMessages = staticCompositionLocalOf<Messages> { error("No Messages") }

class Messages(val host: SnackbarHostState, private val show: (String) -> Unit) {
    operator fun invoke(text: String) = show(text)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpdBar(title: String, scrolled: Boolean, onBack: (() -> Unit)?, small: Boolean = false, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = {
            Text(
                title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() },
                style = if (small) MaterialTheme.typography.titleMedium else LocalTextStyle.current,
            )
        },
        expandedHeight = opdTopBarExpandedHeight(),
        colors = opdTopBarColors(scrolled = scrolled),
        navigationIcon = { if (onBack != null) BackButton(onBack) },
        actions = actions,
    )
}

@Composable
fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text, style = MaterialTheme.typography.titleLarge,
        modifier = modifier.padding(top = OpdSpacing.xl, bottom = OpdSpacing.sm).semantics { heading() },
    )
}

@Composable
fun Quiet(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    Text(text = text, maxLines = maxLines, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    TextField(
        value = value, onValueChange = onChange, modifier = modifier.fillMaxWidth(), singleLine = true, shape = CircleShape,
        placeholder = { Text(label) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = {
            if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Outlined.Close, contentDescription = "Clear search") }
        },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

/** A full-width row that leads somewhere or does one thing. */
@Composable
fun ActionRow(icon: ImageVector, title: String, subtitle: String? = null, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Quiet(subtitle)
        }
    }
}

/** A setting that is on or off. The whole row switches it. */
@Composable
fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 56.dp).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Quiet(subtitle)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
fun ConfirmDialog(title: String, message: String, action: String, onConfirm: () -> Unit, onDismiss: () -> Unit, destructive: Boolean = false) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            Button(
                onClick = {
                    onDismiss()
                    onConfirm()
                },
                colors = if (destructive) {
                    ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) { Text(action) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Asks for one line of text. [problem] says why the current text cannot be used. */
@Composable
fun TextDialog(
    title: String, label: String, initial: String, action: String, onDismiss: () -> Unit,
    problem: (String) -> String? = { null }, extra: @Composable ColumnScope.() -> Unit = {}, onConfirm: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val reason = problem(text.trim())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
                extra()
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    isError = reason != null && text.isNotBlank(),
                    supportingText = if (reason != null && text.isNotBlank()) ({ Text(reason) }) else null,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = text.isNotBlank() && reason == null,
                onClick = {
                    onDismiss()
                    onConfirm(text.trim())
                },
            ) { Text(action) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Opens a web address in the person's browser. Nothing but http and https ever leaves the app this way. */
fun openInBrowser(context: Context, url: String): Boolean {
    val address = Uri.parse(url)
    if (address.scheme?.lowercase() !in setOf("http", "https") || address.host.isNullOrBlank() || address.userInfo != null) return false
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, address).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

/** 128000 → "128K", 1048576 → "1M". */
fun shortCount(value: Long): String = when {
    value >= 1_000_000 -> trimmed(value / 1_000_000.0) + "M"
    value >= 1_000 -> trimmed(value / 1_000.0) + "K"
    else -> value.toString()
}

private fun trimmed(value: Double): String =
    if (value >= 100 || value % 1.0 < 0.05) value.toLong().toString() else "%.1f".format(java.util.Locale.ROOT, value).removeSuffix(".0")

/** Small amounts keep the digits that matter: $0.0042, $0.31, $12.50. */
fun dollars(value: Double): String = when {
    value == 0.0 -> "$0"
    value < 0.0001 -> "under $0.0001"
    value < 0.1 -> "$" + "%.4f".format(java.util.Locale.ROOT, value).trimEnd('0').trimEnd('.')
    else -> "$" + "%.2f".format(java.util.Locale.ROOT, value).removeSuffix(".00")
}

fun timeAgo(then: Long, now: Long = System.currentTimeMillis()): String =
    if (now - then < 60_000) "just now" else android.text.format.DateUtils.getRelativeTimeSpanString(then, now, 60_000).toString()
