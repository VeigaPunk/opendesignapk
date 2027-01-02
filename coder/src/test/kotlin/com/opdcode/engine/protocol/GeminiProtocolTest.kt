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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GeminiProtocolTest {
    private val provider = ProviderServer()
    private val target = provider.target("gemini", base = "v1beta")

    @After fun close() = provider.close()

    private fun parts(parts: String, finish: String? = null) =
        """{"candidates":[{"content":{"role":"model","parts":[$parts]}${finish?.let { ",\"finishReason\":\"$it\"" }.orEmpty()}}]}"""

    @Test fun `text, thoughts and usage`() {
        provider.stream(
            parts("""{"text":"I should","thought":true}"""),
            parts("""{"text":"Hel"}"""),
            parts("""{"text":"lo"}""", "STOP"),
            """{"usageMetadata":{"promptTokenCount":30,"candidatesTokenCount":5,"thoughtsTokenCount":7,"cachedContentTokenCount":10}}""",
        )
        val events = provider.chat(target)
        assertEquals("Hello", events.text())
        assertEquals("I should", events.reasoning())
        assertEquals(TokenUsage(30, 12, 10), events.usage())
        assertEquals(StopReason.END, events.finished().stop)

        val request = provider.next()
        assertEquals("/v1beta/models/test-model:streamGenerateContent", request.url.encodedPath)
        assertEquals("sse", request.url.queryParameter("alt"))
        assertNull("the key never goes into the address", request.url.queryParameter("key"))
        assertEquals(TEST_KEY, request.headers["x-goog-api-key"])
        val write = request.json().at("tools").arr!![0].at("functionDeclarations").arr!![2]
        assertEquals("OBJECT", write.at("parameters", "type").text)
        assertEquals("STRING", write.at("parameters", "properties", "path", "type").text)
    }

    @Test fun `every signed part goes back, also one with empty text`() {
        provider.stream(
            parts("""{"text":"Building"}"""),
            parts("""{"functionCall":{"name":"write_file","args":{"path":"a.html","content":"x"}},"thoughtSignature":"S1"},{"functionCall":{"id":"g2","name":"list_files","args":{}}}"""),
            parts("""{"text":"","thoughtSignature":"S2"}""", "STOP"),
        )
        val events = provider.chat(target)
        assertEquals(listOf("write_file", "list_files"), events.calls().map { it.name })
        assertEquals(StopReason.TOOL_USE, events.finished().stop)
        provider.next()

        provider.stream(parts("""{"text":"ok"}""", "STOP"))
        val results = Message.ToolResults(events.calls().map { Message.Result(it.id, it.name, "done", false) })
        provider.chat(target, ask("hi").copy(messages = listOf(Message.User("hi"), Message.Assistant("", events.finished().raw), results)))
        val contents = provider.next().json().at("contents").arr!!
        assertEquals(listOf("user", "model", "user"), contents.map { it.at("role").text })
        val sent = contents[1].at("parts").arr!!
        assertEquals("S1", sent[1].at("thoughtSignature").text)
        assertEquals("S2", sent[3].at("thoughtSignature").text)
        val responses = contents[2].at("parts").arr!!.map { it.at("functionResponse") }
        assertEquals(listOf("write_file", "list_files"), responses.map { it.at("name").text })
        assertFalse("an id this app made up is not Gemini's", "id" in responses[0].obj!!)
        assertEquals("g2", responses[1].at("id").text)
    }

    @Test fun `cut off, blocked, broken call, wrong key and dropped`() {
        provider.stream(parts("""{"text":"Hal"}""", "MAX_TOKENS"))
        assertEquals(StopReason.LENGTH, provider.chat(target).finished().stop)
        provider.stream("""{"promptFeedback":{"blockReason":"SAFETY"}}""")
        assertEquals(StopReason.REFUSED, provider.chat(target).finished().stop)
        provider.stream(parts("", "MALFORMED_FUNCTION_CALL"))
        assertEquals(ErrorKind.BROKEN_STREAM, provider.chat(target).error().kind)
        provider.stream("""{"error":{"code":503,"message":"The model is overloaded.","status":"UNAVAILABLE"}}""")
        assertEquals(ErrorKind.OVERLOADED, provider.chat(target).error().kind)
        provider.answer(400, """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key."}}""")
        assertEquals(ErrorKind.KEY_REJECTED, provider.chat(target).error().kind)
        provider.stream(parts("""{"text":"Hal"}"""))
        assertEquals(ErrorKind.BROKEN_STREAM, provider.chat(target).error().kind)
    }

    @Test fun `an effort is a thinking level, for the models that have them`() {
        fun sent(id: String, effort: Effort?): String? {
            provider.stream("""{"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}]}""")
            provider.chat(target, ask("hi", ModelInfo(id, reasoning = true)).copy(effort = effort))
            return provider.next().json().at("generationConfig", "thinkingConfig", "thinkingLevel").text
        }
        assertEquals("low", sent("gemini-3.8-flash", Effort.LOW))
        assertEquals("xhigh", sent("gemini-4-neon", Effort.MAX))
        assertNull(sent("gemini-3.8-flash", Effort.MAX))
        assertNull(sent("gemini-2.5-pro", Effort.HIGH))
        assertNull(sent("gemini-3.8-flash", null))
    }
}
