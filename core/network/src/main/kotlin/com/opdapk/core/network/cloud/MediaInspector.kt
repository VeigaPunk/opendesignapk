package com.opdapk.core.network.cloud

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import java.io.File

data class MediaFacts(val width: Int? = null, val height: Int? = null, val durationSec: Double? = null)

/** What the phone can tell about a finished file. A seam, because it needs Android's decoders. */
interface MediaInspector {
    fun facts(file: File, mime: String): MediaFacts

    /** Writes a still of a video to [target]; false when there is none to take. */
    fun still(file: File, mime: String, target: File): Boolean

    /** Knows nothing: dimensions stay empty instead of guessed. */
    object None : MediaInspector {
        override fun facts(file: File, mime: String) = MediaFacts()
        override fun still(file: File, mime: String, target: File) = false
    }
}

/** [MediaInspector] over the platform decoders. A file they cannot read is stored without facts. */
class AndroidMediaInspector : MediaInspector {

    override fun facts(file: File, mime: String): MediaFacts = when {
        mime.startsWith("image/") -> {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            MediaFacts(bounds.outWidth.takeIf { it > 0 }, bounds.outHeight.takeIf { it > 0 })
        }
        else -> reading(file) { retriever ->
            fun number(key: Int) = retriever.extractMetadata(key)?.toLongOrNull()?.takeIf { it > 0 }
            val turned = (number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0L) % 180L != 0L
            val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt()
            val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt()
            MediaFacts(
                width = if (turned) height else width,
                height = if (turned) width else height,
                durationSec = number(MediaMetadataRetriever.METADATA_KEY_DURATION)?.let { it / 1000.0 },
            )
        } ?: MediaFacts()
    }

    override fun still(file: File, mime: String, target: File): Boolean = reading(file) { retriever ->
        val frame = retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, STILL_PX, STILL_PX)
            ?: return@reading false
        target.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    } ?: false

    private fun <T> reading(file: File, block: (MediaMetadataRetriever) -> T): T? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.path)
            block(retriever)
        } catch (e: RuntimeException) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private companion object {
        const val STILL_PX = 640
    }
}
