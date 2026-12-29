@file:OptIn(ExperimentalForeignApi::class)

package androidx.media3.exoplayer

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.ui.PlayerView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import opd.phone.MediaLoader
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.setActive
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.duration
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.resourceLoader
import platform.AVFoundation.seekToTime
import platform.AVFoundation.timeControlStatus
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.kCMTimeZero
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.darwin.NSObjectProtocol

/**
 * AVPlayer behind Media3's interface. The bytes come through the app's own client, with its headers and
 * its pinned certificate; see [MediaLoader]. Used on the main thread, as Media3 is.
 */
class ExoPlayer private constructor(private val source: MediaSource.Factory) : Player {
    class Builder(@Suppress("UNUSED_PARAMETER") context: Context) {
        private var source: MediaSource.Factory? = null
        fun setMediaSourceFactory(value: MediaSource.Factory) = apply { source = value }
        fun build() = ExoPlayer(checkNotNull(source) { "no media source" })
    }

    private val player = AVPlayer()
    private val listeners = mutableListOf<Player.Listener>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loader: MediaLoader? = null
    private var item: MediaItem? = null
    private var ended = false
    private var failure: PlaybackException? = null
    private var watch: NSObjectProtocol? = null
    private var view: PlayerView? = null

    var isPlaying = false
        private set
    var playbackState = Player.STATE_IDLE
        private set
    val mediaItemCount: Int get() = if (item == null) 0 else 1
    val currentPosition: Long get() = millis(CMTimeGetSeconds(player.currentTime()))

    /** Zero while it is not known. */
    val duration: Long get() = player.currentItem?.let { millis(CMTimeGetSeconds(it.duration)) } ?: 0
    var playWhenReady = false
        set(value) {
            field = value
            if (value) play() else pause()
        }

    private fun millis(seconds: Double): Long = if (seconds.isFinite() && seconds > 0) (seconds * 1000).toLong() else 0

    fun setAudioAttributes(@Suppress("UNUSED_PARAMETER") value: AudioAttributes, @Suppress("UNUSED_PARAMETER") focus: Boolean) = Unit
    fun setHandleAudioBecomingNoisy(@Suppress("UNUSED_PARAMETER") value: Boolean) = Unit
    fun setMediaItem(value: MediaItem) {
        item = value
    }

    fun prepare() {
        val wanted = item ?: return
        val from = source.from
        val loading = MediaLoader(from.client, from.headers, wanted.address, wanted.mime)
        loader = loading
        val asset = AVURLAsset.URLAssetWithURL(loading.url, null)
        asset.resourceLoader.setDelegate(loading, loading.queue)
        val playing = AVPlayerItem.playerItemWithAsset(asset)
        watch = NSNotificationCenter.defaultCenter.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, playing, NSOperationQueue.mainQueue) {
            ended = true
            look()
        }
        player.replaceCurrentItemWithPlayerItem(playing)
        playbackState = Player.STATE_BUFFERING
        scope.launch {
            while (true) {
                look()
                delay(150)
            }
        }
    }

    /** Compares what the player does now with what the listeners were told. */
    private fun look() {
        val now = player.currentItem
        val problem = now?.takeIf { it.status == AVPlayerItemStatusFailed }
        if (problem != null && failure == null) {
            val said = loader?.problem ?: problem.error?.localizedDescription
            failure = PlaybackException(said, problem.error?.let { "${it.domain} ${it.code}" } ?: "unknown").also { error -> listeners.toList().forEach { it.onPlayerError(error) } }
        }
        val state = when {
            now == null || failure != null -> Player.STATE_IDLE
            ended -> Player.STATE_ENDED
            now.status != AVPlayerItemStatusReadyToPlay || player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate -> Player.STATE_BUFFERING
            else -> Player.STATE_READY
        }
        if (state != playbackState) {
            playbackState = state
            listeners.toList().forEach { it.onPlaybackStateChanged(state) }
        }
        val playing = player.timeControlStatus == AVPlayerTimeControlStatusPlaying && !ended
        // The controls of the player itself can start it over.
        if (playing != isPlaying) {
            isPlaying = playing
            listeners.toList().forEach { it.onIsPlayingChanged(playing) }
        }
        if (ended && player.timeControlStatus == AVPlayerTimeControlStatusPlaying) ended = false
    }

    fun play() {
        // Sound also with the switch on silent, as in any player.
        AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, null)
        AVAudioSession.sharedInstance().setActive(true, null)
        if (ended) seekTo(0)
        player.play()
        look()
    }

    fun pause() {
        player.pause()
        look()
    }

    fun seekTo(millis: Long) {
        ended = false
        player.seekToTime(CMTimeMake(millis, 1000), kCMTimeZero.readValue(), kCMTimeZero.readValue())
    }

    fun release() {
        scope.cancel()
        listeners.clear()
        watch?.let(NSNotificationCenter.defaultCenter::removeObserver)
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        view?.controller?.player = null
        loader?.close()
        item = null
    }

    override fun addListener(listener: Player.Listener) {
        listeners += listener
    }

    override fun removeListener(listener: Player.Listener) {
        listeners -= listener
    }

    override fun attach(view: PlayerView) {
        this.view = view
        view.controller.player = player
    }
}
