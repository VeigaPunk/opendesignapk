@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package opd.phone

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.VisualMediaType
import java.io.File
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.popoverPresentationController
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.UniformTypeIdentifiers.UTTypeMovie
import platform.darwin.NSObject

/** The system's pickers and share sheet. What is picked is copied into the app, because the right to read it ends soon. */
object Pickers {
    /** The one that is open; nothing else keeps it. */
    private var open: NSObject? = null
    private var count = 0

    private fun place(name: String): File {
        val folder = File(caches, "picked/${++count}")
        folder.deleteRecursively()
        folder.mkdirs()
        return File(folder, name.substringAfterLast('/').ifEmpty { "file" })
    }

    private fun keep(url: NSURL): Uri? {
        val allowed = url.startAccessingSecurityScopedResource()
        val copy = opd.jvm.synchronized(this) { place(url.lastPathComponent.orEmpty()) }
        val fine = NSFileManager.defaultManager.copyItemAtURL(url, copy.toUrl(), null)
        if (allowed) url.stopAccessingSecurityScopedResource()
        return if (fine) copy.toUrl().toUri() else null
    }

    fun file(types: List<String>, many: Boolean, done: (List<Uri>) -> Unit) {
        val known = types.mapNotNull { type ->
            when {
                type == "*/*" -> UTTypeItem
                type == "image/*" -> UTTypeImage
                type == "video/*" -> UTTypeMovie
                type == "application/octet-stream" -> UTTypeData
                else -> UTType.typeWithMIMEType(type)
            }
        }
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = known.ifEmpty { listOf(UTTypeItem) })
        picker.allowsMultipleSelection = many
        show(picker, Documents { urls -> done(urls.mapNotNull(::keep)) })
    }

    /** Lets the person choose where a finished file goes. */
    fun save(file: File, done: (Boolean) -> Unit) = show(UIDocumentPickerViewController(forExportingURLs = listOf(file.toUrl()), asCopy = true), Documents { done(it.isNotEmpty()) })

    private fun show(picker: UIDocumentPickerViewController, delegate: Documents) {
        open = delegate
        picker.delegate = delegate
        top?.presentViewController(picker, true, null)
    }

    private class Documents(private val done: (List<NSURL>) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
        override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) = done(didPickDocumentsAtURLs.filterIsInstance<NSURL>())
        override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = done(emptyList())
    }

    fun photos(kind: VisualMediaType, most: Int, done: (List<Uri>) -> Unit) {
        val wanted = PHPickerConfiguration()
        wanted.selectionLimit = most.toLong()
        wanted.filter = when (kind) {
            VisualMediaType.Images -> PHPickerFilter.imagesFilter
            VisualMediaType.Videos -> PHPickerFilter.videosFilter
            VisualMediaType.Both -> PHPickerFilter.anyFilterMatchingSubfilters(listOf(PHPickerFilter.imagesFilter, PHPickerFilter.videosFilter))
        }
        val picker = PHPickerViewController(wanted)
        val delegate = Photos(done)
        open = delegate
        picker.delegate = delegate
        top?.presentViewController(picker, true, null)
    }

    private class Photos(private val done: (List<Uri>) -> Unit) : NSObject(), PHPickerViewControllerDelegateProtocol {
        override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
            picker.dismissViewControllerAnimated(true, null)
            val picked = didFinishPicking.filterIsInstance<PHPickerResult>()
            val found = arrayOfNulls<Uri>(picked.size)
            var left = picked.size
            if (left == 0) return done(emptyList())
            picked.forEachIndexed { index, result ->
                val source = result.itemProvider
                val type = if (source.hasItemConformingToTypeIdentifier(UTTypeMovie.identifier)) UTTypeMovie else UTTypeImage
                source.loadFileRepresentationForTypeIdentifier(type.identifier) { url, _ ->
                    // The file is gone when this returns.
                    val copy = url?.let(::keep)
                    onMain {
                        found[index] = copy
                        if (--left == 0) done(found.filterNotNull())
                    }
                }
            }
        }
    }

    /** The system's share sheet. */
    fun share(what: List<Any>, done: (Boolean) -> Unit = {}) {
        val sheet = UIActivityViewController(what, null)
        sheet.setCompletionWithItemsHandler { _, completed, _, _ -> done(completed) }
        val over = top ?: return
        // An iPad shows it as a bubble that has to point somewhere.
        sheet.popoverPresentationController?.let { bubble ->
            bubble.sourceView = over.view
            bubble.sourceRect = over.view.bounds.useContents { CGRectMake(size.width / 2, size.height - 80, 1.0, 1.0) }
        }
        over.presentViewController(sheet, true, null)
    }

    fun share(file: File, done: (Boolean) -> Unit = {}) = share(listOf(file.toUrl()), done)
}

/** A copy as JPEG without what the camera noted down, no side longer than [longest], or null when it is not a picture. */
fun smallJpeg(uri: Uri, longest: Int, quality: Double = 0.85): ByteArray? {
    val picture = UIImage.imageWithContentsOfFile(uri.path ?: return null) ?: return null
    val (width, height) = picture.size.useContents { width * picture.scale to height * picture.scale }
    val scale = minOf(1.0, longest / maxOf(width, height, 1.0))
    val box = CGRectMake(0.0, 0.0, maxOf(1.0, kotlin.math.floor(width * scale)), maxOf(1.0, kotlin.math.floor(height * scale)))
    val format = UIGraphicsImageRendererFormat.defaultFormat()
    format.scale = 1.0
    val drawn = UIGraphicsImageRenderer(box, format).imageWithActions { picture.drawInRect(box) }
    return UIImageJPEGRepresentation(drawn, quality)?.toBytes()
}
