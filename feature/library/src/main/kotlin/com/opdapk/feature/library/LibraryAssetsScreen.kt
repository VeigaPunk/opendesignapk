package com.opdapk.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opdapk.core.designsystem.components.AssetThumbnail
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.FileNameText
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.components.connectionText
import com.opdapk.core.designsystem.components.edgeFade
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.network.GatewayApi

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
    onShowUploads: () -> Unit,
    onFromDrive: () -> Unit,
) {
    // The action's height is only known once it has been laid out; the list's bottom gap follows it.
    var uploadFabHeight by remember { mutableIntStateOf(0) }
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

    val pickUploads = rememberUploadPicker(vm = vm, onShowStatus = onShowUploads)
    val uploads by vm.uploads.collectAsStateWithLifecycle()
    var showFilters by rememberSaveable { mutableStateOf(false) }

    val awaitingFirstPage = !page.loaded && page.error == null && assets.isEmpty()
    val loading = page.initialLoading || awaitingFirstPage
    // An empty library offers its own upload button; a floating one next to it would say it twice.
    val libraryEmpty = !pairingPending && !notPaired && !loading && !page.failedEmpty &&
        assets.isEmpty() && !query.isNarrowed

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
    ) {
        uploadSummary(uploads)?.let { summary ->
            UploadSummaryRow(text = summary, onClick = onShowUploads)
        }
        Box(modifier = Modifier.fillMaxSize()) {
            PullToRefreshBox(
                isRefreshing = page.refreshing,
                onRefresh = { vm.refreshAssets() },
                modifier = Modifier.fillMaxSize(),
            ) {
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

                    loading && !query.isNarrowed -> SkeletonCardList(
                        count = 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(OpdSpacing.lg),
                    )

                    page.failedEmpty && !query.isNarrowed -> ErrorState(
                        title = "The library did not load",
                        message = page.error,
                        onRetry = vm::reloadAssets,
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    )

                    libraryEmpty -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        EmptyState(
                            title = "Nothing here yet",
                            icon = Icons.Outlined.PhotoLibrary,
                            message = connectionText(
                                gateway = "Generated images, renders and uploads appear here as the gateway stores them.",
                                standalone = "What you generate in Studio is saved on this phone and appears here. " +
                                    "You can also add an image to use as a reference.",
                            ),
                            actionLabel = connectionText("Upload a file", "Add a file"),
                            onAction = pickUploads,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(onClick = onFromDrive, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Add from Google Drive") }
                    }

                    layout == AssetLayout.GRID -> AssetsGrid(
                        vm = vm,
                        assets = assets,
                        page = page,
                        query = query,
                        api = api,
                        bottomGap = bottomGap,
                        onOpenAsset = onOpenAsset,
                        onOpenFilters = { showFilters = true },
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
                        onOpenFilters = { showFilters = true },
                    )
                }
            }

            if (api != null && !libraryEmpty) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(OpdSpacing.lg)
                        .onSizeChanged { uploadFabHeight = it.height },
                ) {
                    UploadFab(uploads = uploads, onPick = pickUploads, onFromDrive = onFromDrive)
                }
            }
        }
    }

    if (showFilters) {
        AssetFilterSheet(
            query = query,
            onKind = vm::setKind,
            onOrigin = vm::setOrigin,
            onSynthetic = vm::setSynthetic,
            onClear = vm::clearFilterChoices,
            onDismiss = { showFilters = false },
        )
    }
}

/**
 * What stands in for the rows while a search or a filter has none to show. It is drawn inside the
 * list, under the search field, so the field keeps its text and its focus and can be corrected.
 */
