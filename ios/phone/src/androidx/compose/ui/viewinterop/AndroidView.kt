@file:OptIn(ExperimentalForeignApi::class)

package androidx.compose.ui.viewinterop

import android.content.Context
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGAffineTransformMakeScale
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIView

@Composable
fun <T : View> AndroidView(factory: (Context) -> T, modifier: Modifier = Modifier, onRelease: (T) -> Unit = {}, update: (T) -> Unit = {}) =
    ScaledView(factory, null, modifier, onRelease, update)

/**
 * Lays the view out [pageWidth] points wide and shows it shrunk to the width there is. Compose moves a
 * view of the system but does not scale it, so the frame around it does.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun <T : View> ScaledView(factory: (Context) -> T, pageWidth: Float?, modifier: Modifier = Modifier, onRelease: (T) -> Unit = {}, update: (T) -> Unit = {}) {
    val context = LocalContext.current
    val view = remember { factory(context) }
    UIKitView(
        factory = { Frame(view.native) }, modifier = modifier,
        update = {
            it.pageWidth = pageWidth?.toDouble()
            it.setNeedsLayout()
            update(view)
        },
        // The view may have moved to another frame already, as when a page goes to full screen.
        onRelease = { onRelease(view) },
        properties = UIKitInteropProperties(interactionMode = UIKitInteropInteractionMode.NonCooperative, isNativeAccessibilityEnabled = true),
    )
}

private class Frame(private val inner: UIView) : UIView(CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    var pageWidth: Double? = null

    init {
        clipsToBounds = true
        inner.removeFromSuperview()
        addSubview(inner)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        if (inner.superview != this) return
        val (width, height) = bounds.useContents { size.width to size.height }
        if (width <= 0 || height <= 0) return
        val wide = pageWidth ?: width
        val scale = minOf(width / wide, 1.0)
        inner.setTransform(CGAffineTransformMakeScale(scale, scale))
        inner.setBounds(CGRectMake(0.0, 0.0, wide, height / scale))
        inner.setCenter(CGPointMake(width / 2, height / 2))
    }
}
