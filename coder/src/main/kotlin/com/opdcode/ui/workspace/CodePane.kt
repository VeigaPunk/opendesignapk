package com.opdcode.ui.workspace

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.FileNameText
import com.opdapk.core.designsystem.theme.OpdFontFamily
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.engine.files.FileEntry
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectPath
import com.opdcode.engine.preview.Runner
import com.opdcode.engine.preview.Showing
import com.opdcode.run.ProjectSession
import com.opdcode.ui.common.BackButton
import com.opdcode.ui.common.ConfirmDialog
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.TextDialog
import com.opdcode.ui.common.codeColors
import com.opdcode.ui.common.highlightedLines
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The text field lays out the whole text at once, which gets slow beyond this. */
private const val EDIT_LIMIT = 200_000

@Composable
fun CodePane(session: ProjectSession, files: List<FileEntry>, revision: Int, running: Boolean, onShare: (String) -> Unit, onShow: (String) -> Unit, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val path = open
    if (path != null && files.any { it.path == path }) {
        FilePane(session, files, path, revision, running, onShare = { onShare(path) }, onShow = { onShow(path) }, onOpen = { open = it }, onClose = { open = null }, modifier)
    } else {
        FileList(session, files, running, { open = it }, modifier)
    }
}

/** One line of the file tree: a folder heading or a file below it. */
private data class TreeRow(val folder: String?, val file: FileEntry?, val depth: Int)

private fun treeRows(files: List<FileEntry>): List<TreeRow> {
    val rows = mutableListOf<TreeRow>()
    var shown = emptyList<String>()
    files.forEach { file ->
        val folders = file.path.split('/').dropLast(1)
        val same = folders.zip(shown).takeWhile { (a, b) -> a == b }.size
        for (depth in same until folders.size) rows += TreeRow(folders[depth], null, depth)
        shown = folders
        rows += TreeRow(null, file, folders.size)
    }
    return rows
}

@Composable
private fun FileList(session: ProjectSession, files: List<FileEntry>, running: Boolean, onOpen: (String) -> Unit, modifier: Modifier) {
    val messages = LocalMessages.current
    var adding by rememberSaveable { mutableStateOf(false) }
    if (files.isEmpty()) {
        EmptyState(
            "No files yet", "Ask for something in Chat, or start a file yourself.", Icons.Outlined.Code,
            if (running) null else "Add a file", { adding = true }, modifier.fillMaxSize(),
        )
    } else {
        val rows = remember(files) { treeRows(files) }
        LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = OpdSpacing.xxl)) {
            item {
                Row(Modifier.fillMaxWidth().padding(start = OpdSpacing.lg, end = OpdSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    Quiet("${files.size} files, ${fileSize(files.sumOf { it.size })}", Modifier.weight(1f))
                    TextButton(onClick = { adding = true }, enabled = !running) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("Add a file", Modifier.padding(start = OpdSpacing.xs))
                    }
                }
            }
            items(rows) { row -> if (row.file != null) FileRow(row.file, row.depth) { onOpen(row.file.path) } else FolderRow(row.folder.orEmpty(), row.depth) }
        }
    }
    if (adding) {
        TextDialog("Add a file", "Name, such as about.html or src/main.py", "", "Add", { adding = false }, problem = { pathProblem(it, files) }) { name ->
            val path = ProjectPath.normalise(name)
            session.editFiles({ session.files.write(path, "") }) { problem -> if (problem == null) onOpen(path) else messages(problem) }
        }
    }
}

private fun pathProblem(name: String, files: List<FileEntry>): String? = try {
    val path = ProjectPath.normalise(name)
    if (files.any { it.path == path }) "There already is a file with this name." else null
} catch (e: FileRuleException) {
    e.message
}

