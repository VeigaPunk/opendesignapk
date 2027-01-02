package com.opdcode.ui.skills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.theme.OpdFontFamily
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.engine.skills.FetchedSkill
import com.opdcode.engine.skills.SkillOffer
import com.opdcode.engine.skills.SkillShopFailed
import com.opdcode.engine.skills.SkillTool
import com.opdcode.ui.common.ConfirmDialog
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.openInBrowser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything a public skill would tell the model, to read before it is added. */
@Composable
fun OfferScreen(offer: SkillOffer, onBack: () -> Unit, onAdded: () -> Unit = onBack) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val skills by graph.skills.skills.collectAsState()
    val settings by graph.settings.settings.collectAsState()
    val list = rememberLazyListState()
    var fetched by remember { mutableStateOf<Result<FetchedSkill>?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    var open by rememberSaveable { mutableStateOf<String?>(SkillTool.MAIN) }
    var replacing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(tries) {
        if (fetched?.isSuccess == true) return@LaunchedEffect
        fetched = null
        fetched = try {
            Result.success(graph.skillShop.fetch(offer))
        } catch (e: SkillShopFailed) {
            Result.failure(e)
        }
    }
    val found = fetched?.getOrNull()
    val mine = found?.let { new -> skills.firstOrNull { it.name == new.skill.name } }
    val same = mine != null && mine.copy(automatic = true) == found.skill.copy(automatic = true)

    fun add() {
        val skill = found?.skill ?: return
        scope.launch {
            // A skill without a description can still be called by name.
            val kept = skill.copy(automatic = mine?.automatic ?: (skill.automatic && skill.description.isNotBlank()))
            val problem = withContext(Dispatchers.IO) { graph.skills.save(kept, mine?.name) }
            messages(problem ?: "Added. Type /${skill.name} in a message to use it.")
            if (problem == null) onAdded()
        }
    }

    Scaffold(
        topBar = {
            OpdBar(offer.name, list.canScrollBackward, onBack, small = true) {
                IconButton(onClick = { if (!openInBrowser(context, offer.page)) messages("No browser is installed") }) { Icon(Icons.Outlined.Public, contentDescription = "Open its web page") }
            }
        },
        bottomBar = {
            if (found != null) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Button(
                    onClick = { if (mine != null) replacing = true else add() }, enabled = !same,
                    modifier = Modifier.fillMaxWidth().padding(OpdSpacing.lg).heightIn(min = OpdSpacing.touchTarget),
                ) { Text(if (same) "Added" else if (mine != null) "Replace /${found.skill.name}" else "Add /${found.skill.name}") }
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            val failure = fetched?.exceptionOrNull()
            when {
                fetched == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                failure != null -> EmptyState("This skill could not be fetched", failure.message.orEmpty(), Icons.Outlined.Public, "Try again", { tries++ }, Modifier.fillMaxSize())
                found != null -> LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), state = list) {
                    item {
                        Column(Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm), verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
                            if (found.skill.description.isNotBlank()) Text(found.skill.description, style = MaterialTheme.typography.bodyLarge)
                            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
                                Column(Modifier.fillMaxWidth().padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                                    Text("Read it before you add it", style = MaterialTheme.typography.titleSmall)
                                    Quiet(
                                        "It was written by ${offer.source}, and nobody checked it for this app. The model follows what it says" +
                                            if (settings.allowEverything) ", and as it may do everything without asking, that includes GitHub and Google Drive while they are connected." else ".",
                                    )
                                }
                            }
                            if (found.left.isNotEmpty()) Quiet("Left out, as only text files fit: ${found.left.take(8).joinToString()}${if (found.left.size > 8) " and ${found.left.size - 8} more" else ""}")
                        }
                    }
                    items(listOf(SkillTool.MAIN to found.skill.instructions) + found.skill.files.toList()) { (path, text) ->
                        Part(path, text, open == path) { open = if (open == path) null else path }
                    }
                }
            }
        }
    }
    if (replacing && mine != null) {
        ConfirmDialog(
            "Replace /${mine.name}?", "You already have a skill with this name${mine.source?.let { " from $it" }.orEmpty()}. Its text and your changes to it are lost.",
            "Replace", ::add, { replacing = false }, destructive = true,
        )
    }
}

@Composable
private fun Part(path: String, text: String, open: Boolean, onToggle: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Hide" else "Show", onClick = onToggle).heightIn(min = OpdSpacing.touchTarget)
                .padding(horizontal = OpdSpacing.lg), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(path, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) {
            // Each piece is laid out on its own, as one very long text is slow.
            SelectionContainer {
                Column(Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)) {
                    remember(text) { text.lines().chunked(60).map { it.joinToString("\n") } }.forEach {
                        Text(it, style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
