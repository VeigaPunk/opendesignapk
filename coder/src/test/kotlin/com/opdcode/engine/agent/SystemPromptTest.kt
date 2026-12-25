package com.opdcode.engine.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemPromptTest {
    private fun prompt(system: String? = "default", template: String? = "mobile-app", tools: Boolean = true, network: Boolean = false) =
        SystemPrompt.build(bundledCatalogue, system, template, tools, network)

    @Test fun `it carries the chosen design system, tokens and template`() {
        val text = prompt()
        assertTrue("Neutral Modern" in text)
        assertTrue("--accent:" in text)
        assertTrue("@template/assets/template.html" in text)
        assertFalse("metadata for other tools stays out", "triggers:" in text)
    }

    @Test fun `a model without tools gets the side files and the file format`() {
        val text = prompt(tools = false)
        assertTrue("```file:index.html" in text)
        assertTrue("### assets/template.html" in text)
        assertFalse("write_file" in text)
        assertFalse("check_preview" in text)
    }

    @Test fun `the same choices always give the same bytes`() = assertEquals(prompt(), prompt())

    @Test fun `it works with nothing chosen and stays a reasonable size with everything`() {
        assertTrue("Active design system" !in prompt(null, null))
        bundledCatalogue.index.systems.forEach { system ->
            assertTrue(system.id, prompt(system.id, "waitlist-page").length < 110_000)
        }
    }

    @Test fun `a code project is told about languages and running, not about web design`() {
        fun code(tools: Boolean) = SystemPrompt.build(bundledCatalogue, "default", "mobile-app", tools, false, ProjectKind.CODE)
        assertTrue("in any language" in code(true) && "run_code" in code(true))
        assertFalse("Neutral Modern" in code(true))
        assertFalse("run_code" in code(false))
        assertTrue("```file:" in code(false))
        assertTrue(code(true).length < 8_000)
    }
}