@Composable
private fun FolderRow(name: String, depth: Int) {
    Row(
        Modifier.fillMaxWidth().padding(start = OpdSpacing.lg + OpdSpacing.lg * depth.coerceAtMost(4), top = OpdSpacing.sm, bottom = OpdSpacing.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        Icon(Icons.Outlined.FolderOpen, contentDescription = "Folder", modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FileRow(file: FileEntry, depth: Int, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Open", onClick = onOpen).heightIn(min = OpdSpacing.touchTarget)
            .padding(start = OpdSpacing.lg + OpdSpacing.lg * depth.coerceAtMost(4), end = OpdSpacing.lg),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        val icon = if (ProjectPath.isImage(file.path)) Icons.Outlined.Image else if (ProjectPath.isText(file.path)) Icons.Outlined.Code else Icons.Outlined.Description
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        FileNameText(file.path.substringAfterLast('/'), Modifier.weight(1f), MaterialTheme.typography.bodyMedium)
        Quiet(fileSize(file.size))
    }
}

internal fun fileSize(bytes: Long): String = when {
    bytes < 1_000 -> "$bytes B"
    bytes < 1_000_000 -> "${(bytes + 500) / 1_000} KB"
    else -> "%.1f MB".format(java.util.Locale.ROOT, bytes / 1_000_000.0)
}

@Composable
private fun FilePane(
    session: ProjectSession, files: List<FileEntry>, path: String, revision: Int, running: Boolean, onShare: () -> Unit, onShow: () -> Unit, onOpen: (String) -> Unit, onClose: () -> Unit, modifier: Modifier,
) {
    val messages = LocalMessages.current
    val isText = ProjectPath.isText(path)
    var draft by rememberSaveable(path) { mutableStateOf<String?>(null) }
    var base by rememberSaveable(path) { mutableStateOf<String?>(null) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    var overwrite by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val content by produceState<Result<String>?>(null, path, revision) {
        value = if (!isText) null else withContext(Dispatchers.IO) {
            try {
                Result.success(session.files.readText(path))
            } catch (e: FileRuleException) {
                Result.failure(e)
            } catch (e: IOException) {
                Result.failure(e)
            }
        }
    }
    val stored = content?.getOrNull()
    val dirty = draft != null && draft != stored

    fun close() {
        if (dirty) leaving = true else if (draft != null) { draft = null; base = null } else onClose()
    }
    fun writeDraft(text: String) {
        session.editFiles({ session.files.write(path, text) }) { problem ->
            if (problem == null) {
                draft = null
                base = null
            }
            messages(problem ?: "$path saved")
        }
    }
    fun save() {
        val text = draft ?: return
        val startedFrom = base
        scope.launch {
            // Compare with what is on the phone now, since the model may have edited the file during a run.
            val onDisk = withContext(Dispatchers.IO) { runCatching { session.files.readText(path) }.getOrNull() }
            if (onDisk != startedFrom) overwrite = text else writeDraft(text)
        }
    }
    BackHandler(onBack = ::close)

    Column(modifier.fillMaxSize().imePadding()) {
        FileBar(session, files, path, running, editing = draft != null, canEdit = stored != null && stored.length <= EDIT_LIMIT, dirty = dirty,
            onBack = ::close, onEdit = { base = stored; draft = stored }, onSave = ::save, onShare = onShare, onShow = onShow, onRenamed = onOpen, onDeleted = onClose)
        HorizontalDivider()
        val editing = draft
        when {
            !isText -> BinaryFile(session, path, revision)
            editing != null -> Editor(editing) { draft = it }
            stored != null -> CodeView(stored, ProjectPath.extension(path))
            content != null -> Quiet(content?.exceptionOrNull()?.message.orEmpty(), Modifier.padding(OpdSpacing.lg))
        }
    }
    if (leaving) {
        ConfirmDialog("Discard your changes?", "$path keeps the text it had before.", "Discard", destructive = true, onDismiss = { leaving = false }, onConfirm = {
            draft = null
            base = null
        })
    }
    overwrite?.let { text ->
        ConfirmDialog(
            "This file changed since you started editing", "Saving replaces what is in $path now with your version.", "Overwrite",
            onDismiss = { overwrite = null },
            onConfirm = {
                overwrite = null
                writeDraft(text)
            },
        )
    }
}

@Composable
private fun FileBar(
    session: ProjectSession, files: List<FileEntry>, path: String, running: Boolean, editing: Boolean, canEdit: Boolean, dirty: Boolean, onBack: () -> Unit,
    onEdit: () -> Unit, onSave: () -> Unit, onShare: () -> Unit, onShow: () -> Unit, onRenamed: (String) -> Unit, onDeleted: () -> Unit,
) {
    val messages = LocalMessages.current
    var menu by remember { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        BackButton(onBack)
        FileNameText(path, Modifier.weight(1f), MaterialTheme.typography.titleSmall)
        if (editing) {
            Button(onClick = onSave, enabled = dirty && !running, modifier = Modifier.padding(horizontal = OpdSpacing.sm)) { Text("Save") }
        } else {
            Runner.showing(path)?.let { showing ->
                IconButton(onClick = onShow) {
                    if (showing == Showing.PROGRAM) Icon(Icons.Outlined.PlayArrow, contentDescription = "Run") else Icon(Icons.Outlined.Visibility, contentDescription = "Show")
                }
            }
            if (canEdit) IconButton(onClick = onEdit, enabled = !running) { Icon(Icons.Outlined.Edit, contentDescription = "Edit") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More for this file") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Share this file") }, {
                        menu = false
                        onShare()
                    })
                    DropdownMenuItem({ Text("Rename or move") }, enabled = !running, onClick = {
                        menu = false
                        renaming = true
                    })
                    DropdownMenuItem({ Text("Delete") }, enabled = !running, onClick = {
                        menu = false
                        deleting = true
                    })
                }
            }
        }
    }
    if (renaming) {
        TextDialog("Rename or move", "Name with folder", path, "Rename", { renaming = false }, problem = { pathProblem(it, files.filter { f -> f.path != path }) }) { name ->
            val target = ProjectPath.normalise(name)
            session.editFiles({ if (target != path) session.files.rename(path, target) }) { problem -> if (problem == null) onRenamed(target) else messages(problem) }
        }
    }
    if (deleting) {
        ConfirmDialog("Delete $path?", "Earlier versions of the project still have it.", "Delete", destructive = true, onDismiss = { deleting = false }, onConfirm = {
            session.editFiles({ session.files.delete(path) }) { problem -> if (problem == null) onDeleted() else messages(problem) }
        })
    }
}

