package com.opdcode

import platform.Foundation.NSBundle

object BuildConfig {
    val VERSION_NAME: String get() = NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "?"
}
