@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

import kotlinx.cinterop.toKString

/** The files that the Android tests read as resources. */
@Suppress("unused", "DEPRECATION")
@OptIn(ExperimentalStdlibApi::class)
@EagerInitialization
private val folder = run {
    val home = checkNotNull(platform.posix.getenv("OPD_REPOSITORY")) { "OPD_REPOSITORY is not set" }.toKString()
    check(platform.posix.chdir(home) == 0) { "no folder $home" }
    opd.jvm.resourceFolder = java.io.File(home)
}
