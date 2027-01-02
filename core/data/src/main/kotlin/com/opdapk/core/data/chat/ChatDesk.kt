package com.opdapk.core.data.chat

import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.model.ChatLine
import com.opdapk.core.model.ChatModel
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.GatewayException
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A conversation outside any project. It is kept on this phone only. */
@Serializable
data class Chat(
    val id: String,
    val title: String,
    val updated: Long,
    val lines: List<ChatLine> = emptyList(),
    /** The model picked for it, or null for the service's own default. */
    val model: String? = null,
    /** Why the last message has no answer, or only part of one. */
    val problem: String? = null,
)

/**
 * The chats that belong to no project, and the answers on their way. It lives as long as the app, so
 * leaving the screen does not cut an answer off.
 *
 * With an Open Design key the phone asks the service itself. With a gateway the question goes to Open
 * Design on the computer as a run without a project, in the mode that only talks; that service does not
 * keep such runs, so every question carries the conversation so far.
 */
class ChatDesk(
    private val gateway: GatewayRepository,
    private val file: File,
    private val scope: CoroutineScope,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private val _chats = MutableStateFlow<List<Chat>>(emptyList())

    /** Every chat, the one used last first. */
    val chats: StateFlow<List<Chat>> = _chats.asStateFlow()

    private val _answers = MutableStateFlow<Map<String, String>>(emptyMap())

    /** What has arrived so far of each answer that is still on its way, by chat. */
    val answers: StateFlow<Map<String, String>> = _answers.asStateFlow()

    private val loaded = CompletableDeferred<Unit>()
    private val writing = Mutex()
    private val jobs = HashMap<String, Job>()

    init {
        scope.launch(Dispatchers.IO) {
            val stored = read()
            _chats.update { started -> (started + stored).distinctBy { it.id }.sortedByDescending { it.updated } }
            loaded.complete(Unit)
        }
    }

    /** Opens a chat with its first message and returns its id. */
    fun start(text: String, model: String? = null): String {
        val id = UUID.randomUUID().toString()
        _chats.update { listOf(Chat(id, chatTitle(text), now(), model = model)) + it }
        send(id, text)
        return id
    }

    fun send(id: String, text: String) {
        val said = text.trim()
        if (said.isEmpty() || id in _answers.value) return
        change(id) { it.copy(lines = it.lines + ChatLine(mine = true, text = said), updated = now(), problem = null) }
        answer(id)
    }

    /** Asks again for the answer to the last message; part of an answer makes way for the whole one. */
    fun retry(id: String) {
        if (id in _answers.value) return
        change(id) { chat -> chat.copy(lines = chat.lines.dropLastWhile { !it.mine }, problem = null) }
        answer(id)
    }

    /** Ends the answer. What has arrived stays. */
    fun stop(id: String) {
        synchronized(jobs) { jobs[id] }?.cancel()
    }

    fun delete(id: String) {
        stop(id)
        _chats.update { chats -> chats.filter { it.id != id } }
        save()
    }

    fun useModel(id: String, model: String?) = change(id) { it.copy(model = model) }

    private fun answer(id: String) {
        val chat = _chats.value.firstOrNull { it.id == id } ?: return
        if (chat.lines.lastOrNull()?.mine != true) return
        _answers.update { it + (id to "") }
        val job = scope.launch(Dispatchers.Default, CoroutineStart.LAZY) {
            val text = StringBuilder()
            var problem: String? = null
            try {
                words(chat).collect { more ->
                    text.append(more)
                    _answers.update { it + (id to text.toString()) }
                }
                if (text.isBlank()) problem = "The answer was empty."
            } catch (e: CancellationException) {
                problem = "Stopped."
                throw e
            } catch (e: GatewayException) {
                problem = e.message
            } catch (e: Exception) {
                problem = "Something went wrong while the answer arrived."
            } finally {
                withContext(NonCancellable) {
                    synchronized(jobs) { jobs.remove(id) }
                    change(id) {
                        it.copy(lines = if (text.isBlank()) it.lines else it.lines + ChatLine(mine = false, text = text.toString().trim()), updated = now(), problem = problem)
                    }
                    _answers.update { it - id }
                }
            }
        }
        synchronized(jobs) { jobs[id] = job }
        job.start()
    }

    private fun words(chat: Chat): Flow<String> = flow {
        val api = gateway.api ?: throw GatewayException.transport(GatewayException.UNREACHABLE, "This phone is not connected to Open Design.")
        val lines = recent(chat.lines)
        if (gateway.state.value.isCloud) {
            val model = chat.model ?: standardModel(api.chatModels())
                ?: throw GatewayException(GatewayException.BAD_RESPONSE, "This Open Design key has no model that can chat.", httpStatus = 404)
            emitAll(api.chat(model, lines))
        } else {
            emitAll(onComputer(api, lines))
        }
    }

    private fun onComputer(api: GatewayApi, lines: List<ChatLine>): Flow<String> = flow {
        val run = api.odStartRun(
            buildJsonObject {
                put("message", transcript(lines))
                put("currentPrompt", lines.last().text)
                put("sessionMode", "chat")
            },
        ).string("runId")?.takeIf { it.isNotBlank() }
            ?: throw GatewayException(GatewayException.BAD_RESPONSE, "The design service started an answer but did not name it.", httpStatus = 502)
        var ended = false
        try {
            api.odRunEvents(run).collect { data ->
                val event = runCatching { OpdJson.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return@collect
                when {
                    event.string("type") == "text_delta" -> event.string("delta")?.let { emit(it) }
                    event.string("type") == null && ("terminalAt" in event || "artifactPaths" in event) -> {
                        ended = true
                        if (event.string("status") != "succeeded") {
                            throw GatewayException(
                                GatewayException.STREAM_ENDED, event.string("failureDetail") ?: "Open Design on your computer could not finish this answer.", httpStatus = 502,
                            )
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            // Otherwise the computer would go on with an answer nobody waits for.
            if (!ended) withContext(NonCancellable) { withTimeoutOrNull(CANCEL_WAIT_MS) { runCatching { api.odCancelRun(run) } } }
            throw e
        }
    }

    private fun change(id: String, how: (Chat) -> Chat) {
        _chats.update { chats -> chats.map { if (it.id == id) how(it) else it }.sortedByDescending { it.updated } }
        save()
    }

    /** Writes what is there when its turn comes, so that an older list can never replace a newer one. */
    private fun save() {
        scope.launch(Dispatchers.IO) {
            loaded.await()
            writing.withLock {
                try {
                    file.parentFile?.mkdirs()
                    val next = File(file.path + ".new")
                    next.writeText(OpdJson.encodeToString(ListSerializer(Chat.serializer()), _chats.value))
                    if (!next.renameTo(file)) throw IOException("The chats could not be replaced.")
                } catch (e: IOException) {
                    // A full phone keeps the chats on screen until the app closes.
                }
            }
        }
    }

    private fun read(): List<Chat> = try {
        if (file.isFile) OpdJson.decodeFromString(ListSerializer(Chat.serializer()), file.readText()) else emptyList()
    } catch (e: IllegalArgumentException) {
        // Kept beside the new list instead of overwritten, so nothing is silently lost.
        file.renameTo(File(file.path + ".unreadable"))
        emptyList()
    } catch (e: IOException) {
        emptyList()
    }

    companion object {
        private const val CANCEL_WAIT_MS = 5_000L
        private const val MAX_CHARS = 100_000

        /** The service's own default, or the first model when it marks none. */
        fun standardModel(models: List<ChatModel>): String? = (models.firstOrNull { it.standard } ?: models.firstOrNull())?.id

        /** The end of a long chat, from a message of the person on; the last message is always in it. */
        internal fun recent(lines: List<ChatLine>): List<ChatLine> {
            var room = MAX_CHARS
            val kept = lines.takeLastWhile { line -> (room > 0).also { room -= line.text.length } }
            return kept.dropWhile { !it.mine }
        }

        /** The form in which Open Design's own web app sends a conversation. */
        internal fun transcript(lines: List<ChatLine>): String =
            lines.singleOrNull()?.text ?: lines.joinToString("\n\n") { (if (it.mine) "## user\n" else "## assistant\n") + it.text }
    }
}

/** A short name from the first words of a message, for a chat or for the project it starts. */
fun chatTitle(text: String): String {
    val line = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
    if (line.length <= TITLE_CHARS) return line.trimEnd('.', ',', ':', ';').ifEmpty { "New chat" }
    val cut = line.take(TITLE_CHARS)
    return cut.substringBeforeLast(' ', cut).trimEnd('.', ',', ':', ';') + "…"
}

private const val TITLE_CHARS = 48
