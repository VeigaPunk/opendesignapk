package com.opdcode.engine.protocol

import com.opdcode.engine.ProviderServer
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
import com.opdcode.engine.provider.Effort
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.provider.Presets
import com.opdcode.engine.provider.efforts
import com.opdcode.engine.reasoning
import com.opdcode.engine.text
import com.opdcode.engine.usage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompletionsProtocolTest {
    private val provider = ProviderServer()

    @After fun close() = provider.close()

    private fun delta(delta: String, finish: String? = null) =
        """{"choices":[{"index":0,"delta":$delta,"finish_reason":${finish?.let { "\"$it\"" } ?: "null"}}]}"""

    private fun replay(preset: String, answer: List<ChatEvent>) = run {
        provider.next()
        provider.stream(delta("""{"content":"ok"}""", "stop"), "[DONE]")
        val results = Message.ToolResults(answer.calls().map { Message.Result(it.id, it.name, "done", false) })
        provider.chat(provider.target(preset), ask("hi").copy(messages = listOf(Message.User("hi"), Message.Assistant("", answer.finished().raw), results)))
        provider.next().json().at("messages").arr!!
    }

    @Test fun `text with usage in a last chunk without choices`() {
        provider.stream(
            delta("""{"role":"assistant","content":""}"""), delta("""{"content":"Hel"}"""), delta("""{"content":"lo"}""", "stop"),
            """{"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":3,"prompt_tokens_details":{"cached_tokens":4}}}""",
            "[DONE]",
        )
        val events = provider.chat(provider.target("openrouter"))
        assertEquals("Hello", events.text())
        assertEquals(TokenUsage(12, 3, 4), events.usage())
        assertEquals(StopReason.END, events.finished().stop)
        val body = provider.next().json()
        assertEquals("true", body.at("stream_options", "include_usage").text)
        assertEquals("system", body.at("messages").arr!![0].at("role").text)
    }

    @Test fun `an effort is sent once it is picked, and only where the provider takes one`() {
        fun effort(preset: String, model: ModelInfo, effort: Effort?): String? {
            provider.stream(delta("""{"content":"ok"}""", "stop"), "[DONE]")
            provider.chat(provider.target(preset), ask("hi", model).copy(effort = effort))
            return provider.next().json().at("reasoning_effort").text
        }
        val thinks = ModelInfo("deepseek-v4.1-flash-1214", reasoning = true)
        assertEquals("max", effort("open-design", thinks, Effort.MAX))
        assertEquals("low", effort("deepseek", thinks, Effort.LOW))
        assertNull(effort("open-design", thinks, null))
        assertNull(effort("open-design", ModelInfo("plain"), Effort.MAX))
        assertNull(effort("mistral", thinks, Effort.MAX))
        assertNull("not every model takes low", effort("zai", ModelInfo("glm-5.2"), Effort.LOW))
        assertEquals("the highest level has two names", "xhigh", effort("xai", ModelInfo("grok-4.7"), Effort.MAX))
        assertNull("a model the list says takes none", effort("open-design", thinks.copy(efforts = emptyList()), Effort.HIGH))
    }

    @Test fun `DeepSeek's list says which models take an effort`() {
        provider.answer(200, """{"data":[{"id":"deepseek-flash","effort":{"supported_levels":["low","high","max"],"default_level":"high"}},{"id":"plain"}]}""")
        val models = kotlinx.coroutines.runBlocking { provider.client.models(provider.target("deepseek")) }
        assertEquals(listOf(true, null), models.map { it.reasoning })
    }

    @Test fun `each list names its levels in its own way`() {
        fun levels(preset: String, item: String): List<Effort> {
            provider.answer(200, """{"data":[$item]}""")
            val model = kotlinx.coroutines.runBlocking { provider.client.models(provider.target(preset)) }.single()
            return Presets.of(preset).efforts(model)
        }
        val all = Effort.entries.toList()
        assertEquals(all, levels("openrouter", """{"id":"a/b","reasoning":{"supported_efforts":["max","high","low","none"]}}"""))
        assertEquals(all, levels("openrouter", """{"id":"a/b","reasoning":{"supported_efforts":null}}"""))
        assertEquals(emptyList<Effort>(), levels("openrouter", """{"id":"openai/gpt-6.2-cyber","reasoning":{"mandatory":false}}"""))
        assertEquals(all, levels("vercel", """{"id":"a/b","type":"language","reasoning_options":[{"type":"toggle"},{"type":"effort","values":["low","high","xhigh"]}]}"""))
        assertEquals(emptyList<Effort>(), levels("vercel", """{"id":"a/b","type":"language","reasoning_options":[{"type":"budget_tokens"}]}"""))
        assertEquals(listOf(Effort.HIGH, Effort.MAX), levels("opencode-go", """{"id":"b","capabilities":{"reasoning":{"supported":true,"effort":["high","max"]}}}"""))
        assertEquals("omp pass names no levels", all, levels("omp-pass", """{"id":"anthropic/claude-opus-5.6","capabilities":["streaming","reasoning"]}"""))
        assertEquals(emptyList<Effort>(), levels("custom-openai", """{"id":"claude-opus-5.6"}"""))
    }

    @Test fun `parallel calls are joined by index and echoed with DeepSeek's reasoning`() {
        provider.stream(
            delta("""{"reasoning_content":"Plan"}"""),
            delta("""{"tool_calls":[{"index":0,"id":"a","type":"function","function":{"name":"write_file","arguments":""}}]}"""),
            delta("""{"tool_calls":[{"index":1,"id":"b","type":"function","function":{"name":"list_files","arguments":"{}"}}]}"""),
            delta("""{"tool_calls":[{"index":0,"function":{"arguments":"{\"path\":\"a.html\","}}]}"""),
            delta("""{"tool_calls":[{"index":0,"function":{"arguments":"\"content\":\"x\"}"}}]}"""),
            delta("{}", "tool_calls"), "[DONE]",
        )
        val events = provider.chat(provider.target("deepseek"), ask("hi", ModelInfo("m", maxOutputTokens = 8_000)))
        assertEquals("Plan", events.reasoning())
        assertEquals("a.html", events.calls()[0].argumentsObject().at("path").text)
        assertEquals("list_files", events.calls()[1].name)
        assertEquals(StopReason.TOOL_USE, events.finished().stop)

        val messages = replay("deepseek", events)
        assertEquals("Plan", messages[2].at("reasoning_content").text)
        assertEquals(listOf("a", "b"), messages.drop(3).map { it.at("tool_call_id").text })
    }

    @Test fun `a whole call in one delta, no index, no id, and the wrong finish reason`() {
        provider.stream(
            delta("""{"tool_calls":[{"function":{"name":"read_file","arguments":{"path":"a.css"}}}]}""", "stop"),
            "[DONE]",
        )
        val events = provider.chat(provider.target("ollama"))
        assertEquals("a.css", events.calls().single().argumentsObject().at("path").text)
        assertTrue(events.calls().single().id.isNotEmpty())
        assertEquals(StopReason.TOOL_USE, events.finished().stop)
    }

    @Test fun `OpenRouter reasoning details go back in order and unchanged`() {
        provider.stream(
            delta("""{"reasoning":"Hm","reasoning_details":[{"type":"reasoning.text","text":"Hm","index":0}]}"""),
            delta("""{"reasoning_details":[{"type":"reasoning.encrypted","data":"E","index":1}]}"""),
            delta("""{"tool_calls":[{"index":0,"id":"a","function":{"name":"list_files","arguments":"{}"}}]}""", "tool_calls"),
        )
        val events = provider.chat(provider.target("openrouter"))
        assertEquals("shown once although it arrives in two fields", "Hm", events.reasoning())
        val details = replay("openrouter", events)[2].at("reasoning_details").arr!!
        assertEquals(listOf("reasoning.text", "reasoning.encrypted"), details.map { it.at("type").text })
    }

    @Test fun `Mistral chunks keep their shape`() {
        provider.stream(
            delta("""{"content":[{"type":"thinking","thinking":[{"type":"text","text":"Let "}]}]}"""),
            delta("""{"content":[{"type":"thinking","thinking":[{"type":"text","text":"me"}]}]}"""),
            delta("""{"content":[{"type":"text","text":"Hi"}]}"""),
            delta("""{"content":"","tool_calls":[{"index":0,"id":"a","function":{"name":"list_files","arguments":"{}"}}]}""", "tool_calls"),
        )
        val events = provider.chat(provider.target("mistral"))
        assertEquals("Let me", events.reasoning())
        assertEquals("Hi", events.text())
        val sent = replay("mistral", events)[2].at("content").arr!!
        assertEquals("Let me", sent[0].at("thinking").arr!![0].at("text").text)
        assertEquals("Hi", sent[1].at("text").text)
    }

    @Test fun `think tags are reasoning, wherever the chunks break`() {
        provider.stream(
            delta("""{"content":"<th"}"""), delta("""{"content":"ink>secret</thi"}"""), delta("""{"content":"nk>\n\nUse <think> tags"}""", "stop"),
        )
        val events = provider.chat(provider.target("together"))
        assertEquals("secret", events.reasoning())
        assertEquals("Use <think> tags", events.text())
        assertEquals("Use <think> tags", events.finished().raw.at("content").text)
    }

    @Test fun `provider differences`() {
        listOf("mistral", "zai", "moonshot", "groq").forEach { _ -> provider.stream(delta("""{"content":"ok"}""", "stop")) }
        val model = ModelInfo("m", maxOutputTokens = 9_000)
        fun body(preset: String) = provider.chat(provider.target(preset), ask("hi", model)).let { provider.next().json().obj!! }
        assertFalse("stream_options" in body("mistral"))
        assertEquals("true", body("zai")["tool_stream"].text)
        assertEquals("9000", body("moonshot")["max_completion_tokens"].text)
        assertNull(body("groq")["max_tokens"])
    }

    @Test fun `a server that ignores streaming still works`() {
        provider.answer(200, """{"choices":[{"message":{"role":"assistant","content":"Hello"},"finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":2}}""")
        val events = provider.chat(provider.target("custom-openai"))
        assertEquals("Hello", events.text())
        assertEquals(StopReason.END, events.finished().stop)
    }

    @Test fun `cut off, filtered, failed and dropped`() {
        val target = provider.target("custom-openai")
        provider.stream(delta("""{"tool_calls":[{"index":0,"id":"a","function":{"name":"write_file","arguments":"{\"pa"}}]}""", "length"))
        provider.chat(target).let {
            assertEquals(StopReason.LENGTH, it.finished().stop)
            assertTrue(it.calls().isEmpty())
        }
        provider.stream(delta("{}", "content_filter"))
        assertEquals(StopReason.REFUSED, provider.chat(target).finished().stop)
        provider.stream(delta("""{"content":"Hal"}"""), """{"error":{"code":502,"message":"Provider returned error"}}""")
        assertEquals(ErrorKind.OVERLOADED, provider.chat(target).error().kind)
        provider.stream(delta("""{"content":"Hal"}"""))
        assertEquals(ErrorKind.BROKEN_STREAM, provider.chat(target).error().kind)
    }
}
