package com.opdapk.core.connect.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.connect.Drive
import com.opdapk.core.connect.DriveFile
import com.opdapk.core.connect.GitHub
import com.opdapk.core.connect.Repository
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.sizeText
import com.opdapk.core.designsystem.theme.OpdSpacing
import kotlinx.coroutines.delay

@Composable
private fun Search(value: String, label: String, onChange: (String) -> Unit) = TextField(
    value = value, onValueChange = onChange, singleLine = true, shape = CircleShape, placeholder = { Text(label) },
    modifier = Modifier.fillMaxWidth().padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
    colors = TextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
    ),
)

@Composable
private fun PickerRow(icon: ImageVector, title: String, about: String, enabled: Boolean = true, onClick: () -> Unit) {
    val faded = if (enabled) 1f else 0.5f
    Row(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 60.dp).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = faded))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, color = MaterialTheme.colorScheme.onSurface.copy(alpha = faded))
            if (about.isNotBlank()) {
                Text(about, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = faded))
            }
        }
    }
}

/** The person's repositories. One of somebody else's can be named as owner/name. */
@Composable
fun RepositoryPicker(github: GitHub, onlyMine: Boolean, onPick: (Repository) -> Unit, modifier: Modifier = Modifier) {
    var search by rememberSaveable { mutableStateOf("") }
    var all by remember { mutableStateOf(emptyList<Repository>()) }
    var pages by remember { mutableIntStateOf(1) }
    var more by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf<String?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    var named by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pages, tries) {
        loading = true
        problem = null
        try {
            val next = github.repositories(pages)
            all = (all + next).distinctBy { it.name }
            more = next.size == 100
        } catch (e: ServiceException) {
            problem = e.message
        }
        loading = false
    }
    LaunchedEffect(named) {
        val name = named ?: return@LaunchedEffect
        loading = true
        problem = null
        try {
            onPick(github.repository(name))
        } catch (e: ServiceException) {
            problem = e.message
        }
        loading = false
        named = null
    }

    val words = search.trim().lowercase().split(' ')
    val shown = all.filter { repository -> (!onlyMine || repository.canPush) && words.all { it in repository.name.lowercase() } }
    Column(modifier.fillMaxSize()) {
        Search(search, "Search, or type owner/name") { search = it }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        problem?.let { Problem(it, Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)) }
        LazyColumn(Modifier.weight(1f)) {
            val typed = search.trim()
            if (GitHub.isRepository(typed) && all.none { it.name.equals(typed, ignoreCase = true) }) {
                item(key = "typed") { PickerRow(Icons.Outlined.Search, typed, "Look for this repository on GitHub", !loading) { named = typed } }
            }
            items(shown, key = { it.name }) { repository ->
                PickerRow(if (repository.private) Icons.Outlined.Lock else Icons.Outlined.Public, repository.name, repository.about.ifBlank { if (repository.private) "Private" else "Public" }) { onPick(repository) }
            }
            if (!loading) item(key = "end") {
                when {
                    problem != null -> TextButton(onClick = { tries++ }, modifier = Modifier.padding(horizontal = OpdSpacing.sm)) { Text("Try again") }
                    more -> TextButton(onClick = { pages++ }, modifier = Modifier.padding(horizontal = OpdSpacing.sm)) { Text("Show more") }
                    shown.isEmpty() -> Quiet(if (all.isEmpty()) "There is no repository in this account yet." else "No repository of yours has that name.", Modifier.padding(OpdSpacing.lg))
                }
            }
        }
    }
}

/** A look around in Drive. What [accepts] refuses is shown, but cannot be picked. */
@Composable
fun DrivePicker(drive: Drive, accepts: (DriveFile) -> Boolean, onPick: (DriveFile) -> Unit, modifier: Modifier = Modifier) {
    var search by rememberSaveable { mutableStateOf("") }
    // Pairs of id and name, kept as one list so that Android can save it.
    var way by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var files by remember { mutableStateOf(emptyList<DriveFile>()) }
    var next by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf<String?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    val folder = way.getOrNull(way.size - 2)

    fun show(change: () -> Unit) {
        change()
        files = emptyList()
        next = null
        page = null
        loading = true
    }

    BackHandler(enabled = way.isNotEmpty() && search.isBlank()) { show { way = way.dropLast(2) } }
    LaunchedEffect(search, folder, page, tries) {
        // Waits for the end of a word before it asks Google.
        if (search.isNotBlank() && page == null) delay(400)
        loading = true
        problem = null
        try {
            val answer = drive.list(search.trim(), folder, page)
            files = (if (page == null) emptyList() else files) + answer.files
            next = answer.next
        } catch (e: ServiceException) {
            problem = e.message
        }
        loading = false
    }

    Column(modifier.fillMaxSize()) {
        Search(search, "Search in Drive") { text -> show { search = text } }
        if (way.isNotEmpty() && search.isBlank()) {
            Row(Modifier.padding(horizontal = OpdSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { show { way = emptyList() } }) { Text("My Drive") }
                Text("/ " + way.last(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        problem?.let { Problem(it, Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)) }
        LazyColumn(Modifier.weight(1f)) {
            items(files, key = { it.id }) { file ->
                val about = listOfNotNull(if (file.isGoogleDocument) "Google document" else file.size?.let(::sizeText), file.changed?.take(10)).joinToString(" · ")
                PickerRow(icon(file), file.name, if (file.isFolder) "" else about, file.isFolder || accepts(file)) {
                    if (file.isFolder) show { way = way + listOf(file.id, file.name); search = "" } else onPick(file)
                }
            }
            if (!loading) item(key = "end") {
                when {
                    problem != null -> TextButton(onClick = { tries++ }, modifier = Modifier.padding(horizontal = OpdSpacing.sm)) { Text("Try again") }
                    next != null -> TextButton(onClick = { page = next }, modifier = Modifier.padding(horizontal = OpdSpacing.sm)) { Text("Show more") }
                    files.isEmpty() -> Quiet(if (search.isBlank()) "This folder is empty." else "Nothing in your Drive matches.", Modifier.padding(OpdSpacing.lg))
                }
            }
        }
    }
}

private fun icon(file: DriveFile): ImageVector = when {
    file.isFolder -> Icons.Outlined.Folder
    file.mime.startsWith("image/") -> Icons.Outlined.Image
    file.mime.startsWith("video/") -> Icons.Outlined.Movie
    file.isGoogleDocument || file.mime.startsWith("text/") -> Icons.Outlined.Description
    else -> Icons.AutoMirrored.Outlined.InsertDriveFile
}
