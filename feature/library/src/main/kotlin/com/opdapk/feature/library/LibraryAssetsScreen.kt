package com.opdapk.feature.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opdapk.core.designsystem.components.AssetThumbnail
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.FileNameText
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.components.edgeFade
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.network.GatewayApi
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items as listItems

/**
 * The gap the list leaves under its last row. The upload action is as tall as a large font scale
 * makes it, and the gap is measured from the action's own height, so the last row always clears it.
 */
private val listBottomGap = OpdSpacing.xl

/** How near the end of the loaded rows a scroll has to be before the next page is asked for. */
private const val LOAD_MORE_THRESHOLD = 4

/**
 * The asset list: grid or rows, filters, search, order, paging and the upload action.
 *
 * Every filter reads from and writes to the view model, which owns the saved selection. Thumbnails
 * are requested only for the kinds the gateway can actually answer, with the pairing's headers read
 * on each composition so a new pairing takes effect without restarting the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryAssetsScreen(
    vm: LibraryViewModel,
    onOpenAsset: (String) -> Unit,
    uploadFab: @Composable () -> Unit,
) {
    // The action's height is only known once it has been laid out; the list's bottom gap follows it.
    var uploadFabHeight by remember { mutableStateOf(0) }
    val bottomGap = with(LocalDensity.current) { uploadFabHeight.toDp() } + listBottomGap
    val assets by vm.assets.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val layout by vm.layout.collectAsStateWithLifecycle()
    val page by vm.assetPage.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()

    // Read on every composition: the client is replaced when the pairing changes.
    val api = vm.api
    val notPaired = api == null && connection.pairing == null && connection.loaded
    val pairingPending = api == null && connection.pairing == null && !connection.loaded

    val context = LocalContext.current
    val uploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.enqueueUploads(context, uris)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            PullToRefreshBox(
                isRefreshing = page.refreshing,
                onRefresh = { vm.refreshAssets() },
                modifier = Modifier.fillMaxSize(),
            ) {
                val awaitingFirstPage = !page.loaded && page.error == null && assets.isEmpty()
                when {
                    pairingPending -> SkeletonCardList(
                        count = 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(OpdSpacing.lg),
                    )

                    notPaired -> EmptyState(
                        title = "Not paired yet",
                        icon = Icons.Outlined.LinkOff,
                        message = "Pair this phone with a gateway to see generated and uploaded media.",
                        modifier = Modifier.fillMaxSize(),
                    )

                    page.initialLoading || awaitingFirstPage -> SkeletonCardList(
                        count = 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(OpdSpacing.lg),
                    )

                    page.failedEmpty -> ErrorState(
                        title = "The library did not load",
                        message = page.error,
                        onRetry = vm::reloadAssets,
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    )

                    assets.isEmpty() && !query.isDefault -> EmptyState(
                        title = "No assets match these filters",
                        icon = Icons.Outlined.SearchOff,
                        message = "Try a different kind, origin or search.",
                        actionLabel = "Clear filters",
                        onAction = vm::clearAssetFilters,
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    )

                    assets.isEmpty() -> EmptyState(
                        title = "Nothing here yet",
                        icon = Icons.Outlined.PhotoLibrary,
                        message = "Generated images, renders and uploads appear here as the gateway stores them.",
                        actionLabel = "Upload a file",
                        onAction = {
                            uploadLauncher.launch(arrayOf("image/*", "video/*", "audio/*"))
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    )

                    layout == AssetLayout.GRID -> AssetsGrid(
                        vm = vm,
                        assets = assets,
                        page = page,
                        query = query,
                        api = api,
                        bottomGap = bottomGap,
                        onOpenAsset = onOpenAsset,
                    )

                    else -> AssetsRows(
                        vm = vm,
                        assets = assets,
                        page = page,
                        query = query,
                        layout = layout,
                        api = api,
                        bottomGap = bottomGap,
                        onOpenAsset = onOpenAsset,
                    )
                }
            }

            if (api != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(OpdSpacing.lg)
                        .onSizeChanged { uploadFabHeight = it.height },
                ) {
                    uploadFab()
                }
            }
        }
    }
}

@Composable
private fun AssetsGrid(
    vm: LibraryViewModel,
    assets: List<Asset>,
    page: PageState<Asset>,
    query: AssetQuery,
    api: GatewayApi?,
    bottomGap: Dp,
    onOpenAsset: (String) -> Unit,
) {
    val state = rememberLazyGridState()
    LoadMoreWhenNearGridEnd(state = state, page = page, onLoadMore = vm::loadMoreAssets)
    val headers = api?.authHeaders().orEmpty()

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 148.dp),
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = OpdSpacing.lg,
            end = OpdSpacing.lg,
            top = OpdSpacing.sm,
            bottom = bottomGap,
        ),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        item(key = "controls", span = { GridItemSpan(maxLineSpan) }) {
            AssetsHeader(
                vm = vm,
                query = query,
                layout = AssetLayout.GRID,
                hasMore = page.hasMore,
            )
        }
        gridItems(items = assets, key = { asset -> asset.id }) { asset ->
            AssetGridCell(
                asset = asset,
                thumbnailUrl = thumbnailUrl(api, asset),
                headers = headers,
                onClick = { onOpenAsset(asset.id) },
            )
        }
        item(key = "paging", span = { GridItemSpan(maxLineSpan) }) {
            PagingFooter(
                hasMore = page.hasMore,
                loadingMore = page.loadingMore,
                error = page.error,
                loadedCount = page.items.size,
                onLoadMore = vm::loadMoreAssets,
            )
        }
    }
}

@Composable
private fun AssetsRows(
    vm: LibraryViewModel,
    assets: List<Asset>,
    page: PageState<Asset>,
    query: AssetQuery,
    layout: AssetLayout,
    api: GatewayApi?,
    bottomGap: Dp,
    onOpenAsset: (String) -> Unit,
) {
    val state = rememberLazyListState()
    LoadMoreWhenNearListEnd(state = state, page = page, onLoadMore = vm::loadMoreAssets)
    val headers = api?.authHeaders().orEmpty()

    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = OpdSpacing.lg,
            end = OpdSpacing.lg,
            top = OpdSpacing.sm,
            bottom = bottomGap,
        ),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        item(key = "controls") {
            AssetsHeader(
                vm = vm,
                query = query,
                layout = layout,
                hasMore = page.hasMore,
            )
        }
        listItems(items = assets, key = { asset -> asset.id }) { asset ->
            AssetListRow(
                asset = asset,
                thumbnailUrl = thumbnailUrl(api, asset),
                headers = headers,
                onClick = { onOpenAsset(asset.id) },
            )
        }
        item(key = "paging") {
            PagingFooter(
                hasMore = page.hasMore,
                loadingMore = page.loadingMore,
                error = page.error,
                loadedCount = page.items.size,
                onLoadMore = vm::loadMoreAssets,
            )
        }
    }
}

/**
 * The search field, the order menu, the layout toggle and the three filter groups.
 *
 * The filter groups scroll horizontally, so a narrow phone or a doubled font scale scrolls the
 * chips instead of clipping them.
 */
