package com.opdcode.engine.files

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectFilesTest {
    @get:Rule val temp = TemporaryFolder()

    private val root by lazy { File(temp.root, "files") }
    private val files by lazy { ProjectFiles(root) }
    private val versions by lazy { Versions(File(temp.root, "versions"), files) }

    private fun refused(block: () -> Unit) = assertThrows(FileRuleException::class.java) { block() }.message.orEmpty()

    @Test fun `names that leave the project are refused`() {
        File(temp.root, "secret.txt").writeText("key")
        listOf("../secret.txt", "a/../../secret.txt", "/etc/passwd", "C:\\x", "..\\secret.txt", "a\u0000.txt", "", " ", "./", "a/./..", "x:y", "a\nb")
            .forEach { path -> refused { files.write(path, "x") } }
        assertEquals("key", File(temp.root, "secret.txt").readText())
        assertEquals("css/a.css", ProjectPath.normalise("./css//a.css"))
        assertEquals("css/a.css", ProjectPath.normalise("css\\a.css"))
    }

    @Test fun `links cannot lead outside`() {
        val outside = temp.newFolder("outside")
        File(outside, "secret.txt").writeText("key")
        files.write("index.html", "hi")
        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "one.txt").toPath(), File(outside, "secret.txt").toPath())
        refused { files.readText("link/secret.txt") }
        refused { files.readText("one.txt") }
        refused { files.write("link/new.txt", "x") }
        assertNull(files.find("one.txt"))
        assertEquals("links are not listed or exported", listOf("index.html"), files.list().map { it.path })
    }

    @Test fun `limits hold and leave no half-written file`() {
        val small = ProjectFiles(temp.newFolder("small"), FileLimits(file = 10, project = 25, count = 3))
        small.write("a", "0123456789")
        assertTrue("larger" in refused { small.write("b", "0123456789x") })
        assertTrue("larger" in refused { small.write("b", ByteArrayInputStream(ByteArray(100))) })
        small.write("b", "0123456789")
        assertTrue("MB" in refused { small.write("c", "0123456789") })
        small.write("c", "1")
        assertTrue("3 files" in refused { small.write("d", "1") })
        small.write("a", "replacing stays allowed".take(10))
        assertEquals(listOf("a", "b", "c"), small.list().map { it.path })
    }

    @Test fun `folders come first and empty ones go away`() {
        listOf("index.html", "js/app.js", "css/site.css", "about.html").forEach { files.write(it, "x") }
        assertEquals(listOf("css/site.css", "js/app.js", "about.html", "index.html"), files.list().map { it.path })
        files.rename("js/app.js", "scripts/main.js")
        assertFalse(File(root, "js").exists())
        assertTrue("already exists" in refused { files.rename("index.html", "about.html") })
        assertTrue("Did you mean css/site.css" in refused { files.readText("site.css") })
        assertTrue("already a file" in refused { files.write("index.html/x.txt", "x") })
    }

    @Test fun `versions undo and lose nothing`() {
        files.write("index.html", "one")
        val first = versions.save("First")!!
        assertNull("nothing changed", versions.save("Again"))
        files.write("index.html", "two")
        files.write("extra.css", "x")
        val second = versions.save("Second")!!
        assertEquals(VersionChange(listOf("extra.css"), listOf("index.html"), emptyList()), versions.changes(second))
        files.write("index.html", "by hand")

        versions.restore(first.id)
        assertEquals("one", files.readText("index.html"))
        assertFalse(files.exists("extra.css"))
        assertEquals(listOf("First", "Second", "Before going back", "Back to: First"), versions.list().map { it.label })
        versions.restore(versions.list()[2].id)
        assertEquals("the hand edit survived the undo", "by hand", files.readText("index.html"))

        versions.restore(versions.before(first.id))
        assertTrue("undoing the first build empties the project", files.list().isEmpty())
    }

    @Test fun `old versions and their content are dropped`() {
        val few = Versions(File(temp.root, "few"), files, keep = 2)
        listOf("1", "2", "3").forEach {
            files.write("a.txt", it)
            few.save(it)
        }
        assertEquals(listOf("2", "3"), few.list().map { it.label })
        assertEquals(2, File(temp.root, "few/content").list()!!.size)
    }

    @Test fun `a missing version index reads as empty`() {
        assertTrue(versions.list().isEmpty())
        assertFalse(File(temp.root, "versions/versions.json.unreadable").exists())
    }

    @Test fun `an unreadable version index is kept and copied while saving goes on`() {
        files.write("a.txt", "one")
        versions.save("First")
        files.write("a.txt", "two")
        versions.save("Second")

        val index = File(temp.root, "versions/versions.json")
        val whole = index.readText()
        index.writeText("[{\"id\":")
        assertTrue("versions.json.unreadable" in refused { versions.list() })
        assertEquals("left in place", "[{\"id\":", index.readText())
        assertEquals("copied aside", "[{\"id\":", File(temp.root, "versions/versions.json.unreadable").readText())

        files.write("a.txt", "three")
        assertEquals("Third", versions.save("Third")?.label)
        assertEquals(listOf("Third"), versions.list().map { it.label })
        assertEquals("three", files.readText("a.txt"))
        assertEquals("old blobs kept on the healing save", 3, File(temp.root, "versions/content").list()!!.size)
        assertTrue("the chat's old versions are not mixed up", "no longer stored" in refused { versions.before(2) })
        assertTrue("no longer stored" in refused { versions.before(versions.list().single().id) })

        // A list cut off at its end still names the content of its versions, and later saves keep it.
        index.writeText(whole.dropLast(2))
        files.write("a.txt", "four")
        versions.save("Fourth")
        files.write("a.txt", "five")
        versions.save("Fifth")
        val kept = File(temp.root, "versions/content").list()!!.toSet()
        assertTrue(Regex("[0-9a-f]{64}").findAll(whole).all { it.value in kept })
    }

    @Test fun `a project survives export and import`() {
        val picture = ByteArray(5_000) { it.toByte() }
        files.write("index.html", "<h1>Grüße</h1>")
        files.write("img/ü.png", picture)
        val zip = ByteArrayOutputStream().also { ProjectZip.export(files, it) }.toByteArray()
        val copy = ProjectFiles(temp.newFolder("copy"))
        assertEquals(2, ProjectZip.import(ByteArrayInputStream(zip), copy).imported)
        assertEquals("<h1>Grüße</h1>", copy.readText("index.html"))
        assertArrayEquals(picture, copy.read("img/ü.png"))
    }

    private fun zip(vararg entries: Pair<String, ByteArray>) = ByteArrayInputStream(
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                entries.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }.toByteArray(),
    )

    @Test fun `a hostile zip cannot write outside`() {
        val result = ProjectZip.import(zip("../evil.txt" to byteArrayOf(1), "/abs.txt" to byteArrayOf(1), "ok/../../x" to byteArrayOf(1), "index.html" to byteArrayOf(1)), files)
        assertEquals(1, result.imported)
        assertEquals(3, result.skipped.size)
        assertEquals(listOf("files"), temp.root.list()!!.toList())
    }

    @Test fun `a zipped folder is unwrapped and clutter ignored`() {
        ProjectZip.import(zip("site/index.html" to byteArrayOf(1), "site/css/a.css" to byteArrayOf(1), "__MACOSX/._x" to byteArrayOf(1), "site/.git/config" to byteArrayOf(1)), files)
        assertEquals(listOf("css/a.css", "index.html"), files.list().map { it.path })
    }

    @Test fun `a zip bomb stops at the limit and changes nothing`() {
        val small = ProjectFiles(temp.newFolder("bomb"), FileLimits(file = 100_000, project = 150_000, count = 5))
        refused { ProjectZip.import(zip("a" to ByteArray(200_000)), small) }
        refused { ProjectZip.import(zip("a" to ByteArray(90_000), "b" to ByteArray(90_000)), small) }
        refused { ProjectZip.import(zip(*Array(6) { "f$it" to ByteArray(1) }), small) }
        refused { ProjectZip.import(ByteArrayInputStream("not a zip".toByteArray()), small) }
        assertTrue(small.list().isEmpty())
        assertTrue("no temporary unpack folder is left behind", temp.root.list()!!.none { it.startsWith(".opd-import-") })
    }

    @Test fun `large entries stream into the project without leaving a temporary folder`() {
        val small = ProjectFiles(temp.newFolder("stream"), FileLimits(file = 200_000, project = 500_000, count = 10))
        val result = ProjectZip.import(
            zip("top/a.bin" to ByteArray(150_000) { 1 }, "top/sub/b.bin" to ByteArray(150_000) { 2 }), small,
        )
        assertEquals(2, result.imported)
        assertEquals(150_000L, small.find("a.bin")!!.length())
        assertEquals(150_000L, small.find("sub/b.bin")!!.length())
        assertTrue(temp.root.list()!!.none { it.startsWith(".opd-import-") })
    }
}
