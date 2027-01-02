package com.opdcode.engine

import com.opdcode.engine.net.ProviderClient
import com.opdcode.engine.net.parseJson
import com.opdcode.engine.net.providerHttpClient
import com.opdcode.engine.protocol.ChatEvent
import com.opdcode.engine.protocol.ChatRequest
import com.opdcode.engine.protocol.Message
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.provider.Presets
import com.opdcode.engine.provider.Target
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

const val TEST_KEY = "sk-test-0123456789abcdef"

/** A provider that answers with prepared responses, for tests of everything above the socket. */
class ProviderServer : AutoCloseable {
    val server = MockWebServer().apply { start() }
    val client = ProviderClient(providerHttpClient(readTimeoutSeconds = 5))

    fun target(preset: String, base: String = "v1", secret: String = TEST_KEY): Target {
        val chosen = Presets.of(preset)
        return Target(chosen, chosen.protocol, server.url("/$base").toString().trimEnd('/'), secret)
    }

    fun stream(vararg data: String) {
        val body = data.joinToString("") { "data: $it\n\n" }
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(body).build())
    }

    /** Answers by what was asked instead of in turn, for chats that run side by side. Null is a refusal. */
    fun respond(answer: (JsonElement) -> String?) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // The list of models and the like.
                if (request.body == null) return MockResponse.Builder().code(404).body("{}").build()
                val data = answer(request.json()) ?: return MockResponse.Builder().code(400).body("""{"error":{"message":"no"}}""").build()
                return MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body("data: $data\n\n").build()
            }
        }
    }

    /** Every request so far. */
    fun all(): List<RecordedRequest> = generateSequence { server.takeRequest(0, java.util.concurrent.TimeUnit.SECONDS) }.toList()

    fun answer(status: Int, body: String, vararg headers: Pair<String, String>) {
        val response = MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body)
        headers.forEach { (name, value) -> response.addHeader(name, value) }
        server.enqueue(response.build())
    }

    fun chat(target: Target, request: ChatRequest = ask("hi")): List<ChatEvent> = runBlocking { client.chat(target, request).toList() }

    fun next(): RecordedRequest = checkNotNull(server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)) { "no request arrived" }

    override fun close() = server.close()
}

fun RecordedRequest.json(): JsonElement = checkNotNull(parseJson(checkNotNull(body).utf8()))

fun ask(text: String, model: ModelInfo = ModelInfo("test-model")) =
    ChatRequest(model, "You build sites.", listOf(Message.User(text)), com.opdcode.engine.agent.Tools.all)

fun List<ChatEvent>.text() = filterIsInstance<ChatEvent.Text>().joinToString("") { it.delta }
fun List<ChatEvent>.reasoning() = filterIsInstance<ChatEvent.Reasoning>().joinToString("") { it.delta }
fun List<ChatEvent>.calls() = filterIsInstance<ChatEvent.CallFinished>().map { it.call }
fun List<ChatEvent>.usage() = filterIsInstance<ChatEvent.Usage>().last().usage
fun List<ChatEvent>.finished() = last() as ChatEvent.Finished
fun List<ChatEvent>.error() = (last() as ChatEvent.Failed).error
