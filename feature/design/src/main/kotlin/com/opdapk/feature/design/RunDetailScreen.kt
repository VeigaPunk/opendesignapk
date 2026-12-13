package com.opdapk.feature.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.OdRun
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.obj
import com.opdapk.core.model.strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

private const val RECONNECT_PAUSE_MS = 3_000L
private const val MAX_STREAM_RESTARTS = 2
private const val MAX_NOTES_SHOWN = 5

/**
 * One run, live while it is going and authoritative once it stops.
 *
 * The first read establishes the run; a terminal run is shown as it came back and no stream is
 * opened. A live run folds every frame of [odRunEventStream] into [OdRunTimeline], and the detail
 * is read again when the stream ends so a reconnect or a dropped frame cannot leave a stale status
 * on screen. Only the bounded timeline is retained: raw payloads never survive a fold.
 */
@Composable
internal fun RunDetailScreen(runId: String, projectId: String?, nav: NavHostController) {
    val api = rememberGatewayApi()
    val scope = rememberCoroutineScope()

    var run by remember(runId) { mutableStateOf<OdRun?>(null) }
    var loading by remember(runId) { mutableStateOf(api != null) }
    var loadError by remember(runId) { mutableStateOf<String?>(null) }
    var reloadToken by remember(runId) { mutableIntStateOf(0) }

    var timeline by remember(runId) { mutableStateOf(OdRunTimeline()) }
    var lastEventId by remember(runId) { mutableLongStateOf(0L) }
    var streamError by remember(runId) { mutableStateOf<String?>(null) }
    var reconnecting by remember(runId) { mutableStateOf(false) }
    var liveUpdatesStopped by remember(runId) { mutableStateOf(false) }
    var streamToken by remember(runId) { mutableIntStateOf(0) }

    // The server's own currentRun.cancelRequested stays authoritative; a request that was in flight
    // when the screen rotated must not survive as a flag that keeps the button disabled forever.
    var cancelRequested by remember(runId) { mutableStateOf(false) }
    var cancelling by remember(runId) { mutableStateOf(false) }
    var cancelError by remember(runId) { mutableStateOf<String?>(null) }
    var reasoningExpanded by rememberSaveable(runId) { mutableStateOf(false) }

    suspend fun refreshRun(): OdRun? {
        val client = api ?: return null
        return try {
            val parsed = (client.odGet(OdPaths.run(runId)) as? JsonObject)?.let(::OdRun)
            if (parsed == null) {
                loadError = "The gateway sent a run this screen could not read."
                null
            } else {
                run = parsed
                loadError = null
                parsed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            loadError = describe(e)
            null
        }
    }

    LaunchedEffect(api, runId, reloadToken) {
        if (api == null) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        loadError = null
        refreshRun()
        loading = false
    }

    LaunchedEffect(api, runId, run?.status, streamToken) {
        val client = api ?: return@LaunchedEffect
        val current = run ?: return@LaunchedEffect
        if (current.isTerminal) {
            timeline = timeline.copy(
                ended = true,
                endStatus = timeline.endStatus ?: current.status,
                exitCode = timeline.exitCode ?: current.exitCode,
                artifacts = timeline.artifacts.ifEmpty { current.raw.strings("artifactPaths") },
                failure = timeline.failure ?: current.error,
            )
            reconnecting = false
            liveUpdatesStopped = false
            return@LaunchedEffect
        }
        if (timeline.ended) return@LaunchedEffect

        streamError = null
        liveUpdatesStopped = false
        var restarts = 0
        while (isActive && !timeline.ended) {
            var failure: Throwable? = null
            try {
                odRunEventStream(client, runId, startAfterId = lastEventId).collect { frame ->
                    frame.id?.let { lastEventId = maxOf(lastEventId, it) }
                    if (reconnecting) reconnecting = false
                    val payload = runCatching {
                        OpdJson.parseToJsonElement(frame.data) as? JsonObject
                    }.getOrNull()
                    timeline = timeline.fold(frame.event ?: payload?.let(::inferEventName), frame.data)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = e
            }
            if (timeline.ended) break
            if (failure == null) break

            streamError = describe(failure)
            reconnecting = true
            val refreshed = refreshRun()
            if (refreshed == null || refreshed.isTerminal) break
            if (++restarts > MAX_STREAM_RESTARTS) break
            delay(RECONNECT_PAUSE_MS)
        }

        // The run record is authoritative after any stream stop, including a reconnect.
        val authoritative = refreshRun()
        if (authoritative != null && authoritative.isTerminal) {
            timeline = timeline.copy(
                ended = true,
                endStatus = authoritative.status.ifBlank { timeline.endStatus },
                exitCode = authoritative.exitCode ?: timeline.exitCode,
                artifacts = authoritative.raw.strings("artifactPaths").ifEmpty { timeline.artifacts },
                failure = authoritative.error ?: timeline.failure,
            )
        }
        reconnecting = false
        liveUpdatesStopped = !timeline.ended && streamError != null
    }

    fun stopRun() {
        val client = api ?: return
        cancelRequested = true
        cancelling = true
        cancelError = null
        scope.launch {
            try {
                val response = client.odCancelRun(runId)
                response.obj("run")?.let { updated ->
                    val parsed = OdRun(updated)
                    run = parsed
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                cancelError = describe(e)
                cancelRequested = false
            } finally {
                cancelling = false
            }
        }
    }

    val currentRun = run
    val active = currentRun != null && !currentRun.isTerminal && !timeline.ended
    val effectiveStatus = if (currentRun != null && currentRun.isTerminal) {
        currentRun.status
    } else {
        timeline.endStatus ?: currentRun?.status
    }
    val statusText = runStatusLabel(effectiveStatus, terminal = !active)

    DesignScaffold(
        title = if (currentRun == null || active) "Run" else "Run result",
        onBack = { nav.popBackStack() },
    ) { inner ->
        when {
            api == null -> UnpairedState(inner)

            loading && currentRun == null -> SkeletonCardList(
                count = 4,
                modifier = inner.padding(OpdSpacing.lg),
            )

            currentRun == null -> ErrorState(
                title = "That run did not load",
                message = loadError ?: "The gateway did not answer.",
                onRetry = { reloadToken++ },
                modifier = inner.padding(OpdSpacing.lg),
            )

            else -> {
                val stopping = cancelRequested || cancelling || currentRun.cancelRequested
                val knownProjectId = projectId?.takeIf { it.isNotBlank() }
                    ?: currentRun.projectId?.takeIf { it.isNotBlank() }
                val artifacts = timeline.artifacts
                    .ifEmpty { currentRun.raw.strings("artifactPaths") }
                    .mapNotNull(::safeProjectPath)
                    .distinct()
                val normalizedStatus = effectiveStatus.orEmpty().trim().lowercase()
                val isCanceled = normalizedStatus == "canceled" ||
                    normalizedStatus == "cancelled" ||
                    normalizedStatus == "stopped"
                val isFailure = normalizedStatus == "failed" || normalizedStatus == "error"
                val failureReason = currentRun.error?.takeIf { it.isNotBlank() }
                    ?: timeline.failure?.takeIf { it.isNotBlank() }
                    ?: currentRun.errorCode?.takeIf { it.isNotBlank() }
                        ?.let { "The gateway reported: ${it.replace('_', ' ')}." }
                val connectionError = streamError
                val bottomBar = rememberBottomBarPadding()
                // A finished run has no current step: the streamed status would only echo "Streaming".
                val stepText = if (active) timeline.status?.let(::stepLabel) else null

                LazyColumn(
                    modifier = inner,
                    contentPadding = PaddingValues(
                        start = OpdSpacing.lg,
                        end = OpdSpacing.lg,
                        top = OpdSpacing.md,
                        bottom = OpdSpacing.md + bottomBar,
                    ),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    item(key = "status") {
                        RunStatusCard(
                            status = statusText,
                            active = active,
                            step = stepText,
                            agentId = timeline.agentId,
                            model = timeline.model,
                            stopping = stopping,
                            cancelError = cancelError,
                            exitCode = timeline.exitCode ?: currentRun.exitCode,
                            onStop = ::stopRun,
                        )
                    }

                    if (connectionError != null && (reconnecting || liveUpdatesStopped)) {
                        item(key = "connection") {
                            ConnectionCard(
                                error = connectionError,
                                stopped = liveUpdatesStopped,
                                onRetry = {
                                    streamError = null
                                    liveUpdatesStopped = false
                                    streamToken++
                                },
                            )
                        }
                    }

                    if (isCanceled || isFailure) {
                        item(key = "failure") {
                            FailureCard(
                                title = if (isCanceled) "Why the run stopped" else "Why the run failed",
                                reason = failureReason ?: if (isCanceled) {
                                    "The run stopped before it finished."
                                } else {
                                    "The gateway did not report a reason."
                                },
                            )
                        }
                    }

                    if (timeline.stages.isNotEmpty()) {
                        item(key = "stages-heading") { SectionHeading("Stages") }
                        items(
                            items = timeline.stages,
                            key = { "stage-${it.id}-${it.iteration}" },
                        ) { stage -> StageRow(stage) }
                    }

                    if (timeline.thinking.isNotEmpty()) {
                        item(key = "reasoning") {
                            ReasoningCard(
                                thinking = timeline.thinking,
                                truncated = timeline.thinkingTruncated,
                                expanded = reasoningExpanded,
                                onToggle = { reasoningExpanded = !reasoningExpanded },
                            )
                        }
                    }

                    if (timeline.answer.isNotEmpty()) {
                        item(key = "answer") {
                            AnswerCard(answer = timeline.answer, truncated = timeline.answerTruncated)
                        }
                    }

                    if (timeline.tools.isNotEmpty()) {
                        item(key = "tools-heading") { SectionHeading("Tool activity") }
                        items(
                            items = timeline.tools,
                            key = { "tool-${it.id}" },
                        ) { tool -> ToolRow(tool) }
                    }

                    timeline.usage?.takeIf { it.summary.isNotBlank() }?.let { usage ->
                        item(key = "usage") {
                            SectionCard(title = "Usage") {
                                Text(usage.summary, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }

                    if (timeline.notes.isNotEmpty()) {
                        item(key = "notes") {
                            SectionCard(title = "Notes") {
                                timeline.notes.takeLast(MAX_NOTES_SHOWN).forEach { note ->
                                    Text("• $note", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }

                    if (artifacts.isNotEmpty()) {
                        item(key = "files-heading") { SectionHeading("Files") }
                        items(artifacts, key = { "file-$it" }) { path ->
                            val canPreview = knownProjectId != null && path.isPreviewableHtml()
                            ArtifactRow(
                                path = path,
                                canPreview = canPreview,
                                onOpen = {
                                    if (canPreview) {
                                        nav.navigate(PreviewRoute(knownProjectId, path))
                                    }
                                },
                            )
                        }
                    } else if (!active && currentRun.status == "succeeded") {
                        item(key = "files-empty") {
                            SectionCard(title = "Files") {
                                Text(
                                    "No files were produced.",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RunStatusCard(
    status: String,
    active: Boolean,
    step: String?,
    agentId: String?,
    model: String?,
    stopping: Boolean,
    cancelError: String?,
    exitCode: Int?,
    onStop: () -> Unit,
) {
    SectionCard(title = "Run") {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            if (active) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            }
            Text(status, style = MaterialTheme.typography.titleLarge)
        }
        KeyValue("Step", step)
        KeyValue("Agent", agentId)
        KeyValue("Model", model)
        if (!active && exitCode != null) KeyValue("Exit code", exitCode.toString())
        if (active) {
            Button(
                onClick = onStop,
                enabled = !stopping,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (stopping) "Stopping…" else "Stop this run")
            }
        }
        if (cancelError != null) {
            Text(
                text = cancelError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun ConnectionCard(error: String, stopped: Boolean, onRetry: () -> Unit) {
    SectionCard(
        title = if (stopped) "Live updates stopped" else "Reconnecting…",
        subtitle = if (stopped) "The run may still be going on the gateway." else null,
        trailing = {
            if (stopped) {
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Try again")
                }
            }
        },
    ) {
        Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!stopped) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    text = "Waiting for the stream to resume.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun FailureCard(title: String, reason: String) {
    SectionCard(title = title) {
        Text(reason, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier
            .padding(top = OpdSpacing.xs)
            .semantics { heading() },
    )
}

@Composable
private fun StageRow(stage: OdRunTimeline.Stage) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(
                        if (stage.isRunning) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        },
                    ),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(stage.label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = when {
                        stage.isRunning -> "Running"
                        stage.converged == true -> "Done · converged"
                        stage.converged == false -> "Done · needs another pass"
                        else -> "Done"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ReasoningCard(
    thinking: String,
    truncated: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    SectionCard(
        title = "Model's reasoning",
        subtitle = "Working notes from the model, not the answer.",
        trailing = {
            TextButton(
                onClick = onToggle,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (expanded) "Hide" else "Show")
            }
        },
    ) {
        if (expanded) {
            Text(thinking, style = MaterialTheme.typography.bodyMedium)
            if (truncated) {
                Text(
                    text = "Only the first part is shown.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AnswerCard(answer: String, truncated: Boolean) {
    SectionCard(title = "Answer") {
        MarkdownBlock(answer)
        if (truncated) {
            Text(
                text = "Only the first part is shown.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ToolRow(tool: OdRunTimeline.Tool) {
    val state = when {
        tool.isRunning -> "Running"
        tool.isError -> "Failed"
        else -> "Finished"
    }
    val stateColor = when {
        tool.isError -> MaterialTheme.colorScheme.error
        tool.isRunning -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                Text(
                    text = tool.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(state, style = MaterialTheme.typography.labelLarge, color = stateColor)
            }
            if (tool.inputExcerpt.isNotBlank()) {
                Text(
                    text = tool.inputExcerpt,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            tool.outputExcerpt?.takeIf { it.isNotBlank() }?.let { output ->
                Text(
                    text = "Output · $output",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ArtifactRow(path: String, canPreview: Boolean, onOpen: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget)
                .then(
                    if (canPreview) {
                        Modifier.clickable(onClickLabel = "Open preview", onClick = onOpen)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Text(
                text = path,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (canPreview) {
                Text(
                    text = "Open",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

private fun runStatusLabel(status: String?, terminal: Boolean): String {
    val normalized = status?.trim()?.lowercase().orEmpty()
    return when (normalized) {
        "queued" -> "Waiting to start"
        "starting" -> "Starting"
        "running" -> "Running"
        "succeeded", "completed" -> "Succeeded"
        "failed", "error" -> "Failed"
        "canceled", "cancelled", "stopped" -> "Stopped"
        "" -> if (terminal) "Finished" else "Working"
        else -> status.orEmpty().trim()
            .replace('_', ' ')
            .replaceFirstChar { it.uppercase() }
    }
}

private fun stepLabel(raw: String): String {
    val text = raw.trim().replace('_', ' ').replace('-', ' ')
    return text.replaceFirstChar { it.uppercase() }
}

/** A project-relative artifact path; a host path is never shown or offered as a preview. */
private fun safeProjectPath(raw: String): String? {
    val path = raw.trim().replace('\\', '/')
    if (path.isEmpty() || path.startsWith('/') || Regex("^[A-Za-z]:/").containsMatchIn(path)) return null
    if (path.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
    return path
}

private fun String.isPreviewableHtml(): Boolean =
    endsWith(".html", ignoreCase = true) || endsWith(".htm", ignoreCase = true)
