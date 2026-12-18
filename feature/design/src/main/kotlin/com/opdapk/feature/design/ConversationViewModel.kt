package com.opdapk.feature.design

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.odConversationMessages
import com.opdapk.core.network.odCreateConversation
import com.opdapk.core.network.odDeleteConversation
import com.opdapk.core.network.odPatchConversation
import com.opdapk.core.network.odPutConversationMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The conversation calls the project and transcript screens make. */
internal interface ConversationApi {
    suspend fun create(projectId: String, title: String?, sessionMode: String?): JsonObject
    suspend fun update(projectId: String, conversationId: String, title: String?, sessionMode: String?): JsonObject
    suspend fun delete(projectId: String, conversationId: String): JsonObject
    suspend fun messages(projectId: String, conversationId: String): JsonObject
    suspend fun saveMessage(
        projectId: String,
        conversationId: String,
        messageId: String,
        message: JsonObject,
    ): JsonObject
}

internal fun GatewayApi.asConversationApi(): ConversationApi = GatewayConversationApi(this)

private class GatewayConversationApi(private val gateway: GatewayApi) : ConversationApi {
    override suspend fun create(projectId: String, title: String?, sessionMode: String?): JsonObject =
        gateway.odCreateConversation(projectId, conversationBody(title, sessionMode))

    override suspend fun update(
        projectId: String,
        conversationId: String,
        title: String?,
        sessionMode: String?,
    ): JsonObject = gateway.odPatchConversation(projectId, conversationId, conversationBody(title, sessionMode))

    override suspend fun delete(projectId: String, conversationId: String): JsonObject =
        gateway.odDeleteConversation(projectId, conversationId)

    override suspend fun messages(projectId: String, conversationId: String): JsonObject =
        gateway.odConversationMessages(projectId, conversationId)

    override suspend fun saveMessage(
        projectId: String,
        conversationId: String,
        messageId: String,
        message: JsonObject,
    ): JsonObject = gateway.odPutConversationMessage(projectId, conversationId, messageId, message)
}

internal fun conversationBody(title: String?, sessionMode: String?): JsonObject = buildJsonObject {
    title?.trim()?.takeIf { it.isNotEmpty() }?.let { put("title", it.take(200)) }
    sessionMode?.trim()?.lowercase()?.takeIf { it in CONVERSATION_MODES }?.let { put("sessionMode", it) }
}

internal val CONVERSATION_MODES = setOf("design", "chat", "plan")

internal data class ConversationActionsState(
    /** `create`, `rename:<id>` or `delete:<id>` while a request is in flight. */
    val busy: String? = null,
    /** Bumped after a successful mutation so the shared conversation list refreshes. */
    val revision: Int = 0,
    val message: String? = null,
    val messageIsError: Boolean = false,
    val messageId: Int = 0,
)

/** Creates, renames and deletes conversations, one write at a time. */
internal class ConversationActionsViewModel(
    private val projectId: String,
    private val api: () -> ConversationApi?,
) : ViewModel() {

    private val _state = MutableStateFlow(ConversationActionsState())
    val state: StateFlow<ConversationActionsState> = _state.asStateFlow()

    fun messageShown(id: Int) {
        _state.update { if (it.messageId == id) it.copy(message = null, messageIsError = false) else it }
    }

    fun create(title: String?, sessionMode: String?) {
        run("create", "Conversation created") { client ->
            val answer = client.create(projectId, title, sessionMode)
            answer.conversation()?.id?.takeIf { it.isNotBlank() }
        }
    }

    fun rename(conversationId: String, title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) {
            notify("Enter a conversation title.", error = true)
            return
        }
        run("rename:$conversationId", "Conversation renamed") { client ->
            client.update(projectId, conversationId, trimmed.take(200), sessionMode = null)
            conversationId
        }
    }

    fun delete(conversationId: String) {
        run("delete:$conversationId", "Conversation deleted") { client ->
            client.delete(projectId, conversationId)
            conversationId
        }
    }

    private fun run(action: String, success: String, call: suspend (ConversationApi) -> String?) {
        if (_state.value.busy != null) return
        val client = api()
        if (client == null) {
            notify("This phone is not paired with a gateway.", error = true)
            return
        }
        _state.update { it.copy(busy = action) }
        viewModelScope.launch {
            try {
                call(client)
                _state.update { it.copy(revision = it.revision + 1) }
                notify(success)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                notify(describe(e), error = true)
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    private fun notify(text: String, error: Boolean = false) {
        _state.update {
            it.copy(
                message = text,
                messageIsError = error,
                messageId = it.messageId + 1,
            )
        }
    }
}

internal data class ConversationDetailState(
    val messages: List<OdMessage> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    /** The message being edited, while its editor is open. */
    val editingId: String? = null,
    val saving: Boolean = false,
    val saveError: String? = null,
    val message: String? = null,
    val messageIsError: Boolean = false,
    val messageId: Int = 0,
)

/** One conversation's transcript: load, open a message in an editor, and save the edited copy. */
internal class ConversationDetailViewModel(
    private val projectId: String,
    private val conversationId: String,
    private val api: () -> ConversationApi?,
) : ViewModel() {

    private val _state = MutableStateFlow(ConversationDetailState())
    val state: StateFlow<ConversationDetailState> = _state.asStateFlow()

    private var loadSeq = 0

    fun messageShown(id: Int) {
        _state.update { if (it.messageId == id) it.copy(message = null, messageIsError = false) else it }
    }

    fun load() {
        if (_state.value.loading) return
        val client = api()
        if (client == null) {
            _state.update { it.copy(loaded = true, error = "This phone is not paired with a gateway.") }
            return
        }
        val seq = ++loadSeq
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val answer = client.messages(projectId, conversationId)
                if (seq != loadSeq) return@launch
                _state.update {
                    it.copy(
                        messages = answer.messages(),
                        loading = false,
                        loaded = true,
                        error = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (seq != loadSeq) return@launch
                _state.update { it.copy(loading = false, loaded = true, error = describe(e)) }
            }
        }
    }

    fun beginEdit(messageId: String) {
        _state.update { it.copy(editingId = messageId, saveError = null) }
    }

    fun cancelEdit() {
        _state.update { it.copy(editingId = null, saveError = null) }
    }

    fun saveEdit(messageId: String, text: String) {
        val current = _state.value
        if (current.saving) return
        val message = current.messages.firstOrNull { it.id == messageId } ?: return
        if (text == message.content) {
            _state.update { it.copy(editingId = null, saveError = null) }
            return
        }
        val client = api()
        if (client == null) {
            _state.update { it.copy(saveError = "This phone is not paired with a gateway.") }
            return
        }
        _state.update { it.copy(saving = true, saveError = null) }
        viewModelScope.launch {
            try {
                val body = message.withContent(text)
                val answer = client.saveMessage(projectId, conversationId, messageId, body)
                val saved = answer.obj("message")
                    ?.takeIf { it.string("id") == messageId && it.string("content") != null }
                    ?.let(::OdMessage)
                    ?: OdMessage(body)
                _state.update { state ->
                    state.copy(
                        messages = state.messages.map { if (it.id == messageId) saved else it },
                        saving = false,
                        editingId = null,
                        saveError = null,
                        message = "Message saved",
                        messageIsError = false,
                        messageId = state.messageId + 1,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(saving = false, saveError = describe(e)) }
            }
        }
    }
}
