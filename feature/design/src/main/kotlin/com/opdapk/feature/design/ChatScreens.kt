package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.data.chat.Chat
import com.opdapk.core.data.chat.ChatDesk
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.OpdSegmentedChoice
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.ChatLine
import com.opdapk.core.model.ChatModel
import com.opdapk.core.network.GatewayException
import com.opdapk.core.voice.ui.VoiceButton

internal fun NavGraphBuilder.chatDestinations(nav: NavHostController) {
    composable<ChatsRoute> { ChatsScreen(nav) }
    composable<ChatRoute> { entry -> ChatScreen(entry.toRoute<ChatRoute>().id, nav) }
}

/**
 * The first thing in the Design area: one field that needs no project. What is typed opens a chat,
 * unless the person switches to starting a project from it. [onProject] is null where projects cannot
 * be made, and then there is nothing to switch.
 */
@Composable
internal fun StartBar(
    onChat: (String) -> Unit,
    onProject: ((String) -> Unit)?,
    onOpenChats: (() -> Unit)?,
    modifier: Modifier = Modifier,
    starting: Boolean = false,
    error: String? = null,
) {
    var text by rememberSaveable { mutableStateOf("") }
    var wantsProject by rememberSaveable { mutableStateOf(false) }
    val project = onProject.takeIf { wantsProject }
    // Stays in the field until the project is there, so a failure costs no typing.
    var sent by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(starting, error) {
        if (!sent || starting) return@LaunchedEffect
        sent = false
        if (error == null) text = ""
    }
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        MessageField(
            text = text,
            onText = { text = it },
            hint = if (project != null) "Describe what to design" else "Ask anything",
            sendLabel = if (project != null) "Start the project" else "Send",
            enabled = !starting,
            busy = starting,
            onSend = {
                if (project != null) {
                    project(text.trim())
                    sent = true
                } else {
                    onChat(text.trim())
                    text = ""
                }
            },
        )
        error?.let {
            Text(text = it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (onProject != null || onOpenChats != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                Box(Modifier.weight(1f)) {
                    if (onProject != null) {
                        OpdSegmentedChoice(
                            options = listOf("Chat", "New project"),
                            selectedIndex = if (wantsProject) 1 else 0,
                            onSelect = { wantsProject = it == 1 },
                            enabled = !starting,
                        )
                    }
                }
                if (onOpenChats != null) {
                    TextButton(onClick = onOpenChats, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Your chats") }
                }
            }
        }
    }
}

/** A message and the button that sends it, or stops the answer while [onStop] is given. */
@Composable
private fun MessageField(
    text: String,
    onText: (String) -> Unit,
    hint: String,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    sendLabel: String = "Send",
    enabled: Boolean = true,
    busy: Boolean = false,
    onStop: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        TextField(
            value = text,
            onValueChange = onText,
            modifier = Modifier.weight(1f),
            enabled = enabled,
            maxLines = 6,
            shape = MaterialTheme.shapes.large,
            placeholder = { Text(hint) },
            trailingIcon = { VoiceButton(text, onText, enabled = enabled) },
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = scheme.surfaceContainer,
                unfocusedContainerColor = scheme.surfaceContainer,
                disabledContainerColor = scheme.surfaceContainer,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
        )
        if (onStop != null) {
            FilledIconButton(onClick = onStop, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Outlined.Stop, contentDescription = "Stop")
            }
        } else {
            FilledIconButton(onClick = onSend, enabled = enabled && text.isNotBlank(), modifier = Modifier.size(56.dp)) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(20.dp).semantics { contentDescription = "Starting" }, strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.ArrowUpward, contentDescription = sendLabel)
                }
            }
        }
    }
}