@Composable
private fun AssetsHeader(
    vm: LibraryViewModel,
    query: AssetQuery,
    layout: AssetLayout = AssetLayout.GRID,
    hasMore: Boolean,
) {
    val focusManager = LocalFocusManager.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = OpdSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            OutlinedTextField(
                value = query.search,
                onValueChange = vm::setSearch,
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Search assets") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = if (query.search.isEmpty()) {
                    null
                } else {
                    {
                        IconButton(onClick = { vm.setSearch("") }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            )
            IconButton(
                onClick = {
                    vm.setLayout(if (layout == AssetLayout.GRID) AssetLayout.LIST else AssetLayout.GRID)
                },
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                if (layout == AssetLayout.GRID) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ViewList,
                        contentDescription = "List view",
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.GridView,
                        contentDescription = "Grid view",
                    )
                }
            }
        }

        val sortState = rememberScrollState()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .edgeFade(sortState, horizontal = true, color = MaterialTheme.colorScheme.surface)
                .horizontalScroll(sortState),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            SortMenu(sort = query.sort, onSort = vm::setSort)
            if (!query.isDefault) {
                TextButton(
                    onClick = vm::clearAssetFilters,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Clear filters")
                }
            }
        }

        FilterRow(label = "Kind") {
            FilterChip(
                selected = query.kind == null,
                onClick = { vm.setKind(null) },
                label = { Text("Any") },
            )
            filterKinds.forEach { kind ->
                FilterChip(
                    selected = query.kind == kind,
                    onClick = { vm.setKind(kind) },
                    label = { Text(kind.displayLabel) },
                )
            }
        }

        FilterRow(label = "Source") {
            FilterChip(
                selected = query.origin == null,
                onClick = { vm.setOrigin(null) },
                label = { Text("Any") },
            )
            AssetOrigin.entries.forEach { origin ->
                FilterChip(
                    selected = query.origin == origin,
                    onClick = { vm.setOrigin(origin) },
                    label = { Text(origin.label) },
                )
            }
        }

        FilterRow(label = "AI") {
            SyntheticFilter.entries.forEach { filter ->
                FilterChip(
                    selected = query.synthetic == filter,
                    onClick = { vm.setSynthetic(filter) },
                    label = { Text(filter.label) },
                )
            }
        }

        if (!query.sort.isGatewayOrder && hasMore) {
            Text(
                text = "Sorted within the assets loaded so far. Load more to include older ones.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FilterRow(
    label: String,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = OpdSpacing.sm),
        )
        val chips = rememberScrollState()
        Row(
            modifier = Modifier
                .weight(1f)
                .edgeFade(chips, horizontal = true, color = MaterialTheme.colorScheme.surface)
                .horizontalScroll(chips),
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
private fun SortMenu(sort: AssetSort, onSort: (AssetSort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Sort,
                contentDescription = null,
            )
            Text(
                text = "Sort: ${sort.label}",
                modifier = Modifier.padding(start = OpdSpacing.xs),
            )
            Icon(
                imageVector = Icons.Outlined.ArrowDropDown,
                contentDescription = null,
                modifier = Modifier.padding(start = OpdSpacing.xs),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            AssetSort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        expanded = false
                        onSort(option)
                    },
                    leadingIcon = if (option == sort) {
                        { Icon(Icons.Outlined.Check, contentDescription = null) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun AssetGridCell(
    asset: Asset,
    thumbnailUrl: String?,
    headers: Map<String, String>,
    onClick: () -> Unit,
) {
    OpdCard(
        onClick = onClick,
        modifier = Modifier
            .semantics(mergeDescendants = true) {
                contentDescription = asset.contentDescription
            },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            AssetThumbnail(
                model = thumbnailUrl,
                kind = asset.kind,
                headers = headers,
                contentDescription = null,
                durationLabel = asset.durationLabel,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
                cornerRadius = 0.dp,
            )
            Column(
                modifier = Modifier.padding(OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                FileNameText(
                    name = asset.displayName,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = asset.metadataLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (asset.requiresDisclosure) {
                    AiTag()
                }
            }
        }
    }
}

@Composable
private fun AssetListRow(
    asset: Asset,
    thumbnailUrl: String?,
    headers: Map<String, String>,
    onClick: () -> Unit,
) {
    OpdCard(
        onClick = onClick,
        modifier = Modifier
            .semantics(mergeDescendants = true) {
                contentDescription = asset.contentDescription
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(OpdSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AssetThumbnail(
                model = thumbnailUrl,
                kind = asset.kind,
                headers = headers,
                contentDescription = null,
                durationLabel = asset.durationLabel,
                modifier = Modifier.size(88.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                FileNameText(
                    name = asset.displayName,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = asset.metadataLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (asset.requiresDisclosure) {
                    AiTag()
                }
            }
        }
    }
}

@Composable
private fun AiTag() {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.extraSmall,
    ) {
        Text(
            text = "AI",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = OpdSpacing.xs, vertical = 2.dp),
        )
    }
}

/**
 * Asks for the next page when the last visible cell is within [LOAD_MORE_THRESHOLD] of the end.
 * The error check stops an automatic retry loop after a failed page.
 */
@Composable
private fun LoadMoreWhenNearGridEnd(
    state: LazyGridState,
    page: PageState<Asset>,
    onLoadMore: () -> Unit,
) {
    val nearEnd by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            info.totalItemsCount > 0 && last >= info.totalItemsCount - LOAD_MORE_THRESHOLD
        }
    }
    LaunchedEffect(nearEnd, page.hasMore, page.loadingMore, page.refreshing, page.error) {
        if (nearEnd && page.hasMore && !page.busy && page.error == null) onLoadMore()
    }
}

@Composable
private fun LoadMoreWhenNearListEnd(
    state: LazyListState,
    page: PageState<Asset>,
    onLoadMore: () -> Unit,
) {
    val nearEnd by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            info.totalItemsCount > 0 && last >= info.totalItemsCount - LOAD_MORE_THRESHOLD
        }
    }
    LaunchedEffect(nearEnd, page.hasMore, page.loadingMore, page.refreshing, page.error) {
        if (nearEnd && page.hasMore && !page.busy && page.error == null) onLoadMore()
    }
}

private val filterKinds: List<AssetKind> = listOf(
    AssetKind.IMAGE,
    AssetKind.VIDEO,
    AssetKind.AUDIO,
    AssetKind.DOCUMENT,
    AssetKind.OTHER,
)

private val Asset.displayName: String
    get() = name.ifBlank { "Untitled asset" }

private val Asset.metadataLine: String
    get() = "${sizeLabel} · ${kind.displayLabel} · ${origin.label}"

private val Asset.contentDescription: String
    get() {
        val ai = if (requiresDisclosure) ", AI generated" else ""
        return "${displayName}, ${sizeLabel}, ${kind.displayLabel}$ai"
    }

private val AssetKind.displayLabel: String
    get() = when (this) {
        AssetKind.IMAGE -> "Image"
        AssetKind.VIDEO -> "Video"
        AssetKind.AUDIO -> "Audio"
        AssetKind.DOCUMENT -> "Document"
        AssetKind.OTHER -> "Other"
        AssetKind.UNKNOWN -> "Unknown"
    }

/** The thumbnail URL only for the kinds the gateway renders; the rest show their kind glyph. */
private fun thumbnailUrl(api: GatewayApi?, asset: Asset): String? =
    when (asset.kind) {
        AssetKind.IMAGE, AssetKind.VIDEO -> api?.thumbnailUrl(asset.id)
        AssetKind.AUDIO, AssetKind.DOCUMENT, AssetKind.OTHER, AssetKind.UNKNOWN -> null
    }
