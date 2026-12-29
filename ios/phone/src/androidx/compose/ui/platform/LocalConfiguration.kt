package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

class Configuration internal constructor(val screenWidthDp: Int, val screenHeightDp: Int)

object LocalConfiguration {
    val current: Configuration
        @Composable get() {
            val size = LocalWindowInfo.current.containerSize
            val density = LocalDensity.current.density
            return remember(size, density) { Configuration((size.width / density).toInt(), (size.height / density).toInt()) }
        }
}
