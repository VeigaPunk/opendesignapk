package com.opdcode.run

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdcode.AppGraph
import com.opdcode.data.KeyDraft
import com.opdcode.data.ModelRef
import com.opdcode.data.Project
import com.opdcode.data.ThreadState
import com.opdcode.data.testCipher
import com.opdcode.engine.ProviderServer
import com.opdcode.engine.agent.PreviewChecker
import com.opdcode.engine.agent.PreviewReport
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.agent.Turn
import com.opdcode.engine.agent.json
import com.opdcode.engine.json
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.text
import com.opdcode.engine.provider.Protocol
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Threads of a project: side by side on worktrees of their own, reporting to the project's chat, and merged back. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ThreadsTest {
    private val provider = ProviderServer()
    private lateinit var graph: AppGraph
    private lateinit var project: Project
    private val main get() = graph.runs.session(project.id)

    @Before fun open() {
        graph = AppGraph(ApplicationProvider.getApplicationContext(), cipher, provider.client, { PreviewChecker { _, _ -> PreviewReport("ok") } })
        val key = graph.keys.save(KeyDraft(null, "custom-openai", "Mine", Protocol.CHAT, provider.server.url("/v1").toString(), "sk-0123456789ab"))
        project = graph.projects.create("Bakery", "default", null, ModelRef(key.id, "m"))
        main.files.write("index.html", "<h1>Bakery</h1>\n<p>Bread</p>\n<p>Cake</p>\n<footer>2026</footer>\n")
    }

    @After fun close() = provider.close()

    private fun text(said: String) = """{"choices":[{"delta":{"content":${JsonPrimitive(said)}},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":5}}"""
    private fun calls(vararg calls: Pair<String, String>) = calls.withIndex().joinToString(",", """{"choices":[{"delta":{"tool_calls":[""", """]},"finish_reason":"tool_calls"}]}""") { (at, call) ->
        """{"index":$at,"id":"c$at${System.nanoTime()}","function":{"name":"${call.first}","arguments":${JsonPrimitive(call.second)}}}"""
    }
    private fun edit(old: String, new: String) = calls("edit_file" to json("path" to "index.html", "old_text" to old, "new_text" to new))

    private fun JsonElement.messages(): List<JsonElement> = at("messages").arr!!
    private fun JsonElement.lastText(): String = messages().last().at("content").text.orEmpty()
    private fun JsonElement.said(words: String) = messages().any { words in it.at("content").text.orEmpty() }
    private fun JsonElement.tools() = at("tools").arr!!.map { it.at("function", "name").text }
    private fun JsonElement.leads() = "start_thread" in tools()

    private fun waitFor(what: () -> Boolean) = runBlocking {
        withTimeoutOrNull(20_000) {
            while (!what()) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                kotlinx.coroutines.delay(10)
            }
            true
        } ?: fail("Waited in vain. " + graph.projects.projects.value.joinToString("\n") { one -> "${one.name}: ${graph.runs.session(one.id).let { "${it.run.value} ${it.chat.value?.turns?.takeLast(3)}" }}" })
    }

    private fun idle() = waitFor { graph.runs.active.value.isEmpty() && graph.projects.projects.value.none { graph.runs.session(it.id).run.value.running } }
    private fun threads() = graph.threads.of(project.id).sortedBy { it.name }
    private fun info(id: String) = graph.projects.get(id)!!.thread!!
    private fun told(session: ProjectSession = main) = session.chat.value!!.turns.filterIsInstance<Turn.User>().filter { it.sender != null }

    @Test fun `the chat starts two threads, they work at the same time, report back and are merged`() {
        graph.settings.update { it.copy(allowEverything = true) }
        // Both threads have to be here at once, or this never opens.
        val together = CyclicBarrier(2)
        provider.respond { asked ->
            when {
                asked.leads() && asked.lastText() == "Make it better" -> calls(
                    "start_thread" to json("title" to "Improve the heading", "task" to "HEADING: say Corner Bakery"),
                    "start_thread" to json("title" to "Renew the footer", "task" to "FOOTER: the year is 2027"),
                )
                asked.leads() && "is done" in asked.lastText() -> {
                    val ids = Regex("""\[Thread (\S+) “([^”]+)” is done""").findAll(asked.messages().joinToString("\n") { it.at("content").text.orEmpty() }).map { it.groupValues[1] }.toList()
                    if (ids.size < 2) text("One is ready") else calls(*ids.map { "merge_thread" to json("thread" to it) }.toTypedArray())
                }
                asked.leads() && "Merged" in asked.lastText() -> text("Both are in")
                asked.leads() -> text("Started both")
                asked.messages().last().at("role").text == "tool" -> text("Changed it as asked")
                else -> {
                    together.await(15, TimeUnit.SECONDS)
                    if (asked.said("HEADING")) edit("<h1>Bakery", "<h1>Corner Bakery") else edit("2026", "2027")
                }
            }
        }
        main.send("Make it better")
        waitFor { main.chat.value!!.turns.any { it is Turn.Assistant && it.text == "Both are in" } }
        idle()
        assertEquals("<h1>Corner Bakery</h1>\n<p>Bread</p>\n<p>Cake</p>\n<footer>2027</footer>\n", main.files.readText("index.html"))
        assertEquals(listOf("Improve the heading", "Renew the footer"), threads().map { it.name })
        assertEquals(listOf("thread/improve-the-heading", "thread/renew-the-footer"), threads().map { it.thread!!.branch })
        assertTrue(threads().all { it.thread!!.state == ThreadState.RESOLVED && !it.thread!!.worktree && it.thread!!.note == "Merged" })
        assertTrue("its copy is put away", threads().all { graph.projects.folder(it.id).files.list().isEmpty() })
        assertEquals(2, told().size)
        val started = main.chat.value!!.turns.filterIsInstance<Turn.Assistant>().flatMap { it.calls }.filter { it.name == "start_thread" }
        assertEquals("the chat can open what it started", threads().map { it.id }.toSet(), started.map { it.thread }.toSet())
        // One undo takes the merge back.
        assertEquals(listOf("Your edits", "Make it better"), main.versions.list().map { it.label })
        assertTrue("a thread leads no threads", provider.all().map { it.json() }.none { it.leads() && !it.said("Make it better") })
    }

    @Test fun `the person starts a thread, looks at its changes and merges them`() {
        provider.respond { asked -> if (asked.messages().last().at("role").text == "tool") text("**Done**, there is jam now") else edit("Cake", "Jam") }
        val thread = graph.threads.start(project.id, "Sell jam instead of cake")
        idle()
        val info = info(thread.id)
        assertEquals(ThreadState.READY, info.state)
        assertEquals(1, info.changed)
        assertEquals("Done, there is jam now", info.note)
        assertTrue("the project's files wait for the merge", "Cake" in main.files.readText("index.html"))
        assertEquals(listOf("<p>Cake</p>" to 3, "<p>Jam</p>" to 3), runBlocking { graph.threads.changes(thread.id) }.single().lines!!.filter { it.kind.name != "SAME" }.map { it.text to it.number })
        waitFor { told().isNotEmpty() }
        assertTrue(told().single().automatic && "is done" in told().single().text)
        assertFalse("only told, since the person asked for it there", main.run.value.running || main.chat.value!!.turns.any { it is Turn.Assistant })
        assertEquals("threads are not among the projects", listOf(project.id), graph.projects.projects.value.filter { it.thread == null }.map { it.id })

        val end = runBlocking { graph.threads.merge(thread.id) }
        assertEquals("Merged “${thread.name}”. Changed: index.html.", end.text)
        assertTrue("Jam" in main.files.readText("index.html"))
        assertEquals(listOf("Your edits", "Merged: ${thread.name}"), main.versions.list().map { it.label })
        assertEquals(ThreadState.RESOLVED, info(thread.id).state)
        waitFor { graph.runs.session(thread.id).chat.value!!.turns.none { it is Turn.Assistant && it.version != null } }

        // Writing to it again gives it the newest files.
        main.files.write("new.css", "x")
        provider.respond { text("Nothing to do") }
        graph.runs.session(thread.id).send("Anything else?")
        idle()
        assertTrue(graph.projects.folder(thread.id).files.exists("new.css"))
        assertEquals(ThreadState.IDLE, info(thread.id).state)
        assertTrue(graph.runs.session(thread.id).chat.value!!.turns.any { it is Turn.User && it.automatic && "new copy of the project's files" in it.text })
    }

    @Test fun `a conflict is settled in the thread before anything is merged`() {
        provider.respond { asked -> if (asked.messages().last().at("role").text == "tool") text("ok") else edit("<h1>Bakery</h1>", "<h1>Corner Bakery</h1>") }
        val thread = graph.threads.start(project.id, "Rename")
        idle()
        main.files.write("index.html", main.files.readText("index.html").replace("<h1>Bakery</h1>", "<h1>Bakery & Café</h1>"))
        val end = runBlocking { graph.threads.merge(thread.id) }
        assertEquals(listOf("index.html"), end.conflicts)
        assertTrue("& Café" in main.files.readText("index.html"))
        assertEquals(ThreadState.READY, info(thread.id).state)

        provider.respond { asked ->
            if (asked.messages().last().at("role").text == "tool") text("Settled") else {
                assertTrue("<<<<<<<" in asked.lastText())
                edit("<<<<<<< main\n<h1>Bakery & Café</h1>\n=======\n<h1>Corner Bakery</h1>\n>>>>>>> ${thread.thread!!.branch}", "<h1>Corner Bakery & Café</h1>")
            }
        }
        assertEquals(listOf("index.html"), runBlocking { graph.threads.update(thread.id) })
        idle()
        assertEquals(emptyList<String>(), runBlocking { graph.threads.merge(thread.id) }.conflicts)
        assertTrue("<h1>Corner Bakery & Café</h1>" in main.files.readText("index.html"))
    }

    @Test fun `a thread that works is not merged, hears a message at its next step, and goes away with the project`() {
        val reached = CountDownLatch(1)
        val go = CountDownLatch(1)
        provider.respond { asked ->
            when {
                asked.messages().last().at("role").text == "tool" -> {
                    reached.countDown()
                    go.await(15, TimeUnit.SECONDS)
                    if (asked.said("Also")) text("with both") else edit("Cake", "Jam")
                }
                asked.said("Also") -> text("both heard")
                else -> calls("list_files" to "{}")
            }
        }
        val thread = graph.threads.start(project.id, "Look around")
        reached.await(15, TimeUnit.SECONDS)
        assertEquals(ThreadState.WORKING, graph.projects.get(thread.id)!!.threadState(graph.runs.active.value))
        assertEquals("1 thread is working", graph.runs.active.value.ofProject(project.id)?.doing)
        assertTrue("still working" in runCatching { runBlocking { graph.threads.merge(thread.id) } }.exceptionOrNull()!!.message!!)
        val session = graph.runs.session(thread.id)
        session.tell("Also do this", project.id, wake = true)
        go.countDown()
        idle()
        assertEquals("heard in the same run, and once", 1, session.chat.value!!.turns.count { it is Turn.User && it.text == "Also do this" })
        assertEquals("both heard", session.chat.value!!.turns.filterIsInstance<Turn.Assistant>().last().text)

        graph.deleteProject(project.id)
        waitFor { graph.projects.projects.value.isEmpty() }
        val folder = java.io.File(ApplicationProvider.getApplicationContext<Application>().filesDir, "projects/${thread.id}")
        waitFor { !folder.exists() }
    }

    @Test fun `a thread the person stops says so, and can be discarded or resolved`() {
        provider.respond { asked ->
            when {
                asked.messages().last().at("role").text != "tool" -> edit("Cake", "Jam")
                else -> calls("ask_user" to json("question" to "Which jam?"))
            }
        }
        val thread = graph.threads.start(project.id, "Sell jam")
        val session = graph.runs.session(thread.id)
        waitFor { session.run.value.question != null }
        assertEquals(ThreadState.WAITING, graph.projects.get(thread.id)!!.threadState(graph.runs.active.value))
        assertTrue(graph.runs.active.value.ofProject(project.id)!!.waiting)
        runBlocking { graph.threads.resolve(thread.id) }
        assertEquals(ThreadState.RESOLVED, info(thread.id).state)
        assertTrue("what was not merged stays", info(thread.id).worktree && info(thread.id).changed == 1)
        waitFor { told().isNotEmpty() }
        assertTrue("stopped: Stopped" in told().single().text)
        runBlocking { graph.threads.reopen(thread.id) }
        assertEquals(ThreadState.READY, info(thread.id).state)
        runBlocking { graph.threads.discard(thread.id) }
        assertEquals("Discarded", info(thread.id).note)
        assertFalse(info(thread.id).worktree)
        assertNotNull("the chat stays", session.chat.value!!.turns.firstOrNull())
    }

    @Test fun `merging from the chat asks first and only a chat with files leads threads`() {
        provider.respond { asked -> if (asked.messages().last().at("role").text == "tool") text("ok") else if (asked.leads()) calls("merge_thread" to json("thread" to "Sell jam")) else edit("Cake", "Jam") }
        graph.settings.update { it.copy(allowEverything = false) }
        graph.threads.start(project.id, "Sell jam", "Sell jam")
        idle()
        main.send("Merge it")
        waitFor { main.run.value.question != null }
        assertEquals("Merge the thread “Sell jam” into the project's files?", main.run.value.question!!.text)
        main.answer("Not now")
        idle()
        assertTrue("Cake" in main.files.readText("index.html"))

        provider.all()
        provider.respond { text("Hi") }
        graph.settings.update { it.copy(helpers = false) }
        main.send("Hello")
        idle()
        val tools = provider.all().first { it.body != null }.json().tools()
        assertTrue("start_thread" !in tools && "run_subagents" !in tools)
        assertNull(graph.threads.tools(graph.projects.create("Chat", null, null, null, ProjectKind.CHAT)) { _, _ -> "" })
    }

    @Test fun `a subagent's question names it and its work lands in the answer's version`() {
        provider.respond { asked ->
            val last = asked.messages().last()
            when {
                asked.leads() && last.at("role").text == "tool" -> text("The helper did it")
                asked.leads() -> calls("run_subagents" to """{"tasks":[{"title":"Jam","task":"SUB sell jam","can_edit":true}]}""")
                last.at("role").text != "tool" -> calls("ask_user" to json("question" to "Which jam?"))
                "Plum" in asked.lastText() -> edit("Cake", "Plum jam")
                else -> text("Plum it is")
            }
        }
        main.send("Jam please")
        waitFor { main.run.value.question != null }
        assertEquals("Jam: Which jam?", main.run.value.question!!.text)
        main.answer("Plum")
        idle()
        assertTrue("Plum jam" in main.files.readText("index.html"))
        val answers = main.chat.value!!.turns.filterIsInstance<Turn.Assistant>()
        assertEquals("The helper did it", answers.last().text)
        assertNotNull(answers.last().version)
        assertEquals("only its last answer said what it used", 10L, answers.flatMap { it.calls }.single().usage?.input)
    }

    private companion object {
        val cipher = testCipher()
    }
}