/** Every chat that belongs to no project. */
@Composable
internal fun ChatsScreen(nav: NavHostController) {
    val desk = LocalAppGraph.current.chats
    val chats by desk.chats.collectAsStateWithLifecycle()
    val answers by desk.answers.collectAsStateWithLifecycle()
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    DesignScaffold(title = "Your chats", onBack = { nav.popBackStack() }) { content ->
        if (chats.isEmpty()) {
            EmptyState(
                title = "No chats yet",
                message = "Ask something in the field at the top of Design. A chat belongs to no project and stays on this phone.",
                icon = Icons.Outlined.ChatBubbleOutline,
                modifier = Modifier.fillMaxSize().then(content),
            )
            return@DesignScaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().then(content),
            contentPadding = PaddingValues(
                start = OpdSpacing.lg, end = OpdSpacing.lg, top = OpdSpacing.sm, bottom = OpdSpacing.xl + rememberBottomBarPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            items(chats, key = { it.id }) { chat ->
                OpdCard(onClick = { nav.navigate(ChatRoute(chat.id)) { launchSingleTop = true } }) {
                    Row(Modifier.padding(start = OpdSpacing.lg), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = OpdSpacing.md)) {
                            Text(chat.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = if (chat.id in answers) "Answering…" else listTime(chat.updated).orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OverflowMenu(
                            description = "Actions for ${chat.title}",
                            actions = listOf(MenuAction("Delete", destructive = true) { deleting = chat.id }),
                        )
                    }
                }
            }
        }
    }
    chats.firstOrNull { it.id == deleting }?.let { chat ->
        DeleteChatDialog(chat, onDismiss = { deleting = null }) {
            deleting = null
            desk.delete(chat.id)
        }
    }
}

@Composable
private fun DeleteChatDialog(chat: Chat, onDismiss: () -> Unit, onConfirm: () -> Unit) = ConfirmDialog(
    title = "Delete this chat?",
    message = "\"${chat.title}\" is removed from this phone. This cannot be undone.",
    confirmLabel = "Delete",
    destructive = true,
    onConfirm = onConfirm,
    onDismiss = onDismiss,
)

/** One chat outside any project. */
@Composable
internal fun ChatScreen(id: String, nav: NavHostController) {
    val graph = LocalAppGraph.current
    val desk = graph.chats
    val chats by desk.chats.collectAsStateWithLifecycle()
    val answers by desk.answers.collectAsStateWithLifecycle()
    val connection by graph.gateway.state.collectAsStateWithLifecycle()
    var deleting by rememberSaveable { mutableStateOf(false) }
    val chat = chats.firstOrNull { it.id == id }
    // The models are a list of the key; an agent on a computer uses the one that is set up there.
    val models by produceState(emptyList<ChatModel>(), connection.connectionId, connection.isCloud) {
        value = if (!connection.isCloud) {
            emptyList()
        } else {
            try {
                graph.gateway.api?.chatModels().orEmpty()
            } catch (e: GatewayException) {
                // Sending says what is wrong; without the list the default is used.
                emptyList()
            }
        }
    }
    DesignScaffold(
        title = chat?.title ?: "Chat",
        onBack = { nav.popBackStack() },
        actions = {
            if (chat != null) OverflowMenu("Chat menu", listOf(MenuAction("Delete chat", destructive = true) { deleting = true }))
        },
    ) { content ->
        if (chat == null) {
            EmptyState(title = "This chat is gone", message = "It was deleted from this phone.", modifier = Modifier.fillMaxSize().then(content))
            return@DesignScaffold
        }
        ChatConversation(
            chat = chat,
            live = answers[id],
            models = models,
            onModel = { desk.useModel(id, it) },
            onSend = { desk.send(id, it) },
            onRetry = { desk.retry(id) },
            onStop = { desk.stop(id) },
            modifier = content,
        )
    }
    if (deleting && chat != null) {
        DeleteChatDialog(chat, onDismiss = { deleting = false }) {
            deleting = false
            nav.popBackStack()
            desk.delete(id)
        }
    }
}

/** The messages of [chat] and the field for the next one. [live] is the answer on its way, if there is one. */
@Composable
internal fun ChatConversation(
    chat: Chat,
    live: String?,
    models: List<ChatModel>,
    onModel: (String?) -> Unit,
    onSend: (String) -> Unit,
    onRetry: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    val atEnd by remember { derivedStateOf { !list.canScrollForward } }
    var follow by remember { mutableStateOf(true) }
    // Follows new text until the person scrolls up to read, and again once they are back at the end.
    LaunchedEffect(list.isScrollInProgress, atEnd) { if (list.isScrollInProgress || atEnd) follow = atEnd }
    LaunchedEffect(chat.lines.size, live, chat.problem) {
        val last = list.layoutInfo.totalItemsCount - 1
        if (follow && last >= 0) list.scrollToItem(last, Int.MAX_VALUE / 2)
    }
    // The app was closed before the answer came, or it never came.
    val unanswered = live == null && chat.lines.lastOrNull()?.mine == true
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
        ) {
            itemsIndexed(chat.lines) { _, line -> Line(line) }
            if (live != null) {
                item(key = "live") {
                    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                        if (live.isNotBlank()) MarkdownBlock(live)
                        Row(
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(
                                text = if (live.isBlank()) "Thinking" else "Answering",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else if (chat.problem != null || unanswered) {
                item(key = "problem") {
                    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                        Text(
                            text = chat.problem ?: "There is no answer yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Try again") }
                    }
                }
            }
        }
        Column(
            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        ) {
            if (models.isNotEmpty()) ModelChoice(chat.model, models, onModel)
            MessageField(
                text = text,
                onText = { text = it },
                hint = if (live != null) "Write the next message" else "Ask anything",
                onSend = {
                    onSend(text.trim())
                    text = ""
                },
                onStop = onStop.takeIf { live != null },
            )
        }
    }
}

@Composable
private fun Line(line: ChatLine) {
    if (!line.mine) {
        SelectionContainer { MarkdownBlock(line.text) }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            modifier = Modifier.padding(start = OpdSpacing.xxl),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shape = MaterialTheme.shapes.medium,
        ) {
            SelectionContainer {
                Text(line.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md))
            }
        }
    }
}

@Composable
private fun ModelChoice(picked: String?, models: List<ChatModel>, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val standard = ChatDesk.standardModel(models)
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget).semantics { contentDescription = "Model: ${picked ?: standard}" }) {
            Text((picked ?: standard).orEmpty(), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            models.forEach { model ->
                DropdownMenuItem(
                    text = { Text(if (model.id == standard) "${model.id} (default)" else model.id) },
                    onClick = {
                        open = false
                        onPick(model.id.takeIf { it != standard })
                    },
                )
            }
        }
    }
}
