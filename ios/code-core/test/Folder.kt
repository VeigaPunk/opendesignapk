@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

import kotlinx.cinterop.toKString

/** The Android tests run in the app's own folder and find its resources; so do these. */
@Suppress("unused", "DEPRECATION")
@OptIn(ExperimentalStdlibApi::class)
@EagerInitialization
private val folder = run {
    val home = checkNotNull(platform.posix.getenv("OPD_REPOSITORY")) { "OPD_REPOSITORY is not set" }.toKString() + "/coder"
    check(platform.posix.chdir(home) == 0) { "no folder $home" }
    opd.jvm.resourceFolder = java.io.File("$home/src/main/resources")
}
