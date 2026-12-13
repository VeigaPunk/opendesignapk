package com.opdapk.nav

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.opdapk.core.network.UploadSourceException
import com.opdapk.core.network.UriUploadSource
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val AUTHORITY = "com.opdapk.test.uri-upload-source"
private const val UNREADABLE_MESSAGE = "That file could not be read."
private const val OK_PAYLOAD = "bytes that survive the content resolver"

/**
 * Pins the contract the upload client relies on: every unreadable `content://` URI surfaces as an
 * [IOException] carrying one message, a provider that cannot report a MIME type still yields a
 * usable source, and a readable provider keeps streaming.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UriUploadSourceTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun registerProvider() {
        Robolectric.buildContentProvider(FakeProvider::class.java).create(AUTHORITY)
    }

    @Test
    fun `a denied uri becomes an io exception carrying the security failure`() {
        val thrown: Throwable = assertThrows(UploadSourceException::class.java) {
            UriUploadSource.from(context, uri("denied")).openStream()
        }

        assertEquals(UNREADABLE_MESSAGE, thrown.message)
        assertTrue("cause should be the provider's SecurityException", thrown.cause is SecurityException)
        assertTrue("OkHttp needs an IOException", thrown is IOException)
    }

    @Test
    fun `a provider that returns no file fails with the same io exception`() {
        val thrown: Throwable = assertThrows(UploadSourceException::class.java) {
            UriUploadSource.from(context, uri("nothing")).openStream()
        }

        assertEquals(UNREADABLE_MESSAGE, thrown.message)
        assertTrue("OkHttp needs an IOException", thrown is IOException)
    }

    @Test
    fun `a provider that cannot type a uri falls back to octet stream`() {
        val source = UriUploadSource.from(context, uri("typeless-throws"))

        assertEquals("application/octet-stream", source.mimeType)
    }

    @Test
    fun `a readable provider still streams its bytes`() {
        val bytes = UriUploadSource.from(context, uri("ok")).openStream().use { it.readBytes() }

        assertArrayEquals(OK_PAYLOAD.toByteArray(), bytes)
    }

    private fun uri(path: String): Uri = Uri.parse("content://$AUTHORITY/$path")
}

/**
 * Stands in for the documents provider the user picks from: each path selects one failure the
 * resolver can report, plus one healthy stream.
 */
class FakeProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = when (uri.lastPathSegment) {
        "denied" -> throw SecurityException("Permission Denial")
        "nothing" -> null
        "ok" -> readableFile()
        else -> throw FileNotFoundException(uri.toString())
    }

    override fun getType(uri: Uri): String? = when (uri.lastPathSegment) {
        "typeless-throws" -> throw IllegalStateException("provider cannot type this uri")
        "ok" -> "text/plain"
        else -> null
    }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    /** A file that already holds the payload, so the descriptor reads to EOF without a live writer. */
    private fun readableFile(): ParcelFileDescriptor {
        val file = File.createTempFile("uri-upload-source", ".bin").apply {
            writeBytes(OK_PAYLOAD.toByteArray())
            deleteOnExit()
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
