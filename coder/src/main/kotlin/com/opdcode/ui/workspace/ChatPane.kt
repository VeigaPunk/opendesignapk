package com.opdcode.ui.workspace

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.theme.OpdFontFamily
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.data.Project
import com.opdcode.engine.agent.Activity
import com.opdcode.engine.agent.CallRecord
import com.opdcode.engine.agent.Helper
import com.opdcode.engine.agent.ImageRef
import com.opdcode.engine.agent.LiveAnswer
import com.opdcode.engine.net.ErrorFix
import com.opdcode.engine.net.explain
import com.opdcode.run.ActiveRun
import com.opdcode.run.Pause
import com.opdcode.run.ProjectSession
import com.opdcode.run.Question
import com.opdcode.run.RunManager
import com.opdcode.run.RunState
import com.opdcode.ui.common.MarkdownBlock
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.dollars
import com.opdcode.ui.common.shortCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val STEPS_SHOWN = 4

@Composable
fun ChatPane(
    session: ProjectSession, items: List<ChatItem>, run: RunState, starter: String?, modifier: Modifier = Modifier,
    onStarter: (String) -> Unit, onFix: (ErrorFix) -> Unit, onUndo: (Long) -> Unit,
    result: String? = null, onResult: () -> Unit = {},
    /** A chat outside any project, where there are no files to speak of. */
    chatOnly: Boolean = false,
    /** The parts that are ticked while parts are being selected; null when nothing is being selected. */
    selected: Set<String>? = null, onSelect: (String) -> Unit = {},
    /** The threads of this project, for the places in the chat that speak of one. */
    threads: List<Project> = emptyList(), active: List<ActiveRun> = emptyList(), onThread: (String) -> Unit = {},
) {
    val list = rememberLazyListState()
    val atEnd by remember { derivedStateOf { !list.canScrollForward } }
    var follow by remember { mutableStateOf(true) }
    val showsLive = run.running && run.question == null

    // Follows new text until the person scrolls up to read, and again once they are back at the end.
    LaunchedEffect(list) {
        androidx.compose.runtime.snapshotFlow { list.isScrollInProgress to atEnd }.collect { (moving, end) -> if (moving || end) follow = end }
    }
    LaunchedEffect(items.size, run) {
        val last = list.layoutInfo.totalItemsCount - 1
        if (follow && last >= 0) list.scrollToItem(last, Int.MAX_VALUE / 2)
    }

    if (items.isEmpty() && !run.running && run.pause == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (chatOnly) EmptyState("What is on your mind?", "Ask a question, or say what to build. A chat becomes a project once something is made in it.", Icons.Outlined.AutoAwesome)
            else EmptyState(
                "What should it be?", starter?.let { "For example: $it" } ?: "Describe it below. Say who it is for and what it should do.",
                Icons.Outlined.AutoAwesome, if (starter != null) "Use this text" else null, starter?.let { { onStarter(it) } },
            )
        }
        return
    }
    LazyColumn(
        state = list, modifier = modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
        contentPadding = PaddingValues(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md), verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        items(items, key = { it.key }) { item ->
            Box(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                if (selected != null) {
                    if (item !is ChatItem.Summary && item !is ChatItem.Started) Selectable(item, item.key in selected, { onSelect(item.key) }) {
                        when (item) {
                            is ChatItem.Said -> SaidBubble(session, item, canCopy = false)
                            is ChatItem.Answer -> AnswerText(item, canCopy = false)
                            is ChatItem.Steps -> StepList(item, canCopy = false)
                            is ChatItem.Told -> ToldBubble(item, threads)
                            is ChatItem.Started, is ChatItem.Summary -> Unit
                        }
                    }
                } else when (item) {
                    is ChatItem.Said -> SaidBubble(session, item)
                    is ChatItem.Answer -> AnswerText(item)
                    is ChatItem.Steps -> StepList(item)
                    is ChatItem.Told -> {
                        val thread = threads.firstOrNull { it.id == item.sender }
                        if (thread == null) ToldBubble(item, threads) else ThreadCard(thread, active, words = reported(item.text)) { onThread(thread.id) }
                    }
                    is ChatItem.Started -> {
                        val thread = threads.firstOrNull { it.id == item.thread }
                        if (thread == null) Quiet("The thread “${item.title}” was deleted") else ThreadCard(thread, active) { onThread(thread.id) }
                    }
                    is ChatItem.Summary -> SummaryRow(if (chatOnly) item.copy(unchanged = false) else item, canUndo = item.undoable && !run.running, result.takeIf { item == items.last() && item.undoable }, onResult) { onUndo(item.turnId) }
                }
            }
        }
        if (showsLive) item(key = "live") { Box(Modifier.widthIn(max = 760.dp).fillMaxWidth()) { Live(run.live ?: LiveAnswer()) } }
        run.question?.let { item(key = "question") { QuestionCard(it, session::answer) } }
        run.pause?.let { item(key = "pause") { PauseCard(it, onFix) } }
    }
}

