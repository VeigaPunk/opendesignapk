package com.opdcode.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdapk.core.designsystem.theme.OpdTheme
import com.opdcode.AppGraph
import com.opdcode.data.KeyDraft
import com.opdcode.data.testCipher
import com.opdcode.engine.ProviderServer
import com.opdcode.engine.agent.PreviewChecker
import com.opdcode.engine.agent.PreviewReport
import com.opdcode.engine.agent.json
import com.opdcode.engine.provider.Protocol
import com.opdcode.ui.common.LocalGraph
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h780dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    @get:Rule val compose = createComposeRule()
    private val provider = ProviderServer()
    private lateinit var graph: AppGraph

    @Before fun open() {
        graph = AppGraph(ApplicationProvider.getApplicationContext(), testCipher(), provider.client, { PreviewChecker { _, _ -> PreviewReport("ok") } })
        // The system's permission dialog has no place in a JVM test.
        graph.settings.update { it.copy(askedForNotifications = true) }
    }

    @After fun close() = provider.close()

    private fun show() = compose.setContent {
        OpdTheme { CompositionLocalProvider(LocalGraph provides graph) { CoderApp(null) {} } }
    }

    private fun waitForText(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun `from a fresh install to a built page with nothing but a key`() {
        show()
        compose.onNodeWithText("Describe a website. Watch it get built on your phone.").assertIsDisplayed()
        compose.onNodeWithText("13 more").performClick()
        compose.onNodeWithText("Other (OpenAI-compatible)").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("Key", substring = true)).performScrollTo().performTextInput("sk-0123456789abWXYZ")
        compose.onNodeWithText("Server address").performScrollTo().performTextInput(provider.server.url("/v1").toString())
        provider.answer(200, """{"data":[{"id":"maker-1"}]}""")
        provider.answer(200, """{"data":[{"id":"maker-1"}]}""")
        compose.onNodeWithText("Check key and start").performScrollTo().performClick()

        waitForText("What should it be?")
        compose.onNodeWithText("Pick a model and build").assertIsNotEnabled()
        compose.onNodeWithText("What should it be?").performTextInput("A bakery page")
        compose.onNodeWithText("Pick a model and build").assertIsEnabled().performClick()
        waitForText("maker-1")
        provider.stream(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c","function":{"name":"write_file","arguments":${JsonPrimitive(json("path" to "index.html", "content" to "<h1>Bread</h1>"))}}}]},"finish_reason":"tool_calls"}]}""",
        )
        provider.stream("""{"choices":[{"delta":{"content":"Your **bakery** page is ready."},"finish_reason":"stop"}],"usage":{"prompt_tokens":1200,"completion_tokens":80}}""")
        compose.onNodeWithText("maker-1").performClick()

        waitForText("Your bakery page is ready.")
        compose.onNodeWithText("Wrote index.html").assertIsDisplayed()
        compose.onNodeWithText("Undo these changes").assertIsDisplayed()
        compose.onNodeWithText("Code").performClick()
        waitForText("index.html")
        compose.onNodeWithText("index.html").performClick()
        waitForText("<h1>Bread</h1>")
        assertEquals("A bakery page", graph.projects.projects.value.single().name)
    }

    @Test fun `a wrong key is explained and nothing is saved until asked`() {
        show()
        compose.onNodeWithText("Check key and start").performScrollTo().performClick()
        compose.onNodeWithText("Paste the key.").assertIsDisplayed()
        compose.onNodeWithText("13 more").performScrollTo().performClick()
        compose.onNodeWithText("Other (OpenAI-compatible)").performScrollTo().performClick()
        compose.onNodeWithText("Server address").performScrollTo().performTextInput(provider.server.url("/v1").toString())
        provider.answer(401, "{}")
        compose.onNodeWithText("Check key and start").performScrollTo().performClick()
        waitForText("Key rejected")
        assertTrue(graph.keys.keys.value.isEmpty())
        compose.onNodeWithText("Save anyway").performScrollTo().performClick()
        assertEquals(1, graph.keys.keys.value.size)
    }

    @Test fun `every screen behind settings opens and closes`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        show()
        compose.onNodeWithContentDescription("Settings and keys").performClick()
        compose.onNodeWithText("Keys").performClick()
        compose.onNodeWithText("Desk").performClick()
        compose.onNodeWithText("Delete this key").performScrollTo().assertIsDisplayed()
        repeat(2) { compose.onNodeWithContentDescription("Back").performClick() }
        compose.onNodeWithText("Open-source licences").performScrollTo().performClick()
        compose.onNodeWithText("Kotlin standard library").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Light").performScrollTo().performClick()
        assertEquals(com.opdcode.data.ThemeMode.LIGHT, graph.settings.settings.value.theme)
    }

    @Test fun `what was typed and picked survives a recreated activity`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        val restoration = StateRestorationTester(compose)
        restoration.setContent { OpdTheme { CompositionLocalProvider(LocalGraph provides graph) { CoderApp(null) {} } } }
        compose.onNodeWithText("New project").performClick()
        compose.onNodeWithText("What should it be?").performTextInput("A tea shop")
        compose.onNodeWithText("Design system").performClick()
        compose.onNodeWithText("Neutral Modern").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("A tea shop").assertIsDisplayed()
        compose.onNodeWithText("Neutral Modern").assertIsDisplayed()
    }
}
