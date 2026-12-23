package com.opdcode.data

import com.opdcode.engine.ProviderServer
import com.opdcode.engine.agent.ChatLog
import com.opdcode.engine.agent.Turn
import com.opdcode.engine.net.ErrorKind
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

    @Test fun `a project is named after its request`() {
        assertEquals("A landing page for my bakery in", projectName("a landing page for my bakery in Lisbon with opening hours"))
        assertEquals("Portfolio", projectName("\n  portfolio.  \nmore"))
        assertEquals("", projectName("  "))
    }
}
