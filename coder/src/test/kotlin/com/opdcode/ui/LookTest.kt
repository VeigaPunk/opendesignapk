package com.opdcode.ui

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.agent.bundledCatalogue
import com.opdcode.ui.common.lookOf
import com.opdcode.ui.workspace.suggestions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LookTest {
    private fun contrast(a: Color, b: Color): Float {
        val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + 0.05f) / (dark + 0.05f)
    }

    @Test fun `every bundled design system gives a headline that can be read on its page`() {
        bundledCatalogue.index.systems.forEach { system ->
            val look = lookOf(system.swatches)
            assertTrue(system.name, contrast(look.page, look.ink) >= 4.5f)
            assertTrue(system.name, contrast(look.page, look.card) < 1.6f)
        }
    }

    @Test fun `a newly picked design system is the first thing offered`() {
        assertEquals("Restyle with Linear", suggestions(ProjectKind.WEB, "Linear").first().label)
        assertTrue(suggestions(ProjectKind.WEB, null).none { "Restyle" in it.label })
        assertTrue(suggestions(ProjectKind.CODE, "Linear").none { "design" in it.request })
    }
}
