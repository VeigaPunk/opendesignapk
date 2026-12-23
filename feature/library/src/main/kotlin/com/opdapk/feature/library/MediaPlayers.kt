// Media3 marks its data-source and controller APIs as opt-in; this file is the only place that uses them.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.opdapk.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.opdapk.core.designsystem.components.connectionText
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.streamingClient
import kotlinx.coroutines.delay

/**
 * The gateway answers `Range` requests, so the player asks for the bytes it needs instead of the
 * whole file. Seeking is only instant inside the buffered part; the rest arrives on demand.
 */
private const val RANGE_NOTE =
    "Streaming from the gateway. Seeking is instant only for the part already buffered; " +
        "the gateway serves the rest on demand."

/**
 * Builds the one data source factory this player needs. It carries the bearer header and the
 * pinned, redirect-free client without a whole-call deadline, so a long stream is never cut off
 * by a JSON call's budget.
 */
@Composable
private fun rememberDataSourceFactory(api: GatewayApi): OkHttpDataSource.Factory = remember(api) {
    OkHttpDataSource.Factory(api.streamingClient())
        .setDefaultRequestProperties(api.authHeaders())
}

/**
 * Builds a prepared player for [asset] and releases it when it leaves the composition or when
 * [retryKey] changes. Playback never starts by itself: the user presses play.
 */
@Composable
private fun rememberPlayer(
    api: GatewayApi,
    asset: Asset,
    factory: OkHttpDataSource.Factory,
    retryKey: Int,
): ExoPlayer {
    val context = LocalContext.current
    val player = remember(factory, asset.id, asset.mime, retryKey) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(ProgressiveMediaSource.Factory(factory))
            .build()
            .apply {
                setAudioAttributes(AudioAttributes.DEFAULT, true)
                setHandleAudioBecomingNoisy(true)
                setMediaItem(
                    MediaItem.Builder()
                        .setUri(api.assetContentUrl(asset.id))
                        .setMimeType(asset.mime)
                        .build(),
                )
                prepare()
            }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
    return player
}

/** A failed playback's plain sentence plus the player's own message and a 48 dp retry button. */
@Composable
private fun PlaybackErrorBlock(
    title: String,
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Text(text = title, style = MaterialTheme.typography.titleSmall)
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        TextButton(
            onClick = onRetry,
            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
        ) {
            Text("Try again")
        }
    }
}

/** Plays an asset's video through the gateway with HTTP Range requests. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun VideoPlayer(asset: Asset, api: GatewayApi, modifier: Modifier = Modifier) {
    val factory = rememberDataSourceFactory(api)
    var retryKey by rememberSaveable(asset.id) { mutableIntStateOf(0) }
    val player = rememberPlayer(api, asset, factory, retryKey)

    var isBuffering by remember(player) { mutableStateOf(false) }
    var hasEnded by remember(player) { mutableStateOf(false) }
    var isPlaying by remember(player) { mutableStateOf(false) }
    var error by remember(player) { mutableStateOf<String?>(null) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                hasEnded = playbackState == Player.STATE_ENDED
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayerError(playbackError: PlaybackException) {
                isBuffering = false
                isPlaying = false
                error = playbackError.message ?: playbackError.errorCodeName
            }
        }
        player.addListener(listener)
        isBuffering = player.playbackState == Player.STATE_BUFFERING
        hasEnded = player.playbackState == Player.STATE_ENDED
        isPlaying = player.isPlaying
        onDispose { player.removeListener(listener) }
    }

    val playbackStateText = when {
        error != null -> "Playback failed"
        hasEnded -> "Playback finished"
        isBuffering -> "Loading"
        isPlaying -> "Playing"
        else -> "Paused"
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(asset.aspectRatio ?: (16f / 9f))
                .clip(RoundedCornerShape(12.dp))
                .semantics { stateDescription = playbackStateText },
        ) {
            AndroidView(
                factory = { context ->
                    PlayerView(context).apply {
                        useController = true
                        setShowNextButton(false)
                        setShowPreviousButton(false)
                        keepScreenOn = true
                    }
                },
                update = { view -> view.player = player },
                modifier = Modifier.fillMaxSize(),
            )
            if (isBuffering) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .semantics { contentDescription = "Loading video" },
                )
            }
        }
        if (error == null) {
            Text(
                text = connectionText(RANGE_NOTE, "Playing from this phone."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            PlaybackErrorBlock(
                title = "This video could not be played",
                message = error.orEmpty(),
                onRetry = { retryKey += 1 },
            )
        }
    }
}

/**
 * Plays an asset's audio with a card of its own: no video surface, a play/pause button, a
 * position slider and the two time labels. A ticker keeps the slider honest while playing.
 */
@Composable
internal fun AudioPlayer(asset: Asset, api: GatewayApi, modifier: Modifier = Modifier) {
    val factory = rememberDataSourceFactory(api)
    var retryKey by rememberSaveable(asset.id) { mutableIntStateOf(0) }
    val player = rememberPlayer(api, asset, factory, retryKey)

    var isPlaying by remember(player) { mutableStateOf(false) }
    var isBuffering by remember(player) { mutableStateOf(false) }
    var position by remember(player) { mutableLongStateOf(0L) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    var error by remember(player) { mutableStateOf<String?>(null) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
            }

            override fun onPlayerError(playbackError: PlaybackException) {
                isBuffering = false
                isPlaying = false
                error = playbackError.message ?: playbackError.errorCodeName
            }
        }
        player.addListener(listener)
        isPlaying = player.isPlaying
        isBuffering = player.playbackState == Player.STATE_BUFFERING
        position = player.currentPosition.coerceAtLeast(0L)
        duration = player.duration.takeIf { it > 0L } ?: 0L
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(player) {
        while (player.mediaItemCount > 0) {
            position = player.currentPosition.coerceAtLeast(0L)
            duration = player.duration.takeIf { it > 0L } ?: 0L
            delay(500)
        }
    }

    val fraction = if (duration > 0L) {
        (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val positionLabel = if (duration > 0L) formatDuration(position / 1000.0) else null
    val durationLabel = if (duration > 0L) formatDuration(duration / 1000.0) else null

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Text(
                text = asset.name.ifBlank { "Audio" },
                style = MaterialTheme.typography.titleMedium,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                IconButton(
                    onClick = {
                        if (player.isPlaying) {
                            player.pause()
                        } else {
                            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                            player.play()
                        }
                    },
                    modifier = Modifier.size(OpdSpacing.touchTarget),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Slider(
                        value = fraction,
                        onValueChange = { value ->
                            if (duration > 0L) {
                                val target = (value * duration).toLong()
                                position = target
                                player.seekTo(target)
                            }
                        },
                        valueRange = 0f..1f,
                        enabled = duration > 0L,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = positionLabel ?: "0:00",
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Text(
                            text = durationLabel ?: "–:––",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
            if (isBuffering) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Loading audio" },
                )
            }
            error?.let { message ->
                PlaybackErrorBlock(
                    title = "This audio could not be played",
                    message = message,
                    onRetry = { retryKey += 1 },
                )
            }
        }
    }
}
