package com.opdcode.engine.protocol

import com.opdcode.engine.ProviderServer
import com.opdcode.engine.TEST_KEY
import com.opdcode.engine.ask
import com.opdcode.engine.calls
import com.opdcode.engine.error
import com.opdcode.engine.finished
import com.opdcode.engine.json
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.obj
import com.opdcode.engine.net.parseJson
import com.opdcode.engine.net.text
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.reasoning
import com.opdcode.engine.text
import com.opdcode.engine.usage
import com.opdcode.engine.provider.Effort
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicProtocolTest {
    private val provider = ProviderServer()
    private val target = provider.target("anthropic", base = "")

    @After fun close() = provider.close()

    private val start = """{"type":"message_start","message":{"id":"m","usage":{"input_tokens":10,"cache_read_input_tokens":90,"output_tokens":1}}}"""
    private fun stop(reason: String) = arrayOf(
        """{"type":"message_delta","delta":{"stop_reason":"$reason"},"usage":{"output_tokens":42}}""",
        """{"type":"message_stop"}""",
    )

    @Test fun `text arrives in pieces with cumulative usage`() {
        provider.stream(
            start,
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            """{"type":"ping"}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello "}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"there"}}""",
            """{"type":"content_block_stop","index":0}""",
            *stop("end_turn"),
        )
        val events = provider.chat(target)
        assertEquals("Hello there", events.text())
        assertEquals(TokenUsage(input = 100, output = 42, cached = 90), events.usage())
        assertEquals(StopReason.END, events.finished().stop)

        val request = provider.next()
        assertEquals("/v1/messages", request.url.encodedPath)
        assertEquals(TEST_KEY, request.headers["x-api-key"])
        val body = request.json()
        assertNull("sampling is refused by the current version", body.obj?.get("temperature"))
        assertEquals("true", body.at("stream").text)
    }

    @Test fun `parallel tools and signed reasoning come back unchanged on the next request`() {
        provider.stream(
            start,
            """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Plan it"}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"SIG=="}}""",
            """{"type":"content_block_stop","index":0}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"redacted_thinking","data":"XYZ"}}""",
            """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"t1","name":"write_file","input":{}}}""",
            """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"path\":\"a.html\","}}""",
            """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"\"content\":\"hi\"}"}}""",
            """{"type":"content_block_stop","index":2}""",
            """{"type":"content_block_start","index":3,"content_block":{"type":"tool_use","id":"t2","name":"list_files","input":{}}}""",
            """{"type":"content_block_stop","index":3}""",
            *stop("tool_use"),
        )
        val events = provider.chat(target)
        assertEquals("Plan it", events.reasoning())
        assertEquals(listOf("write_file", "list_files"), events.calls().map { it.name })
        assertEquals("a.html", events.calls()[0].argumentsObject().at("path").text)
        assertEquals("no arguments means an empty object", 0, events.calls()[1].argumentsObject()?.size)
        assertEquals(StopReason.TOOL_USE, events.finished().stop)
        provider.next()

        val history = listOf(
            Message.User("hi"),
            Message.Assistant("", events.finished().raw),
            Message.ToolResults(listOf(Message.Result("t1", "write_file", "ok", false), Message.Result("t2", "list_files", "no", true))),
        )
        provider.stream(start, *stop("end_turn"))
        provider.chat(target, ask("hi").copy(messages = history))
        val messages = provider.next().json().at("messages").arr!!
        val blocks = messages[1].at("content").arr!!
        assertEquals(parseJson("""{"type":"thinking","thinking":"Plan it","signature":"SIG=="}"""), blocks[0])
        assertEquals(parseJson("""{"type":"redacted_thinking","data":"XYZ"}"""), blocks[1])
        assertEquals("a.html", blocks[2].at("input", "path").text)
        val results = messages[2].at("content").arr!!
        assertEquals("both results share one message", listOf("t1", "t2"), results.map { it.at("tool_use_id").text })
        assertEquals("true", results[1].at("is_error").text)

        provider.stream(start, *stop("end_turn"))
        val changed = history.map { if (it is Message.Assistant) it.copy(keepReasoning = false) else it }
        provider.chat(target, ask("hi").copy(messages = changed))
        val kept = provider.next().json().at("messages").arr!![1].at("content").arr!!.map { it.at("type").text }
        assertEquals(listOf("tool_use", "tool_use"), kept)
    }

    @Test fun `adaptive thinking is requested only from models that list it`() {
        repeat(2) { provider.stream(start, *stop("end_turn")) }
        provider.chat(target, ask("hi", ModelInfo("new", adaptiveThinking = true, maxOutputTokens = 128_000)))
        val asked = provider.next().json()
        assertEquals("adaptive", asked.at("thinking", "type").text)
        assertEquals("64000", asked.at("max_tokens").text)
        provider.chat(target, ask("hi", ModelInfo("old")))
        assertNull(provider.next().json().obj?.get("thinking"))
    }

    @Test fun `an error in the middle of a stream ends it`() {
        provider.stream(start, """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""")
        assertEquals(ErrorKind.OVERLOADED, provider.chat(target).error().kind)
    }

    @Test fun `running out of output is not a tool call`() {
        provider.stream(
            start,
            """{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"t1","name":"write_file","input":{}}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"path\":\"a"}}""",
            *stop("max_tokens"),
        )
        val events = provider.chat(target)
        assertEquals(StopReason.LENGTH, events.finished().stop)
        assertTrue(events.calls().isEmpty())
    }

    @Test fun `a dropped connection is reported, a refusal is not an error`() {
        provider.stream(start)
        assertEquals(ErrorKind.BROKEN_STREAM, provider.chat(target).error().kind)
        provider.stream(start, *stop("refusal"))
        assertEquals(StopReason.REFUSED, provider.chat(target).finished().stop)
    }

    @Test fun `compatible servers get the plain request`() {
        provider.stream(start, *stop("end_turn"))
        provider.chat(provider.target("custom-anthropic", base = "v1"))
        val request = provider.next()
        assertEquals("/v1/messages", request.url.encodedPath)
        assertEquals("2023-06-01", request.headers["anthropic-version"])
        assertFalse("cache_control" in request.json().obj!!)
    }

    @Test fun `an effort goes out as the model lists it, also through a gateway`() {
        provider.answer(200, """{"data":[{"id":"claude-a","capabilities":{"effort":{"supported":true,"low":{"supported":true},"high":{"supported":true},"max":{"supported":false}}}}]}""")
        val model = kotlinx.coroutines.runBlocking { provider.client.models(target) }.single()
        provider.next()
        fun sent(to: com.opdcode.engine.provider.Target, model: ModelInfo, effort: Effort?): String? {
            provider.stream("""{"type":"message_stop"}""")
            provider.chat(to, ask("hi", model).copy(effort = effort))
            return provider.next().json().at("output_config", "effort").text
        }
        assertEquals("high", sent(target, model, Effort.HIGH))
        assertNull(sent(target, model, Effort.MAX))
        assertNull(sent(target, model, null))
        val claude = ModelInfo("claude-opus-5.6")
        assertEquals("max", sent(provider.target("open-design").forModel(claude), claude, Effort.MAX))
        assertNull("another server may not know it", sent(provider.target("custom-anthropic"), claude, Effort.MAX))
    }
}
