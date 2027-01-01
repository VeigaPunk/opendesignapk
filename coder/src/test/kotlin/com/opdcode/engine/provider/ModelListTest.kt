package com.opdcode.engine.provider

import com.opdcode.engine.ProviderServer
import com.opdcode.engine.net.ApiException
import com.opdcode.engine.net.ErrorKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelListTest {
    private val provider = ProviderServer()

    @After fun close() = provider.close()

    private fun models(preset: String, base: String = "v1") = runBlocking { provider.client.models(provider.target(preset, base)) }

    @Test fun `Anthropic pages are followed and capabilities read`() {
        provider.answer(
            200,
            """{"data":[{"id":"a","display_name":"Model A","max_input_tokens":1000000,"max_tokens":128000,"capabilities":
               {"image_input":{"supported":true},"thinking":{"supported":true,"types":{"adaptive":{"supported":true}}}}}],"has_more":true,"last_id":"a"}""",
        )
        provider.answer(200, """{"data":[{"id":"b","display_name":"Model B"}],"has_more":false,"last_id":"b"}""")
        val models = models("anthropic", base = "")
        assertEquals(listOf("a", "b"), models.map { it.id })
        assertEquals("Model A", models[0].name)
        assertEquals(1_000_000L, models[0].contextTokens)
        assertEquals(true, models[0].vision)
        assertTrue(models[0].adaptiveThinking)
        assertNull(provider.next().url.queryParameter("after_id"))
        assertEquals("a", provider.next().url.queryParameter("after_id"))
    }

    @Test fun `OpenAI's bare list loses what cannot chat`() {
        provider.answer(
            200,
            """{"data":[{"id":"gpt-x"},{"id":"text-embedding-3-large"},{"id":"gpt-image-2"},{"id":"whisper-1"},{"id":"tts-1"},{"id":"davinci-002"},
               {"id":"omni-moderation-latest"},{"id":"gpt-realtime"},{"id":"o9-mini"}]}""",
        )
        assertEquals(listOf("gpt-x", "o9-mini"), models("openai").map { it.id })
    }

    @Test fun `Gemini pages, names and methods`() {
        provider.answer(
            200,
            """{"models":[{"name":"models/gemini-x","displayName":"Gemini X","inputTokenLimit":1048576,"outputTokenLimit":65536,"thinking":true,
               "supportedGenerationMethods":["generateContent"]},{"name":"models/embed","supportedGenerationMethods":["embedContent"]}],"nextPageToken":"p2"}""",
        )
        provider.answer(200, """{"models":[{"name":"models/gemini-y","supportedGenerationMethods":["generateContent"]}]}""")
        val models = models("gemini", base = "v1beta")
        assertEquals(listOf("gemini-x", "gemini-y"), models.map { it.id })
        assertEquals(65_536L, models[0].maxOutputTokens)
        assertEquals(true, models[0].reasoning)
        provider.next()
        assertEquals("p2", provider.next().url.queryParameter("pageToken"))
    }

    @Test fun `OpenRouter prices and badges`() {
        provider.answer(
            200,
            """{"data":[{"id":"x/y","name":"X: Y","context_length":200000,"pricing":{"prompt":"0.000003","completion":"0.000015","input_cache_read":"0.0000003"},
               "supported_parameters":["tools","reasoning"],"architecture":{"input_modalities":["text","image"]},"top_provider":{"max_completion_tokens":64000}},
               {"id":"router/auto","pricing":{"prompt":"-1","completion":"-1"},"supported_parameters":[]}]}""",
        )
        val (model, router) = models("openrouter")
        assertEquals(3.0, model.inputPrice!!, 1e-9)
        assertEquals(15.0, model.outputPrice!!, 1e-9)
        assertEquals(0.3, model.cachedInputPrice!!, 1e-9)
        assertEquals(listOf(true, true, true), listOf(model.tools, model.vision, model.reasoning))
        assertEquals(64_000L, model.maxOutputTokens)
        assertNull("-1 means it depends", router.inputPrice)
        assertEquals(false, router.tools)
    }

    @Test fun `only a complete list can say a model has no tools`() {
        val list = """{"data":[{"id":"kimi-k3.2-flash","kind":"chat","supported_parameters":["reasoning","include_reasoning"]},{"id":"b","supported_parameters":["tools"]}]}"""
        provider.answer(200, list)
        assertEquals("a gateway added by its address", listOf(null, true), models("custom-openai").sortedByDescending { it.id }.map { it.tools })
        provider.answer(200, list)
        assertEquals("OpenRouter's list is complete", listOf(false, true), models("openrouter").sortedByDescending { it.id }.map { it.tools })
    }

    @Test fun `the other shapes providers use`() {
        provider.answer(200, """{"data":[{"id":"a/b","type":"language","context_window":1000,"max_tokens":100,"tags":["tool-use"],"pricing":{"input":"0.000001","output":"0.000002"}},{"id":"c","type":"embedding"}]}""")
        models("vercel").single().let {
            assertEquals(true, it.tools)
            assertEquals(1.0, it.inputPrice!!, 1e-9)
        }
        provider.answer(200, """[{"id":"t/chat","type":"chat","context_length":32768,"pricing":{"input":0.2,"output":0.2}},{"id":"t/image","type":"image"}]""")
        models("together").single().let {
            assertEquals(32_768L, it.contextTokens)
            assertNull("the unit is not documented", it.inputPrice)
        }
        provider.answer(200, """{"data":[{"id":"m1","max_context_length":131072,"capabilities":{"completion_chat":true,"function_calling":true,"vision":false}},{"id":"m2","capabilities":{"completion_chat":false}}]}""")
        models("mistral").single().let {
            assertEquals(131_072L, it.contextTokens)
            assertEquals(false, it.vision)
        }
        provider.answer(200, """{"data":[{"id":"g1","active":true,"context_window":8192},{"id":"g2","active":false}]}""")
        assertEquals(listOf("g1"), models("groq").map { it.id })
    }

    @Test fun `Ollama is asked for what its list leaves out`() {
        provider.answer(200, """{"data":[{"id":"qwen:7b"}]}""")
        provider.answer(200, """{"capabilities":["completion","tools"],"model_info":{"qwen.context_length":32768}}""")
        val model = models("ollama").single()
        assertEquals(true, model.tools)
        assertEquals(false, model.vision)
        assertEquals(32_768L, model.contextTokens)
        provider.next()
        assertEquals("/api/show", provider.next().url.encodedPath)
        assertNull("the model's name decides", model.efforts)
        provider.answer(200, """{"data":[{"id":"gpt-oss"},{"id":"thinker"}]}""")
        repeat(2) { provider.answer(200, """{"capabilities":["completion","thinking"],"thinking":{"values":[false,"low","max"]}}""") }
        assertEquals(listOf(listOf("low", "max"), listOf("low", "max")), models("ollama").map { it.efforts })
    }

    @Test fun `a public list does not prove a key`() {
        provider.answer(401, """{"error":{"message":"No auth credentials found"}}""")
        val failure = assertThrows(ApiException::class.java) { runBlocking { provider.client.checkKey(provider.target("openrouter")) } }
        assertEquals(ErrorKind.KEY_REJECTED, failure.error.kind)
        provider.answer(404, "{}")
        runBlocking { provider.client.checkKey(provider.target("openrouter")) }
    }

    @Test fun `a web page instead of a list is an address problem`() {
        provider.answer(200, "<html>Welcome</html>")
        val failure = assertThrows(ApiException::class.java) { models("custom-openai") }
        assertEquals(ErrorKind.UNEXPECTED, failure.error.kind)
    }
}
