package com.opdcode.data

import com.opdcode.engine.net.AppJson
import com.opdcode.engine.ProviderServer
import com.opdcode.engine.agent.ChatLog
import com.opdcode.engine.agent.Turn
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.provider.Effort
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.provider.Protocol
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StoresTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `a model list is kept, refreshed and never mixed between servers`() {
        ProviderServer().use { provider ->
            val keys = KeyRing(temp.root, testCipher())
            val address = provider.server.url("/v1").toString()
            val key = keys.save(KeyDraft(null, "custom-openai", "", Protocol.CHAT, address, "sk-0123456789ab"))
            val folder = File(temp.root, "models")
            val library = ModelLibrary(folder, keys, provider.client)
            assertTrue(library.isStale(key.id))
            provider.answer(200, """{"data":[{"id":"old","created":1},{"id":"new","created":2}]}""")
            runBlocking { library.refresh(key.id) }
            assertEquals(listOf("new", "old"), library.lists.value.getValue(key.id).models.map { it.id })
            assertFalse(library.isStale(key.id))

            library.addTyped(key.id, "secret-preview")
            provider.answer(500, "{}")
            runBlocking { library.refresh(key.id) }
            val after = ModelLibrary(folder, keys, provider.client).lists.value.getValue(key.id)
            assertEquals("a failed refresh keeps the last list", listOf("secret-preview", "new", "old"), after.models.map { it.id })
            assertEquals(ErrorKind.OVERLOADED, library.lists.value.getValue(key.id).error?.kind)

            keys.save(KeyDraft(key.id, "custom-openai", "", Protocol.CHAT, "$address/other", ""))
            assertEquals(listOf("secret-preview"), ModelLibrary(folder, keys, provider.client).lists.value.getValue(key.id).models.map { it.id })
            assertEquals(ModelInfo("anything", unconfirmed = true), library.find(ModelRef(key.id, "anything")))

            // Editing the address on a live library drops the old server's models at once, even when the new list fails.
            val liveKey = keys.keys.value.single()
            provider.answer(200, """{"data":[{"id":"from-old-server","context_length":64000}]}""")
            runBlocking { library.refresh(liveKey.id) }
            assertTrue(library.find(ModelRef(liveKey.id, "from-old-server")).contextTokens != null)
            val edited = keys.save(KeyDraft(liveKey.id, "custom-openai", "", Protocol.CHAT, "$address/third", ""))
            provider.answer(404, "{}")
            runBlocking { library.refresh(edited.id) }
            assertNull(library.find(ModelRef(edited.id, "from-old-server")).contextTokens)
            assertTrue("from-old-server" !in library.lists.value.getValue(edited.id).models.map { it.id })
        }
    }

    @Test fun `a fetched model replaces a typed name of the same id and tools can be retried`() {
        ProviderServer().use { provider ->
            val keys = KeyRing(temp.root, testCipher())
            val address = provider.server.url("/v1").toString()
            val key = keys.save(KeyDraft(null, "custom-openai", "", Protocol.CHAT, address, "sk-0123456789ab"))
            val library = ModelLibrary(File(temp.root, "models"), keys, provider.client)
            library.addTyped(key.id, "new-model")
            library.addTyped(key.id, "typed-only")
            assertTrue(library.find(ModelRef(key.id, "new-model")).unconfirmed)

            provider.answer(200, """{"data":[{"id":"new-model","context_length":200000,"max_completion_tokens":32000}]}""")
            runBlocking { library.refresh(key.id) }
            val found = library.find(ModelRef(key.id, "new-model"))
            assertEquals(200_000L, found.contextTokens)
            assertFalse(found.unconfirmed)
            assertEquals(listOf("typed-only", "new-model"), library.lists.value.getValue(key.id).models.map { it.id })

            val store = SettingsStore(temp.root)
            val a = ModelRef(key.id, "a")
            val b = ModelRef("other", "b")
            store.update { it.copy(withoutTools = setOf(a, b)) }
            store.retryTools(key.id)
            assertEquals(setOf(b), store.settings.value.withoutTools)
            store.retryTools()
            assertTrue(store.settings.value.withoutTools.isEmpty())
        }
    }

    @Test fun `a provider without a list offers its documented names as unconfirmed`() {
        val keys = KeyRing(temp.root, testCipher())
        val key = keys.save(KeyDraft(null, "zai", "", Protocol.CHAT, "https://api.z.ai/api/paas/v4", "0123456789abcdef"))
        val models = ModelLibrary(File(temp.root, "models"), keys, com.opdcode.engine.net.ProviderClient()).lists.value.getValue(key.id).models
        assertTrue(models.isNotEmpty() && models.all { it.unconfirmed })
    }

    @Test fun `settings remember recents and favourites without repeats`() {
        val store = SettingsStore(temp.root)
        val a = ModelRef("k", "a")
        val b = ModelRef("other", "b")
        listOf(a, b, a).forEach(store::used)
        store.toggleFavourite(a)
        assertEquals(listOf(a, b), SettingsStore(temp.root).settings.value.recents)
        store.forgetKey("k")
        assertEquals(Settings(recents = listOf(b)), store.settings.value)
    }

    @Test fun `an effort belongs to one model of one key and goes with the key`() {
        val store = SettingsStore(temp.root)
        val a = ModelRef("k", "a")
        val b = ModelRef("other", "a")
        store.setEffort(a, Effort.HIGH)
        store.setEffort(a, Effort.MAX)
        store.setEffort(b, Effort.LOW)
        val again = SettingsStore(temp.root)
        assertEquals(listOf(Effort.MAX, Effort.LOW), listOf(a, b).map(again.settings.value::effort))
        again.setEffort(b, null)
        assertNull(again.settings.value.effort(b))
        again.forgetKey("k")
        assertEquals(Settings(), again.settings.value)
    }

    @Test fun `everything is allowed from the start, also for settings and projects of an earlier version`() {
        File(temp.root, "settings.json").writeText("""{"theme":"LIGHT"}""")
        val store = SettingsStore(temp.root)
        assertTrue(store.settings.value.allowEverything)
        val project = AppJson.decodeFromString(Project.serializer(), """{"id":"p","name":"P","created":1,"updated":1,"allowNetwork":false}""")
        assertTrue(project.mayUseNetwork(store.settings.value))
        assertFalse(project.copy(blockNetwork = true).mayUseNetwork(store.settings.value))

        store.update { it.copy(allowEverything = false) }
        val off = SettingsStore(temp.root).settings.value
        assertFalse(off.allowEverything)
        assertFalse(project.mayUseNetwork(off))
        assertTrue(project.copy(allowNetwork = true).mayUseNetwork(off))
    }

    @Test fun `projects survive a restart and leave nothing behind`() {
        val root = File(temp.root, "projects")
        val store = ProjectStore(root)
        val project = store.create("Bakery", "default", "waitlist-page", ModelRef("k", "m"))
        val folder = store.folder(project.id)
        folder.files.write("index.html", "x")
        val log = ChatLog(listOf(Turn.User(1, 5, "Hi"), Turn.Assistant(2, 6, "Hello")), open = true)
        folder.writeChat(log)
        store.update(project.id) { it.copy(allowNetwork = true) }

        val again = ProjectStore(root)
        assertEquals(project.copy(allowNetwork = true), again.projects.value.single())
        assertEquals(log, again.folder(project.id).readChat())
        again.delete(project.id)
        assertTrue(root.list()!!.isEmpty())
        assertNull(again.get(project.id))
    }

    @Test fun `forget takes a project out of the list at once and moves its folder aside`() {
        val root = File(temp.root, "projects")
        val store = ProjectStore(root)
        val keep = store.create("Keep", "default", null, null)
        val gone = store.create("Gone", "default", null, null)
        store.folder(gone.id).files.write("a/b.txt", "many bytes")

        val moved = store.forget(gone.id)
        assertNull(store.get(gone.id))
        assertEquals(listOf(keep.id), store.projects.value.map { it.id })
        assertTrue(moved != null && moved.isDirectory)
        assertFalse(File(root, gone.id).exists())
        assertTrue(ProjectStore(root).projects.value.none { it.id == gone.id })

        store.removeTrash()
        assertFalse(moved!!.exists())
        assertTrue(File(root, keep.id).exists())

        // delete itself stays synchronous for callers that already run off the main thread.
        store.delete(keep.id)
        assertFalse(File(root, keep.id).exists())
        assertTrue(root.list()!!.isEmpty())
    }

    @Test fun `storage write failures in usage and model caches do not escape`() = runBlocking {
        val keys = KeyRing(temp.root, testCipher())
        val key = keys.save(KeyDraft(null, "zai", "", Protocol.CHAT, "https://api.z.ai/api/paas/v4", "0123456789abcdef"))
        val blocker = File(temp.root, "not-a-folder").apply { writeText("file") }

        val board = UsageBoard(File(blocker, "usage"), keys, com.opdcode.engine.net.ProviderClient())
        board.forget(key.id)
        assertTrue(key.id !in board.usage.value)

        ProviderServer().use { provider ->
            val address = provider.server.url("/v1").toString()
            val modelsKey = keys.save(KeyDraft(null, "custom-openai", "", Protocol.CHAT, address, "sk-0123456789ab"))
            val library = ModelLibrary(File(blocker, "models"), keys, provider.client)
            library.addTyped(modelsKey.id, "typed")
            assertFalse(library.lists.value.getValue(modelsKey.id).loading)
            provider.answer(200, """{"data":[{"id":"from-server","created":1}]}""")
            library.refresh(modelsKey.id)
            assertFalse(library.lists.value.getValue(modelsKey.id).loading)
            assertFalse(library.lists.value.getValue(modelsKey.id).models.any { it.id == "from-server" })
        }
    }

    @Test fun `a project is named after its request`() {
        assertEquals("A landing page for my bakery in", projectName("a landing page for my bakery in Lisbon with opening hours"))
        assertEquals("Portfolio", projectName("\n  portfolio.  \nmore"))
        assertEquals("", projectName("  "))
    }
}