@Composable
private fun NarrowedPlaceholder(vm: LibraryViewModel, page: PageState<Asset>) {
    when {
        page.failedEmpty -> ErrorState(
            title = "The library did not load",
            message = page.error,
            onRetry = vm::reloadAssets,
        )

        !page.loaded && page.error == null -> SkeletonCardList(count = 4)

        // Older pages may still hold a match; the footer below says they are loading.
        page.hasMore -> Unit

        else -> EmptyState(
            title = "No assets match",
            icon = Icons.Outlined.SearchOff,
            message = "Try another search or fewer filters.",
            actionLabel = "Clear search and filters",
            onAction = vm::clearAssetFilters,
        )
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
    onOpenFilters: () -> Unit,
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
                onOpenFilters = onOpenFilters,
            )
        }
        if (assets.isEmpty()) {
            item(key = "placeholder", span = { GridItemSpan(maxLineSpan) }) {
                NarrowedPlaceholder(vm = vm, page = page)
            }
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
                error = page.error.takeUnless { page.failedEmpty },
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
    onOpenFilters: () -> Unit,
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
                onOpenFilters = onOpenFilters,
            )
        }
        if (assets.isEmpty()) {
            item(key = "placeholder") {
                NarrowedPlaceholder(vm = vm, page = page)
            }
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
                error = page.error.takeUnless { page.failedEmpty },
                loadedCount = page.items.size,
                onLoadMore = vm::loadMoreAssets,
            )
        }
    }
}

/**
 * One row: the search field, the order and layout menu, and the filters with how many are on. The
 * filters themselves open in a sheet, so the assets start right under this row; the ones that are
 * on stay visible as chips that turn them off.
 */
@Composable
private fun AssetsHeader(
    vm: LibraryViewModel,
    query: AssetQuery,
    layout: AssetLayout,
    hasMore: Boolean,
    onOpenFilters: () -> Unit,
) {
    val focusManager = LocalFocusManager.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = OpdSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                value = query.search,
                onValueChange = vm::setSearch,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = OpdSpacing.xs),
                singleLine = true,
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                placeholder = {
                    Text("Search", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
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
            SortAndLayoutMenu(
                sort = query.sort,
                layout = layout,
                onSort = vm::setSort,
                onLayout = vm::setLayout,
            )
            FilterButton(count = query.filterCount, onClick = onOpenFilters)
        }

        KindFilters(selected = query.kind, onSelect = vm::setKind)
        ActiveFilters(vm = vm, query = query)

        if (!query.sort.isGatewayOrder && hasMore) {
            Text(
                text = "${query.sort.label}, within the assets loaded so far.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Opens the filter sheet; the badge and the spoken name both say how many filters are on. */
@Composable
private fun FilterButton(count: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(OpdSpacing.touchTarget)) {
        BadgedBox(badge = { if (count > 0) Badge { Text("$count") } }) {
            Icon(
                imageVector = Icons.Outlined.FilterList,
                contentDescription = if (count > 0) "Filters, $count on" else "Filters",
                tint = if (count > 0) MaterialTheme.colorScheme.primary else LocalContentColor.current,
            )
        }
    }
}

/** The one filter most people want, always in sight. The sheet has it too, with the others. */
@Composable
private fun KindFilters(selected: AssetKind?, onSelect: (AssetKind?) -> Unit) {
    val scroll = rememberScrollState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .edgeFade(scroll, horizontal = true, color = MaterialTheme.colorScheme.surface)
            .horizontalScroll(scroll)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        (listOf(null) + quickKinds).forEach { kind ->
            FilterChip(
                selected = selected == kind,
                onClick = { onSelect(kind) },
                label = { Text(kind?.pluralLabel ?: "All") },
                shape = CircleShape,
            )
        }
    }
}

private val quickKinds = listOf(AssetKind.IMAGE, AssetKind.VIDEO, AssetKind.AUDIO, AssetKind.DOCUMENT)

private val AssetKind.pluralLabel: String
    get() = when (this) {
        AssetKind.IMAGE -> "Images"
        AssetKind.VIDEO -> "Videos"
        AssetKind.AUDIO -> "Audio"
        AssetKind.DOCUMENT -> "Documents"
        AssetKind.OTHER, AssetKind.UNKNOWN -> displayLabel
    }

/** The filters that are on and not shown above, each one tap from off. Nothing is drawn while none is. */
@Composable
private fun ActiveFilters(vm: LibraryViewModel, query: AssetQuery) {
    val kind = query.kind?.takeIf { it !in quickKinds }
    if (kind == null && query.origin == null && query.synthetic == SyntheticFilter.ANY) return
    val scroll = rememberScrollState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .edgeFade(scroll, horizontal = true, color = MaterialTheme.colorScheme.surface)
            .horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        kind?.let { ActiveFilterChip(it.displayLabel) { vm.setKind(null) } }
        query.origin?.let { origin -> ActiveFilterChip(origin.filterLabel) { vm.setOrigin(null) } }
        if (query.synthetic != SyntheticFilter.ANY) {
            ActiveFilterChip(query.synthetic.label) { vm.setSynthetic(SyntheticFilter.ANY) }
        }
    }
}

