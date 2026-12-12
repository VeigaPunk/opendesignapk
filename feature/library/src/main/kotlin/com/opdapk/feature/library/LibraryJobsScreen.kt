package com.opdapk.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.JobProgressCard
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus

/** The statuses the filter row offers; [JobStatus.UNKNOWN] is not a gateway filter. */
private val JOB_STATUS_FILTERS = listOf(
    JobStatus.QUEUED,
    JobStatus.RUNNING,
    JobStatus.SUCCEEDED,
    JobStatus.FAILED,
    JobStatus.CANCELED,
)

/**
 * Every job the gateway ran, with kind and status filters and live updates.
 *
 * The list itself is fed by the view model: paged rows from the gateway and live rows pushed by the
 * app's event stream, already merged and ordered. This screen does not poll.
 */
@Composable
internal fun LibraryJobsScreen(vm: LibraryViewModel, onOpenJob: (String) -> Unit) {
    val jobs by vm.jobs.collectAsStateWithLifecycle()
    val query by vm.jobQuery.collectAsStateWithLifecycle()
    val page by vm.jobPage.collectAsStateWithLifecycle()
    val offline by vm.offline.collectAsStateWithLifecycle()

    Column(modifier = Modifier.fillMaxSize()) {
        JobsFilterRow(
            query = query,
            onKind = vm::setJobKind,
            onStatus = vm::setJobStatus,
            onClear = vm::clearJobFilters,
        )
        if (offline && jobs.isNotEmpty()) {
            JobsOfflineBanner()
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                jobs.isEmpty() && page.initialLoading -> JobsLoading()
                jobs.isEmpty() && page.failedEmpty -> JobsStateFrame {
                    ErrorState(
                        title = "The jobs did not load",
                        message = page.error,
                        onRetry = vm::reloadJobs,
                    )
                }

                jobs.isEmpty() && !query.isDefault -> JobsStateFrame {
                    EmptyState(
                        title = "No jobs match these filters",
                        message = "Try a different kind or status.",
                        actionLabel = "Clear filters",
                        onAction = vm::clearJobFilters,
                    )
                }

                jobs.isEmpty() -> JobsStateFrame {
                    EmptyState(
                        title = "No jobs yet",
                        message = "Generation, pipeline and design jobs appear here as the gateway runs them.",
                    )
                }

                else -> JobsList(
                    jobs = jobs,
                    page = page,
                    onOpenJob = onOpenJob,
                    onRefresh = vm::refreshJobs,
                    onLoadMore = vm::loadMoreJobs,
                )
            }
        }
    }
}

/**
 * The kind and status chips in one horizontally scrolling row, so a long kind list never wraps
 * into a clipped block at large font scales. "Clear filters" appears only while a filter is set.
 */
@Composable
private fun JobsFilterRow(
    query: JobQuery,
    onKind: (String?) -> Unit,
    onStatus: (JobStatus?) -> Unit,
    onClear: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = OpdSpacing.lg, vertical = OpdSpacing.xs),
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item(key = "kind-any") {
                JobsFilterChip(
                    selected = query.kind == null,
                    label = "Any kind",
                    onClick = { onKind(null) },
                )
            }
            items(KNOWN_JOB_KINDS, key = { "kind-$it" }) { kind ->
                JobsFilterChip(
                    selected = query.kind == kind,
                    label = JobKinds.label(kind),
                    onClick = { onKind(if (query.kind == kind) null else kind) },
                )
            }
            item(key = "group-divider") {
                VerticalDivider(
                    modifier = Modifier.height(OpdSpacing.touchTarget),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
            item(key = "status-any") {
                JobsFilterChip(
                    selected = query.status == null,
                    label = "Any status",
                    onClick = { onStatus(null) },
                )
            }
            items(JOB_STATUS_FILTERS, key = { "status-${it.name}" }) { status ->
                JobsFilterChip(
                    selected = query.status == status,
                    label = status.label(),
                    onClick = { onStatus(if (query.status == status) null else status) },
                )
            }
        }
        if (!query.isDefault) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpdSpacing.md),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onClear,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Clear filters")
                }
            }
        }
    }
}

@Composable
private fun JobsFilterChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
    )
}

/** The list: pull to refresh, live rows, paging and the offline line above them. */
@Composable
private fun JobsList(
    jobs: List<Job>,
    page: PageState<Job>,
    onOpenJob: (String) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
) {
    val listState = rememberLazyListState()
    val nearEnd by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 5
        }
    }
    // Keying on the loaded count makes a short list keep filling while the gateway has more.
    LaunchedEffect(nearEnd, page.items.size, page.hasMore) {
        if (nearEnd && page.hasMore) onLoadMore()
    }

    val navBarInset = WindowInsets.safeDrawing
        .only(WindowInsetsSides.Bottom)
        .asPaddingValues()
        .calculateBottomPadding()

    PullToRefreshBox(
        isRefreshing = page.refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = OpdSpacing.lg,
                end = OpdSpacing.lg,
                top = OpdSpacing.xs,
                bottom = OpdSpacing.lg + navBarInset,
            ),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            items(jobs, key = { "job-${it.id}" }) { job ->
                JobProgressCard(
                    job = job,
                    onClick = { onOpenJob(job.id) },
                )
            }
            item(key = "jobs-paging") {
                PagingFooter(
                    hasMore = page.hasMore,
                    loadingMore = page.loadingMore,
                    error = page.error,
                    loadedCount = page.items.size,
                    // A failed refresh has no next page to ask for, so its retry refreshes instead.
                    onLoadMore = { if (page.hasMore) onLoadMore() else onRefresh() },
                )
            }
        }
    }
}

/** The same one-line banner the asset list shows above its cached rows. */
@Composable
private fun JobsOfflineBanner() {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text(
            text = "Offline — showing the last list this phone loaded",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        )
    }
}

/** The first page's placeholders; [SkeletonCardList] carries the merged "Loading" description. */
@Composable
private fun JobsLoading() {
    SkeletonCardList(
        count = 4,
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
    )
}

/** A scrollable frame for the empty and error states, so they never clip at large font scales. */
@Composable
private fun JobsStateFrame(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .verticalScroll(rememberScrollState()),
    ) {
        content()
    }
}
