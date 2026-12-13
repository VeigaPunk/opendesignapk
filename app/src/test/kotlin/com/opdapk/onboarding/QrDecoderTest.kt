package com.opdapk.onboarding

import com.google.zxing.BarcodeFormat
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import javax.imageio.ImageIO

private const val PAIRING_QR = "/pairing-qr.png"

/**
 * Round trip: a generated QR code becomes a luma plane, and the decoder that runs on camera frames
 * must read the original text back. No Android class is involved, so this runs on a plain JVM.
 */
class QrDecoderTest {

    /** A fixture image flattened to one byte per pixel, plus the dimensions it was read at. */
    private class Fixture(val pixels: ByteArray, val width: Int, val height: Int)

    private val pairingLink =
        "opdapk://pair?url=https%3A%2F%2Fstudio.local%3A8790&code=12345678&fp=none"

    private fun fixtureImage(): Fixture {
        val stream = javaClass.getResourceAsStream(PAIRING_QR)
        assertNotNull("test fixture $PAIRING_QR is missing from src/test/resources", stream)
        val image = requireNotNull(ImageIO.read(stream)) { "test fixture $PAIRING_QR is not a readable PNG" }
        val raster = image.raster
        val pixels = ByteArray(image.width * image.height) { index ->
            val sample = raster.getSample(index % image.width, index / image.width, 0)
            if (sample == 0) 0x00 else 0xFF.toByte()
        }
        return Fixture(pixels, image.width, image.height)
    }

    private fun qr(size: Int = 360, text: String = pairingLink): BitMatrix =
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)

    private fun lumaOf(matrix: BitMatrix): ByteArray =
        ByteArray(matrix.width * matrix.height) { index ->
            if (matrix.get(index % matrix.width, index / matrix.width)) 0x00 else 0xFF.toByte()
        }

    @Test
    fun `decodes a generated qr code`() {
        val matrix = qr()
        val decoded = decodeQrLuma(lumaOf(matrix), matrix.width, matrix.height)
        assertEquals(pairingLink, decoded)
    }

    @Test
    fun `decodes a generated qr code other than the pairing link`() {
        val text = "opdapk://pair?url=http%3A%2F%2F127.0.0.1%3A8790&code=00000042&fp=none"
        val matrix = qr(text = text)
        assertEquals(text, decodeQrLuma(lumaOf(matrix), matrix.width, matrix.height))
    }

    @Test
    fun `decodes a frame whose rows carry stride padding`() {
        val matrix = qr()
        val width = matrix.width
        val height = matrix.height
        val rowStride = width + 7
        val buffer = ByteBuffer.allocate(rowStride * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                buffer.put(y * rowStride + x, if (matrix.get(x, y)) 0x00 else 0xFF.toByte())
            }
        }
        assertEquals(
            pairingLink,
            decodeQrFrame(buffer, width, height, rowStride, pixelStride = 1),
        )
        // The decoder must not consume the caller's buffer.
        assertEquals(0, buffer.position())
        assertEquals(rowStride * height, buffer.remaining())
    }

    @Test
    fun `decodes a frame with two-byte pixels`() {
        val matrix = qr()
        val width = matrix.width
        val height = matrix.height
        val pixelStride = 2
        val rowStride = width * pixelStride
        val buffer = ByteBuffer.allocate(rowStride * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val at = y * rowStride + x * pixelStride
                buffer.put(at, if (matrix.get(x, y)) 0x00 else 0xFF.toByte())
                buffer.put(at + 1, 0x80.toByte())
            }
        }
        assertEquals(
            pairingLink,
            decodeQrFrame(buffer, width, height, rowStride, pixelStride),
        )
    }

    @Test
    fun `decodes the gateway's segno fixture`() {
        val fixture = fixtureImage()
        assertEquals(
            pairingLink,
            decodeQrLuma(fixture.pixels, fixture.width, fixture.height),
        )
    }

    @Test
    fun `decodes an inverted frame`() {
        val fixture = fixtureImage()
        // A light terminal theme prints light modules dark and dark modules light; without
        // DecodeHintType.ALSO_INVERTED this polarity decodes to null.
        val inverted = ByteArray(fixture.pixels.size) { index ->
            (0xFF - (fixture.pixels[index].toInt() and 0xFF)).toByte()
        }
        assertEquals(
            pairingLink,
            decodeQrLuma(inverted, fixture.width, fixture.height),
        )
    }

    @Test
    fun `returns null when the frame holds no qr code`() {
        val noise = ByteArray(320 * 320) { (it % 251).toByte() }
        assertNull(decodeQrLuma(noise, 320, 320))
    }

    @Test
    fun `returns null for impossible dimensions`() {
        assertNull(decodeQrLuma(ByteArray(0), 0, 0))
        assertNull(decodeQrLuma(ByteArray(4), 2, 2 + 1))
        assertNull(decodeQrFrame(ByteBuffer.allocate(4), 2, 2, rowStride = 0, pixelStride = 1))
        assertNull(decodeQrFrame(ByteBuffer.allocate(4), 2, 2, rowStride = 2, pixelStride = 0))
    }

    @Test
    fun `returns null when a frame is shorter than its declared size`() {
        val matrix = qr()
        val luma = lumaOf(matrix)
        assertNull(decodeQrLuma(luma, matrix.width + 10, matrix.height))
        assertNull(
            decodeQrFrame(
                ByteBuffer.wrap(luma, 0, luma.size / 2),
                matrix.width,
                matrix.height,
                matrix.width,
                pixelStride = 1,
            ),
        )
    }
}
