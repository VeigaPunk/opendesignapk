package com.opdcode.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdapk.core.connect.Services
import com.opdapk.core.connect.Services.Companion.answer
import com.opdapk.core.designsystem.theme.OpdTheme
import com.opdcode.AppGraph
import com.opdcode.data.KeyDraft
import com.opdcode.data.ModelRef
import com.opdcode.data.testCipher
import com.opdcode.engine.ProviderServer
import com.opdcode.engine.agent.PreviewChecker
import com.opdcode.engine.agent.PreviewReport
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.agent.json
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.text
import com.opdcode.engine.provider.Effort
import com.opdcode.engine.provider.Protocol
import com.opdcode.engine.search.SearchService
import com.opdcode.engine.skills.Skill
import com.opdcode.engine.skills.SkillOffer
import com.opdcode.engine.skills.SkillShop
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.Messages
import com.opdcode.ui.skills.OfferScreen
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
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
    private val services = Services()
    private lateinit var graph: AppGraph

    @Before fun open() {
        graph = AppGraph(ApplicationProvider.getApplicationContext(), testCipher(), provider.client, { PreviewChecker { _, _ -> PreviewReport("ok") } }, services.http)
        // The system's permission dialog has no place in a JVM test.
        graph.settings.update { it.copy(askedForNotifications = true) }
    }

    @After fun close() {
        provider.close()
        services.close()
    }

    private fun show() = compose.setContent {
        OpdTheme { CompositionLocalProvider(LocalGraph provides graph) { CoderApp(null) {} } }
    }

    /** Opens a keyboard over the app and checks that the page ends right at its top edge, without an empty band. */
    private fun assertPageMeetsKeyboard(view: View) {
        val keyboard = 600
        compose.runOnUiThread {
            view.rootView.dispatchApplyWindowInsets(
                WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 48))
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboard))
                    .setVisible(WindowInsets.Type.ime(), true).build(),
            )
        }
        compose.waitForIdle()
        val window = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom
        val page = compose.onAllNodes(hasScrollAction()).onFirst().fetchSemanticsNode().boundsInRoot.bottom
        assertEquals(window - keyboard, page, 1f)
    }

    @Test fun `the keyboard leaves no empty band while a key is typed`() {
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            OpdTheme { CompositionLocalProvider(LocalGraph provides graph) { CoderApp(null) {} } }
        }
        compose.onNodeWithText("Describe it. Watch it get built on your phone.").assertIsDisplayed()
        assertPageMeetsKeyboard(view)
    }

    @Test fun `the keyboard leaves no empty band under the request`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            OpdTheme { CompositionLocalProvider(LocalGraph provides graph) { CoderApp(null) {} } }
        }
        waitForText("What is on your mind?")
        assertPageMeetsKeyboard(view)
    }

    /** The field for the request on the home screen. */
    private fun request() = compose.onNode(hasSetTextAction())

    private fun waitForText(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun `web search is tried out with the pass, pinned, and switched off`() {
        graph.keys.save(KeyDraft(null, "omp-pass", "", Protocol.CHAT, provider.server.url("/v1").toString(), "sk-omp-0123456789ab"))
        // By address, as the home screen asks the same server how full the pass is.
        var refusing = false
        provider.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when {
                request.url.encodedPath != "/v1/search" -> MockResponse(code = 404, body = "{}")
                refusing -> MockResponse(code = 401, body = "{}")
                else -> MockResponse(body = """{"results":[{"url":"https://kotlinlang.org/new","title":"What is new","excerpts":["x"]}]}""")
            }
        }
        show()
        compose.onNodeWithContentDescription("Settings and keys").performClick()
        compose.onNodeWithText("On, with omp pass").performScrollTo().performClick()
        compose.onNodeWithText("Try a search").performScrollTo().performClick()
        waitForText("Answered by omp pass")
        compose.onNodeWithText("What is new").performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("omp pass").performScrollTo().performClick()
        assertEquals(SearchService.OMP_PASS, graph.settings.settings.value.searchWith)
        refusing = true
        compose.onNodeWithText("Try a search").performScrollTo().performClick()
        waitForText("The search failed")
        compose.onNodeWithText("omp pass: the key was rejected", substring = true).performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("Let the model search the web").performScrollTo().performClick()
        compose.onNodeWithText("Try a search").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Web search").assertTextContains("Off")
    }

    @Test fun `changing the app says what it needs first and opens the source once it is there`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        val source = graph.projects.create("OPD Code itself", null, null, null)
        show()
        compose.onNodeWithContentDescription("Settings and keys").performClick()
        compose.onNodeWithText("Change this app").performScrollTo().performClick()
        compose.onNodeWithText("Signing key").assertExists()
        compose.onNodeWithText("Bring it in").performScrollTo().performClick()
        compose.onNodeWithText("Connect GitHub first").assertExists()
        graph.projects.update(source.id) { it.copy(own = true) }
        compose.onNodeWithText("Open it").performScrollTo().performClick()
        compose.onNodeWithText("OPD Code itself").assertExists()
        compose.onNodeWithText("Install").assertDoesNotExist()
    }

    // The size is small for the reason given at the other test with a text field in a dialog.
    @Config(qualifiers = "w320dp-h470dp-mdpi")
    @Test fun `a search key of one's own is added, used and removed`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        show()
        compose.onNodeWithContentDescription("Settings and keys").performClick()
        compose.onNodeWithText("Web search").performScrollTo().performClick()
        compose.onNodeWithText("Brave").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("Key")).performTextInput("two words")
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("no spaces", substring = true).assertExists()
        compose.onNode(hasSetTextAction() and hasText("Key")).performTextReplacement("BSA-0123456789wxyz")
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("ending in wxyz", substring = true).assertExists()
        assertEquals(SearchService.BRAVE, graph.settings.settings.value.searchWith)
        compose.onNodeWithText("Change key").performScrollTo().performClick()
        compose.onNodeWithText("Remove this key").performClick()
        compose.waitForIdle()
        assertEquals(null, graph.settings.settings.value.searchWith)
        assertTrue(graph.searchKeys.keys.value.isEmpty())
    }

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

        waitForText("What is on your mind?")
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
        compose.onNodeWithText("Website").performClick()
        compose.onNodeWithText("What should we make?").assertIsDisplayed()
        request().performTextInput("A bakery page")
        compose.onNodeWithContentDescription("Build it").assertIsEnabled().performClick()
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

    @Test fun `one message, some of them or the whole chat is copied`() {
        val key = graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, provider.server.url("/v1").toString(), ""))
        graph.settings.used(ModelRef(key.id, "maker-1"))
        show()
        request().performTextInput("What is rye?")
        provider.stream("""{"choices":[{"delta":{"content":"Rye is a **grain**."},"finish_reason":"stop"}]}""")
        compose.onNodeWithText("Any code").performClick()
        compose.onNodeWithContentDescription("Build it").performClick()
        waitForText("Rye is a grain.")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("No files were changed").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithContentDescription("Copy your message").performClick()
        assertEquals("What is rye?", copied())
        compose.onNodeWithContentDescription("Copy this answer").performScrollTo().performClick()
        assertEquals("Rye is a **grain**.", copied())

        val whole = "**You**\n\nWhat is rye?\n\n**OPD Code**\n\nRye is a **grain**."
        compose.onNodeWithContentDescription("Select all messages").performClick()
        compose.onNodeWithText("2 of 2").assertIsDisplayed()
        compose.onNodeWithText("Copy").performClick()
        assertEquals(whole, copied())
        compose.onNodeWithText("2 of 2").assertDoesNotExist()

        compose.onNodeWithContentDescription("Select all messages").performClick()
        compose.onNodeWithContentDescription("You: What is rye?").performClick()
        compose.onNodeWithText("1 of 2").assertIsDisplayed()
        compose.onNodeWithText("Copy").performClick()
        assertEquals("Rye is a **grain**.", copied())

        compose.onNodeWithContentDescription("Project menu").performClick()
        compose.onNodeWithText("Copy the whole chat").performClick()
        assertEquals(whole, copied())
    }

    @Test fun `the input bar opens a chat outside any project, which becomes one when something is made`() {
        val key = graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, provider.server.url("/v1").toString(), ""))
        graph.settings.used(ModelRef(key.id, "maker-1"))
        show()
        compose.onNodeWithText("Design system").assertDoesNotExist()
        request().performTextInput("What is rye?")
        provider.stream("""{"choices":[{"delta":{"content":"Rye is a grain."},"finish_reason":"stop"}]}""")
        compose.onNodeWithContentDescription("Send").performClick()
        waitForText("Rye is a grain.")
        compose.onNodeWithText("Ask anything").assertExists()
        compose.onNodeWithText("Preview").assertDoesNotExist()
        compose.onNodeWithText("No files were changed").assertDoesNotExist()
        assertEquals(ProjectKind.CHAT, graph.projects.projects.value.single().kind)

        compose.onNodeWithContentDescription("Chat menu").performClick()
        compose.onNodeWithText("Push to GitHub").assertDoesNotExist()
        compose.onNodeWithText("New chat").performClick()
        compose.onNodeWithText("Ask a question", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNode(hasScrollToNodeAction() and hasAnyDescendant(hasText("What is on your mind?"))).performScrollToNode(hasText("What is rye?"))
        compose.onNodeWithText("Your chats").assertExists()
        compose.onNodeWithText("Your projects").assertDoesNotExist()
        compose.onNodeWithText("What is rye?").performClick()

        provider.stream(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c","function":{"name":"write_file","arguments":${JsonPrimitive(json("path" to "index.html", "content" to "<h1>Rye</h1>"))}}}]},"finish_reason":"tool_calls"}]}""",
        )
        provider.stream("""{"choices":[{"delta":{"content":"The page is ready."},"finish_reason":"stop"}]}""")
        request().performTextInput("Make a page about it")
        compose.onNodeWithContentDescription("Send").performClick()
        waitForText("The page is ready.")
        waitForText("See the page")
        compose.onNodeWithText("Preview").assertExists()
        compose.onNodeWithText("Rye is a grain.").assertExists()
        assertEquals(ProjectKind.WEB, graph.projects.projects.value.single { it.name == "What is rye?" }.kind)
    }

    @Test fun `what starts without a request is a project, not an empty chat`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        show()
        compose.onNodeWithContentDescription("More ways to start").performClick()
        compose.onNodeWithText("Start with an empty project").performClick()
        compose.onNodeWithText("Preview").assertIsDisplayed()
        assertEquals(ProjectKind.WEB, graph.projects.projects.value.single().kind)
    }

    private fun copied(): String {
        val context: Context = ApplicationProvider.getApplicationContext()
        return context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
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
        compose.onNodeWithText("Website").performClick()
        compose.onNodeWithText("Design system").performClick()
        compose.onNodeWithText("Neutral Modern").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("A tea shop").assertIsDisplayed()
        compose.onNodeWithText("Neutral Modern").assertIsDisplayed()
    }

    @Test fun `an effort is picked beside the model and sent with the request`() {
        val key = graph.keys.save(KeyDraft(null, "open-design", "Go", Protocol.CHAT, provider.server.url("/v1").toString(), "sk-amr-0123456789abcdef"))
        provider.answer(200, """{"data":[{"id":"deepseek-v4.1-flash-1214","supports_reasoning":true},{"id":"plain"}]}""")
        kotlinx.coroutines.runBlocking { graph.models.refresh(key.id) }
        val model = ModelRef(key.id, "deepseek-v4.1-flash-1214")
        graph.settings.used(ModelRef(key.id, "plain"))
        show()
        compose.onNodeWithText("plain").assertIsDisplayed()
        compose.onNodeWithText("Effort").assertDoesNotExist()
        compose.runOnIdle { graph.settings.used(model) }
        compose.onNodeWithText("plain").performClick()
        compose.onAllNodesWithText("deepseek-v4.1-flash-1214")[0].performClick()
        compose.onNodeWithText("Effort").performClick()
        compose.onNodeWithText("The provider decides").assertIsDisplayed()
        compose.onNodeWithText("Max").performClick()
        compose.onNodeWithText("Max effort").assertIsDisplayed()
        assertEquals(Effort.MAX, graph.settings.settings.value.effort(model))
    }

    @Test fun `Claude and GPT offer their effort too, with the steps the model has`() {
        val claude = graph.keys.save(KeyDraft(null, "anthropic", "", Protocol.ANTHROPIC, provider.server.url("/").toString(), "sk-ant-0123456789abcdef"))
        val gpt = graph.keys.save(KeyDraft(null, "openai", "", Protocol.RESPONSES, provider.server.url("/v1").toString(), "sk-proj-0123456789abcdef"))
        assertEquals(Effort.entries.toList(), graph.efforts(ModelRef(claude.id, "claude-sonnet-5-6")))
        assertEquals(emptyList<Effort>(), graph.efforts(ModelRef(gpt.id, "gpt-4.1")))
        graph.settings.used(ModelRef(gpt.id, "gpt-5.1"))
        show()
        compose.onNodeWithText("Effort").performClick()
        compose.onNodeWithText("Low").assertIsDisplayed()
        compose.onNodeWithText("Max").assertDoesNotExist()
        compose.onNodeWithText("High").performClick()
        compose.onNodeWithText("High effort").assertIsDisplayed()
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
        assertEquals(ProjectKind.CODE, graph.projects.projects.value.single().kind)
    }

    @Test fun `a template brings its example but leaves the person's own words alone`() {
        show()
        compose.onNodeWithText("Look around first").performScrollTo().performClick()
        val starter = graph.catalogue.template("waitlist-page")!!.starter
        compose.onNodeWithText("Waitlist").performClick()
        request().assertTextContains(starter)
        compose.onNodeWithText("What should we make?").assertIsDisplayed()
        compose.onNodeWithText("Gamified app").performClick()
        request().assertTextContains(graph.catalogue.template("gamified-app")!!.starter)
        compose.onNodeWithContentDescription("Surprise me with an idea").performClick()
        assertTrue(graph.catalogue.index.templates.any { it.id != "gamified-app" && compose.onAllNodesWithText(it.starter).fetchSemanticsNodes().isNotEmpty() })
        request().performTextReplacement("Mine")
        compose.onNodeWithText("Waitlist").performClick()
        request().assertTextContains("Mine")
        compose.onNodeWithContentDescription("Surprise me with an idea").assertDoesNotExist()
    }

    // A small phone, for the same reason as at the dialog for a new name below.
    @Config(qualifiers = "w320dp-h470dp-mdpi")
    @Test fun `a thread is started, reviewed and merged on the screens`() {
        val key = graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, provider.server.url("/v1").toString(), ""))
        val project = graph.projects.create("Bakery", null, null, ModelRef(key.id, "m"))
        val files = graph.projects.folder(project.id).files
        files.write("index.html", "<h1>Bakery</h1>\n<p>Cake</p>\n")
        provider.respond { asked ->
            if (asked.at("messages").arr!!.last().at("role").text == "tool") """{"choices":[{"delta":{"content":"Jam is in"},"finish_reason":"stop"}]}"""
            else """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c","function":{"name":"edit_file","arguments":${JsonPrimitive("""{"path":"index.html","old_text":"Cake","new_text":"Jam"}""")}}}]},"finish_reason":"tool_calls"}]}"""
        }
        show()
        compose.onNode(hasScrollToNodeAction() and hasAnyDescendant(hasText("What is on your mind?") or hasText("Your projects")))
            .performScrollToNode(hasText("Bakery"))
        compose.onNodeWithText("Bakery").performClick()
        compose.onNodeWithText("Threads").performClick()
        waitForText("No threads yet")
        compose.onNodeWithText("New thread").performClick()
        compose.onNode(hasSetTextAction() and hasText("What should it do?")).performTextReplacement("Sell jam instead of cake")
        compose.onNodeWithText("Start").performClick()
        waitForText("Ready for review")
        compose.onNodeWithText("Threads 1").assertIsDisplayed()
        compose.onNodeWithText("1 file changed", substring = true).performClick()
        waitForText("Jam is in")
        compose.onNodeWithText("thread/sell-jam-instead-of-cake").assertIsDisplayed()
        compose.onNodeWithText("Review").performClick()
        waitForText("<p>Jam</p>")
        compose.onNodeWithText("<p>Cake</p>").assertIsDisplayed()
        assertTrue("Cake" in files.readText("index.html"))
        compose.onNodeWithText("Merge").performClick()
        waitForText("Write here to go on with the newest files")
        assertTrue("Jam" in files.readText("index.html"))
        compose.onNodeWithContentDescription("Back").performClick()
        waitForText("Resolved")
        // The project's chat knows about it.
        compose.onNodeWithText("Chat").performClick()
        waitForText("Jam is in")
        assertEquals("only the project is on the home screen", 1, graph.projects.projects.value.count { it.thread == null })
    }

    @Test fun `a project can be pinned, copied and deleted from the home screen`() {
        graph.projects.create("Older", null, null, null).let { graph.projects.folder(it.id).files.write("index.html", "<h1>Old</h1>".toByteArray()) }
        Thread.sleep(5)
        graph.projects.create("Newer", null, null, null)
        show()
        fun choose(entry: String) {
            compose.onNode(hasScrollToNodeAction() and hasAnyDescendant(hasText("What is on your mind?") or hasText("Your projects")))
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

    @Test fun `an unsaved edit survives switching tabs and discard returns to the file`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        val project = graph.projects.create("Bakery", null, null, null)
        val files = graph.projects.folder(project.id).files
        files.write("index.html", "<h1>Bread</h1>".toByteArray())
        files.write("about.html", "<p>About</p>".toByteArray())
        show()

        waitForText("Bakery")
        compose.onNodeWithText("Bakery").performClick()
        compose.onNodeWithText("Code").performClick()
        waitForText("index.html")
        compose.onNodeWithText("index.html").performClick()
        waitForText("<h1>Bread</h1>")
        compose.onNodeWithContentDescription("Edit").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("<h1>New</h1>")

        compose.onNodeWithText("Chat").performClick()
        compose.onNodeWithText("Code").performClick()
        compose.onNode(hasSetTextAction()).assertTextContains("<h1>New</h1>")

        val backs = compose.onAllNodesWithContentDescription("Back")
        val tops = backs.fetchSemanticsNodes().map { it.boundsInRoot.top }
        backs[tops.indices.maxBy { tops[it] }].performClick()
        compose.onNodeWithText("Discard your changes?").assertIsDisplayed()
        compose.onNodeWithText("Discard").performClick()

        compose.onNodeWithText("<h1>Bread</h1>").assertIsDisplayed()
        compose.onNodeWithText("about.html").assertDoesNotExist()
        assertEquals("<h1>Bread</h1>", files.readText("index.html"))
    }

    // At the size above, Robolectric lays out any text field in a dialog again and again and never goes idle.
    @Config(qualifiers = "w320dp-h470dp-mdpi")
    @Test fun `renaming a file onto an existing name is refused in the dialog`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        val project = graph.projects.create("Bakery", null, null, null)
        val files = graph.projects.folder(project.id).files
        files.write("index.html", "<h1>Bread</h1>".toByteArray())
        files.write("about.html", "<p>About</p>".toByteArray())
        show()

        compose.onNode(hasScrollToNodeAction() and hasAnyDescendant(hasText("What is on your mind?") or hasText("Your projects")))
            .performScrollToNode(hasText("Bakery"))
        compose.onNodeWithText("Bakery").performClick()
        compose.onNodeWithText("Code").performClick()
        waitForText("index.html")
        compose.onNodeWithText("index.html").performClick()
        waitForText("<h1>Bread</h1>")

        compose.onNodeWithContentDescription("More for this file").performClick()
        compose.onNodeWithText("Rename or move").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("about.html")

        compose.onNodeWithText("There already is a file with this name.").assertIsDisplayed()
        compose.onNodeWithText("Rename").assertIsNotEnabled()
        compose.onNodeWithText("Rename or move").assertIsDisplayed()
        assertEquals("<h1>Bread</h1>", files.readText("index.html"))
        assertEquals("<p>About</p>", files.readText("about.html"))
    }

    @Test fun `a project goes to a new repository, with the sign-in on the way`() {
        val repo = "api.github.com/repos/me/Bakery"
        services.on("GET api.github.com/user", """{"login":"me"}""")
        services.on("POST api.github.com/user/repos", """{"full_name":"me/Bakery","private":true,"default_branch":"main","permissions":{"push":true}}""")
        services.on("GET $repo/git/ref/heads/main", """{"object":{"sha":"c1"}}""")
        services.on("GET $repo/git/trees/*", """{"tree":[]}""")
        services.on("POST $repo/git/trees", """{"sha":"t2"}""")
        services.on("POST $repo/git/commits", """{"sha":"c2"}""")
        services.on("PATCH $repo/git/refs/heads/main") { answer(200, "{}") }
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        val project = graph.projects.create("Bakery", null, null, null)
        graph.projects.folder(project.id).files.write("index.html", "<h1>Bread</h1>".toByteArray())
        show()

        waitForText("Bakery")
        compose.onNodeWithText("Bakery").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Project menu").performClick()
        compose.onNodeWithText("Push to GitHub").performClick()
        waitForText("Token")
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        waitForText("Enter “Token” first.")
        compose.onNode(hasSetTextAction() and hasText("Token", substring = true)).performScrollTo().performTextInput("ghp_0123456789abcdef")
        compose.onNodeWithText("Connect").performScrollTo().performClick()

        waitForText("New repository")
        compose.onNodeWithText("Create it and push").performScrollTo().performClick()
        waitForText("Pushed 1 file in me/Bakery, branch main.")
        compose.onNodeWithText("Open it in the browser").assertExists()
        assertEquals("me/Bakery", graph.cloud.links(project.id).github?.repository)
        // The next time it goes to the same place.
        compose.onNodeWithText("Push").assertExists()
        compose.onNodeWithText("me/Bakery").assertExists()
        assertEquals(emptyList<String>(), services.unexpected.toList())
    }

    @Test fun `always allow everything is on and can be switched off in settings`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        show()
        compose.onNodeWithContentDescription("Settings and keys").performClick()
        compose.onNodeWithText("Always allow everything").assertIsOn().performClick()
        compose.onNodeWithText("Always allow everything").assertIsOff()
        assertEquals(false, graph.settings.settings.value.allowEverything)
        waitForText("The model asks before it changes anything on GitHub")
    }

    @Test fun `connections are listed and lead to their sign-in`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        show()
        compose.onNodeWithContentDescription("Settings and keys").performClick()
        compose.onNodeWithText("Connections").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Not connected").fetchSemanticsNodes().size == 2 }
        compose.onNodeWithText("Google Drive").performClick()
        waitForText("Once: register your own app at Google")
        compose.onNodeWithText("Sign in with Google").performScrollTo().performClick()
        waitForText("Enter “Client ID” first.")
    }

    @Test fun `new chat from a pause card asks first`() {
        val key = graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, provider.server.url("/v1").toString(), "sk-0123456789abWXYZ"))
        val project = graph.projects.create("Bakery", null, null, ModelRef(key.id, "maker-1"))
        val session = graph.runs.session(project.id)
        repeat(2) { provider.answer(413, """{"error":{"message":"context length exceeded"}}""") }
        show()

        waitForText("Bakery")
        compose.onNodeWithText("Bakery").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Build a page")
        compose.onNodeWithContentDescription("Send").performClick()
        waitForText("This chat no longer fits in maker-1")

        compose.onNodeWithText("New chat").performClick()
        compose.onNodeWithText("Start a new chat?").assertIsDisplayed()
        compose.onNodeWithText("Build a page").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Start a new chat?").assertDoesNotExist()
        compose.onNodeWithText("Build a page").assertIsDisplayed()

        compose.onNodeWithText("New chat").performClick()
        compose.onNodeWithText("Start new").performClick()
        compose.waitUntil(10_000) { session.chat.value?.turns.isNullOrEmpty() }
        compose.onNodeWithText("Build a page").assertDoesNotExist()
    }

    @Test fun `a picker with all keys off leads to keys`() {
        val key = graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, provider.server.url("/v1").toString(), "sk-0123456789abWXYZ"))
        graph.keys.setEnabled(key.id, false)
        provider.answer(200, """{"data":[{"id":"maker-1"}]}""")
        show()

        compose.onNodeWithText("Pick a model").performClick()
        compose.onNodeWithText("All keys are off").assertIsDisplayed()
        compose.onNodeWithText("Turn a key on in Keys, or add another one.").assertIsDisplayed()
        compose.onNodeWithText("Add a key").assertDoesNotExist()

        compose.onNodeWithText("Open Keys").performClick()
        compose.onNodeWithText("Keys and usage").assertIsDisplayed()
        compose.onNodeWithContentDescription("Use Desk").performClick()
        compose.waitUntil(10_000) { graph.keys.keys.value.single().enabled }
        compose.onNodeWithContentDescription("Back").performClick()

        compose.onNodeWithText("Search models").assertIsDisplayed()
        compose.onNodeWithText("All keys are off").assertDoesNotExist()
    }

    @Test fun `a skill is written, called with a slash and edited`() {
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        show()
        waitForText("What is on your mind?")
        request().performTextInput("/")
        compose.onNodeWithText("No skills yet").performClick()
        waitForText("My skills")
        compose.onNodeWithContentDescription("New skill").performClick()
        waitForText("When to use it")
        compose.onNode(hasSetTextAction() and hasText("Instructions")).performScrollTo()
            .performTextReplacement("---\nname: menu-page\ndescription: Use for food\n---\nSort by price.")
        compose.onNodeWithText("Use for food").assertExists()
        compose.onNodeWithText("Save").performClick()
        waitForText("/menu-page")
        assertEquals("Sort by price.", graph.skills.skills.value.single().instructions)

        compose.onNodeWithContentDescription("Let the model pick menu-page by itself").assertIsOn().performClick()
        compose.waitUntil(5_000) { !graph.skills.skills.value.single().automatic }
        compose.onNodeWithText("Use for food").performClick()
        waitForText("When to use it")
        compose.onNode(hasSetTextAction() and hasText("menu-page")).performTextReplacement("Food List")
        compose.onNodeWithText("Saved as /food-list").assertExists()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { graph.skills.skills.value.single().name == "food-list" }

        compose.onNodeWithContentDescription("Back").performClick()
        waitForText("What is on your mind?")
        request().performTextReplacement("/fo")
        compose.onNodeWithText("/food-list").performClick()
        request().performTextInput("for my bakery")
        request().assertTextContains("/food-list for my bakery")
    }

    @Test fun `a pasted link leads straight to the skill made for this app, and adding it ends at my skills`() {
        provider.answer(200, """{"tree":[{"path":"tower/SKILL.md","type":"blob"},{"path":"opdcode/tower-mode/SKILL.md","type":"blob"}]}""")
        // It is read twice, and its list only once.
        repeat(2) { provider.answer(200, "---\nname: tower-mode\ndescription: Big jobs\n---\nPlan in waves") }
        val base = provider.server.url("/").toString().trimEnd('/')
        graph = AppGraph(
            ApplicationProvider.getApplicationContext(), testCipher(), provider.client, { PreviewChecker { _, _ -> PreviewReport("ok") } }, services.http,
            skillShop = SkillShop(provider.client, base, base, base, base),
        )
        graph.keys.save(KeyDraft(null, "custom-openai", "Desk", Protocol.CHAT, "http://localhost:1/v1", ""))
        show()
        waitForText("What is on your mind?")
        request().performTextInput("/")
        compose.onNodeWithText("No skills yet").performClick()
        waitForText("My skills")
        compose.onNodeWithContentDescription("New skill").performClick()
        waitForText("Link or owner/repo")

        // In the wrong field, where it is understood all the same.
        compose.onNode(hasSetTextAction() and hasText("Name")).performTextInput("github.com/a/tower-mode")
        waitForText("Plan in waves")
        compose.onNodeWithContentDescription("Back").performClick()
        waitForText("2 skills found")
        compose.onNodeWithText("made for OPD Code", substring = true).performClick()
        waitForText("Plan in waves")
        compose.onNodeWithText("Add /tower-mode").performClick()
        waitForText("From a/tower-mode")
        assertEquals("Plan in waves", graph.skills.skills.value.single().instructions)
    }

    @Test fun `a public skill is read in full before it is added, and replaces one of the same name only when told to`() {
        graph.skills.save(Skill("c", "Mine", "My own text"))
        provider.answer(200, """{"files":[{"path":"SKILL.md","contents":"---\nname: c\ndescription: Theirs\n---\nTheir text"}]}""")
        val shop = SkillShop(provider.client, provider.server.url("/").toString().trimEnd('/'))
        graph = AppGraph(ApplicationProvider.getApplicationContext(), testCipher(), provider.client, { PreviewChecker { _, _ -> PreviewReport("ok") } }, services.http, skillShop = shop)
        graph.skills.load()
        compose.setContent {
            OpdTheme {
                CompositionLocalProvider(LocalGraph provides graph, LocalMessages provides Messages(SnackbarHostState()) {}) {
                    OfferScreen(SkillOffer("c", "a/b"), {})
                }
            }
        }
        waitForText("Their text")
        compose.onNodeWithText("Read it before you add it").assertExists()
        compose.onNodeWithText("Replace /c").performClick()
        assertEquals("My own text", graph.skills.skills.value.single().instructions)
        compose.onNodeWithText("Replace").performClick()
        compose.waitUntil(5_000) { graph.skills.skills.value.single().instructions == "Their text" }
        assertEquals("a/b", graph.skills.skills.value.single().source)
    }
}
