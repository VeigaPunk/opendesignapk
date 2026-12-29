package com.opdapk.core.network.cloud

import android.graphics.BitmapFactory
import java.io.File
import opd.phone.Recording

/** [MediaInspector] over the system's decoders. A file they cannot read is stored without facts. */
class PhoneMediaInspector : MediaInspector {
    override fun facts(file: File, mime: String): MediaFacts {
        if (mime.startsWith("image/")) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            return MediaFacts(bounds.outWidth.takeIf { it > 0 }, bounds.outHeight.takeIf { it > 0 })
        }
        return Recording.read(file, mime) { MediaFacts(it.size?.first, it.size?.second, it.seconds) }
    }

    override fun still(file: File, mime: String, target: File): Boolean {
        val frame = Recording.read(file, mime) { it.still(640) } ?: return false
        target.writeBytes(frame)
        return true
    }
}
