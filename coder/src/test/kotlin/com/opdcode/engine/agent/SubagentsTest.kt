package com.opdcode.engine.agent

import com.opdcode.engine.ProviderServer
import com.opdcode.engine.files.ProjectFiles
import com.opdcode.engine.json
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.text
import com.opdcode.engine.protocol.ToolCall
import com.opdcode.engine.protocol.argumentsObject
import com.opdcode.engine.provider.ModelInfo
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubagentsTest {
    @get:Rule val temp = TemporaryFolder()
    private val provider = ProviderServer()
    private val files by lazy { ProjectFiles(File(temp.root, "files")) }
    private val scratch by lazy { File(temp.root, "scratch") }
    private val progress = mutableListOf<List<Helper>>()
    private val checker = PreviewChecker { _, _ -> PreviewReport("ok") }
    private val model = ModelInfo("m", inputPrice = 1.0, outputPrice = 1.0)

    private val tool by lazy {
        SubagentTool(
            provider.client, files, scratch,
            kit = { its, title, edits ->
                val basic = SubagentTool.basicTools(edits)
                SubagentKit(
                    ToolRunner(its, emptyMap(), checker, { _, _ -> title }, { _, _, _ -> RunReport(true, "", "") }, null, basic), checker,
                    LoopSetup(provider.target("custom-openai"), model, "SUB", "SUB", true, tools = basic),
                )
            },
            onProgress = { synchronized(progress) { progress += it } }, describe = { (it as? Activity.Running)?.summary ?: "Thinking" },
            limits = AgentLoop.Limits(steps = 4, firstDelayMillis = 1),
        )
    }

    @After fun close() = provider.close()

    private fun run(tasks: String): ToolOutcome = runBlocking {
        tool.run(SubagentTool.NAME, ToolCall("c", SubagentTool.NAME, """{"tasks":$tasks}""").argumentsObject()!!)!!
    }

    private fun text(said: String) = """{"choices":[{"delta":{"content":${JsonPrimitive(said)}},"finish_reason":"stop"}],"usage":{"prompt_tokens":1000,"completion_tokens":100}}"""
    private fun call(name: String, vararg arguments: Pair<String, String>) =
        """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"$name","arguments":${JsonPrimitive(json(*arguments))}}}]},"finish_reason":"tool_calls"}]}"""

    private fun JsonElement.task() = at("messages").arr!!.first { it.at("role").text == "user" }.at("content").text!!
    private fun JsonElement.steps() = at("messages").arr!!.count { it.at("role").text == "tool" }

    @Test fun `each sees only its task, and only the last answers come back, in order`() {
        files.write("menu.txt", "Bread")
        provider.respond { asked ->
            val task = asked.task()
            if ("look" in task && asked.steps() == 0) call("read_file", "path" to "menu.txt") else text("Answer to: $task")
        }
        val outcome = run("""[{"title":"Look","task":"look at the menu"},{"title":"Think","task":"think about it"}]""")
        assertEquals("## 1. Look\nAnswer to: look at the menu\n\n## 2. Think\nAnswer to: think about it", outcome.text)
        assertEquals("Worked with 2 subagents", outcome.summary)
        assertFalse(outcome.failed || outcome.changedFiles)
        assertEquals("what it cost is known and passed on", 2000L, outcome.usage?.input)
        val asked = provider.all().map { it.json() }
        assertTrue("one that only looks gets no tool that writes", asked.all { body -> body.at("tools").arr!!.none { it.at("function", "name").text == "write_file" } })
        assertEquals("SUB", asked.first().at("messages").arr!!.first().at("content").text)
        assertEquals(listOf("Done", "Done"), progress.last().map { it.doing })
        assertTrue(progress.any { rows -> rows.any { it.doing == "Reading menu.txt" } })
    }

    @Test fun `several change the same file at once, each in its own copy, and all of it is merged`() {
        files.write("page.txt", "top\n1\n2\n3\nbottom\n")
        provider.respond { asked ->
            val (old, new) = if ("top" in asked.task()) "top" to "TOP" else "bottom" to "BOTTOM"
            if (asked.steps() == 0) call("edit_file", "path" to "page.txt", "old_text" to old, "new_text" to new) else text("Changed $old")
        }
        val outcome = run("""[{"title":"Top","task":"top","can_edit":true},{"title":"Foot","task":"foot","can_edit":true}]""")
        assertEquals("TOP\n1\n2\n3\nBOTTOM\n", files.readText("page.txt"))
        assertTrue(outcome.changedFiles)
        assertTrue(outcome.text, "[Files it changed, now in the project: page.txt]" in outcome.text && "both sides" !in outcome.text)
        assertEquals("the copies are gone", 0, scratch.list().orEmpty().size)
    }

    @Test fun `changes to the same line are both kept for the model to settle`() {
        files.write("page.txt", "title\n")
        provider.respond { asked -> if (asked.steps() == 0) call("write_file", "path" to "page.txt", "content" to asked.task() + "\n") else text("ok") }
        val outcome = run("""[{"title":"A","task":"one","can_edit":true},{"title":"B","task":"two","can_edit":true}]""")
        assertEquals("<<<<<<< main\none\n=======\ntwo\n>>>>>>> B\n", files.readText("page.txt"))
        assertTrue(outcome.text, "Settle each one now" in outcome.text && "page.txt" in outcome.text)
    }

    @Test fun `one that fails says so and the others still count`() {
        provider.respond { asked -> if ("bad" in asked.task()) null else if ("long" in asked.task()) call("list_files") else text("fine") }
        val outcome = run("""[{"title":"Bad","task":"bad"},{"title":"Good","task":"good"},{"title":"Long","task":"long"}]""")
        assertFalse(outcome.failed)
        assertTrue(outcome.text, "## 1. Bad\nIt stopped:" in outcome.text && "## 2. Good\nfine" in outcome.text && "ran out of steps" in outcome.text)
        assertEquals(listOf("Stopped early", "Done", "Stopped early"), progress.last().map { it.doing })
    }
}
