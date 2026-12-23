package com.opdapk.accounts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing

internal const val ADD_KEY = "Add an Open Design key"
internal const val ADD_GATEWAY = "Pair a gateway"

/** Every saved account with the one in use marked. Tapping a row uses it; [trailing] adds what else a row offers. */
@Composable
internal fun AccountList(
    accounts: List<AccountRow>,
    onUse: (AccountRow) -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable (AccountRow) -> Unit = {},
) {
    Column(modifier = modifier.fillMaxWidth().selectableGroup()) {
        accounts.forEach { account ->
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .selectable(selected = account.active, role = Role.RadioButton) { onUse(account) }
                        .heightIn(min = OpdSpacing.touchTarget)
                        .padding(vertical = OpdSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    RadioButton(selected = account.active, onClick = null)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(account.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = if (account.running > 0) "${account.detail} · ${account.running} running" else account.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                trailing(account)
            }
        }
    }
}

/** The two ways to add an account. Neither changes the ones that are saved. */
@Composable
internal fun AddAccountActions(onAddKey: () -> Unit, onAddGateway: () -> Unit) {
    val button = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget)
    TextButton(onClick = onAddKey, modifier = button) { Text(ADD_KEY) }
    TextButton(onClick = onAddGateway, modifier = button) { Text(ADD_GATEWAY) }
}

/** The accounts in Settings: use, rename, remove, add. */
@Composable
internal fun AccountsCard(
    accounts: List<AccountRow>,
    onUse: (String) -> Unit,
    onRename: suspend (id: String, name: String) -> String?,
    onRemove: (String) -> Unit,
    onAddKey: () -> Unit,
    onAddGateway: () -> Unit,
    launch: (suspend () -> Unit) -> Unit,
) {
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }

    if (accounts.isEmpty()) {
        Text(
            text = "No account yet. Add an Open Design key, or pair the gateway on your computer.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    AccountList(accounts, onUse = { onUse(it.id) }) { account ->
        AccountMenu(account, onRename = { renaming = account.id }, onRemove = { removing = account.id })
    }
    AddAccountActions(onAddKey, onAddGateway)

    accounts.firstOrNull { it.id == renaming }?.let { account ->
        RenameDialog(
            account = account,
            onDismiss = { renaming = null },
            onRename = { name, failed ->
                launch {
                    val problem = onRename(account.id, name)
                    if (problem == null) renaming = null else failed(problem)
                }
            },
        )
    }
    accounts.firstOrNull { it.id == removing }?.let { account ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove “${account.name}”?") },
            text = { Text(removalText(account, accounts.firstOrNull { it.id != account.id })) },
            confirmButton = {
                TextButton(
                    onClick = {
                        removing = null
                        onRemove(account.id)
                    },
                ) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Keep") } },
        )
    }
}

@Composable
private fun AccountMenu(account: AccountRow, onRename: () -> Unit, onRemove: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Outlined.MoreVert, contentDescription = "Options for ${account.name}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Rename") },
                onClick = {
                    open = false
                    onRename()
                },
            )
            DropdownMenuItem(
                text = { Text("Remove", color = MaterialTheme.colorScheme.error) },
                onClick = {
                    open = false
                    onRemove()
                },
            )
        }
    }
}

@Composable
private fun RenameDialog(
    account: AccountRow,
    onDismiss: () -> Unit,
    onRename: (name: String, failed: (String) -> Unit) -> Unit,
) {
    // Not saved with the instance state: a key pasted here by mistake must not reach the disk.
    var name by remember(account.id) { mutableStateOf(account.name) }
    var problem by remember(account.id) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename this account") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    problem = null
                },
                label = { Text("Name") },
                singleLine = true,
                isError = problem != null,
                supportingText = { Text(problem ?: "Leave it empty to use the standard name.") },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { if (name == account.name) onDismiss() else onRename(name) { problem = it } }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * The frame's line that names the account in use, shown only when there is another one to switch to.
 * It opens [AccountSheet].
 */
@Composable
internal fun AccountLine(account: AccountRow, onClick: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "Switch account", role = Role.Button, onClick = onClick)
                .heightIn(min = OpdSpacing.touchTarget)
                .padding(horizontal = OpdSpacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Icon(
                imageVector = if (account.isCloud) Icons.Outlined.Key else Icons.Outlined.Dns,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = account.name,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** The quick switcher: the saved accounts and the two ways to add one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountSheet(
    accounts: List<AccountRow>,
    onUse: (String) -> Unit,
    onAddKey: () -> Unit,
    onAddGateway: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpdSpacing.lg)
                .padding(bottom = OpdSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Text(
                text = "Switch account",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "What you generate next is charged to the account you choose. Work that is running finishes " +
                    "under the one it started with.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AccountList(
                accounts,
                onUse = {
                    onDismiss()
                    onUse(it.id)
                },
            )
            AddAccountActions(
                onAddKey = {
                    onDismiss()
                    onAddKey()
                },
                onAddGateway = {
                    onDismiss()
                    onAddGateway()
                },
            )
        }
    }
}
