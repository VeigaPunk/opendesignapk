package com.opdapk.nav

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Intake contract for shares arriving from other apps: media is merged from ClipData and the
 * `EXTRA_STREAM` shapes Android senders use, de-duplicated, restricted to `content://` uris and
 * capped at ten; text sends fall back to a URL.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LaunchRequestTest {

    private fun uri(number: Int): Uri = Uri.parse("content://media/external/images/media/$number")

    private fun multiple(vararg uris: Uri, mimeType: String? = "image/*"): Intent =
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mimeType
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(*uris))
        }

    private fun single(stream: Uri, mimeType: String?): Intent =
        Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, stream)
        }

    @Test
    fun `merges clip data items in order`() {
        val first = uri(1)
        val second = uri(2)
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            clipData = ClipData.newRawUri("shared", first).apply { addItem(ClipData.Item(second)) }
        }
        assertEquals(
            LaunchRequest.SharedMedia(listOf(first, second), "image/*"),
            LaunchRequest.from(intent),
        )
    }

    @Test
    fun `reads a parcelable array list of streams`() {
        val first = uri(1)
        val second = uri(2)
        assertEquals(
            LaunchRequest.SharedMedia(listOf(first, second), "image/*"),
            LaunchRequest.from(multiple(first, second)),
        )
    }

    @Test
    fun `merges clip data with stream extras without duplicating`() {
        val first = uri(1)
        val second = uri(2)
        val intent = multiple(first, second).apply {
            clipData = ClipData.newRawUri("shared", first)
        }
        assertEquals(
            LaunchRequest.SharedMedia(listOf(first, second), "image/*"),
            LaunchRequest.from(intent),
        )
    }

    @Test
    fun `reads a single uri stream extra for send multiple`() {
        val stream = uri(3)
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, stream)
        }
        assertEquals(
            LaunchRequest.SharedMedia(listOf(stream), "image/jpeg"),
            LaunchRequest.from(intent),
        )
    }

    @Test
    fun `reads a string array stream extra`() {
        val first = uri(1)
        val second = uri(2)
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, arrayOf(first.toString(), second.toString()))
        }
        assertEquals(
            LaunchRequest.SharedMedia(listOf(first, second), "image/*"),
            LaunchRequest.from(intent),
        )
    }

    @Test
    fun `reads a string array list stream extra`() {
        val first = uri(1)
        val second = uri(2)
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putStringArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(first.toString(), second.toString()))
        }
        assertEquals(
            LaunchRequest.SharedMedia(listOf(first, second), "image/*"),
            LaunchRequest.from(intent),
        )
    }

    @Test
    fun `caps at ten distinct items after deduplication`() {
        val shared = listOf(1, 2, 3, 4, 5, 2, 6, 7, 8, 9, 10, 11).map(::uri)
        assertEquals(
            LaunchRequest.SharedMedia((1..10).map(::uri), "image/*"),
            LaunchRequest.from(multiple(*shared.toTypedArray())),
        )
    }

    @Test
    fun `drops file uris and returns null when only file uris remain`() {
        val file = Uri.parse("file:///sdcard/Download/photo.jpg")
        val image = uri(1)
        val intent = multiple(image, file).apply {
            clipData = ClipData.newRawUri("shared", file)
        }
        assertEquals(
            LaunchRequest.SharedMedia(listOf(image), "image/*"),
            LaunchRequest.from(intent),
        )
        assertNull(LaunchRequest.from(multiple(file)))
    }

    @Test
    fun `drops string extras that are not content uris`() {
        val image = uri(2)
        val link = "https://example.com/photo.png"
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putStringArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(link, image.toString()))
        }
        assertEquals(
            LaunchRequest.SharedMedia(listOf(image), "image/*"),
            LaunchRequest.from(intent),
        )
        val linkOnly = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, link)
        }
        assertNull(LaunchRequest.from(linkOnly))
    }

    @Test
    fun `returns shared media for a single content stream`() {
        val stream = uri(4)
        assertEquals(
            LaunchRequest.SharedMedia(listOf(stream), "image/png"),
            LaunchRequest.from(single(stream, "image/png")),
        )
    }

    @Test
    fun `returns a shared link for a text send with a url`() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Save this design: https://studio.local/d/42")
            putExtra(Intent.EXTRA_SUBJECT, "Design link")
        }
        assertEquals(
            LaunchRequest.SharedLink("https://studio.local/d/42", "Design link"),
            LaunchRequest.from(intent),
        )
    }

    @Test
    fun `returns null for send multiple without streams`() {
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
        }
        assertNull(LaunchRequest.from(intent))
    }

    @Test
    fun `keeps a uri stream next to a text clip item`() {
        val stream = uri(5)
        val intent = multiple(stream).apply {
            clipData = ClipData.newPlainText("shared", "caption")
        }
        assertEquals(
            LaunchRequest.SharedMedia(listOf(stream), "image/*"),
            LaunchRequest.from(intent),
        )
    }
}
