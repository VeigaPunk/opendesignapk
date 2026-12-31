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
import com.opdcode.engine.net.text
import com.opdcode.engine.reasoning
import com.opdcode.engine.text
import com.opdcode.engine.usage
import com.opdcode.engine.provider.Effort
import com.opdcode.engine.provider.ModelInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponsesProtocolTest {
    private val provider = ProviderServer()
    private val target = provider.target("openai")

    @After fun close() = provider.close()

    private val usage = """"usage":{"input_tokens":50,"input_tokens_details":{"cached_tokens":20},"output_tokens":9}"""
    private val completed = """{"type":"response.completed","response":{"status":"completed",$usage}}"""

    @Test fun `text and usage`() {
        provider.stream(
            """{"type":"response.created","response":{}}""",
            """{"type":"response.output_item.added","output_index":0,"item":{"type":"message","role":"assistant","content":[]}}""",
            """{"type":"response.output_text.delta","output_index":0,"delta":"Hel"}""",
            """{"type":"response.output_text.delta","output_index":0,"delta":"lo"}""",
            """{"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_1","role":"assistant","content":[{"type":"output_text","text":"Hello"}]}}""",
            completed,
        )
        val events = provider.chat(target)
        assertEquals("Hello", events.text())
        assertEquals(TokenUsage(50, 9, 20), events.usage())
        assertEquals(StopReason.END, events.finished().stop)

        val request = provider.next()
        assertEquals("/v1/responses", request.url.encodedPath)
        assertEquals("Bearer $TEST_KEY", request.headers["Authorization"])
        val body = request.json()
        assertEquals("false", body.at("store").text)
        assertEquals("tools are flat here", "write_file", body.at("tools").arr!![2].at("name").text)
        assertEquals("false", body.at("tools").arr!![2].at("strict").text)
        assertNull(body.obj?.get("temperature"))
    }

    @Test fun `parallel calls and encrypted reasoning are replayed`() {
        provider.stream(
            """{"type":"response.reasoning_summary_text.delta","output_index":0,"delta":"Thinking"}""",
            """{"type":"response.output_item.done","output_index":0,"item":{"type":"reasoning","id":"rs_1","summary":[],"encrypted_content":"ENC"}}""",
            """{"type":"response.output_item.added","output_index":1,"item":{"type":"function_call","call_id":"c1","name":"read_file","arguments":""}}""",
            """{"type":"response.function_call_arguments.delta","output_index":1,"delta":"{\"path\":"}""",
            """{"type":"response.function_call_arguments.delta","output_index":1,"delta":"\"a.css\"}"}""",
            """{"type":"response.output_item.done","output_index":1,"item":{"type":"function_call","call_id":"c1","name":"read_file","arguments":"{\"path\":\"a.css\"}"}}""",
            """{"type":"response.output_item.done","output_index":2,"item":{"type":"function_call","call_id":"c2","name":"list_files","arguments":"{broken"}}""",
            """{"type":"response.output_item.done","output_index":3,"item":{"type":"reasoning","id":"rs_2","summary":[]}}""",
            completed,
        )
        val events = provider.chat(target)
        assertEquals("Thinking", events.reasoning())
        assertEquals(listOf("c1", "c2"), events.calls().map { it.id })
        assertEquals("a.css", events.calls()[0].argumentsObject().at("path").text)
        assertNull("the loop sees the broken text", events.calls()[1].argumentsObject())
        assertEquals(StopReason.TOOL_USE, events.finished().stop)
        provider.next()

        provider.stream(completed)
        val results = Message.ToolResults(listOf(Message.Result("c1", "read_file", "body{}", false), Message.Result("c2", "list_files", "bad", true)))
        provider.chat(target, ask("hi").copy(messages = listOf(Message.User("hi"), Message.Assistant("", events.finished().raw), results)))
        val input = provider.next().json().at("input").arr!!
        assertEquals(
            "reasoning without its encrypted form is left out",
            listOf(null, "reasoning", "function_call", "function_call", "function_call_output", "function_call_output"),
            input.map { it.at("type").text },
        )
        assertEquals("ENC", input[1].at("encrypted_content").text)
        assertEquals("a broken string must not be sent back", "{}", input[3].at("arguments").text)
        assertEquals("c1", input[4].at("call_id").text)
    }

    @Test fun `cut off, refused, failed and dropped`() {
        provider.stream("""{"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"}}}""")
        assertEquals(StopReason.LENGTH, provider.chat(target).finished().stop)
        provider.stream(
            """{"type":"response.output_item.done","output_index":0,"item":{"type":"message","content":[{"type":"refusal","refusal":"No"}]}}""",
            completed,
        )
        assertEquals(StopReason.REFUSED, provider.chat(target).finished().stop)
        provider.stream("""{"type":"response.failed","response":{"error":{"code":"server_error","message":"Oops"}}}""")
        assertEquals(ErrorKind.OVERLOADED, provider.chat(target).error().kind)
        provider.stream("""{"type":"error","code":"rate_limit_exceeded","message":"Slow down"}""")
        assertEquals(ErrorKind.RATE_LIMITED, provider.chat(target).error().kind)
        provider.stream("""{"type":"response.output_text.delta","output_index":0,"delta":"Hal"}""")
        assertTrue(provider.chat(target).error().transient)
    }

    @Test fun `an effort is sent to the models that take it`() {
        fun sent(id: String, effort: Effort?): String? {
            provider.stream("""{"type":"response.completed","response":{"status":"completed"}}""")
            provider.chat(target, ask("hi", ModelInfo(id)).copy(effort = effort))
            return provider.next().json().at("reasoning", "effort").text
        }
        assertEquals("max", sent("gpt-6.3-astra", Effort.MAX))
        assertEquals("xhigh", sent("gpt-5.4", Effort.MAX))
        assertNull(sent("gpt-5.4-pro", Effort.LOW))
        assertNull(sent("gpt-4.1", Effort.HIGH))
        assertNull(sent("gpt-6.3-astra", null))
    }
}