/** A part of the chat with a tick box. The whole of it is the target, so nothing inside answers a tap meanwhile. */
@Composable
private fun Selectable(item: ChatItem, ticked: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    val words = (if (item is ChatItem.Said) "You: " else "OPD Code: ") + textOf(item).take(200)
    Box {
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
            // Level with the first line: an answer has no edge of its own around it.
            Checkbox(ticked, onCheckedChange = null, modifier = Modifier.padding(top = if (item is ChatItem.Answer) 0.dp else OpdSpacing.sm))
            Box(Modifier.weight(1f)) { content() }
        }
        Box(
            Modifier.matchParentSize().clip(MaterialTheme.shapes.small).toggleable(ticked, role = Role.Checkbox) { onToggle() }
                .semantics { contentDescription = words },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SaidBubble(session: ProjectSession, item: ChatItem.Said, canCopy: Boolean = true) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.Bottom) {
        if (canCopy && item.text.isNotEmpty()) CopyButton("your message") { item.text }
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shape = MaterialTheme.shapes.medium, modifier = Modifier.weight(1f, fill = false),
        ) {
            Column(Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                if (item.images.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) { item.images.take(4).forEach { Picture(session, it, 72) } }
                }
                if (item.text.isNotEmpty()) SelectionContainer { Text(item.text, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

/** What a thread reported, without the line that is only for the model. */
private fun reported(text: String): String = (if (text.startsWith("[")) text.substringAfter('\n', "") else text).trim().ifEmpty { text.substringBefore('\n').trim('[', ']') }

/** Words from another chat of the project: on the person's side, because they ask for something, but not as the person's. */
@Composable
private fun ToldBubble(item: ChatItem.Told, threads: List<Project>) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
            val report = item.text.startsWith("[Thread ")
            Quiet(if (report) "From the thread ${threads.firstOrNull { it.id == item.sender }?.name ?: "that was deleted"}" else "From the project's chat")
            SelectionContainer { MarkdownBlock(if (report) reported(item.text) else item.text) }
        }
    }
}

@Composable
fun Picture(session: ProjectSession, ref: ImageRef, sizeDp: Int) {
    val picture by produceState<ImageBitmap?>(null, ref) {
        value = withContext(Dispatchers.IO) {
            session.image(ref)?.let { BitmapFactory.decodeFile(it.path, BitmapFactory.Options().apply { inSampleSize = 4 }) }?.asImageBitmap()
        }
    }
    Surface(Modifier.size(sizeDp.dp).clip(MaterialTheme.shapes.small), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        picture?.let { Image(it, contentDescription = "Attached picture", contentScale = ContentScale.Crop) }
    }
}

@Composable
private fun AnswerText(item: ChatItem.Answer, canCopy: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        if (item.reasoning.isNotBlank()) Reasoning(item.reasoning)
        SelectionContainer { MarkdownBlock(item.text) }
        if (item.stopped) Quiet("Stopped here")
        // The icon, not its larger touch area, lines up with the text.
        if (canCopy) CopyButton("this answer", Modifier.offset(x = -OpdSpacing.lg + 1.dp)) { item.text }
    }
}

@Composable
private fun Reasoning(text: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.clip(MaterialTheme.shapes.extraSmall).clickable(role = Role.Button, onClickLabel = if (open) "Hide" else "Show") { open = !open }
            .heightIn(min = OpdSpacing.touchTarget).padding(end = OpdSpacing.sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Quiet("What it was thinking")
        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open) SelectionContainer { Quiet(text) }
}

@Composable
private fun StepList(item: ChatItem.Steps, canCopy: Boolean = true) {
    val calls = item.calls
    var all by rememberSaveable { mutableStateOf(false) }
    val hidden = if (all || calls.size <= STEPS_SHOWN + 1) 0 else calls.size - STEPS_SHOWN
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
        Row {
            Column(Modifier.weight(1f).padding(vertical = OpdSpacing.xs)) {
                if (hidden > 0) {
                    TextButton(onClick = { all = true }, modifier = Modifier.padding(horizontal = OpdSpacing.xs)) { Text("$hidden earlier steps") }
                }
                calls.drop(hidden).forEach { StepRow(it) }
            }
            if (canCopy) CopyButton("these steps") { textOf(item) }
        }
    }
}

