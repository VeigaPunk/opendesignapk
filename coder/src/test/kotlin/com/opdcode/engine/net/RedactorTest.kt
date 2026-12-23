package com.opdcode.engine.net

import com.opdcode.engine.provider.Presets
import com.opdcode.engine.provider.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RedactorTest {
    @Test fun `known and look-alike keys are hidden`() {
        assertEquals("bad [key hidden] here", Redactor.clean("bad 9f8e7d6c5b4a here", secret = "9f8e7d6c5b4a"))
        listOf("sk-ant-REDACTED", "gsk_abcdefghijkl", "AIzaSyA1234567890abc", "sk-proj-ab***********yz", "Bearer abcdefgh12345678")
            .forEach { assertFalse(it, it in Redactor.clean("Incorrect key: $it provided")) }
    }

    @Test fun `ordinary words stay`() {
        val text = "This key-value request asks for 200000 tokens; the limit is 128000."
        assertEquals(text, Redactor.clean(text))
    }

    @Test fun `a target never prints its key`() {
        val preset = Presets.of("openai")
        assertFalse("hunter2hunter2" in Target(preset, preset.protocol, preset.baseUrl, "hunter2hunter2").toString())
    }
}
