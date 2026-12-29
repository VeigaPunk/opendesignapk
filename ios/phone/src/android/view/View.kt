@file:OptIn(ExperimentalForeignApi::class)

package android.view

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import opd.jvm.Runnable
import platform.UIKit.UIScreen
import platform.UIKit.UIView

/** A view of the iPhone behind the few things the apps ask of an Android one. Sizes are in points. */
abstract class View {
    abstract val native: UIView
    var layoutParams: ViewGroup.LayoutParams? = null
    val parent: Any? get() = native.superview?.let { ViewGroup() }
    val isShown: Boolean get() = native.window != null
    val width: Int get() = native.bounds.useContents { size.width.toInt() }
    val height: Int get() = native.bounds.useContents { size.height.toInt() }

    private val waiting = mutableSetOf<Runnable>()

    fun post(action: () -> Unit) = opd.phone.onMain(action)

    fun postDelayed(action: Runnable, millis: Long) {
        waiting += action
        val at = platform.darwin.dispatch_time(platform.darwin.DISPATCH_TIME_NOW, millis * 1_000_000)
        platform.darwin.dispatch_after(at, platform.darwin.dispatch_get_main_queue()) { if (waiting.remove(action)) action.run() }
    }

    fun removeCallbacks(action: Runnable) {
        waiting -= action
    }

    companion object {
        val density: Double get() = UIScreen.mainScreen.scale
    }
}

class ViewGroup internal constructor() {
    fun removeView(view: View) = view.native.removeFromSuperview()

    class LayoutParams(@Suppress("UNUSED_PARAMETER") width: Int, @Suppress("UNUSED_PARAMETER") height: Int) {
        companion object {
            const val MATCH_PARENT = -1
            const val WRAP_CONTENT = -2
        }
    }
}