@Composable
private fun ActiveFilterChip(label: String, onRemove: () -> Unit) {
    InputChip(
        selected = true,
        onClick = onRemove,
        label = { Text(label) },
        trailingIcon = {
            Icon(Icons.Outlined.Close, contentDescription = "Remove filter", modifier = Modifier.size(18.dp))
        },
    )
}

@Composable
private fun SortAndLayoutMenu(
    sort: AssetSort,
    layout: AssetLayout,
    onSort: (AssetSort) -> Unit,
    onLayout: (AssetLayout) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(OpdSpacing.touchTarget)) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Sort,
                contentDescription = "Sort and layout, ${sort.label}",
                tint = if (sort.isGatewayOrder) LocalContentColor.current else MaterialTheme.colorScheme.primary,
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
                    modifier = Modifier.semantics { selected = option == sort },
                    trailingIcon = if (option == sort) {
                        { Icon(Icons.Outlined.Check, contentDescription = null) }
                    } else {
                        null
                    },
                )
            }
            HorizontalDivider()
            val isGrid = layout == AssetLayout.GRID
            DropdownMenuItem(
                text = { Text(if (isGrid) "Show as list" else "Show as grid") },
                onClick = {
                    expanded = false
                    onLayout(if (isGrid) AssetLayout.LIST else AssetLayout.GRID)
                },
                trailingIcon = {
                    Icon(
                        imageVector = if (isGrid) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.GridView,
                        contentDescription = null,
                    )
                },
            )
        }
    }
}

/** The picture is the cell; its name stands under it and everything else is one tap away. */
@Composable
private fun AssetGridCell(
    asset: Asset,
    thumbnailUrl: String?,
    headers: Map<String, String>,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = asset.contentDescription
            },
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Box {
            AssetThumbnail(
                model = thumbnailUrl,
                kind = asset.kind,
                headers = headers,
                contentDescription = null,
                durationLabel = asset.durationLabel,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
                cornerRadius = 16.dp,
            )
            if (asset.requiresDisclosure) {
                Box(Modifier.align(Alignment.TopStart).padding(OpdSpacing.sm)) { AiTag() }
            }
        }
        FileNameText(
            name = asset.displayName,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = OpdSpacing.xs, end = OpdSpacing.xs, bottom = OpdSpacing.sm),
        )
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
                    // One line: wrapping would leave a separator dangling at the line's end.
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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

internal val filterKinds: List<AssetKind> = listOf(
    AssetKind.IMAGE,
    AssetKind.VIDEO,
    AssetKind.AUDIO,
    AssetKind.DOCUMENT,
    AssetKind.OTHER,
)

private val Asset.displayName: String
    get() = name.ifBlank { "Untitled asset" }

private val Asset.metadataLine: String
    get() = "${formatBytes(bytes)} · ${kind.displayLabel} · ${origin.label}"

private val Asset.contentDescription: String
    get() {
        val ai = if (requiresDisclosure) ", AI generated" else ""
        return "${displayName}, ${formatBytes(bytes)}, ${kind.displayLabel}$ai"
    }

internal val AssetKind.displayLabel: String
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
