package android.util

import platform.Foundation.NSLog

object Log {
    fun w(tag: String, text: String): Int {
        NSLog("%@", "$tag: $text")
        return 0
    }
}
