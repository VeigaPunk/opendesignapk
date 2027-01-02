package com.opdcode.run

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdcode.AppGraph
import com.opdcode.data.KeyDraft
import com.opdcode.data.ModelRef
import com.opdcode.data.testCipher
import com.opdcode.engine.ProviderServer
import com.opdcode.engine.agent.PreviewChecker
import com.opdcode.engine.agent.PreviewReport
import com.opdcode.engine.agent.Turn
import com.opdcode.engine.agent.json
import com.opdcode.engine.json
import com.opdcode.engine.net.ErrorFix
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.text
import com.opdcode.engine.provider.Protocol
import com.opdcode.engine.skills.Skill
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ProjectSessionTest {
    private val provider = ProviderServer()
    private lateinit var graph: AppGraph
    private lateinit var session: ProjectSession

    @Before fun open() {
        graph = graph()
        val key = graph.keys.save(KeyDraft(null, "custom-openai", "Mine", Protocol.CHAT, provider.server.url("/v1").toString(), "sk-0123456789ab"))
        val project = graph.projects.create("Bakery", "default", null, ModelRef(key.id, "m"))
        session = graph.runs.session(project.id)
    }

    @After fun close() = provider.close()

    private fun graph() = AppGraph(ApplicationProvider.getApplicationContext(), testCipher, provider.client, { PreviewChecker { _, _ -> PreviewReport("ok") } })

    private fun reply(text: String) = provider.stream("""{"choices":[{"delta":{"content":${JsonPrimitive(text)}},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":5}}""")

    private fun write(path: String, content: String) = provider.stream(
        """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c$path","function":{"name":"write_file","arguments":${JsonPrimitive(json("path" to path, "content" to content))}}}]},"finish_reason":"tool_calls"}]}""",
    )

    private fun settled(from: ProjectSession = session) = runBlocking { withTimeout(10_000) { from.run.first { !it.running } } }

    private fun waitFor(what: () -> Boolean) = runBlocking {
        withTimeout(10_000) {
            while (!what()) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                kotlinx.coroutines.delay(10)
            }
        }
    }

    private fun answers() = session.chat.value!!.turns.filterIsInstance<Turn.Assistant>()

    @Test fun `a request builds files, keeps hand edits apart and can be undone`() {
        write("index.html", "one")
        reply("Ready")
        session.send("Build a bakery page")
        assertNull(settled().pause)
        assertEquals("Build a bakery page", session.versions.list().single().label)
        assertFalse(session.chat.value!!.open)

        session.files.write("mine.css", "body{}")
        write("index.html", "two")
        reply("Changed")
        session.send("Make it blue")
        settled()
        assertEquals(listOf("Build a bakery page", "Your edits", "Make it blue"), session.versions.list().map { it.label })
        repeat(2) { provider.next() }
        val sent = provider.next().json().at("messages").arr!!.last().at("content").text!!
        assertTrue("the model hears about hand edits", "changed files by hand" in sent && sent.endsWith("Make it blue"))

        val turn = answers().last { it.version != null }
        var said: String? = null
        session.undo(turn.id) { said = it }
        waitFor { said != null }
        assertEquals("one", session.files.readText("index.html"))
        assertTrue("undo takes back the answer, not the person's own file", session.files.exists("mine.css"))
        waitFor { answers().none { it.id == turn.id && it.version != null } }
    }

    @Test fun `the model searches with the omp pass from Keys, while it is switched on`() {
        graph.keys.save(KeyDraft(null, "omp-pass", "", Protocol.CHAT, provider.server.url("/pass/v1").toString(), "sk-omp-0123456789ab"))
        provider.stream("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"s","function":{"name":"web_search","arguments":"{\"queries\":[\"kotlin release\"]}"}}]},"finish_reason":"tool_calls"}]}""")
        provider.answer(200, """{"results":[{"url":"https://kotlinlang.org","title":"Kotlin","excerpts":["2.5.0 is out"]}]}""")
        reply("It is 2.5.0")
        session.send("Which Kotlin is newest?")
        assertNull(settled().pause)
        fun tools() = provider.next().json().at("tools").arr!!.map { it.at("function", "name").text }
        assertTrue("web_search" in tools())
        val asked = provider.next()
        assertEquals("/pass/v1/search", asked.url.encodedPath)
        assertEquals("Bearer sk-omp-0123456789ab", asked.headers["Authorization"])
        val told = provider.next().json().at("messages").arr!!.last()
        assertEquals("tool", told.at("role").text)
        assertTrue("2.5.0 is out" in told.at("content").text!!)

        graph.settings.update { it.copy(webSearch = false) }
        reply("Hello")
        session.send("Hi")
        settled()
        assertFalse("web_search" in tools())
    }

    @Test fun `a rejected key pauses with the way to fix it and the request can go on`() {
        provider.answer(401, "{}")
        session.send("Build")
        val pause = settled().pause!!
        assertEquals("Key rejected by Mine", pause.title)
        assertEquals(ErrorFix.OPEN_KEYS, pause.fix)
        assertTrue(session.chat.value!!.open)

        // The app is closed here; the next start knows the request is unfinished.
        val later = graph().runs.session(session.projectId)
        runBlocking { withTimeout(5_000) { later.chat.first { it != null } } }
        assertEquals("This was interrupted", later.run.value.pause?.title)
        reply("Done")
        later.resume()
        assertNull(settled(later).pause)
        assertEquals(1, later.chat.value!!.turns.filterIsInstance<Turn.User>().size)
    }

    @Test fun `a question waits for its answer and stop ends the run`() {
        provider.stream("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"q","function":{"name":"ask_user","arguments":"{\"question\":\"Which colour?\",\"choices\":[\"Blue\"]}"}}]},"finish_reason":"tool_calls"}]}""")
        session.send("Build")
        waitFor { session.run.value.question != null }
        assertEquals(Question("Which colour?", listOf("Blue")), session.run.value.question)
        assertTrue(graph.runs.active.value.single().waiting)
        session.stop()
        assertEquals("Stopped", settled().pause?.title)

        session.resume()
        waitFor { session.run.value.question != null }
        reply("Blue it is")
        session.answer("Blue")
        assertNull(settled().pause)
        waitFor { graph.runs.active.value.isEmpty() }
    }

    @Test fun `the time limit keeps the work and says why it paused`() {
        write("index.html", "one")
        provider.stream("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"q","function":{"name":"ask_user","arguments":"{\"question\":\"Go on?\"}"}}]},"finish_reason":"tool_calls"}]}""")
        session.send("Build")
        waitFor { session.run.value.question != null }
        graph.runs.pauseForTimeLimit()
        assertEquals("Android paused this", settled().pause?.title)
        assertTrue(session.files.exists("index.html"))
        assertNotNull(session.versions.list().singleOrNull())
    }

    @Test fun `running work is a data-sync foreground service that shows what it does`() {
        provider.stream("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"q","function":{"name":"ask_user","arguments":"{\"question\":\"Go on?\"}"}}]},"finish_reason":"tool_calls"}]}""")
        session.send("Build")
        waitFor { session.run.value.question != null }
        val started = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedService
        assertEquals(BuildService::class.java.name, started.component?.className)
        assertEquals("Bakery", graph.runs.active.value.single().name)
        session.stop()
        settled()
    }

    @Test fun `a project deleted while it runs does not come back`() {
        provider.stream("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"q","function":{"name":"ask_user","arguments":"{\"question\":\"Go on?\"}"}}]},"finish_reason":"tool_calls"}]}""")
        session.send("Build")
        waitFor { session.run.value.question != null }
        graph.deleteProject(session.projectId)
        settled()
        val folder = java.io.File(ApplicationProvider.getApplicationContext<Application>().filesDir, "projects/${session.projectId}")
        waitFor { !folder.exists() }
        assertTrue(graph.projects.projects.value.isEmpty())
    }

    private companion object {
        val testCipher = testCipher()
    }

    private fun JsonElement.tools() = at("tools").arr!!.map { it.at("function", "name").text }.toSet()

    @Test fun `only the app's own source can build the app, and it says what is missing`() {
        graph.projects.update(session.projectId) { it.copy(own = true) }
        provider.stream("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"update_app","arguments":"{\"message\":\"Bigger text\"}"}}]},"finish_reason":"tool_calls"}]}""")
        reply("You have to connect GitHub first")
        session.send("Make the text bigger")
        assertNull(settled().pause)
        val asked = provider.next().json()
        assertTrue("update_app" in asked.tools() && "change_this_app" !in asked.tools())
        assertTrue("the prompt says what this project is", "OPD Code" in asked.at("messages").arr!!.first().at("content").text!!)
        val result = provider.next().json().at("messages").arr!!.last().at("content").text!!
        assertTrue(result, "GitHub" in result)
    }

    @Test fun `any other chat can only pass a change of the app on`() {
        reply("Hello")
        session.send("Hi")
        settled()
        val tools = provider.next().json().tools()
        assertTrue("change_this_app" in tools && "update_app" !in tools)
    }

    @Test fun `a skill is used when it is called by name, and when the model picks it`() {
        graph.skills.save(Skill("menu-page", "Use for anything that lists food", "Sort by price."))
        reply("Ready")
        session.send("/menu-page for my bakery")
        settled()
        val first = provider.next().json()
        val sent = first.at("messages").arr!!.last().at("content").text!!
        assertTrue(sent.startsWith("/menu-page for my bakery") && "Sort by price." in sent)
        assertEquals("the chat shows only what was typed", "/menu-page for my bakery", (session.chat.value!!.turns.first() as Turn.User).text)
        val tool = first.at("tools").arr!!.single { it.at("function", "name").text == "use_skill" }
        assertTrue("menu-page: Use for anything that lists food" in tool.at("function", "description").text!!)

        provider.stream("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"s","function":{"name":"use_skill","arguments":${JsonPrimitive(json("name" to "menu-page"))}}}]},"finish_reason":"tool_calls"}]}""")
        reply("Done")
        session.send("Show what we bake")
        settled()
        assertEquals("Used the skill menu-page", answers().flatMap { it.calls }.single().summary)
        provider.next()
        assertTrue("Sort by price." in provider.next().json().at("messages").arr!!.last().at("content").text!!)
    }
}
