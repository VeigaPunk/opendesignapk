@file:OptIn(ExperimentalForeignApi::class)

package opd.phone

import java.io.File
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.duration
import platform.AVFoundation.naturalSize
import platform.AVFoundation.preferredTransform
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.CoreGraphics.CGRectApplyAffineTransform
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UniformTypeIdentifiers.UTType
import platform.posix.link
import platform.posix.unlink

/** What the system's decoders say about a film or a sound; a file they cannot read has none of it. Not on the main thread. */
class Recording private constructor(private val asset: AVURLAsset) {
    val seconds: Double? get() = CMTimeGetSeconds(asset.duration).takeIf { it.isFinite() && it > 0 }

    /** Width and height the way it is meant to be held. */
    val size: Pair<Int, Int>? get() {
        val track = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack ?: return null
        val (width, height) = track.naturalSize.useContents { width to height }
        return CGRectApplyAffineTransform(CGRectMake(0.0, 0.0, width, height), track.preferredTransform)
            .useContents { size.width.toInt() to size.height.toInt() }.takeIf { it.first > 0 && it.second > 0 }
    }

    /** The first picture as a JPEG, [longest] dots at most on its longer side. */
    fun still(longest: Int): ByteArray? {
        val frames = AVAssetImageGenerator(asset)
        frames.appliesPreferredTrackTransform = true
        frames.maximumSize = CGSizeMake(longest.toDouble(), longest.toDouble())
        val picture = frames.copyCGImageAtTime(CMTimeMake(0, 600), null, null) ?: return null
        return try {
            UIImageJPEGRepresentation(UIImage.imageWithCGImage(picture), 0.85)?.toBytes()
        } finally {
            CFRelease(picture)
        }
    }

    companion object {
        /** [mime] matters for a file without an ending: the system goes by the name. */
        fun <T> read(file: File, mime: String?, look: (Recording) -> T): T {
            if (typeOf(file.name) != null) return look(Recording(AVURLAsset(file.toUrl(), null)))
            val ending = mime?.let { UTType.typeWithMIMEType(it)?.preferredFilenameExtension } ?: "mp4"
            val named = File(NSTemporaryDirectory(), "${NSUUID().UUIDString}.$ending")
            if (link(file.path, named.path) != 0) file.copyTo(named)
            return try {
                look(Recording(AVURLAsset(named.toUrl(), null)))
            } finally {
                unlink(named.path)
            }
        }
    }
}
