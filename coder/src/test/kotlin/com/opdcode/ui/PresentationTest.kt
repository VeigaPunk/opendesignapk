package com.opdcode.ui

import com.opdcode.data.ApiKey
import com.opdcode.data.ModelList
import com.opdcode.data.ModelRef
import com.opdcode.data.Settings
import com.opdcode.data.StoredModels
import com.opdcode.engine.agent.CallRecord
import com.opdcode.engine.agent.ChatLog
import com.opdcode.engine.agent.ImageRef
import com.opdcode.engine.agent.Turn
import com.opdcode.engine.net.ApiError
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.explain
import com.opdcode.engine.protocol.TokenUsage
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.provider.Protocol
import com.opdcode.ui.common.CodeColors
import com.opdcode.ui.common.Highlighter
import com.opdcode.ui.common.TokenKind
import com.opdcode.ui.common.dollars
import com.opdcode.ui.common.highlightedLines
import com.opdcode.ui.common.shortCount
import com.opdcode.ui.models.PickerRow
import com.opdcode.ui.models.facts
import com.opdcode.ui.models.pickerRowKey
import com.opdcode.ui.models.pickerRows
import com.opdcode.ui.projects.another
import com.opdcode.ui.workspace.ChatItem
import com.opdcode.ui.workspace.chatItems
import com.opdcode.ui.workspace.copyable
import com.opdcode.ui.workspace.transcript
import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresentationTest {
    private fun call(id: String, result: String? = "ok") = CallRecord(id, "write_file", "{}", result, summary = "Wrote $id")
    private fun usage(input: Long, output: Long) = TokenUsage(input = input, output = output)

    @Test fun `the chat groups steps and adds up one request`() {
        val log = ChatLog(listOf(
            Turn.User(1, 0, "Build"),
            Turn.Assistant(2, 0, "On it", calls = listOf(call("a"), call("b")), usage = usage(100, 10), costUsd = 0.1),
            Turn.Assistant(3, 0, "", calls = listOf(call("c")), usage = usage(200, 20), costUsd = 0.2),
            Turn.User(4, 0, "[note]", automatic = true),
            Turn.Assistant(5, 0, "Done", usage = usage(300, 30), costUsd = 0.3, modelName = "M", version = 7),
            Turn.User(6, 0, "More"),
            Turn.Assistant(7, 0, "Next", usage = usage(1, 1)),
        ))
        val items = chatItems(log, running = false)
        assertEquals(listOf("Said", "Answer", "Steps", "Answer", "Summary", "Said", "Answer", "Summary"), items.map { it::class.simpleName })
        assertEquals(3, (items[2] as ChatItem.Steps).calls.size)
        val sum = items[4] as ChatItem.Summary
        assertEquals(600L to 60L, sum.input to sum.output)
        assertEquals(0.6, sum.costUsd!!, 1e-9)
        assertTrue(sum.undoable && sum.turnId == 5L)
        assertNull("no price known, none shown", (items.last() as ChatItem.Summary).costUsd)
        assertFalse("no total while it is still adding up", chatItems(log, running = true).last() is ChatItem.Summary)
        assertEquals("keys are unique", items.size, items.map { it.key }.toSet().size)
    }

    @Test fun `threads and subagents show where they were started and what they used`() {
        val started = CallRecord("s", "start_thread", """{"title":"Sell jam","task":"x"}""", "Started", summary = "Started", thread = "t1")
        val helped = CallRecord("h", "run_subagents", "{}", "done", summary = "Worked with 2 subagents", usage = usage(1000, 100), costUsd = 1.0)
        val log = ChatLog(listOf(
            Turn.User(1, 0, "Build"),
            Turn.Assistant(2, 0, "", calls = listOf(helped, started), usage = usage(100, 10), costUsd = 0.5),
            Turn.Assistant(3, 0, "Started it", usage = usage(100, 10), costUsd = 0.5),
            Turn.User(4, 0, "[Thread t1 “Sell jam” is done. No files were changed.]\nJam is in.", automatic = true, sender = "t1"),
            Turn.Assistant(5, 0, "It is done", usage = usage(1, 1)),
        ))
        val items = chatItems(log, running = false)
        assertEquals(listOf("Said", "Steps", "Started", "Answer", "Summary", "Told", "Answer", "Summary"), items.map { it::class.simpleName })
        assertEquals("t1" to "Sell jam", (items[2] as ChatItem.Started).let { it.thread to it.title })
        val sum = items[4] as ChatItem.Summary
        assertEquals("the subagents count too", 1200L to 120L, sum.input to sum.output)
        assertEquals(2.0, sum.costUsd!!, 1e-9)
        assertFalse("work is going on elsewhere", sum.unchanged)
        assertFalse("an answer to a report claims no change here", (items.last() as ChatItem.Summary).unchanged)
        assertEquals("keys are unique", items.size, items.map { it.key }.toSet().size)
    }

    @Test fun `a copied chat says who wrote what and leaves out what it cost`() {
        val asked = CallRecord("q", "ask_user", "{\"question\":\"Which colour?\"}", "The person answered: Blue", summary = "You answered: Blue")
        val broken = CallRecord("b", "edit_file", "{}", "No such file.\nMore about it", failed = true, summary = "Could not edit a.css")
        val log = ChatLog(listOf(
            Turn.User(1, 0, "Build", images = listOf(ImageRef("p", "image/jpeg"))),
            Turn.Assistant(2, 0, "On it", reasoning = "secret thoughts", calls = listOf(call("a"), asked, broken), usage = usage(100, 10), costUsd = 0.1),
            Turn.User(3, 0, "[note]", automatic = true),
            Turn.Assistant(4, 0, "**Done**\n\n- one", usage = usage(300, 30), modelName = "M", version = 7),
            Turn.User(5, 0, "More"),
        ))
        val parts = chatItems(log, running = false).copyable()
        assertEquals(
            "**You**\n\n[1 picture]\n\nBuild\n\n**OPD Code**\n\nOn it\n\n- Wrote a\n- Which colour? You answered: Blue\n- Could not edit a.css: No such file.\n\n" +
                "**Done**\n\n- one\n\n**You**\n\nMore",
            transcript(parts),
        )
        assertEquals("one part is only its own words", "More", transcript(parts.takeLast(1)))
    }

    @Test fun `an answer that changed nothing is marked, whatever it claims`() {
        fun unchanged(vararg calls: CallRecord, version: Long? = null, stopped: Boolean = false, open: Boolean = false): Boolean {
            val answer = Turn.Assistant(2, 0, "I drew the harbour.", calls = calls.toList(), usage = usage(1, 1), version = version, stopped = stopped)
            return (chatItems(ChatLog(listOf(Turn.User(1, 0, "Draw"), answer), open = open), running = false).last() as ChatItem.Summary).unchanged
        }
        assertTrue(unchanged())
        assertTrue("reading and failing change nothing", unchanged(call("a").copy(name = "read_file"), call("b").copy(failed = true)))
        assertFalse(unchanged(call("a"), version = 3))
        assertFalse("undone later, but it did change files", unchanged(call("a")))
        assertFalse("a program may have written files", unchanged(call("a").copy(name = "run_code", failed = true)))
        assertFalse("stopped", unchanged(stopped = true))
        assertFalse("paused", unchanged(open = true))
    }

    @Test fun `the picker puts favourites first, searches every word and hides keys that are off`() {
        fun key(id: String, label: String, enabled: Boolean = true) = ApiKey(id, "openai", label, Protocol.RESPONSES, "https://a.example", enabled = enabled)
        fun list(vararg ids: String) = ModelList(StoredModels(fetched = ids.map { ModelInfo(it) }))
        val keys = listOf(key("1", "Work"), key("2", "Home"), key("3", "Off", enabled = false))
        val lists = mapOf("1" to list("gpt-big", "gpt-small"), "2" to list("gpt-big"), "3" to list("gpt-hidden"))
        val settings = Settings(favourites = listOf(ModelRef("2", "gpt-big"), ModelRef("3", "gpt-hidden")), recents = listOf(ModelRef("1", "gpt-small")))
        val rows = pickerRows(keys, lists, settings, "", null)
        assertEquals(listOf("Favourites", "Recent", "Work", "Home"), rows.filterIsInstance<PickerRow.Title>().map { it.text })
        assertTrue(rows.filterIsInstance<PickerRow.Model>().none { it.ref.keyId == "3" })
        val found = pickerRows(keys, lists, settings, "big WORK", null).filterIsInstance<PickerRow.Model>()
        assertEquals(listOf(ModelRef("1", "gpt-big")), found.map { it.ref })
        assertEquals(setOf("2"), pickerRows(keys, lists, settings, "", "2").filterIsInstance<PickerRow.Model>().map { it.ref.keyId }.toSet())
    }

    @Test fun `picker rows have unique keys even when key names repeat or name a built-in section`() {
        fun key(id: String, label: String) = ApiKey(id, "openai", label, Protocol.RESPONSES, "https://a.example")
        fun list(vararg ids: String) = ModelList(StoredModels(fetched = ids.map { ModelInfo(it) }))
        val keys = listOf(key("1", "Work"), key("2", "Work"), key("3", "Favourites"))
        val lists = mapOf("1" to list("m1"), "2" to list("m1"), "3" to list("m3"))
        val settings = Settings(favourites = listOf(ModelRef("1", "m1")), recents = listOf(ModelRef("2", "m1")))
        val rows = pickerRows(keys, lists, settings, "", null)
        assertEquals(rows.size, rows.map { pickerRowKey(it) }.toSet().size)
        assertTrue(rows.filterIsInstance<PickerRow.Title>().map { it.text }.containsAll(listOf("Favourites", "Work")))
    }

    @Test fun `numbers are short and honest`() {
        assertEquals(listOf("950", "8.2K", "128K", "200K", "1M", "1M"), listOf(950L, 8_192, 128_000, 200_000, 1_000_000, 1_048_576).map(::shortCount))
        assertEquals(listOf("$0", "$0.0042", "$0.31", "$12.50", "$3"), listOf(0.0, 0.0042, 0.31, 12.5, 3.0).map(::dollars))
        assertEquals("200K context · 64K out · $4 in, $20 out per 1M", facts(ModelInfo("m", contextTokens = 200_000, maxOutputTokens = 64_000, inputPrice = 4.0, outputPrice = 20.0), null))
        assertEquals("", facts(ModelInfo("m"), null))
    }

    @Test fun `every failure has a title, a next step and no raw code`() {
        ErrorKind.entries.forEach { kind ->
            val text = ApiError(kind, status = 418).explain("Acme", "model-x")
            assertTrue(kind.name, text.title.isNotBlank() && text.message.length > 20)
            assertFalse(kind.name, "418" in text.title + text.message)
        }
    }

    @Test fun `markup, embedded script and style are coloured where they are`() {
        val page = "<p class=\"a\">Hi</p>\n<style>a{color:#fff}</style>\n<script>\n// note\nconst x = 'y'\n</script><!-- end"
        val found = Highlighter.tokens(page, "html").map { page.substring(it.start, it.end) to it.kind }
        assertTrue(("<p" to TokenKind.TAG) in found)
        assertTrue(("\"a\"" to TokenKind.STRING) in found)
        assertTrue(("#fff" to TokenKind.NUMBER) in found)
        assertTrue(("// note" to TokenKind.COMMENT) in found)
        assertTrue(("const" to TokenKind.KEYWORD) in found)
        assertTrue("an open comment runs to the end", ("<!-- end" to TokenKind.COMMENT) in found)
    }

    @Test fun `lines keep every character and long files stay quick`() {
        val black = androidx.compose.ui.graphics.Color.Black
        val colors = CodeColors(black, black, black, black, black, black)
        File("src/main/assets/od/templates").walk().filter { it.extension in setOf("html", "md", "css") }.forEach { file ->
            val text = file.readText()
            assertEquals(file.path, text.replace("\r", ""), highlightedLines(text, file.extension, colors).joinToString("\n") { it.text })
        }
        val big = "const a = \"x\"; // c\n".repeat(20_000)
        val start = System.nanoTime()
        assertEquals(20_001, highlightedLines(big, "js", colors).size)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 5_000)
    }

    @Test fun `other languages are coloured by their own comments`() {
        fun kinds(code: String, extension: String) = Highlighter.tokens(code, extension).map { code.substring(it.start, it.end) to it.kind }
        assertTrue(("# note" to TokenKind.COMMENT) in kinds("def a():  # note\n  return 'x'", "py"))
        assertTrue(("def" to TokenKind.KEYWORD) in kinds("def a():  # note\n  return 'x'", "py"))
        assertTrue(("\"\"\"a\nb\"\"\"" to TokenKind.STRING) in kinds("\"\"\"a\nb\"\"\"", "py"))
        assertTrue(("// x" to TokenKind.COMMENT) in kinds("fun main() {} // x", "kt"))
        assertTrue(("select" to TokenKind.KEYWORD) in kinds("select 1 -- one", "sql"))
        assertTrue(kinds("select one from many", "txt").isEmpty())
    }

    @Test fun `a surprise is never the idea already on the screen`() {
        val random = Random(7)
        val seen = generateSequence("a") { another(listOf("a", "b", "c"), it, random) }.take(60).toList()
        assertTrue(seen.zipWithNext().all { (now, next) -> now != next })
        assertEquals(setOf("a", "b", "c"), seen.toSet())
        assertNull(another(listOf("a"), "a"))
    }
}
