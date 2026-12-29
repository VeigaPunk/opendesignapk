@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package opd.phone

import android.content.Context
import android.net.Uri
import java.io.File
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.setUnhandledExceptionHook
import kotlin.native.terminateWithUnhandledException
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSBundle
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSData
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.UIKit.UIApplication
import platform.UIKit.UIPasteboard
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UniformTypeIdentifiers.UTType
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.posix.memcpy

val app = Context()

/** The fonts behind the numbers in `R.font`; the design system fills it in. */
val fontNames = mutableListOf<String>()

/** The same for `R.string` and `R.drawable`. */
val strings = mutableListOf<String>()
val drawings = mutableListOf<androidx.compose.ui.graphics.vector.ImageVector>()

/** Call first: tells the ported code where its packaged files are. */
@OptIn(ExperimentalNativeApi::class)
fun start() {
    // The names of what went wrong, for the log: the stack that Kotlin prints takes long to come.
    setUnhandledExceptionHook { problem ->
        val names = generateSequence(problem) { it.cause }.take(6).joinToString(" / caused by ") { "${it::class.qualifiedName}: ${it.message}" }
        platform.Foundation.NSLog("The app ends: " + names.replace("%", "%%"))
        terminateWithUnhandledException(problem)
    }
    opd.jvm.resourceFolder = File(NSBundle.mainBundle.resourcePath!!)
}

private fun folder(kind: ULong): File = File(NSSearchPathForDirectoriesInDomains(kind, NSUserDomainMask, true).first() as String).also { it.mkdirs() }
/** What the Files app shows under the app's name, when Info.plist allows that. */
val shownFiles: File get() = folder(NSDocumentDirectory)
internal val documents: File get() = folder(NSApplicationSupportDirectory)
internal val caches: File get() = folder(NSCachesDirectory)

fun onMain(action: () -> Unit) = dispatch_async(dispatch_get_main_queue(), action)

val window: UIWindow? get() {
    val windows = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>().flatMap { it.windows.filterIsInstance<UIWindow>() }
    return windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull()
}

/** The screen that is in front, for a sheet to come up over. */
val top: UIViewController? get() {
    var controller = window?.rootViewController
    while (true) controller = controller?.presentedViewController?.takeIf { !it.isBeingDismissed() } ?: return controller
}

fun ByteArray.toData(): NSData = if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

fun NSData.toBytes(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    return ByteArray(size).also { copy -> copy.usePinned { memcpy(it.addressOf(0), bytes, length) } }
}

fun File.toUrl(): NSURL = NSURL.fileURLWithPath(absolutePath)
fun NSURL.toUri(): Uri = Uri.parse(absoluteString!!)

internal fun typeOf(name: String): String? = name.substringAfterLast('.', "").takeIf { it.isNotEmpty() }?.let { UTType.typeWithFilenameExtension(it)?.preferredMIMEType }

/** What was copied, which iOS shows or asks about. */
fun clipboardText(): String = UIPasteboard.generalPasteboard.string.orEmpty()

/** For the browser's schemes, and for those of other apps that Info.plist names. */
fun canOpen(address: String): Boolean = NSURL.URLWithString(address)?.let(UIApplication.sharedApplication::canOpenURL) == true

/** Hands an address to the browser or to the app it belongs to. */
fun openUrl(address: String): Boolean {
    val url = NSURL.URLWithString(address) ?: return false
    if (!UIApplication.sharedApplication.canOpenURL(url)) return false
    UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any>(), null)
    return true
}
