package com.opdcode.engine.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyFinderTest {
    private val body = "0123456789abcdefABCDEF0123456789"

    private fun preset(key: String) = KeyFinder.find(key).single().presetId

    @Test fun `a key on its own names its provider`() {
        mapOf(
            "sk-omp-" to "omp-pass", "vck_" to "vercel", "sk-amr-" to "open-design", "sk-ant-api03-" to "anthropic", "sk-or-v1-" to "openrouter",
            "sk-proj-" to "openai", "AIza" to "gemini", "xai-" to "xai", "gsk_" to "groq", "hf_" to "huggingface", "nvapi-" to "nvidia", "sk-cp-" to "minimax",
        ).forEach { (prefix, id) -> assertEquals(prefix, id, preset("  $prefix$body\n")) }
    }

    @Test fun `a key anyone could have made is found without a provider`() {
        assertEquals(listOf(FoundKey(null, "sk-$body")), KeyFinder.find("sk-$body"))
        assertNull(KeyFinder.presetOf("sk-$body"))
        assertTrue(KeyFinder.find("Just some words that were copied").isEmpty())
        assertTrue(KeyFinder.find("https://example.com/a/long/address").isEmpty())
        assertTrue(KeyFinder.find("").isEmpty())
    }

    @Test fun `an env file, a shell line and JSON give every key once`() {
        val env = """
            # my keys
            STENCIL_API_KEY=sk-omp-$body
            export AI_GATEWAY_API_KEY="vck_$body"
            DEEPSEEK_API_KEY = 'sk-$body'
            DATABASE_URL=postgres://user:password@host/db
            "OPENROUTER_API_KEY": "sk-or-v1-$body",
            BACKUP=sk-omp-$body
        """.trimIndent()
        assertEquals(
            listOf("omp-pass" to "sk-omp-$body", "vercel" to "vck_$body", "deepseek" to "sk-$body", "openrouter" to "sk-or-v1-$body"),
            KeyFinder.find(env).map { it.presetId to it.secret },
        )
    }

    @Test fun `a found key does not print itself`() = assertFalse(body in KeyFinder.find("vck_$body").toString())

    @Test fun `no two providers claim the same prefix or variable`() {
        val prefixes = Presets.all.flatMap { it.keyPrefixes }
        val names = Presets.all.flatMap { it.envNames }
        assertEquals(prefixes.toSet().size, prefixes.size)
        assertEquals(names.toSet().size, names.size)
    }
}
