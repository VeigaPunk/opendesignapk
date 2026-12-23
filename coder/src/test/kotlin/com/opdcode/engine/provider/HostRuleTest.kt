package com.opdcode.engine.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostRuleTest {
    private fun allowed(text: String) = HostRule.check(text) is HostCheck.Allowed

    @Test fun `https works everywhere`() {
        Presets.all.filter { !it.customAddress }.forEach { assertTrue(it.baseUrl, allowed(it.baseUrl)) }
    }

    @Test fun `plain http works only at home`() {
        listOf(
            "http://localhost:11434", "http://127.0.0.1:8000/v1", "http://10.0.2.2:8000", "http://192.168.1.5:11434", "http://172.20.0.3",
            "http://169.254.1.1", "http://100.101.102.103", "http://nas", "http://studio.local:1234/v1", "http://[::1]:8000", "http://[fd12::1]",
        ).forEach { assertTrue(it, allowed(it)) }
        listOf(
            "http://api.openai.com/v1", "http://8.8.8.8", "http://172.32.0.1", "http://100.128.0.1", "http://192.168.1.5.evil.com",
            "http://localhost.evil.com", "http://[2001:4860:4860::8888]",
        ).forEach { assertFalse(it, allowed(it)) }
    }

    @Test fun `addresses that hide something are refused`() {
        listOf("", "not a url at all", "https://user:pw@api.example.com", "https://api.example.com/v1?key=1", "ftp://example.com")
            .forEach { assertFalse(it, allowed(it)) }
    }

    @Test fun `a missing scheme and a missing version are filled in`() {
        fun complete(text: String, preset: String) = (completeBaseUrl(text, Presets.of(preset)) as HostCheck.Allowed).text
        assertEquals("http://192.168.1.5:11434/v1", complete("192.168.1.5:11434", "ollama"))
        assertEquals("https://llm.example.com/v1", complete("llm.example.com", "custom-openai"))
        assertEquals("https://llm.example.com/api/v3", complete("https://llm.example.com/api/v3/", "custom-openai"))
        assertEquals("https://api.deepseek.com", complete("https://api.deepseek.com/", "deepseek"))
    }
}
