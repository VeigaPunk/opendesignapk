package android.content

import android.net.Uri
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import opd.phone.documents
import opd.phone.caches

/** The app's own folders and files. There is one. */
class Context internal constructor() {
    val filesDir: File by lazy { documents }
    val cacheDir: File by lazy { caches }
    val assets = AssetManager()
    val contentResolver = ContentResolver()
    val applicationContext: Context get() = this
    val packageName: String get() = platform.Foundation.NSBundle.mainBundle.bundleIdentifier.orEmpty()
    val packageManager = android.content.pm.PackageManager()
    fun startActivity(intent: Intent) = intent.start()
}

class AssetManager internal constructor() {
    private fun find(path: String) = File(checkNotNull(opd.jvm.resourceFolder) { "the app has not started" }, "assets/$path")

    fun open(path: String): InputStream = find(path).also { if (!it.isFile) throw FileNotFoundException(path) }.inputStream()
    fun list(path: String): Array<String>? = find(path).list()
}

/** Files that a picker handed over; the pickers copy them into the app first. */
class ContentResolver internal constructor() {
    fun openInputStream(uri: Uri): InputStream? = file(uri)?.inputStream()
    fun openOutputStream(uri: Uri, @Suppress("UNUSED_PARAMETER") mode: String = "w"): OutputStream? = uri.path?.let { File(it).outputStream() }
    fun getType(uri: Uri): String? = opd.phone.typeOf(uri.lastPathSegment.orEmpty())
    fun openAssetFileDescriptor(uri: Uri, @Suppress("UNUSED_PARAMETER") mode: String): AssetFileDescriptor? = file(uri)?.let { AssetFileDescriptor(it.length()) }
    private fun file(uri: Uri) = uri.takeIf { it.scheme == "file" }?.path?.let(::File)?.takeIf { it.isFile }
}

class AssetFileDescriptor internal constructor(val length: Long) : AutoCloseable {
    override fun close() = Unit
}
