package com.opdcode.engine.files

import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorktreeTest {
    @get:Rule val temp = TemporaryFolder()
    private val main by lazy { ProjectFiles(File(temp.root, "main")) }

    private fun worktree(name: String) = ProjectFiles(File(temp.root, "$name/files")).let { Worktree(it, Versions(File(temp.root, "$name/versions"), it)) }

    private fun lines(vararg text: String) = text.joinToString("\n", postfix = "\n")

    private fun problem(work: () -> Unit): String {
        try {
            work()
        } catch (e: FileRuleException) {
            return e.message.orEmpty()
        }
        fail("it worked")
        return ""
    }

    private fun apply(old: List<String>, new: List<String>): List<String> {
        val out = mutableListOf<String>()
        var at = 0
        Lines.changes(old, new).forEach { change ->
            out += old.subList(at, change.from)
            out += new.subList(change.start, change.end)
            at = change.to
        }
        return out + old.subList(at, old.size)
    }

    @Test fun `the changes between two texts turn one into the other, whatever they are`() {
        val random = Random(7)
        repeat(400) {
            val old = List(random.nextInt(14)) { "abcd"[random.nextInt(4)].toString() }
            val new = List(random.nextInt(14)) { "abcd"[random.nextInt(4)].toString() }
            assertEquals("$old to $new", new, apply(old, new))
            val changes = Lines.changes(old, new)
            assertTrue("apart from each other", changes.zipWithNext().all { (a, b) -> b.from > a.to && b.start > a.end })
            assertEquals("one side alone merges as it is", new, Lines.merge(old, new, old, "a", "b").lines)
            assertEquals(new, Lines.merge(old, old, new, "a", "b").lines)
            assertEquals("the same on both sides is no conflict", 0, Lines.merge(old, new, new, "a", "b").conflicts)
        }
        val long = List(5_000) { "line $it" }
        val other = List(5_000) { "other $it" }
        assertEquals("texts without a common line count as one change", 1, Lines.changes(long, other).size)
        assertEquals(other, apply(long, other))
    }

    @Test fun `two threads that change different places both end up in the project`() {
        main.write("index.html", lines("<h1>Bakery</h1>", "<p>Bread</p>", "<p>Cake</p>", "<footer>2026</footer>"))
        main.write("old.css", "x")
        main.write("logo.png", byteArrayOf(0, 1, 2))
        val first = worktree("first").apply { start(main) }
        val second = worktree("second").apply { start(main) }
        first.files.write("index.html", lines("<h1>Corner Bakery</h1>", "<p>Bread</p>", "<p>Cake</p>", "<footer>2026</footer>"))
        first.files.write("css/new.css", "body{}")
        second.files.write("index.html", lines("<h1>Bakery</h1>", "<p>Bread</p>", "<p>Cake</p>", "<footer>2027</footer>", "<script></script>"))
        second.files.delete("old.css")
        assertEquals(VersionChange(listOf("css/new.css"), listOf("index.html"), emptyList()), first.changes())
        assertEquals("nothing reaches the project by itself", "x", main.readText("old.css"))

        assertEquals(listOf("css/new.css", "index.html"), first.mergeInto(main, "thread/first").changed)
        val merged = second.mergeInto(main, "thread/second")
        assertEquals(emptyList<String>(), merged.conflicts)
        assertEquals(listOf("index.html", "old.css"), merged.changed)
        assertEquals(lines("<h1>Corner Bakery</h1>", "<p>Bread</p>", "<p>Cake</p>", "<footer>2027</footer>", "<script></script>"), main.readText("index.html"))
        assertEquals(listOf("css/new.css", "index.html", "logo.png"), main.list().map { it.path })
    }

    @Test fun `the same line changed on both sides stops the merge until the thread has settled it`() {
        main.write("a.txt", lines("one", "two", "three"))
        main.write("gone.txt", "was here")
        main.write("pic.png", byteArrayOf(0, 1))
        val thread = worktree("thread").apply { start(main) }
        thread.files.write("a.txt", lines("one", "TWO", "three"))
        thread.files.write("gone.txt", "changed in the thread")
        thread.files.write("pic.png", byteArrayOf(0, 2))
        thread.files.write("b.txt", "new")
        main.write("a.txt", lines("zero", "one", "2", "three"))
        main.delete("gone.txt")
        main.write("pic.png", byteArrayOf(0, 3))

        val stopped = thread.mergeInto(main, "thread/x")
        assertEquals(listOf("a.txt", "gone.txt", "pic.png"), stopped.conflicts)
        assertFalse("nothing at all was merged", main.exists("b.txt") || main.exists("gone.txt"))
        assertEquals(lines("zero", "one", "2", "three"), main.readText("a.txt"))

        val updated = thread.updateFrom(main, "thread/x")
        assertEquals(listOf("a.txt", "gone.txt", "pic.png"), updated.conflicts)
        assertEquals(lines("zero", "one", "<<<<<<< main", "2", "=======", "TWO", ">>>>>>> thread/x", "three"), thread.files.readText("a.txt"))
        assertEquals("the thread's side stays where there are no lines to put side by side", "changed in the thread", thread.files.readText("gone.txt"))
        assertEquals(listOf("a.txt"), thread.unsettled())
        assertTrue("a.txt" in problem { thread.mergeInto(main, "thread/x") })

        thread.files.write("a.txt", lines("zero", "one", "TWO 2", "three"))
        assertEquals(emptyList<String>(), thread.mergeInto(main, "thread/x").conflicts)
        assertEquals(lines("zero", "one", "TWO 2", "three"), main.readText("a.txt"))
        assertEquals("changed in the thread", main.readText("gone.txt"))
        assertEquals(2.toByte(), main.read("pic.png")[1])
    }

    @Test fun `what both sides did alike and endings of lines are no trouble`() {
        main.write("win.txt", "a\r\nb\r\nc\r\nd\r\ne")
        val thread = worktree("thread").apply { start(main) }
        thread.files.write("win.txt", "a\r\nb\r\nc\r\nd\r\nE")
        thread.files.write("same.txt", "both")
        main.write("win.txt", "A\r\nb\r\nc\r\nd\r\ne")
        main.write("same.txt", "both")
        assertEquals(listOf("win.txt"), thread.mergeInto(main, "t").changed)
        assertEquals("A\r\nb\r\nc\r\nd\r\nE", main.readText("win.txt"))
    }

    @Test fun `a merge that cannot fit changes nothing`() {
        main.write("menu", "a file")
        val thread = worktree("thread").apply { start(main) }
        thread.files.delete("menu")
        thread.files.write("menu/cakes.txt", "a folder now")
        main.write("other.txt", "x")
        assertEquals(listOf("menu", "menu/cakes.txt"), thread.mergeInto(main, "t").changed)
        assertEquals("a folder now", main.readText("menu/cakes.txt"))

        val small = ProjectFiles(File(temp.root, "small"), FileLimits(count = 2))
        small.write("one.txt", "1")
        val full = worktree("full").apply { start(small) }
        full.files.write("two.txt", "2")
        full.files.write("three.txt", "3")
        assertTrue("2 files" in problem { full.mergeInto(small, "t") })
        assertEquals(listOf("one.txt"), small.list().map { it.path })
    }

    @Test fun `the start of a branch outlives the versions and goes with the worktree`() {
        main.write("a.txt", "start")
        val files = ProjectFiles(File(temp.root, "kept/files"))
        val thread = Worktree(files, Versions(File(temp.root, "kept/versions"), files, keep = 2))
        assertFalse(thread.exists)
        thread.start(main)
        repeat(5) {
            files.write("a.txt", "step $it")
            thread.versions.save("Step $it", time = it.toLong())
        }
        assertEquals(2, thread.versions.list().size)
        val diff = thread.diff().single()
        assertEquals(listOf("start", "step 4"), diff.lines!!.map { it.text })
        val before = thread.fingerprint()
        files.write("b.txt", "more")
        assertTrue(before != thread.fingerprint())
        files.delete("b.txt")
        assertEquals(before, thread.fingerprint())
        thread.remove()
        assertFalse(thread.exists)
        assertTrue(files.list().isEmpty() && thread.versions.list().isEmpty())
    }

    @Test fun `a review shows each change with the lines around it`() {
        main.write("long.txt", List(30) { "line ${it + 1}" }.joinToString("\n", postfix = "\n"))
        main.write("gone.txt", "bye\n")
        main.write("pic.png", byteArrayOf(0))
        val thread = worktree("thread").apply { start(main) }
        thread.files.write("long.txt", List(30) { if (it == 14) "changed" else "line ${it + 1}" }.joinToString("\n", postfix = "\n"))
        thread.files.delete("gone.txt")
        thread.files.write("pic.png", byteArrayOf(0, 0))
        val diff = thread.diff(around = 1).associateBy { it.path }
        assertEquals(setOf("gone.txt", "long.txt", "pic.png"), diff.keys)
        assertNull(diff.getValue("pic.png").lines)
        assertEquals(FileDiff.Kind.REMOVED, diff.getValue("gone.txt").kind)
        val long = diff.getValue("long.txt")
        assertEquals(1 to 1, long.added to long.removed)
        assertEquals(
            listOf(DiffLine.Kind.GAP, DiffLine.Kind.SAME, DiffLine.Kind.REMOVED, DiffLine.Kind.ADDED, DiffLine.Kind.SAME, DiffLine.Kind.GAP), long.lines!!.map { it.kind },
        )
        assertEquals(listOf(0, 14, 15, 15, 16, 0), long.lines!!.map { it.number })
    }
}
