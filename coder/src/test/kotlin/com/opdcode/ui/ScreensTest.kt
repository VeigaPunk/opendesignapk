package com.opdcode.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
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

    /** The field for the request on the home screen. */
    private fun request() = compose.onNode(hasSetTextAction())

    private fun waitForText(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun `from a fresh install to a built page with nothing but a key`() {
        show()
        compose.onNodeWithText("Describe it. Watch it get built on your phone.").assertIsDisplayed()
        compose.onNodeWithText("18 more").performClick()
        compose.onNodeWithText("Other (OpenAI-compatible)").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("Key", substring = true)).performScrollTo().performTextInput("sk-0123456789abWXYZ")
        compose.onNodeWithText("Server address").performScrollTo().performTextInput(provider.server.url("/v1").toString())
        provider.answer(200, """{"data":[{"id":"maker-1"}]}""")
        provider.answer(200, """{"data":[{"id":"maker-1"}]}""")
        compose.onNodeWithText("Check key and start").performScrollTo().performClick()

        waitForText("What should we make?")
        compose.onNodeWithText("Build it").assertIsNotEnabled()
        request().performTextInput("A bakery page")
        compose.onNodeWithText("Build it").assertIsEnabled().performClick()
        waitForText("maker-1")
        provider.stream(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c","function":{"name":"write_file","arguments":${JsonPrimitive(json("path" to "index.html", "content" to "<h1>Bread</h1>"))}}}]},"finish_reason":"tool_calls"}]}""",
        )
        provider.stream("""{"choices":[{"delta":{"content":"Your **bakery** page is ready."},"finish_reason":"stop"}],"usage":{"prompt_tokens":1200,"completion_tokens":80}}""")
        compose.onNodeWithText("maker-1").performClick()

        waitForText("Your bakery page is ready.")
        compose.onNodeWithText("Wrote index.html").assertIsDisplayed()
        compose.onNodeWithText("Undo these changes").assertIsDisplayed()
        compose.onNodeWithText("See the page").assertIsDisplayed()
        compose.onNodeWithText("Refine the design").performClick()
        compose.onNode(hasSetTextAction() and hasText("Look at the page the way a demanding designer would", substring = true)).assertExists()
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
        compose.onNodeWithText("18 more").performScrollTo().performClick()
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
        compose.onNodeWithText("Keys and usage").performClick()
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
        request().performTextInput("A tea shop")
        compose.onNodeWithText("Design system").performClick()
        compose.onNodeWithText("Neutral Modern").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("A tea shop").assertIsDisplayed()
        compose.onNodeWithText("Neutral Modern").assertIsDisplayed()
    }

    private fun copy(text: String) {
        val context: Context = ApplicationProvider.getApplicationContext()
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", text))
    }

    @Test fun `a copied key without a known owner waits for the person to choose`() {
        copy("0123456789abcdef0123WXYZ")
        show()
        compose.onNodeWithText("Paste a copied key").performClick()
        waitForText("Choose whose key this is")
        compose.onNodeWithText("24 characters, ends in WXYZ").performScrollTo().assertIsDisplayed()
        assertEquals("nothing was sent anywhere", 0, provider.server.requestCount)
    }

    @Test fun `typing a key picks its provider`() {
        show()
        compose.onNode(hasSetTextAction() and hasText("omp pass key", substring = true)).performScrollTo().performTextInput("vck_0123456789abcdefWXYZ")
        compose.onNodeWithText("Vercel key").assertExists()
        compose.onNodeWithText("Get a key from Vercel").assertExists()
    }

    @Test fun `usage is on the home screen and in full behind it`() {
        val key = graph.keys.save(KeyDraft(null, "omp-pass", "My pass", Protocol.CHAT, provider.server.url("/v1").toString(), "sk-omp-0123456789abcdef"))
        provider.answer(200, """{"plan":{"name":"Pro"},"windows":{"rolling5h":{"usedFraction":0.42},"weekly7d":{"usedFraction":0.1}}}""")
        graph.ledger.add(key.id, "deepseek/deepseek-v4.1-flash", com.opdcode.engine.protocol.TokenUsage(12_000, 900), 0.02)
        show()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("42% used", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("My pass. 5 hours: 42% used. Open keys and usage").performClick()
        compose.onNodeWithText("Keys and usage").assertIsDisplayed()
        compose.onNodeWithText("42% used", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("1 answer · 12K in · 900 out · $0.02", useUnmergedTree = true).assertExists()
    }

    @Test fun `a code project has no design choices and a Run tab`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        show()
        compose.onNodeWithText("Any code").performClick()
        compose.onNodeWithText("Design system").assertDoesNotExist()
        compose.onNodeWithContentDescription("More ways to start").performClick()
        compose.onNodeWithText("Start with an empty project").performClick()
        compose.onNodeWithText("Run").performClick()
        waitForText("Nothing to show yet")
        assertEquals(com.opdcode.engine.agent.ProjectKind.CODE, graph.projects.projects.value.single().kind)
    }

    @Test fun `a template brings its example but leaves the person's own words alone`() {
        show()
        compose.onNodeWithText("Look around first").performScrollTo().performClick()
        val starter = graph.catalogue.template("waitlist-page")!!.starter
        compose.onNodeWithText("Waitlist").performClick()
        request().assertTextContains(starter)
        compose.onNodeWithText("Gamified app").performClick()
        request().assertTextContains(graph.catalogue.template("gamified-app")!!.starter)
        request().performTextReplacement("Mine")
        compose.onNodeWithText("Waitlist").performClick()
        request().assertTextContains("Mine")
    }

    @Test fun `a project can be pinned, copied and deleted from the home screen`() {
        graph.projects.create("Older", null, null, null).let { graph.projects.folder(it.id).files.write("index.html", "<h1>Old</h1>".toByteArray()) }
        Thread.sleep(5)
        graph.projects.create("Newer", null, null, null)
        show()
        fun choose(entry: String) {
            compose.onNode(hasScrollToNodeAction() and hasAnyDescendant(hasText("What should we make?") or hasText("Your projects")))
                .performScrollToNode(hasContentDescription("Options for Older"))
            compose.onNodeWithContentDescription("Options for Older").performClick()
            compose.onNodeWithText(entry).performClick()
        }
        choose("Pin to the top")
        assertEquals(listOf("Older", "Newer"), graph.projects.projects.value.map { it.name })
        choose("Duplicate")
        compose.waitUntil(5_000) { graph.projects.projects.value.size == 3 }
        val copy = graph.projects.projects.value.single { it.name == "Older copy" }
        assertEquals("<h1>Old</h1>", graph.projects.folder(copy.id).files.readText("index.html"))
        choose("Delete")
        compose.onNode(hasText("Delete") and hasClickAction()).performClick()
        assertEquals(setOf("Newer", "Older copy"), graph.projects.projects.value.map { it.name }.toSet())
    }
}
