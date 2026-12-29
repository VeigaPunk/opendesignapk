package androidx.media3.common

import androidx.media3.ui.PlayerView

/** The parts of Media3 that the apps use; see [androidx.media3.exoplayer.ExoPlayer]. */
interface Player {
    interface Listener {
        fun onPlaybackStateChanged(playbackState: Int) = Unit
        fun onIsPlayingChanged(isPlaying: Boolean) = Unit
        fun onPlayerError(error: PlaybackException) = Unit
    }

    fun addListener(listener: Listener)
    fun removeListener(listener: Listener)
    fun attach(view: PlayerView)

    companion object {
        const val STATE_IDLE = 1
        const val STATE_BUFFERING = 2
        const val STATE_READY = 3
        const val STATE_ENDED = 4
    }
}

class PlaybackException internal constructor(message: String?, val errorCodeName: String) : Exception(message)

class AudioAttributes private constructor() {
    companion object {
        val DEFAULT = AudioAttributes()
    }
}

class MediaItem private constructor(internal val address: String, internal val mime: String?) {
    class Builder {
        private var address = ""
        private var mime: String? = null
        fun setUri(value: String) = apply { address = value }
        fun setMimeType(value: String?) = apply { mime = value }
        fun build() = MediaItem(address, mime)
    }

    companion object {
        fun fromUri(address: String) = MediaItem(address, null)
    }
}