@Composable
private fun CodeView(text: String, extension: String) {
    val colors = codeColors()
    // Plain text first: colouring a long file takes a moment.
    val lines by produceState(remember(text) { text.split('\n').map { AnnotatedString(it.trimEnd('\r')) } }, text, extension, colors) {
        value = withContext(Dispatchers.Default) { highlightedLines(text, extension, colors) }
    }
    val style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily)
    val numberWidth = (12 + 8 * lines.size.toString().length).dp
    SelectionContainer {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = OpdSpacing.sm)) {
            itemsIndexed(lines) { index, line ->
                Row(Modifier.fillMaxWidth().padding(end = OpdSpacing.md)) {
                    androidx.compose.foundation.text.selection.DisableSelection {
                        Text(
                            "${index + 1}", style = style, color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.End, softWrap = false,
                            modifier = Modifier.widthIn(min = numberWidth).padding(end = OpdSpacing.md).clearAndSetSemantics {},
                        )
                    }
                    Text(line, style = style, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Editor(text: String, onChange: (String) -> Unit) {
    BasicTextField(
        value = text, onValueChange = onChange,
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(OpdSpacing.md),
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily, color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
    )
}

@Composable
private fun BinaryFile(session: ProjectSession, path: String, revision: Int) {
    val picture by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, path, revision) {
        value = withContext(Dispatchers.IO) {
            val file = session.files.find(path)?.takeIf { ProjectPath.isImage(path) } ?: return@withContext null
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.path, it) }
            val sample = generateSequence(1) { it * 2 }.first { maxOf(size.outWidth, size.outHeight) / it <= 1_600 }
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        }
    }
    val shown = picture
    if (shown != null) {
        Box(Modifier.fillMaxSize().padding(OpdSpacing.lg), contentAlignment = Alignment.Center) { Image(shown, contentDescription = path) }
    } else {
        Quiet("This kind of file has no text to show. Share it to open it in another app.", Modifier.padding(OpdSpacing.lg))
    }
}
