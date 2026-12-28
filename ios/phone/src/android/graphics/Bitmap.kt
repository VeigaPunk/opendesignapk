package android.graphics

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

class Bitmap internal constructor(val image: Image) {
    val width: Int get() = image.width
    val height: Int get() = image.height
    val byteCount: Int get() = width * height * 4

    enum class CompressFormat { JPEG, PNG, WEBP_LOSSY }

    fun compress(format: CompressFormat, quality: Int, out: OutputStream): Boolean {
        val kind = when (format) {
            CompressFormat.JPEG -> EncodedImageFormat.JPEG
            CompressFormat.PNG -> EncodedImageFormat.PNG
            CompressFormat.WEBP_LOSSY -> EncodedImageFormat.WEBP
        }
        out.write((image.encodeToData(kind, quality) ?: return false).bytes)
        return true
    }

    internal fun scaled(width: Int, height: Int): Bitmap {
        val surface = Surface.makeRasterN32Premul(maxOf(width, 1), maxOf(height, 1))
        surface.canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(surface.width.toFloat(), surface.height.toFloat()), SamplingMode.LINEAR, null, true)
        return Bitmap(surface.makeImageSnapshot())
    }

    /** True when every sixth dot in both directions has the same colour. */
    fun isFlat(): Boolean {
        val dots = org.jetbrains.skia.Bitmap.makeFromImage(image)
        val first = dots.getColor(0, 0)
        for (y in 0 until height step 6) for (x in 0 until width step 6) if (dots.getColor(x, y) != first) return false
        return true
    }
}

object BitmapFactory {
    class Options {
        var inSampleSize = 1
        var inJustDecodeBounds = false
        var outWidth = -1
        var outHeight = -1
        var outMimeType: String? = null
    }

    fun decodeByteArray(bytes: ByteArray, offset: Int, length: Int, options: Options? = null): Bitmap? {
        val all = if (offset == 0 && length == bytes.size) bytes else bytes.copyOfRange(offset, offset + length)
        val image = try {
            Image.makeFromEncoded(all)
        } catch (e: IllegalArgumentException) {
            return null
        }
        options?.outWidth = image.width
        options?.outHeight = image.height
        if (options?.inJustDecodeBounds == true) return null
        val sample = maxOf(options?.inSampleSize ?: 1, 1)
        return Bitmap(image).let { if (sample == 1) it else it.scaled(it.width / sample, it.height / sample) }
    }

    fun decodeStream(input: InputStream): Bitmap? = input.readBytes().let { decodeByteArray(it, 0, it.size) }
    fun decodeFile(path: String, options: Options? = null): Bitmap? = File(path).takeIf { it.isFile }?.readBytes()?.let { decodeByteArray(it, 0, it.size, options) }
}

object Color {
    const val TRANSPARENT = 0

    fun parseColor(text: String): Int {
        val digits = text.removePrefix("#")
        require(text.startsWith("#") && (digits.length == 6 || digits.length == 8)) { "Unknown color" }
        val value = digits.toLong(16)
        return (if (digits.length == 6) value or 0xFF000000 else value).toInt()
    }
}
