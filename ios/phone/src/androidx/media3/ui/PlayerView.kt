@file:OptIn(ExperimentalForeignApi::class)

package androidx.media3.ui

import android.content.Context
import android.view.View
import androidx.media3.common.Player
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVKit.AVPlayerViewController
import platform.UIKit.UIView

/** The system's own player with its controls. */
class PlayerView(@Suppress("UNUSED_PARAMETER") context: Context) : View() {
    internal val controller = AVPlayerViewController()
    override val native: UIView get() = controller.view

    var player: Player? = null
        set(value) {
            if (field === value) return
            field = value
            value?.attach(this)
        }
    var useController: Boolean
        get() = controller.showsPlaybackControls
        set(value) {
            controller.showsPlaybackControls = value
        }
    var controllerAutoShow = true

    /** The system does that by itself while a video plays. */
    var keepScreenOn = false
    fun setShowNextButton(@Suppress("UNUSED_PARAMETER") value: Boolean) = Unit
    fun setShowPreviousButton(@Suppress("UNUSED_PARAMETER") value: Boolean) = Unit
}
