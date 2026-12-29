package android.os

object Build {
    object VERSION {
        /** The apps ask this to know what the system can do; the iPhone's answer is "all of it". */
        const val SDK_INT = 36
    }
    val MANUFACTURER = "Apple"
    val MODEL: String get() = platform.UIKit.UIDevice.currentDevice.model
}
