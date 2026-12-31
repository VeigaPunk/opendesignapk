package com.opdapk.feature.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.opdapk.core.designsystem.components.DisclosureAckSheet
import com.opdapk.core.designsystem.components.accountName
import com.opdapk.core.designsystem.components.connectionText
import com.opdapk.core.designsystem.theme.OpdFontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opdapk.core.designsystem.components.AssetThumbnail
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.FileNameText
import com.opdapk.core.designsystem.components.edgeFade
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.parseObject
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val MAX_IMAGE_ZOOM = 5f
private const val IMAGE_ZOOM_STEP = 1.5f
private const val DOCUMENT_MAX_HEIGHT = 480

/** How much of a long line the document viewer softens at its right edge. */
private val documentEdgeFade = 32.dp
private const val IMAGE_LOAD_CAP_MESSAGE =
    "This image is larger than this app can load; download it to view it in another app."

/** One asset: preview or player, facts, provenance, download, delete and the actions menu. */
@Composable
internal fun AssetDetailScreen(
    vm: LibraryViewModel,
    assetId: String,
    onBack: () -> Unit,
    onOpenActions: (Asset) -> Unit,
    onOpenPage: (FilePage) -> Unit,
) {
    val detail by vm.assetDetail.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val actionBusy by vm.actionBusy.collectAsStateWithLifecycle()
    val api = vm.api

    LaunchedEffect(assetId) {
        val current = vm.assetDetail.value
        if (current.asset?.id != assetId && !current.loading) vm.openAsset(assetId)
    }

    val asset = detail.asset?.takeIf { it.id == assetId }
    var showDelete by rememberSaveable(assetId) { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        AssetDetailTopBar(
            title = asset?.name?.takeIf { it.isNotBlank() } ?: "Asset",
            actionsEnabled = asset != null,
            onBack = onBack,
            onOpenActions = { asset?.let(onOpenActions) },
        )
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when {
                detail.loading && asset == null -> LoadingBox()
                detail.missing -> MessageBox {
                    EmptyState(
                        title = "This asset is gone",
                        message = connectionText(
                            gateway = "The gateway no longer has it. It may have been deleted from another device or by a job that replaced it.",
                            standalone = "It is no longer on this phone.",
                        ),
                        actionLabel = "Back to the library",
                        onAction = onBack,
                    )
                }

                detail.error != null && asset == null -> MessageBox {
                    ErrorState(
                        title = "This asset did not load",
                        message = detail.error,
                        onRetry = vm::refreshOpenAsset,
                    )
                }

                asset != null -> AssetDetailContent(
                    asset = asset,
                    api = api,
                    detail = detail,
                    actionBusy = actionBusy,
                    vm = vm,
                    onRequestDelete = { showDelete = true },
                    onOpenPage = onOpenPage,
                )

                else -> MessageBox {
                    EmptyState(
                        title = "This asset is not available",
                        message = when (connection.state) {
                            ConnectionState.UNPAIRED ->
                                "Pair this phone with a gateway to see the files it holds."

                            ConnectionState.OFFLINE, ConnectionState.UNAUTHORIZED ->
                                connectionText(
                                    gateway = "The gateway cannot be reached right now. Reconnect and try again.",
                                    standalone = "This file could not be read.",
                                )

                            else -> "This file could not be read."
                        },
                        actionLabel = if (api != null) "Try again" else null,
                        onAction = if (api != null) vm::refreshOpenAsset else null,
                    )
                }
            }
        }
    }

    if (showDelete) {
        ConfirmDialog(
            title = "Delete this asset?",
            message = connectionText(
                gateway = "This removes the file and its details from the gateway for every device. It cannot be undone.",
                standalone = "This removes the file and its details from this phone. It cannot be undone.",
            ),
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = {
                vm.deleteOpenAsset()
                showDelete = false
            },
            onDismiss = { showDelete = false },
        )
    }
}