@Composable
private fun StepRow(call: CallRecord) {
    var open by rememberSaveable(call.id) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Hide the details" else "Show the details") { open = !open }
            .padding(horizontal = OpdSpacing.md, vertical = OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm), modifier = Modifier.heightIn(min = 32.dp)) {
            Icon(
                if (call.failed) Icons.Outlined.ErrorOutline else Icons.Outlined.Check, contentDescription = if (call.failed) "Failed" else "Done",
                modifier = Modifier.size(18.dp), tint = if (call.failed) scheme.error else scheme.primary,
            )
            Text(call.summary.ifEmpty { call.name }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        }
        if (open) {
            Text(
                call.result.orEmpty().let { if (it.length > 3_000) it.take(3_000) + "\n…" else it },
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily), color = scheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryRow(item: ChatItem.Summary, canUndo: Boolean, result: String?, onResult: () -> Unit, onUndo: () -> Unit) {
    val used = listOfNotNull(
        item.model.ifEmpty { null },
        if (item.input + item.output > 0) "${shortCount(item.input)} in, ${shortCount(item.output)} out" else null,
        item.costUsd?.let { "about ${dollars(it)}" },
    ).joinToString(" · ")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        if (item.unchanged) Text("No files were changed", style = MaterialTheme.typography.bodySmall)
        // The last answer leads to what it made; the earlier ones only offer the way back.
        if (result != null || canUndo) {
            FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                if (result != null) {
                    Button(onClick = onResult, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) {
                        Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.padding(end = OpdSpacing.sm).size(18.dp))
                        Text(result)
                    }
                }
                if (canUndo) TextButton(onClick = onUndo) { Text("Undo these changes") }
            }
        }
        if (used.isNotEmpty()) Quiet(used)
    }
}

@Composable
private fun Live(live: LiveAnswer) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        if (live.text.isNotBlank()) MarkdownBlock(live.text)
        Row(
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Quiet(activityLine(live.activity))
        }
        (live.activity as? Activity.Running)?.helpers?.forEach { HelperRow(it) }
        // Thought summaries are long; the last lines show that something is happening.
        if (live.activity == Activity.Thinking && live.reasoning.isNotBlank()) Quiet(live.reasoning.takeLast(240).substringAfter(' ').trim())
    }
}

@Composable
private fun HelperRow(helper: Helper) {
    Row(Modifier.padding(start = OpdSpacing.xl).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        if (helper.done) Icon(Icons.Outlined.Check, contentDescription = null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        else CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
        Column {
            Text(helper.title, style = MaterialTheme.typography.bodySmall)
            Quiet(helper.doing, maxLines = 1)
        }
    }
}

@Composable
private fun activityLine(activity: Activity): String = when (activity) {
    is Activity.Drafting -> RunManager.describe(activity) + if (activity.characters > 0) " · ${shortCount(activity.characters.toLong())} characters" else ""
    is Activity.Waiting -> {
        var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(activity) {
            while (now < activity.untilMillis) {
                delay(1_000)
                now = System.currentTimeMillis()
            }
        }
        val seconds = ((activity.untilMillis - now + 999) / 1000).coerceAtLeast(0)
        activity.error.explain("The provider").title + ". Trying again" + if (seconds > 0) " in ${seconds}s" else ""
    }
    else -> RunManager.describe(activity)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionCard(question: Question, onAnswer: (String) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            Text(question.text, style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                question.choices.forEach { choice ->
                    OutlinedButton(onClick = { onAnswer(choice) }) { Text(choice, color = MaterialTheme.colorScheme.onPrimaryContainer) }
                }
            }
            Text("Or write your own answer below.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PauseCard(pause: Pause, onFix: (ErrorFix) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(pause.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                CopyButton("this message") { pause.title + "\n" + pause.message }
            }
            Text(pause.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                when (pause.fix) {
                    ErrorFix.RETRY -> Button(onClick = { onFix(ErrorFix.RETRY) }) { Text("Continue") }
                    else -> {
                        Button(onClick = { onFix(pause.fix) }) {
                            Text(
                                when (pause.fix) {
                                    ErrorFix.OPEN_KEYS -> "Open Keys"
                                    ErrorFix.PICK_MODEL -> "Pick a model"
                                    else -> "New chat"
                                },
                            )
                        }
                        OutlinedButton(onClick = { onFix(ErrorFix.RETRY) }) { Text("Try again") }
                    }
                }
            }
        }
    }
}
