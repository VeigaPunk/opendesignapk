package com.opdapk.core.data.chat

import com.opdapk.core.data.FakeGatewayApi
import com.opdapk.core.data.FakePairingStore
import com.opdapk.core.data.connection.CloudConnection
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.data.pairing
import com.opdapk.core.model.ChatLine
import com.opdapk.core.model.ChatModel
import com.opdapk.core.model.Health
import com.opdapk.core.model.Status
import com.opdapk.core.model.parseObject
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.GatewayException
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chats that belong to no project, with a key of the phone's own and through a gateway. */
class ChatDeskTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val file = File(Files.createTempDirectory("chats").toFile(), "chats.json")
    private val asked = mutableListOf<Pair<String, List<ChatLine>>>()
    private val runs = mutableListOf<JsonObject>()
    private val cancelled = mutableListOf<String>()
    private var words: () -> Flow<String> = { flow { emit("Rye is "); emit("a grain.") } }
    private var runEvents: () -> Flow<String> = { flow { } }

    @After fun close() {
        scope.cancel()
        file.parentFile?.deleteRecursively()
    }

    private val service = object : FakeGatewayApi() {
        override suspend fun health() = Health(ok = true)
        override suspend fun status() = Status()
        override suspend fun chatModels() = listOf(ChatModel("a"), ChatModel("b", standard = true))
        override fun chat(model: String, lines: List<ChatLine>): Flow<String> {
            asked += model to lines
            return words()
        }
    }
    private val computer = object : FakeGatewayApi() {
        override suspend fun health() = Health(ok = true)
        override suspend fun status() = Status()
        override suspend fun odStartRun(body: JsonObject): JsonObject = parseObject("""{"runId":"r1"}""").also { runs += body }
        override suspend fun odCancelRun(id: String): JsonObject = JsonObject(emptyMap()).also { cancelled += id }
        override fun odRunEvents(runId: String): Flow<String> = runEvents()
    }

    private suspend fun desk(paired: Boolean = false): ChatDesk {
        val repository = GatewayRepository(
            pairingStore = if (paired) FakePairingStore(pairing(), "device-token") else FakePairingStore(),
            createApi = { _, _ -> computer }, scope = scope,
            cloud = CloudConnection(GatewayEndpoint.parse("https://cloud.test")) { _, _ -> service },
        )
        if (paired) withTimeout(5_000) { repository.state.first { it.pairing != null } } else repository.connectCloud("test-key-0123456789").getOrThrow()
        return ChatDesk(repository, file, scope)
    }

    private suspend fun ChatDesk.settled(id: String): Chat = withTimeout(5_000) {
        answers.first { id !in it }
        chats.first { list -> list.any { it.id == id } }.first { it.id == id }
    }

    @Test fun `a chat is answered by the default model, goes on, and is there after a new start`() = runBlocking<Unit> {
        val desk = desk()
        val id = desk.start("What is rye?")
        assertEquals(listOf(ChatLine(true, "What is rye?"), ChatLine(false, "Rye is a grain.")), desk.settled(id).lines)
        desk.useModel(id, "a")
        desk.send(id, "And spelt?")
        assertEquals(4, desk.settled(id).lines.size)
        assertEquals(listOf("b" to 1, "a" to 3), asked.map { it.first to it.second.size })

        withTimeout(5_000) { while (!file.isFile || "And spelt?" !in file.readText()) kotlinx.coroutines.delay(10) }
        val later = withTimeout(5_000) { desk().chats.first { it.isNotEmpty() } }.single()
        assertEquals("What is rye?", later.title)
        assertEquals("a", later.model)
    }

    @Test fun `a broken answer keeps what came, says why and can be asked for again`() = runBlocking<Unit> {
        words = { flow { emit("Rye"); throw GatewayException(GatewayException.STREAM_ENDED, "It broke off.", httpStatus = 502) } }
        val desk = desk()
        val id = desk.start("What is rye?")
        val broken = desk.settled(id)
        assertEquals("It broke off.", broken.problem)
        assertEquals("Rye", broken.lines.last().text)

        words = { flow { emit("Rye is a grain.") } }
        desk.retry(id)
        val whole = desk.settled(id)
        assertNull(whole.problem)
        assertEquals(listOf("What is rye?", "Rye is a grain."), whole.lines.map { it.text })
    }

    @Test fun `through a gateway a chat is a run without a project that only talks`() = runBlocking<Unit> {
        runEvents = {
            flow {
                emit("""{"runId":"r1","agentId":"claude"}""")
                emit("""{"type":"thinking_delta","delta":"hm"}""")
                emit("""{"type":"text_delta","delta":"Rye is a grain."}""")
                emit("""{"status":"succeeded","terminalAt":1,"artifactPaths":[]}""")
            }
        }
        val desk = desk(paired = true)
        val id = desk.start("What is rye?")
        assertEquals("Rye is a grain.", desk.settled(id).lines.last().text)
        desk.send(id, "And spelt?")
        desk.settled(id)
        assertEquals("""{"message":"What is rye?","currentPrompt":"What is rye?","sessionMode":"chat"}""", runs.first().toString())
        assertTrue("projectId" !in runs.last())
        assertTrue("## user\\nWhat is rye?" in runs.last().toString())
        assertTrue(cancelled.isEmpty())
    }

    @Test fun `stopping keeps what came and ends the run on the computer`() = runBlocking<Unit> {
        runEvents = { flow { emit("""{"type":"text_delta","delta":"Rye"}"""); awaitCancellation() } }
        val desk = desk(paired = true)
        val id = desk.start("What is rye?")
        withTimeout(5_000) { desk.answers.first { it[id] == "Rye" } }
        desk.stop(id)
        val stopped = desk.settled(id)
        assertEquals("Stopped.", stopped.problem)
        assertEquals("Rye", stopped.lines.last().text)
        assertEquals(listOf("r1"), cancelled)
    }

    @Test fun `a deleted chat does not come back with its answer`() = runBlocking<Unit> {
        words = { flow { emit("Rye"); awaitCancellation() } }
        val desk = desk()
        val id = desk.start("What is rye?")
        withTimeout(5_000) { desk.answers.first { it[id] == "Rye" } }
        desk.delete(id)
        withTimeout(5_000) { desk.answers.first { it.isEmpty() } }
        assertTrue(desk.chats.value.isEmpty())
    }

    @Test fun `a long chat keeps its end and starts with the person`() {
        val long = "x".repeat(60_000)
        val kept = ChatDesk.recent(listOf(ChatLine(true, long), ChatLine(false, long), ChatLine(true, long), ChatLine(false, "ok"), ChatLine(true, "last")))
        assertEquals(listOf(long, "ok", "last"), kept.map { it.text })
        assertEquals("A page for a bakery", chatTitle("\n A page for a bakery.\nmore"))
    }
}
