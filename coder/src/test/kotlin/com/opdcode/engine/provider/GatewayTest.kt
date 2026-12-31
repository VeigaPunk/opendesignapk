package com.opdcode.engine.provider

import com.opdcode.engine.ProviderServer
import com.opdcode.engine.TEST_KEY
import com.opdcode.engine.ask
import com.opdcode.engine.json
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.obj
import com.opdcode.engine.net.text
import com.opdcode.engine.usage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Services that offer many companies' models on one key. */
class GatewayTest {
    private val provider = ProviderServer()

    @After fun close() = provider.close()

    private fun wire(preset: String, model: String) = provider.target(preset).forModel(ModelInfo(model)).protocol

    @Test fun `each model is asked in its own format`() {
        listOf("omp-pass", "vercel").forEach {
            assertEquals(Protocol.ANTHROPIC, wire(it, "anthropic/claude-opus-5-6"))
            assertEquals(Protocol.RESPONSES, wire(it, "openai/gpt-6-luna"))
            assertEquals(Protocol.CHAT, wire(it, "google/gemini-4-neon"))
            assertEquals(Protocol.CHAT, wire(it, "deepseek/deepseek-v4.1-flash"))
        }
        assertEquals(Protocol.ANTHROPIC, wire("open-design", "claude-haiku-5.5"))
        assertEquals(Protocol.RESPONSES, wire("open-design", "gpt-6-luna"))
        assertEquals(Protocol.CHAT, wire("open-design", "glm-5.3"))
        val single = provider.target("openrouter")
        assertSame(single, single.forModel(ModelInfo("anthropic/claude-opus-5-6")))
    }

    @Test fun `OpenCode's own list decides the format and address`() {
        val preset = Presets.of("opencode-go")
        val target = Target(preset, preset.protocol, preset.baseUrl, TEST_KEY)
        val claude = target.forModel(ModelInfo("m", protocol = Protocol.ANTHROPIC))
        assertEquals("https://opencode.ai/inference/go/anthropic/v1", claude.baseUrl)
        assertEquals(preset.baseUrl, target.forModel(ModelInfo("m", protocol = Protocol.RESPONSES)).baseUrl)
    }

    @Test fun `Claude through a gateway gets cache marks and none of Anthropic's own extras`() {
        provider.stream(
            """{"type":"message_start","message":{"usage":{"input_tokens":10,"output_tokens":1}}}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":5,"cost":{"total_cost":0.0125}}}""", """{"type":"message_stop"}""",
        )
        val events = provider.chat(provider.target("open-design").forModel(ModelInfo("claude-haiku-5.5")), ask("hi", ModelInfo("claude-haiku-5.5")))
        assertEquals("the price the provider sent is kept", 0.0125, events.usage().cost!!, 1e-12)
        val request = provider.next()
        assertEquals("/v1/messages", request.url.encodedPath)
        assertEquals("Bearer $TEST_KEY", request.headers["Authorization"])
        assertEquals("2023-06-01", request.headers["anthropic-version"])
        val body = request.json()
        assertEquals("ephemeral", body.at("system").arr!!.single().at("cache_control", "type").text)
        assertEquals("ephemeral", body.at("messages").arr!!.last().at("content").arr!!.last().at("cache_control", "type").text)
        assertNull(body.at("cache_control"))
        assertFalse("eager_input_streaming" in body.toString())
    }

    @Test fun `Open Design's list keeps chat models and does not call them tool-less`() {
        provider.answer(
            200,
            """{"data":[{"id":"claude-haiku-5.5","kind":"chat","enabled":true,"context_length":200000,"supported_parameters":["reasoning","include_reasoning"],
               "supports_reasoning":true,"architecture":{"input_modalities":["text","image"]}},{"id":"seedance-2","kind":"video"},{"id":"old","kind":"chat","enabled":false}]}""",
        )
        val model = runBlocking { provider.client.models(provider.target("open-design")) }.single()
        assertNull("nothing was said about tools", model.tools)
        assertEquals(listOf(true, true, true), listOf(model.reasoning, model.vision, model.adaptiveThinking))
    }

    @Test fun `omp pass and OpenCode lists are read with their prices`() {
        provider.answer(
            200,
            """{"data":[{"id":"deepseek/deepseek-v4.1-flash","name":"DeepSeek V4.1 Flash","contextWindow":1000000,"capabilities":["streaming","tools","reasoning"],
               "available":true,"listPrice":{"input":0.15,"output":0.6,"cacheRead":0.003,"cacheWrite":0}},{"id":"x/off","capabilities":["streaming"],"available":false},
               {"id":"x/batch","capabilities":["tools"],"available":true}]}""",
        )
        val pass = runBlocking { provider.client.models(provider.target("omp-pass")) }.single()
        assertEquals(listOf(true, false, true), listOf(pass.tools, pass.vision, pass.reasoning))
        assertEquals(1_000_000L, pass.contextTokens)
        assertEquals(listOf(0.15, 0.6, 0.003), listOf(pass.inputPrice, pass.outputPrice, pass.cachedInputPrice))

        provider.answer(
            200,
            """{"data":[{"id":"subq","type":"chat","recommended_api":"responses","limit":{"context":4194304,"output":64000},"modalities":{"input":["text","image/png"]},
               "capabilities":{"tools":{"supported":true},"reasoning":{"supported":true}},"cost":{"text":{"input":{"price":0.1,"cache":{"read":0.01}},"output":{"price":0.5}}}},
               {"id":"embed","type":"embedding"}]}""",
        )
        val go = runBlocking { provider.client.models(provider.target("opencode-go")) }.single()
        assertEquals(Protocol.RESPONSES, go.protocol)
        assertEquals(listOf(true, true, true), listOf(go.tools, go.vision, go.reasoning))
        assertEquals(listOf(0.1, 0.5, 0.01), listOf(go.inputPrice, go.outputPrice, go.cachedInputPrice))
        assertEquals(4_194_304L, go.contextTokens)
    }

    @Test fun `prices are read from chat answers of providers that send them`() {
        val end = """{"choices":[{"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":5,"completion_tokens":2,"cost":0.004}}"""
        provider.stream(end)
        assertEquals(0.004, provider.chat(provider.target("openrouter")).usage().cost!!, 1e-12)
        provider.stream(end)
        assertNull("another server's number may mean anything", provider.chat(provider.target("custom-openai")).usage().cost)
        assertNotNull(provider.next().json().obj)
    }

    @Test fun `presets have unique ids, sound addresses and https links`() {
        assertEquals(Presets.all.size, Presets.all.map { it.id }.toSet().size)
        assertEquals(listOf("omp-pass", "vercel", "open-design"), Presets.all.take(3).map { it.id })
        Presets.all.filter { !it.customAddress }.forEach { preset ->
            assertTrue(preset.id, preset.baseUrl.startsWith("https://") && !preset.baseUrl.endsWith("/"))
            assertTrue(preset.id, listOfNotNull(preset.keysUrl, preset.accountUrl, preset.signUpUrl).all { it.startsWith("https://") })
        }
        assertEquals("only Open Design has a referral link", listOf("open-design"), Presets.all.filter { it.signUpUrl != null }.map { it.id })
    }
}
