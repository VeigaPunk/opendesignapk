package com.opdapk.core.voice

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LanguageStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = MockWebServer()
    private val asked = CopyOnWriteArrayList<String>()
    private val files = mutableMapOf<String, ByteArray>()
    private val root get() = File(folder.root, "voice")

    private val speech = pack("speech.onnx")
    private val west = pack("west.tzf", "es", "pt")
    private val uzbek = pack("uz.tzf", "uz-Latn", "uz-Cyrl")

    // The languages are the real ones; only the files behind them are small.
    private val spanish = Languages.of("es")!!.copy(pack = west)
    private val portuguese = Languages.of("pt")!!.copy(pack = west)

    private fun pack(name: String, vararg codes: String): Pack {
        val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { zip -> repeat(20_000) { zip.write("$name $it".toByteArray()) } } }.toByteArray()
        files["/$name.gz"] = zipped
        return Pack(name, zipped.size.toLong(), MessageDigest.getInstance("SHA-256").digest(zipped).joinToString("") { "%02x".format(it) }, codes.toList())
    }

    @Before fun serve() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.headers["Range"]
                asked += request.url.encodedPath + (range?.let { " $it" } ?: "")
                val bytes = files[request.url.encodedPath] ?: return MockResponse.Builder().code(404).build()
                val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                return MockResponse.Builder().code(if (range == null) 200 else 206).body(Buffer().write(bytes, from, bytes.size - from)).build()
            }
        }
        server.start()
    }

    @After fun close() {
        scope.cancel()
        server.close()
    }

    private fun store() = LanguageStore(root, OkHttpClient(), scope, server.url("/").toString(), listOf(speech))

    private fun LanguageStore.wait(until: (VoiceState) -> Boolean) = runBlocking { withTimeout(10_000) { state.first(until) } }

    @Test fun `a language comes with what it needs, and its file serves the others in it`() {
        val store = store()
        store.add(portuguese)
        var state = store.wait { it.ready && it.loading.isEmpty() }
        assertEquals(VoiceChoice(listOf("pt"), "pt"), state.choice)
        assertEquals(setOf("west.tzf"), state.packs)
        assertTrue(store.file(west).readText().startsWith("west.tzf 0west.tzf 1"))
        assertEquals(listOf("/speech.onnx.gz", "/west.tzf.gz"), asked)

        store.add(spanish)
        state = store.wait { it.choice.mine.size == 2 && it.loading.isEmpty() }
        assertTrue("two languages are told apart by listening", state.automatic)
        assertEquals("nothing is downloaded twice", 2, asked.size)
        assertEquals("only whole files are left", setOf("speech.onnx", "west.tzf", "choice.json"), root.list()!!.toSet())
    }

    @Test fun `an interrupted download goes on, and a damaged file is refused`() {
        root.mkdirs()
        File(root, "west.tzf.gz.part").writeBytes(files["/west.tzf.gz"]!!.copyOf(100))
        val store = store()
        store.add(spanish)
        store.wait { it.ready }
        assertEquals("/west.tzf.gz bytes=100-", asked.last())

        val broken = pack("broken.tzf").copy(sha256 = "0".repeat(64))
        store.add(Languages.of("fr")!!.copy(pack = broken))
        val state = store.wait { it.problems.isNotEmpty() }
        assertEquals("The file arrived damaged. Try again.", state.problems["fr"])
        assertFalse(File(root, "broken.tzf").exists() || File(root, "broken.tzf.gz.part").exists())
        assertEquals(listOf("es"), state.choice.mine)
    }

    @Test fun `a missing file says so and can be tried again`() {
        val store = store()
        val bytes = files.remove("/west.tzf.gz")!!
        store.add(spanish)
        assertTrue(store.wait { it.problems.isNotEmpty() }.problems.getValue("es").startsWith("The download stopped"))
        files["/west.tzf.gz"] = bytes
        store.add(spanish)
        assertTrue(store.wait { it.ready }.problems.isEmpty())
    }
}
