package com.opdapk.feature.studio.ui

import android.view.ViewGroup
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.Locale

/**
 * Shows one generated asset: an image that can be zoomed, a video with the Media3 player, or an
 * audio track with play/pause and a position slider.
 *
 * Only the URL the caller passes is ever loaded, through the gateway's own client, and a missing
 * URL or a failed load says so instead of guessing another source.
 */
@Composable
fun MediaViewer(
    asset: Asset,
    contentUrl: String?,
    headers: Map<String, String>,
    httpClient: OkHttpClient?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        when {
            contentUrl == null -> Text(
                text = "This asset has no address to load from yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            asset.kind == AssetKind.IMAGE -> ZoomableImage(
                url = contentUrl,
                headers = headers,
                description = asset.name.ifBlank { "Generated image" },
                aspectRatio = asset.aspectRatio,
            )

            asset.kind == AssetKind.VIDEO -> VideoPlayer(
                url = contentUrl,
                headers = headers,
                httpClient = httpClient,
                description = asset.name.ifBlank { "Generated video" },
            )

            asset.kind == AssetKind.AUDIO -> AudioPlayer(
                url = contentUrl,
                headers = headers,
                httpClient = httpClient,
                durationSec = asset.durationSec,
                description = asset.name.ifBlank { "Generated audio" },
            )

            else -> Text(
                text = "This file cannot be shown here; open it from Library.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ZoomableImage(
    url: String,
    headers: Map<String, String>,
    description: String,
    aspectRatio: Float?,
) {
    val context = LocalPlatformContext.current
    val request = remember(url, headers, context) { imageRequest(context, url, headers) }
    var scale by remember(url) { mutableFloatStateOf(1f) }
    var offsetX by remember(url) { mutableFloatStateOf(0f) }
    var offsetY by remember(url) { mutableFloatStateOf(0f) }
    var failed by remember(url) { mutableStateOf(false) }
    var zoomed by remember(url) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                // The asset's own shape, so a 16:9 result fills the width instead of being
                // letterboxed into a square. A shape the gateway did not record falls back to a
                // square, and one taller than 2:1 is capped so the zoom controls stay reachable.
                .aspectRatio((aspectRatio ?: 1f).coerceIn(MIN_IMAGE_ASPECT, MAX_IMAGE_ASPECT))
                .heightIn(min = 180.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .pointerInput(url) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                        offsetX = if (scale > 1f) offsetX + pan.x else 0f
                        offsetY = if (scale > 1f) offsetY + pan.y else 0f
                        zoomed = scale > 1f
                    }
                }
                .semantics {
                    contentDescription = description
                    stateDescription = if (zoomed) "Zoomed in" else "Fit to screen"
                },
            contentAlignment = Alignment.Center,
        ) {
            if (failed) {
                Text(
                    text = "The image could not be loaded.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(OpdSpacing.lg),
                )
            } else {
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    onError = { failed = true },
                    onSuccess = { failed = false },
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offsetX,
                            translationY = offsetY,
                        ),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            IconButton(
                onClick = { scale = (scale + ZOOM_STEP).coerceAtMost(MAX_ZOOM); zoomed = scale > 1f },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.ZoomIn, contentDescription = "Zoom in")
            }
            IconButton(
                onClick = {
                    scale = (scale - ZOOM_STEP).coerceAtLeast(1f)
                    if (scale == 1f) {
                        offsetX = 0f
                        offsetY = 0f
                    }
                    zoomed = scale > 1f
                },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.ZoomOut, contentDescription = "Zoom out")
            }
            Text(
                text = if (zoomed) "Pinch or drag to move." else "Pinch to zoom.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

// Media3 marks its data-source and controller APIs as opt-in; these two players are the only users.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun VideoPlayer(
    url: String,
    headers: Map<String, String>,
    httpClient: OkHttpClient?,
    description: String,
) {
    val context = LocalContext.current
    val player = remember(url, httpClient, headers) {
        val factory = OkHttpDataSource.Factory(httpClient ?: OkHttpClient())
            .setDefaultRequestProperties(headers)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context).setDataSourceFactory(factory),
            )
            .build()
            .apply {
                setMediaItem(MediaItem.fromUri(url))
                prepare()
                playWhenReady = false
            }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .heightIn(min = 180.dp)
            .background(Color.Black)
            .semantics { contentDescription = description },
    ) {
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    useController = true
                    controllerAutoShow = true
                    setShowNextButton(false)
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
            },
            update = { view -> view.player = player },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun AudioPlayer(
    url: String,
    headers: Map<String, String>,
    httpClient: OkHttpClient?,
    durationSec: Double?,
    description: String,
) {
    val context = LocalContext.current
    val player = remember(url, httpClient, headers) {
        val factory = OkHttpDataSource.Factory(httpClient ?: OkHttpClient())
            .setDefaultRequestProperties(headers)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context).setDataSourceFactory(factory),
            )
            .build()
            .apply {
                setMediaItem(MediaItem.fromUri(url))
                prepare()
                playWhenReady = false
            }
    }
    var playing by remember(player) { mutableStateOf(false) }
    var positionMs by remember(player) { mutableFloatStateOf(0f) }
    var durationMs by remember(player) { mutableFloatStateOf(((durationSec ?: 0.0) * 1000.0).toFloat()) }
    var failed by remember(player) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var tickerJob by remember(player) { mutableStateOf<Job?>(null) }

    fun updatePosition() {
        positionMs = player.currentPosition.toFloat()
        val known = player.duration
        if (known > 0) durationMs = known.toFloat()
    }

    fun startTicker() {
        updatePosition()
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            while (isActive && player.isPlaying) {
                delay(POSITION_POLL_MILLIS)
                if (!isActive || !player.isPlaying) break
                updatePosition()
            }
        }
    }

    fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (isPlaying) startTicker() else {
                    stopTicker()
                    updatePosition()
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                failed = true
                stopTicker()
            }
        }
        player.addListener(listener)
        playing = player.isPlaying
        updatePosition()
        if (player.isPlaying) startTicker()
        onDispose {
            stopTicker()
            player.removeListener(listener)
            player.release()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        updatePosition()
        if (player.isPlaying) startTicker()
    }

    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        if (failed) {
            Text(
                text = "The audio could not be played.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            IconButton(
                onClick = { if (playing) player.pause() else player.play() },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Icon(
                    imageVector = if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    contentDescription = if (playing) "Pause" else "Play",
                )
            }
            Slider(
                value = positionMs.coerceIn(0f, durationMs.coerceAtLeast(1f)),
                onValueChange = { value ->
                    positionMs = value
                    player.seekTo(value.toLong())
                },
                valueRange = 0f..durationMs.coerceAtLeast(1f),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = OpdSpacing.touchTarget)
                    .semantics { stateDescription = "${formatSeconds(positionMs)} of ${formatSeconds(durationMs)}" },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(formatSeconds(positionMs), style = MaterialTheme.typography.labelMedium)
            Text(formatSeconds(durationMs), style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun imageRequest(
    context: coil3.PlatformContext,
    url: String,
    headers: Map<String, String>,
): ImageRequest {
    val builder = ImageRequest.Builder(context).data(url)
    if (headers.isNotEmpty()) {
        val networkHeaders = NetworkHeaders.Builder().apply {
            for ((name, value) in headers) if (name.isNotBlank()) set(name, value)
        }.build()
        builder.httpHeaders(networkHeaders)
    }
    return builder.build()
}

private fun formatSeconds(millis: Float): String {
    val total = (millis / 1000f).toInt().coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", total / 60, total % 60)
}

private const val MAX_ZOOM = 4f
private const val MIN_IMAGE_ASPECT = 0.5f
private const val MAX_IMAGE_ASPECT = 2.4f
private const val ZOOM_STEP = 0.5f
private const val POSITION_POLL_MILLIS = 500L