@Composable
private fun AssetDetailTopBar(
    title: String,
    actionsEnabled: Boolean,
    onBack: () -> Unit,
    onOpenActions: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = OpdSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(OpdSpacing.touchTarget)) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = "Back",
            )
        }
        FileNameText(
            name = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.md)
                .semantics { heading() },
        )
        IconButton(
            onClick = onOpenActions,
            enabled = actionsEnabled,
            modifier = Modifier.size(OpdSpacing.touchTarget),
        ) {
            Icon(
                imageVector = Icons.Outlined.MoreVert,
                contentDescription = "More actions",
            )
        }
    }
}

@Composable
private fun LoadingBox() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .semantics(mergeDescendants = true) { contentDescription = "Loading" },
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator()
    }
}

@Composable
private fun MessageBox(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun AssetDetailContent(
    asset: Asset,
    api: GatewayApi?,
    detail: AssetDetailState,
    actionBusy: Boolean,
    vm: LibraryViewModel,
    onRequestDelete: () -> Unit,
    onOpenPage: (FilePage) -> Unit,
) {
    val context = LocalContext.current
    var acknowledging by rememberSaveable(asset.id) { mutableStateOf(false) }
    val share = {
        vm.shareOpenAsset { client, target -> shareAsset(context, client, target) }
    }
    if (acknowledging) {
        DisclosureAckSheet(
            platform = null,
            asset = asset,
            onAcknowledge = {
                acknowledging = false
                share()
            },
            onDismiss = { acknowledging = false },
        )
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = OpdSpacing.lg)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .verticalScroll(rememberScrollState())
            .padding(vertical = OpdSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
    ) {
        AssetPreview(asset = asset, api = api)
        AssetFacts(asset = asset)
        val provenance = asset.provenance
        if (provenance != null) {
            ProvenanceView(provenance = provenance, synthetic = asset.synthetic)
        } else {
            SectionCard(title = "How it was made") {
                Text(
                    text = "No generation details were recorded for this file.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            val wide = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget)
            if (asset.kind == AssetKind.IMAGE || asset.kind == AssetKind.VIDEO) {
                Button(onClick = { onOpenPage(FilePage.PUBLISH) }, enabled = !detail.deleting, modifier = wide) { Text("Publish") }
            }
            OutlinedButton(
                onClick = {
                    val appContext = context.applicationContext
                    vm.downloadOpenAsset { client, target, onProgress ->
                        downloadAssetToDevice(appContext, client, target, onProgress)
                    }
                },
                enabled = !detail.downloading && !detail.deleting && !actionBusy,
                modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(connectionText("Download to this phone", "Save to Downloads"))
            }

            OutlinedButton(onClick = { onOpenPage(FilePage.TO_DRIVE) }, enabled = !detail.deleting, modifier = wide) { Text("Save to Google Drive") }
            OutlinedButton(onClick = { onOpenPage(FilePage.TO_GITHUB) }, enabled = !detail.deleting, modifier = wide) { Text("Save to GitHub") }

            // A file made by a model leaves the app only after its label has been acknowledged.
            OutlinedButton(
                onClick = { if (asset.synthetic) acknowledging = true else share() },
                enabled = !detail.sharing && !detail.deleting && !actionBusy,
                modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (detail.sharing) "Preparing the file…" else "Share to another app")
            }

            if (detail.downloading) {
                DownloadProgress(fraction = detail.downloadFraction)
            }

            if (detail.error != null) {
                Text(
                    text = detail.error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            TextButton(
                onClick = onRequestDelete,
                enabled = !detail.deleting && !actionBusy,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(connectionText("Delete from the gateway", "Delete from this phone"))
            }

            if (detail.deleting) {
                Row(
                    modifier = Modifier
                        .heightIn(min = OpdSpacing.touchTarget)
                        .semantics(mergeDescendants = true) { contentDescription = "Deleting" },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("Deleting…", style = MaterialTheme.typography.bodyMedium)
                }
            }

            TextButton(
                onClick = vm::refreshOpenAsset,
                enabled = !detail.loading && !detail.deleting,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Refresh")
            }
        }
    }
}

@Composable
private fun DownloadProgress(fraction: Float?) {
    val bounded = fraction?.coerceIn(0f, 1f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "Downloading" },
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        if (bounded != null) {
            LinearProgressIndicator(progress = { bounded }, modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Text(
            text = if (bounded != null) {
                "Downloading… ${(bounded * 100).roundToInt()}%"
            } else {
                "Downloading…"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AssetPreview(asset: Asset, api: GatewayApi?) {
    when (asset.kind) {
        AssetKind.IMAGE -> ImagePreview(asset = asset, api = api)
        AssetKind.VIDEO -> if (api != null) {
            VideoPlayer(asset = asset, api = api, modifier = Modifier.fillMaxWidth())
        } else {
            NoConnectionBlock()
        }

        AssetKind.AUDIO -> if (api != null) {
            AudioPlayer(asset = asset, api = api, modifier = Modifier.fillMaxWidth())
        } else {
            NoConnectionBlock()
        }

        AssetKind.DOCUMENT -> if (isJsonMime(asset.mime)) {
            JsonDocumentSection(asset = asset, api = api)
        } else {
            NoPreviewBlock(asset = asset)
        }

        AssetKind.OTHER, AssetKind.UNKNOWN -> NoPreviewBlock(asset = asset)
    }
}

@Composable
private fun NoPreviewBlock(asset: Asset) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = OpdSpacing.xl)
            .semantics(mergeDescendants = true) {
                contentDescription =
                    "This file has no preview. Download it to open it in another app."
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        AssetThumbnail(
            model = null,
            kind = asset.kind,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
        )
        Text(
            text = "This file has no preview. Download it to open it in another app.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun NoConnectionBlock() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = OpdSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Connect to the gateway to play this file.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Decodes an image, halving it until it fits [MAX_BITMAP_PIXELS]. Android refuses to draw a bitmap
 * above 100 MB, so a larger one would end the app instead of appearing.
 */
private fun decodeBounded(bytes: ByteArray): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    var sample = 1
    while ((options.outWidth / sample).toLong() * (options.outHeight / sample) > MAX_BITMAP_PIXELS) sample *= 2
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}

/** 96 MB at four bytes a pixel. */
private const val MAX_BITMAP_PIXELS = 24_000_000L

@Composable
private fun ImagePreview(asset: Asset, api: GatewayApi?) {
    var load by remember(asset.id) { mutableStateOf<ImageLoad>(ImageLoad.Loading) }
    var attempt by remember(asset.id) { mutableIntStateOf(0) }

    LaunchedEffect(asset.id, api, attempt) {
        val client = api
        if (client == null) {
            load = ImageLoad.Failed("Connect to the gateway to see this image.")
            return@LaunchedEffect
        }
        load = ImageLoad.Loading
        load = try {
            val content = client.assetContent(asset.id)
            val bitmap = withContext(Dispatchers.Default) {
                runCatching { decodeBounded(content.bytes) }.getOrNull()
            }
            if (bitmap != null) {
                ImageLoad.Ready(bitmap)
            } else {
                ImageLoad.Failed("This image could not be opened. Download it to view it in another app.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GatewayException) {
            if (e.code == GatewayException.PAYLOAD_TOO_LARGE) {
                ImageLoad.Failed(IMAGE_LOAD_CAP_MESSAGE)
            } else {
                ImageLoad.Failed(gatewayMessage(e))
            }
        } catch (e: Exception) {
            ImageLoad.Failed(gatewayMessage(e))
        }
    }

    when (val state = load) {
        ImageLoad.Loading -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(asset.aspectRatio ?: 1f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .semantics(mergeDescendants = true) { contentDescription = "Loading" },
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }

        is ImageLoad.Failed -> Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp)
                .padding(OpdSpacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm, Alignment.CenterVertically),
        ) {
            Text(
                text = state.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            TextButton(
                onClick = { attempt += 1 },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Try again")
            }
        }

        is ImageLoad.Ready -> ZoomableImage(asset = asset, bitmap = state.bitmap)
    }
}

@Composable
private fun ZoomableImage(asset: Asset, bitmap: Bitmap) {
    var scale by remember(asset.id) { mutableFloatStateOf(1f) }
    var offset by remember(asset.id) { mutableStateOf(Offset.Zero) }
    var viewport by remember(asset.id) { mutableStateOf(IntSize.Zero) }

    fun clamp(candidate: Offset, forScale: Float): Offset {
        val maxX = (viewport.width * (forScale - 1f) / 2f).coerceAtLeast(0f)
        val maxY = (viewport.height * (forScale - 1f) / 2f).coerceAtLeast(0f)
        return Offset(
            x = candidate.x.coerceIn(-maxX, maxX),
            y = candidate.y.coerceIn(-maxY, maxY),
        )
    }

    fun applyScale(target: Float) {
        val next = target.coerceIn(1f, MAX_IMAGE_ZOOM)
        scale = next
        offset = if (next <= 1f) Offset.Zero else clamp(offset, next)
    }

    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(asset.aspectRatio ?: 1f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .onSizeChanged { viewport = it }
                .pointerInput(asset.id, viewport) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val next = (scale * zoom).coerceIn(1f, MAX_IMAGE_ZOOM)
                        scale = next
                        offset = if (next <= 1f) Offset.Zero else clamp(offset + pan, next)
                    }
                }
                .pointerInput(asset.id, viewport) {
                    detectTapGestures(
                        onDoubleTap = { applyScale(if (scale >= 2f) 1f else 2f) },
                    )
                }
                .semantics(mergeDescendants = true) {
                    contentDescription = "Zoom ${(scale * 100).roundToInt()}%"
                },
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = asset.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            IconButton(
                onClick = { applyScale(scale / IMAGE_ZOOM_STEP) },
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(imageVector = Icons.Outlined.ZoomOut, contentDescription = "Zoom out")
            }
            Text(
                text = "${(scale * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = OpdSpacing.sm),
            )
            IconButton(
                onClick = { applyScale(scale * IMAGE_ZOOM_STEP) },
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(imageVector = Icons.Outlined.ZoomIn, contentDescription = "Zoom in")
            }
            IconButton(
                onClick = { applyScale(1f) },
                enabled = scale > 1f,
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(imageVector = Icons.Outlined.RestartAlt, contentDescription = "Reset zoom")
            }
        }
    }
}

@Composable
private fun JsonDocumentSection(asset: Asset, api: GatewayApi?) {
    var load by remember(asset.id) { mutableStateOf<DocumentLoad>(DocumentLoad.Loading) }
    var attempt by remember(asset.id) { mutableIntStateOf(0) }
    val verticalState = rememberScrollState()
    val horizontalState = rememberScrollState()

    LaunchedEffect(asset.id, api, attempt) {
        val client = api
        if (client == null) {
            load = DocumentLoad.Failed("Connect to the gateway to read this document.")
            return@LaunchedEffect
        }
        load = DocumentLoad.Loading
        load = try {
            val content = client.assetContent(asset.id)
            withContext(Dispatchers.Default) {
                val document = runCatching { parseObject(content.bytes.decodeToString()) }.getOrNull()
                if (document == null) {
                    DocumentLoad.Failed("This document is not valid JSON.")
                } else {
                    DocumentLoad.Ready(prettyJson(document))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DocumentLoad.Failed(gatewayMessage(e))
        }
    }

    SectionCard(
        title = "Document",
        modifier = Modifier.heightIn(max = DOCUMENT_MAX_HEIGHT.dp),
    ) {
        when (val state = load) {
            DocumentLoad.Loading -> Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget)
                    .semantics(mergeDescendants = true) { contentDescription = "Loading" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text("Loading document…", style = MaterialTheme.typography.bodyMedium)
            }

            is DocumentLoad.Failed -> Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(
                    onClick = { attempt += 1 },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Try again")
                }
            }

            is DocumentLoad.Ready -> Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(verticalState)
                        .horizontalScroll(horizontalState)
                        .edgeFade(
                            state = horizontalState,
                            horizontal = true,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            width = documentEdgeFade,
                        ),
                ) {
                    Text(
                        text = state.text,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily),
                        softWrap = false,
                    )
                }
                val moreToRead = verticalState.canScrollForward || horizontalState.canScrollForward
                Text(
                    text = if (moreToRead) {
                        "Long lines scroll sideways; the document also scrolls down."
                    } else {
                        "The whole document is on screen."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics {
                        contentDescription = "Document viewer. " +
                            if (moreToRead) "More to read; scroll sideways and down." else "The whole document is on screen."
                    },
                )
            }
        }
    }
}

@Composable
private fun AssetFacts(asset: Asset) {
    SectionCard(title = "Details") {
        FactRow(label = "Kind", value = kindLabel(asset.kind))
        if (asset.mime.isNotBlank()) {
            FactRow(label = "Type", value = asset.mime)
        }
        FactRow(label = "Size", value = "${formatBytes(asset.bytes)} (${asset.bytes} bytes)")
        FactRow(
            label = "Dimensions",
            value = when {
                asset.width != null && asset.height != null -> "${asset.width} × ${asset.height} px"
                else -> "Not recorded"
            },
        )
        FactRow(label = "Duration", value = formatDuration(asset.durationSec) ?: "Not recorded")
        if (asset.sha256.isNotBlank()) {
            MonoFactRow(label = "SHA-256", value = groupHex(asset.sha256))
        }
        FactRow(label = "Added", value = formatTimestamp(asset.createdAt) ?: "Not recorded")
        FactRow(label = "Origin", value = asset.origin.label)
        accountName(asset.account)?.let { FactRow(label = "Account", value = it) }
        FactRow(label = "AI generated", value = if (asset.synthetic) "Yes" else "No")
    }
}

@Composable
private fun MonoFactRow(label: String, value: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "$label: $value" },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = OpdFontFamily),
        )
    }
}

private fun kindLabel(kind: AssetKind): String = when (kind) {
    AssetKind.IMAGE -> "Image"
    AssetKind.VIDEO -> "Video"
    AssetKind.AUDIO -> "Audio"
    AssetKind.DOCUMENT -> "Document"
    AssetKind.OTHER -> "Other"
    AssetKind.UNKNOWN -> "Unknown"
}

private fun isJsonMime(mime: String): Boolean {
    val normalized = mime.substringBefore(';').trim().lowercase()
    return normalized == "application/json" || normalized.endsWith("+json")
}

/** The gateway's sentence plus its structured detail, where the screen can show it. */
private fun gatewayMessage(error: Throwable): String {
    val base = error.message?.takeIf { it.isNotBlank() } ?: "The gateway did not answer."
    val detail = (error as? GatewayException)?.detail ?: return base
    val rows = errorDetailRows(detail)
    if (rows.isEmpty()) return base
    return base + "\n" + rows.joinToString("\n") { "${it.label}: ${it.value}" }
}

private sealed interface ImageLoad {
    data object Loading : ImageLoad
    data class Ready(val bitmap: Bitmap) : ImageLoad
    data class Failed(val message: String) : ImageLoad
}

private sealed interface DocumentLoad {
    data object Loading : DocumentLoad
    data class Ready(val text: String) : DocumentLoad
    data class Failed(val message: String) : DocumentLoad
}
