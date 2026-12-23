package com.opdcode.engine.agent

import com.opdcode.engine.json
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.obj
import com.opdcode.engine.net.text
import com.opdcode.engine.provider.ModelInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentLoopTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var agent: AgentHarness

    @Before fun open() {
        agent = AgentHarness(temp)
    }

    @After fun close() = agent.close()

    @Test fun `builds a three-file site, recovers from a failed edit and finishes`() {
        var broken = true
        agent.report = {
            if (broken) PreviewReport("Bakery", errors = listOf("ReferenceError: opn is not defined (js/app.js:1)")) else PreviewReport("Bakery")
        }
        agent.say("Build a bakery site")
        agent.replyCalls(
            "write_file" to json("path" to "index.html", "content" to "<link href=css/site.css><script src=js/app.js></script>"),
            "write_file" to json("path" to "css/site.css", "content" to "body{}"),
            "write_file" to json("path" to "js/app.js", "content" to "opn()"),
        )
        agent.replyCalls("check_preview" to "{}")
        agent.replyCalls("edit_file" to json("path" to "js/app.js", "old_text" to "open()", "new_text" to "start()"))
        agent.replyCalls("edit_file" to json("path" to "js/app.js", "old_text" to "opn()", "new_text" to "start()"))
        agent.replyCalls("check_preview" to json("width" to "desktop"))
        agent.replyText("Your bakery site is ready.")

        // The page works once the file is really fixed.
        val report = agent.report
        agent.report = {
            broken = "opn" in agent.files.readText("js/app.js")
            report()
        }
        assertEquals(LoopEnd.Finished, agent.run())

        assertEquals(listOf("css/site.css", "js/app.js", "index.html"), agent.files.list().map { it.path })
        assertEquals("start()", agent.files.readText("js/app.js"))
        assertEquals(listOf("index.html", "index.html"), agent.checked)
        val failed = agent.calls.single { it.failed }
        assertTrue("the model is told what to do", "Read the file" in failed.result!!)
        assertEquals("Could not edit js/app.js", failed.summary)
        assertTrue("ReferenceError" in agent.calls.first { it.name == "check_preview" }.result!!)
        assertEquals("Checked index.html: no problems", agent.calls.last().summary)
        assertEquals("Your bakery site is ready.", agent.answers.last().text)
    }

    @Test fun `waits out a rate limit and a dropped stream without repeating work`() {
        agent.say("Go")
        agent.provider.answer(429, "{}", "Retry-After" to "0")
        agent.provider.stream("""{"choices":[{"delta":{"content":"Half an ans"}}]}""")
        agent.provider.answer(503, "{}")
        agent.replyText("Done")
        assertEquals(LoopEnd.Finished, agent.run())
        assertEquals(listOf("Done"), agent.answers.map { it.text })
        assertTrue(agent.lives.any { (it.activity as? Activity.Waiting)?.error?.kind == ErrorKind.RATE_LIMITED })
    }

    @Test fun `gives up on what waiting cannot fix`() {
        agent.say("Go")
        agent.provider.answer(401, "{}")
        assertEquals(ErrorKind.KEY_REJECTED, (agent.run() as LoopEnd.Failed).error.kind)
        agent.provider.answer(429, "{}", "Retry-After" to "3600")
        assertEquals(ErrorKind.RATE_LIMITED, (agent.run() as LoopEnd.Failed).error.kind)
        repeat(5) { agent.provider.answer(500, "{}") }
        assertEquals(ErrorKind.OVERLOADED, (agent.run() as LoopEnd.Failed).error.kind)
        assertEquals(7, agent.provider.server.requestCount)
    }

    @Test fun `a failed run continues where it stopped`() {
        agent.say("Go")
        agent.replyCalls("write_file" to json("path" to "a.html", "content" to "a"))
        agent.provider.answer(402, "{}")
        assertTrue(agent.run() is LoopEnd.Failed)
        assertTrue(agent.files.exists("a.html"))
        agent.replyText("Done")
        assertEquals(LoopEnd.Finished, agent.run())
        repeat(2) { agent.provider.next() }
        val roles = agent.provider.next().json().at("messages").arr!!.map { it.at("role").text }
        assertEquals(listOf("system", "user", "assistant", "tool"), roles)
    }

    @Test fun `a call interrupted before its result runs when the app is back`() {
        agent.say("Go")
        agent.log = agent.log.copy(turns = agent.log.turns + Turn.Assistant(2, 0, "", calls = listOf(
            CallRecord("c1", "write_file", json("path" to "a.html", "content" to "a"), result = "Created a.html (1 lines)."),
            CallRecord("c2", "write_file", json("path" to "b.html", "content" to "b")),
        )))
        agent.replyText("Done")
        assertEquals(LoopEnd.Finished, agent.run())
        assertEquals("only the open call runs", listOf("b.html"), agent.files.list().map { it.path })
    }

    @Test fun `stopping keeps the words and the finished files`() = runBlocking {
        agent.say("Go")
        agent.replyCalls("write_file" to json("path" to "a.html", "content" to "a"))
        val chunk = "data: {\"choices\":[{\"delta\":{\"content\":\"word \"}}]}\n\n"
        agent.provider.server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(chunk.repeat(500))
                .throttleBody(chunk.length.toLong(), 20, java.util.concurrent.TimeUnit.MILLISECONDS).build(),
        )
        val job = launch(Dispatchers.Default) { agent.loop.run(agent.setup(), agent) }
        while (agent.lives.toList().none { it.text.length > 20 }) kotlinx.coroutines.delay(10)
        job.cancelAndJoin()
        val last = agent.answers.last()
        assertTrue(last.stopped)
        assertTrue(last.text.startsWith("word word"))
        assertTrue(agent.files.exists("a.html"))
        assertEquals("Created a.html (1 lines).", agent.calls.single().result)
    }

    @Test fun `a cut-off call is not run and the model is told`() {
        agent.say("Go")
        agent.replyCalls("write_file" to """{"path":"a.html","content":"half""", finish = "length")
        agent.replyText("Done")
        assertEquals(LoopEnd.Finished, agent.run())
        assertFalse(agent.files.exists("a.html"))
        assertTrue(agent.log.turns.filterIsInstance<Turn.User>().last().let { it.automatic && "cut off" in it.text })
    }

    @Test fun `unreadable arguments come back as a failure, not a crash`() {
        agent.say("Go")
        agent.replyCalls("write_file" to "{\"path\": oops", "no_such_tool" to "{}")
        agent.replyText("Done")
        assertEquals(LoopEnd.Finished, agent.run())
        assertTrue(agent.calls.all { it.failed })
        repeat(1) { agent.provider.next() }
        val sent = agent.provider.next().json().at("messages").arr!![2].at("tool_calls").arr!![0]
        assertEquals("{}", sent.at("function", "arguments").text)
    }

    @Test fun `the step limit pauses instead of running forever`() {
        agent.say("Go")
        repeat(agent.limits.steps) { agent.replyCalls("list_files" to "{}") }
        assertEquals(LoopEnd.StepLimit, agent.run())
    }

    @Test fun `a model without tools writes fenced files and the app checks them`() {
        var problems = 1
        agent.report = { if (problems-- > 0) PreviewReport(errors = listOf("SyntaxError: x")) else PreviewReport("ok") }
        var remembered = false
        agent.loop.onToolsUnsupported = { remembered = true }
        agent.say("Go")
        agent.provider.answer(400, """{"error":{"message":"this model does not support tools"}}""")
        agent.replyText("Here it is.\n\n```file:index.html\n<h1>Hi</h1>\n```\n\nEnjoy.")
        agent.replyText("Fixed.\n```file:index.html\n<h1>Hello</h1>\n```")
        assertEquals(LoopEnd.Finished, agent.run())

        assertTrue(remembered)
        assertEquals("<h1>Hello</h1>\n", agent.files.readText("index.html"))
        assertEquals("Here it is.\n\n\nEnjoy.", agent.answers.first().text)
        agent.provider.next()
        assertFalse("tools" in agent.provider.next().json().obj!!)
        val retry = agent.provider.next().json().at("messages").arr!!
        assertEquals("SYSTEM-FENCED", retry[0].at("content").text)
        val asked = retry.last().at("content").text!!
        assertTrue("SyntaxError" in asked)
        assertTrue("the current file is included, since it cannot be read", "<h1>Hi</h1>" in asked)
    }

    @Test fun `a long chat is shortened before it stops fitting`() {
        agent.say("Start")
        val page = "x".repeat(9_000)
        repeat(6) { agent.replyCalls("write_file" to json("path" to "p$it.html", "content" to page)) }
        agent.replyText("Done")
        assertEquals(LoopEnd.Finished, agent.run(agent.setup(ModelInfo("m", contextTokens = 20_000))))
        assertTrue(agent.log.compactedBefore > 0)
        val last = generateSequence { agent.provider.server.takeRequest(100, java.util.concurrent.TimeUnit.MILLISECONDS) }.last().json()
        val texts = last.at("messages").arr!!.mapNotNull { it.at("content").text }
        assertTrue("what was done is still known", texts.any { "wrote p0.html" in it })
        assertTrue(last.toString().length < 60_000)
        assertEquals("the chat on screen is complete", 6, agent.calls.size)
    }

    @Test fun `the server saying too long compacts once and goes on`() {
        agent.say("Start")
        repeat(3) { agent.replyCalls("write_file" to json("path" to "p$it.html", "content" to "x")) }
        agent.provider.answer(400, """{"error":{"message":"This model's maximum context length is 8192 tokens"}}""")
        agent.replyText("Done")
        assertEquals(LoopEnd.Finished, agent.run())
        assertTrue(agent.log.compactedBefore > 0)
    }

    @Test fun `asking the person waits for the answer`() {
        agent.say("Go")
        agent.replyCalls("ask_user" to """{"question":"Which colour?","choices":["Blue","Red"]}""")
        agent.replyText("Blue it is")
        assertEquals(LoopEnd.Finished, agent.run())
        assertEquals("The person answered: Blue", agent.calls.single().result)
    }

    @Test fun `signed reasoning a provider refuses is dropped once`() {
        agent.close()
        agent = AgentHarness(TemporaryFolder().apply { create() }, preset = "custom-anthropic")
        agent.say("Go")
        fun reply(vararg blocks: String, stop: String) = agent.provider.stream(
            """{"type":"message_start","message":{"usage":{"input_tokens":1}}}""", *blocks,
            """{"type":"message_delta","delta":{"stop_reason":"$stop"}}""", """{"type":"message_stop"}""",
        )
        reply(
            """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":"S"}}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"t","name":"list_files","input":{}}}""",
            """{"type":"content_block_stop","index":1}""", stop = "tool_use",
        )
        agent.provider.answer(400, """{"error":{"type":"invalid_request_error","message":"Invalid signature in thinking block"}}""")
        reply("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":"Done"}}""", stop = "end_turn")
        assertEquals(LoopEnd.Finished, agent.run())
        fun types() = agent.provider.next().json().at("messages").arr!!.getOrNull(1).at("content").arr?.map { it.at("type").text }
        types()
        assertEquals(listOf("thinking", "tool_use"), types())
        assertEquals(listOf("tool_use"), types())
    }

}
