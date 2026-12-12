package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.theme.OpdSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The artifacts a project publishes for live preview and refresh. */
@Composable
internal fun LiveArtifactsScreen(projectId: String, nav: NavHostController) {
    val api = rememberGatewayApi()
    val load = rememberOdCachedLoad("live-artifacts:$projectId", projectId) { client ->
        client.odGet(OdPaths.LIVE_ARTIFACTS, mapOf("projectId" to projectId))
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var refreshingId by remember { mutableStateOf<String?>(null) }

    fun refresh(artifact: OdLiveArtifact) {
        val client = api ?: return
        if (refreshingId != null) return
        refreshingId = artifact.id
        scope.launch {
            try {
                OdHttp.postQuery(
                    api = client,
                    path = OdPaths.liveArtifactRefresh(artifact.id),
                    query = mapOf("projectId" to projectId),
                )
                snackbar.showSnackbar("Refresh requested for ${artifact.title}.")
                load.reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val message = if (e.isNotFound()) {
                    "This artifact can no longer be refreshed."
                } else {
                    describe(e)
                }
                snackbar.showSnackbar(message)
            } finally {
                refreshingId = null
            }
        }
    }

    DesignScaffold(
        title = "Live artifacts",
        onBack = { nav.popBackStack() },
        snackbar = snackbar,
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        OdLoadBox(
            load = load,
            modifier = modifier,
            emptyTitle = "No live artifacts",
            emptyMessage = "Artifacts this project publishes for live preview appear here.",
            isEmpty = { answer -> answer.liveArtifacts().isEmpty() },
        ) { answer ->
            val artifacts = answer.liveArtifacts()
            val bottomBar = rememberBottomBarPadding()
            LazyColumn(
                modifier = modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = OpdSpacing.lg,
                    end = OpdSpacing.lg,
                    top = OpdSpacing.sm,
                    bottom = OpdSpacing.lg + bottomBar,
                ),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                items(artifacts, key = { it.id }) { artifact ->
                    LiveArtifactRow(
                        artifact = artifact,
                        refreshing = refreshingId == artifact.id,
                        onPreview = {
                            nav.navigate(
                                HtmlPreviewRoute(
                                    title = artifact.title,
                                    path = OdPaths.liveArtifactPreview(artifact.id) +
                                        "?projectId=" + projectId,
                                ),
                            ) { launchSingleTop = true }
                        },
                        onRefresh = { refresh(artifact) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveArtifactRow(
    artifact: OdLiveArtifact,
    refreshing: Boolean,
    onPreview: () -> Unit,
    onRefresh: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = artifact.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOfNotNull(
                artifact.status?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() },
                artifact.kind?.takeIf { it.isNotBlank() },
                artifact.variant?.takeIf { it.isNotBlank() },
                formatTime(artifact.updatedAt),
            )
            if (meta.isNotEmpty()) {
                Text(
                    text = meta.joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                TextButton(
                    onClick = onPreview,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Preview")
                }
                TextButton(
                    onClick = onRefresh,
                    enabled = !refreshing,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(if (refreshing) "Refreshing…" else "Refresh")
                }
            }
        }
    }
}
