package com.opdapk.feature.design

import com.opdapk.core.model.parseObject
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Conversation create/rename/delete single-flight plus the transcript load and message edit flow. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setMain() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    @Test
    fun createIsSingleFlightAndBumpsTheListRevision() = runTest(dispatcher) {
        val api = FakeConversationApi()
        val gate = CompletableDeferred<JsonObject>()
        api.createAnswer = { gate.await() }
        val viewModel = ConversationActionsViewModel("p1") { api }

        viewModel.create("Ideas", "chat")
        advanceUntilIdle()
        viewModel.create("Second", "plan")
        advanceUntilIdle()
        assertEquals(1, api.creates.size)
        assertEquals("create", viewModel.state.value.busy)

        gate.complete(parseObject("""{"conversation":{"id":"c1","title":"Ideas"}}"""))
        advanceUntilIdle()
        assertNull(viewModel.state.value.busy)
        assertEquals(1, viewModel.state.value.revision)
        assertEquals("Conversation created", viewModel.state.value.message)
        assertEquals(Triple("p1", "Ideas", "chat"), api.creates.single())
    }

    @Test
    fun renameRequiresATitleAndDeleteBumpsRevision() = runTest(dispatcher) {
        val api = FakeConversationApi()
        val viewModel = ConversationActionsViewModel("p1") { api }

        viewModel.rename("c1", "   ")
        assertTrue(viewModel.state.value.messageIsError)
        assertTrue(api.updates.isEmpty())

        viewModel.rename("c1", "  Renamed  ")
        advanceUntilIdle()
        assertEquals(Triple("c1", "Renamed", null), api.updates.single())
        assertEquals(1, viewModel.state.value.revision)

        viewModel.delete("c1")
        advanceUntilIdle()
        assertEquals(listOf("c1"), api.deletes)
        assertEquals(2, viewModel.state.value.revision)
        assertEquals("Conversation deleted", viewModel.state.value.message)
    }

    @Test
    fun aRefusedMutationShowsTheGatewayMessageAndClearsBusy() = runTest(dispatcher) {
        val api = FakeConversationApi()
        api.createAnswer = { throw GatewayException("invalid_request", "sessionMode is invalid") }
        val viewModel = ConversationActionsViewModel("p1") { api }

        viewModel.create(null, "design")
        advanceUntilIdle()

        assertNull(viewModel.state.value.busy)
        assertEquals(0, viewModel.state.value.revision)
        assertEquals("sessionMode is invalid", viewModel.state.value.message)
        assertTrue(viewModel.state.value.messageIsError)
        viewModel.messageShown(viewModel.state.value.messageId)
        assertNull(viewModel.state.value.message)
    }

    @Test
    fun transcriptLoadsAndEditedMessagesPreserveTheirOtherFields() = runTest(dispatcher) {
        val api = FakeConversationApi()
        api.messagesAnswer = {
            parseObject(
                """{"messages":[
                   {"id":"m1","role":"user","content":"make a page","createdAt":10},
                   {"id":"m2","role":"assistant","content":"done","agentName":"Builder","runId":"r1",
                    "runStatus":"succeeded","events":[{"raw":true}],"producedFiles":["index.html"]}]}""",
            )
        }
        val viewModel = ConversationDetailViewModel("p1", "c1") { api }
        viewModel.load()
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(state.loaded)
        assertFalse(state.loading)
        assertEquals(listOf("m1", "m2"), state.messages.map { it.id })
        assertEquals("Builder", state.messages[1].roleLabel)
        assertEquals("r1", state.messages[1].runId)
        assertEquals(listOf("index.html"), state.messages[1].producedFiles)

        viewModel.beginEdit("m2")
        assertEquals("m2", viewModel.state.value.editingId)
        viewModel.saveEdit("m2", "done, updated")
        advanceUntilIdle()

        val call = api.savedMessages.single()
        assertEquals("m2", call.messageId)
        assertEquals("done, updated", call.message["content"]?.jsonPrimitive?.content)
        assertEquals("r1", call.message["runId"]?.jsonPrimitive?.content)
        assertEquals("assistant", call.message["role"]?.jsonPrimitive?.content)
        assertTrue("raw events survive an edit", call.message.containsKey("events"))
        assertEquals("done, updated", viewModel.state.value.messages[1].content)
        assertNull(viewModel.state.value.editingId)
        assertEquals("Message saved", viewModel.state.value.message)
    }

    @Test
    fun anUnchangedEditClosesWithoutAWritesAndAFailureKeepsTheEditorOpen() = runTest(dispatcher) {
        val api = FakeConversationApi()
        api.messagesAnswer = { parseObject("""{"messages":[{"id":"m1","role":"user","content":"same"}]}""") }
        val viewModel = ConversationDetailViewModel("p1", "c1") { api }
        viewModel.load()
        advanceUntilIdle()

        viewModel.beginEdit("m1")
        viewModel.saveEdit("m1", "same")
        advanceUntilIdle()
        assertTrue(api.savedMessages.isEmpty())
        assertNull(viewModel.state.value.editingId)

        api.saveAnswer = { throw GatewayException("conflict", "Stale message") }
        viewModel.beginEdit("m1")
        viewModel.saveEdit("m1", "changed")
        advanceUntilIdle()
        assertEquals("m1", viewModel.state.value.editingId)
        assertEquals("Stale message", viewModel.state.value.saveError)
        assertFalse(viewModel.state.value.saving)

        api.saveAnswer = { parseObject("""{"message":{"id":"m1","role":"user","content":"changed"}}""") }
        viewModel.saveEdit("m1", "changed")
        advanceUntilIdle()
        assertNull(viewModel.state.value.editingId)
        assertNull(viewModel.state.value.saveError)
        assertEquals("changed", viewModel.state.value.messages.single().content)
    }

    @Test
    fun aFailedTranscriptLoadOffersRetry() = runTest(dispatcher) {
        val api = FakeConversationApi()
        api.messagesAnswer = { throw GatewayException("not_found", "Conversation not found.") }
        val viewModel = ConversationDetailViewModel("p1", "c1") { api }
        viewModel.load()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.loaded)
        assertEquals("Conversation not found.", viewModel.state.value.error)

        api.messagesAnswer = { parseObject("""{"messages":[]}""") }
        viewModel.load()
        advanceUntilIdle()
        assertNull(viewModel.state.value.error)
        assertTrue(viewModel.state.value.messages.isEmpty())
    }

    private data class SavedMessage(val messageId: String, val message: JsonObject)

    private class FakeConversationApi : ConversationApi {
        var createAnswer: suspend () -> JsonObject = { parseObject("""{"conversation":{"id":"c1"}}""") }
        var messagesAnswer: suspend () -> JsonObject = { parseObject("""{"messages":[]}""") }
        var saveAnswer: suspend () -> JsonObject = { parseObject("""{"message":{}}""") }

        val creates = mutableListOf<Triple<String, String?, String?>>()
        val updates = mutableListOf<Triple<String, String?, String?>>()
        val deletes = mutableListOf<String>()
        val savedMessages = mutableListOf<SavedMessage>()

        override suspend fun create(projectId: String, title: String?, sessionMode: String?): JsonObject {
            creates += Triple(projectId, title, sessionMode)
            return createAnswer()
        }

        override suspend fun update(
            projectId: String,
            conversationId: String,
            title: String?,
            sessionMode: String?,
        ): JsonObject {
            updates += Triple(conversationId, title, sessionMode)
            return parseObject("""{"conversation":{"id":"$conversationId"}}""")
        }

        override suspend fun delete(projectId: String, conversationId: String): JsonObject {
            deletes += conversationId
            return parseObject("""{"ok":true}""")
        }

        override suspend fun messages(projectId: String, conversationId: String): JsonObject = messagesAnswer()

        override suspend fun saveMessage(
            projectId: String,
            conversationId: String,
            messageId: String,
            message: JsonObject,
        ): JsonObject {
            savedMessages += SavedMessage(messageId, message)
            return saveAnswer()
        }
    }
}
