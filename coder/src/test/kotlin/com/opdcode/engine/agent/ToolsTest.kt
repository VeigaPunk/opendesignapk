package com.opdcode.engine.agent

import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.protocol.ToolCall
import com.opdcode.engine.protocol.argumentsObject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ToolsTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var agent: AgentHarness
    private lateinit var tools: ToolRunner

    @Before fun open() {
        agent = AgentHarness(temp)
        tools = ToolRunner(agent.files, bundledCatalogue.referenceFiles("kami", "mobile-app"), { _, _ -> agent.report() }, { _, _ -> "Yes" }, { path, input, arguments -> agent.run(path, input, arguments) })
    }

    @After fun close() = agent.close()

    private fun run(name: String, vararg arguments: Pair<String, String>) = runBlocking { tools.run(ToolCall("1", name, json(*arguments))) }

    @Test fun `an edit needs exactly one match`() {
        agent.files.write("a.css", "a{}\nb{}\na{}\n")
        assertTrue("2 times" in run("edit_file", "path" to "a.css", "old_text" to "a{}", "new_text" to "c{}").text)
        assertTrue(run("edit_file", "path" to "a.css", "old_text" to "A{}", "new_text" to "c{}").failed)
        assertEquals("a{}\nb{}\na{}\n", agent.files.readText("a.css"))
        val outcome = run("edit_file", "path" to "a.css", "old_text" to "b{}\na{}", "new_text" to "$1\\0")
        assertEquals("Edited a.css at line 2.", outcome.text)
        assertEquals("the new text is taken literally", "a{}\n$1\\0\n", agent.files.readText("a.css"))
    }

    @Test fun `an edit works in a file with Windows line ends`() {
        agent.files.write("a.txt", "one\r\ntwo\r\nthree")
        assertFalse(run("edit_file", "path" to "a.txt", "old_text" to "one\ntwo", "new_text" to "1\n2").failed)
        assertEquals("1\r\n2\r\nthree", agent.files.readText("a.txt"))
    }

    @Test fun `references can be read but not written`() {
        assertTrue("@template/references/layouts.md" in run("list_files").text)
        assertFalse(run("read_file", "path" to "@design/tokens.css").failed)
        assertFalse(run("read_file", "path" to "@craft/color.md").failed)
        assertTrue(run("read_file", "path" to "@craft/../../../keys.json").failed)
        assertTrue(run("write_file", "path" to "@craft/color.md", "content" to "x").failed)
        assertTrue(run("write_file", "path" to "../x", "content" to "x").failed)
    }

    @Test fun `long files are read in parts that add up`() {
        val text = (1..9_000).joinToString("\n") { "line number $it" }
        agent.files.write("long.txt", text)
        val first = run("read_file", "path" to "long.txt").text
        val next = Regex("start_line (\\d+)").find(first)!!.groupValues[1]
        val second = runBlocking { tools.run(ToolCall("1", "read_file", """{"path":"long.txt","start_line":$next}""")) }.text
        fun body(part: String) = part.substringBefore("\n[Lines")
        assertTrue(text.startsWith(body(first) + "\n" + body(second) + "\n"))
    }

    @Test fun `search finds lines and says when it finds none`() {
        agent.files.write("a.html", "<h1>\n  Hello World\n</h1>")
        assertEquals("a.html:2: Hello World", run("search_files", "query" to "hello").text)
        assertTrue("No matches" in run("search_files", "query" to "absent").text)
    }

    @Test fun `the preview report says what is wrong`() {
        assertTrue("Write index.html first" in run("check_preview").text)
        agent.files.write("index.html", "x")
        agent.report = { PreviewReport("T", listOf("boom"), listOf("img/a.png (404)"), overflowPx = 32, visibleTextLength = 5, elementCount = 9) }
        val outcome = run("check_preview")
        listOf("boom", "img/a.png (404)", "32px wider").forEach { assertTrue(it, it in outcome.text) }
        assertEquals("Checked index.html: 3 problems", outcome.summary)
    }

    @Test fun `a page that never finishes still reports the errors it had`() {
        agent.files.write("index.html", "x")
        agent.report = { PreviewReport(errors = listOf("boom"), loaded = false) }
        val outcome = run("check_preview")
        listOf("did not finish loading", "boom").forEach { assertTrue(it, it in outcome.text) }
        assertEquals("Checked index.html: it did not finish loading", outcome.summary)
    }

    @Test fun `every required field is declared and every tool is handled`() {
        Tools.all.forEach { tool ->
            val declared = tool.schema.at("properties")
            tool.schema.at("required").arr.orEmpty().forEach { assertTrue(tool.name, it.toString().trim('"') in declared.toString()) }
            assertFalse(tool.name, "no tool" in runBlocking { tools.run(ToolCall("1", tool.name, "{}")) }.text)
        }
    }

    @Test fun `a program runs with its input, and what it writes joins the project`() {
        agent.files.write("main.py", "print(input())")
        var asked = ""
        agent.run = { path, input, arguments ->
            asked = "$path|$input|$arguments"
            val made = listOf(RunReport.MadeFile("out/a.txt", "hi".toByteArray()), RunReport.MadeFile("../../evil", ByteArray(1)))
            RunReport(true, "x".repeat(40_000), "finished without errors", made)
        }
        val outcome = run("run_code", "path" to "main.py", "input" to "Ada\n7", "arguments" to "--top 5")
        assertEquals("main.py|Ada\n7|--top 5", asked)
        assertFalse(outcome.failed)
        assertTrue(outcome.changedFiles)
        assertTrue("long output is cut in the middle", outcome.text.length < 17_000 && "characters left out" in outcome.text)
        assertTrue(outcome.text.endsWith("now in the project: out/a.txt"))
        assertEquals("hi", agent.files.readText("out/a.txt"))
        assertEquals("Ran main.py: it worked", outcome.summary)

        agent.run = { _, _, _ -> RunReport(false, "NameError: name 'x' is not defined", "stopped with an error") }
        val broken = run("run_code", "path" to "main.py")
        assertTrue("a program that stops with an error is a failed step", broken.failed && "NameError" in broken.text)
    }

    @Test fun `a program that deletes or renames files removes the old ones from the project`() {
        agent.files.write("main.py", "pass")
        agent.files.write("a.json", "{}")
        agent.files.write("keep.txt", "keep")
        agent.run = { _, _, _ ->
            RunReport(
                true, "", "finished without errors",
                files = listOf(RunReport.MadeFile("b.json", "{\"new\":1}".toByteArray())),
                removed = listOf("a.json", "../outside.txt", "missing.txt"),
            )
        }
        val outcome = run("run_code", "path" to "main.py")
        assertFalse(outcome.failed)
        assertTrue(outcome.changedFiles)
        assertFalse(agent.files.exists("a.json"))
        assertTrue(agent.files.exists("keep.txt"))
        assertEquals("{\"new\":1}", agent.files.readText("b.json"))
        assertTrue("a.json" in outcome.text && "removed from the project" in outcome.text)
    }

    @Test fun `only what the phone can run is run`() {
        agent.files.write("Main.kt", "fun main() {}")
        assertTrue("cannot run on this phone" in run("run_code", "path" to "Main.kt").text)
        assertTrue(run("run_code", "path" to "missing.py").failed)
    }
}


class FencedFilesTest {
    @Test fun `files, deletions and prose are told apart`() {
        val parsed = FencedFiles.parse("Intro\n```file: css/a.css\nbody{}\n```\n```js\nalert(1)\n```\n````file:readme.md\n```\ncode\n```\n````\n```delete:old.html\n```\nEnd")
        assertEquals(listOf("write_file", "write_file", "delete_file"), parsed.calls.map { it.name })
        assertEquals("```\ncode\n```\n", (parsed.calls[1].argumentsObject().at("content") as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("Intro\n```js\nalert(1)\n```\nEnd", parsed.prose)
    }

    @Test fun `half a file is never saved`() {
        val parsed = FencedFiles.parse("```file:index.html\n<h1>")
        assertTrue(parsed.calls.isEmpty())
        assertEquals("index.html", parsed.unfinished)
    }
}
