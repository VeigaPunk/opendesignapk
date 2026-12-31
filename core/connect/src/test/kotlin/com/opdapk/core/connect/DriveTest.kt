package com.opdapk.core.connect

import com.opdapk.core.connect.Services.Companion.answer
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveTest {
    private val services = Services()
    private val folder = temporaryFolder()
    private val drive = Drive(services.http) { "ya29.token-of-the-test" }
    private val files = "www.googleapis.com/drive/v3/files"
    private val upload = "www.googleapis.com/upload/drive/v3/files"

    @After fun close() {
        services.close()
        folder.deleteRecursively()
    }

    private fun media(size: Int) = Media(File(folder, "clip.mp4").apply { writeBytes(ByteArray(size) { (it * 7 % 251).toByte() }) }, "clip.mp4", "video/mp4")

    @Test fun looksThroughAFolderAndSearches() = runBlocking {
        services.on("GET $files", """{"files":[{"id":"1","name":"Brief","mimeType":"application/vnd.google-apps.document"},{"id":"2","name":"a.png","mimeType":"image/png","size":"12"},{"id":"3","name":"More","mimeType":"${Drive.FOLDER}"}],"nextPageToken":"n"}""")
        val page = drive.list()
        assertEquals("trashed = false and 'root' in parents", services.asked.last().query("q"))
        assertTrue(page.files[0].isGoogleDocument && !page.files[1].isGoogleDocument && page.files[2].isFolder && !page.files[2].isGoogleDocument)
        assertEquals(12L, page.files[1].size)
        assertEquals("n", page.next)
        drive.list("it's \\ mine", page = "n")
        val asked = services.asked.last()
        assertEquals("""trashed = false and (name contains 'it\'s \\ mine' or fullText contains 'it\'s \\ mine')""", asked.query("q"))
        assertNull("Google refuses an order for a search in the text", asked.query("orderBy"))
        assertEquals("n", asked.query("pageToken"))
    }

    @Test fun aGoogleDocumentComesDownAsMarkdown() = runBlocking {
        services.on("GET $files/1/export", "# Brief")
        services.on("GET $files/2", "bytes")
        val target = File(folder, "in")
        assertEquals("Brief.md", drive.download(DriveFile("1", "Brief", "application/vnd.google-apps.document", null, null, null), target, 100))
        assertEquals("text/markdown", services.asked.last().query("mimeType"))
        assertEquals("# Brief", target.readText())
        assertEquals("a.txt", drive.download(DriveFile("2", "a.txt", "text/plain", 5, null, null), target, 100))
        assertEquals("media", services.asked.last().query("alt"))
        assertEquals(Problem.INVALID, problemOf { drive.download(DriveFile("2", "a.txt", "text/plain", 500, null, null), target, 100) })
        assertEquals(Problem.INVALID, problemOf { drive.download(DriveFile("4", "Form", "application/vnd.google-apps.form", null, null, null), target, 100) })
    }

    @Test fun findsItsOwnFolderAgain() = runBlocking {
        var found = """{"files":[]}"""
        services.on("GET $files") { answer(200, found) }
        services.on("POST $files", """{"id":"folder-1"}""")
        assertEquals("folder-1", drive.folder("OPD Code"))
        assertEquals("OPD Code", services.asked.last().json.obj("appProperties")?.string("opd"))
        found = """{"files":[{"id":"folder-1"}]}"""
        assertEquals("folder-1", drive.folder("OPD Code"))
        assertEquals(1, services.count("POST $files"))
    }

    /** A Drive that takes an upload in pieces, and breaks the connection where [breaks] says so. */
    private fun receive(size: Int, breaks: MutableList<Int> = mutableListOf()): ByteArrayOutputStream {
        val got = ByteArrayOutputStream()
        services.on("POST $upload") { answer(200, "", "Location" to "https://www.googleapis.com/upload/drive/v3/files/session-1?upload_id=u") }
        services.on("PATCH $upload/old") { answer(200, "", "Location" to "https://www.googleapis.com/upload/drive/v3/files/session-1?upload_id=u") }
        services.on("PUT $upload/session-1") { asked ->
            val range = asked.header("Content-Range").orEmpty()
            val from = range.removePrefix("bytes ").substringBefore('-').toIntOrNull()
            if (from != null) {
                assertEquals("a piece starts where the last one ended", got.size(), from)
                got.write(asked.body.toByteArray())
            }
            when {
                from != null && breaks.remove(from) -> Services.lost()
                got.size() == size -> answer(200, """{"id":"9","name":"clip.mp4","mimeType":"video/mp4","webViewLink":"https://drive.google.com/x"}""")
                got.size() == 0 -> answer(308)
                else -> answer(308, "", "Range" to "bytes=0-${got.size() - 1}")
            }
        }
        return got
    }

    @Test fun savesALargeFileInPiecesAcrossABrokenConnection() = runTest {
        val media = media(20_000_000)
        val got = receive(20_000_000, mutableListOf(8 * 1024 * 1024))
        val seen = mutableListOf<Float>()
        val saved = drive.save(media, "folder-1") { seen += it }
        assertEquals("9", saved.id)
        assertEquals("https://drive.google.com/x", saved.link)
        assertArrayEquals(media.file.readBytes(), got.toByteArray())
        assertEquals(1f, seen.last())
        val opened = services.last("POST $upload")
        assertEquals("""{"name":"clip.mp4","parents":["folder-1"]}""", opened.text)
        assertEquals("resumable", opened.query("uploadType"))
        assertEquals("20000000", opened.header("X-Upload-Content-Length"))
    }

    @Test fun replacesAFileAndSavesAnEmptyOne() = runBlocking {
        val media = media(0)
        receive(0)
        assertEquals("9", drive.save(media, "folder-1", replace = "old").id)
        assertEquals("""{"name":"clip.mp4","trashed":false}""", services.last("PATCH $upload/old").text)
    }

    @Test fun neverSendsAFileToAnAddressOutsideGoogle() = runBlocking {
        services.on("POST $upload") { answer(200, "", "Location" to "https://googleapis.com.example.org/upload") }
        assertEquals(Problem.FAILED, problemOf { drive.save(media(10), null) })
        assertEquals(1, services.asked.size)
    }
}
