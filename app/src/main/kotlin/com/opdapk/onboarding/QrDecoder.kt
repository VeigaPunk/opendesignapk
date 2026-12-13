package com.opdapk.onboarding

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.nio.ByteBuffer

/**
 * QR decoding for camera frames: the camera hands over the luma plane's buffer and its layout,
 * and these functions turn that into the text of a pairing code.
 *
 * Nothing here touches Android types, so the round trip from a generated QR code back to its text
 * is testable on a plain JVM.
 */

private val qrHints = mapOf(
    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    DecodeHintType.TRY_HARDER to true,
    // The gateway prints its pairing code through a terminal renderer that paints light modules in
    // the terminal's own foreground colour, so a light theme inverts the symbol's polarity. ZXing
    // consults this hint only after the normal readers have failed, so upright frames are unaffected.
    DecodeHintType.ALSO_INVERTED to true,
)

/**
 * Decodes the first luma plane of one camera frame. Row padding ([rowStride]) and interleaved
 * pixels ([pixelStride]) are respected, and the caller's buffer position is left untouched.
 */
internal fun decodeQrFrame(
    buffer: ByteBuffer,
    width: Int,
    height: Int,
    rowStride: Int,
    pixelStride: Int,
): String? {
    if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0) return null
    val luma = ByteArray(width * height)
    val source = buffer.duplicate()
    if (pixelStride == 1 && rowStride == width) {
        if (source.remaining() < luma.size) return null
        source.get(luma, 0, luma.size)
    } else {
        val row = ByteArray(rowStride)
        var offset = 0
        for (y in 0 until height) {
            val remaining = source.remaining()
            if (remaining <= 0) return null
            val toRead = minOf(rowStride, remaining)
            source.get(row, 0, toRead)
            for (x in 0 until width) {
                val index = x * pixelStride
                if (index >= toRead) break
                luma[offset + x] = row[index]
            }
            offset += width
        }
    }
    return decodeQrLuma(luma, width, height)
}

/** Decodes a tightly packed grayscale image, one byte per pixel, as a QR code. */
internal fun decodeQrLuma(luma: ByteArray, width: Int, height: Int): String? {
    if (width <= 0 || height <= 0 || luma.size < width * height) return null
    val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
    val reader = MultiFormatReader().apply { setHints(qrHints) }
    return runCatching {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    }.getOrNull()
}
