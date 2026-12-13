package com.opdapk.feature.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A template detail only offers an example when one exists as a page. The gateway answers a prompt
 * template's example route with its detail JSON, so that route must never be opened as HTML.
 */
class TemplateExampleTest {

    @Test
    fun aDesignTemplatePointsAtItsRenderedExample() {
        assertEquals(
            OdPaths.designTemplateExample("tpl-1"),
            templateExamplePath(isPrompt = false, id = "tpl-1"),
        )
    }

    @Test
    fun aPromptTemplateHasNoExamplePage() {
        assertNull(templateExamplePath(isPrompt = true, id = "prompt-1"))
    }

    @Test
    fun anEmptyIdHasNoExample() {
        assertNull(templateExamplePath(isPrompt = false, id = ""))
    }
}
