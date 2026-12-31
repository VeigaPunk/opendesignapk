package com.opdcode.engine.protocol

import com.opdcode.engine.net.ApiError
import com.opdcode.engine.net.SseEvent
import com.opdcode.engine.provider.Effort
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.engine.provider.ModelPage
import com.opdcode.engine.provider.Protocol
import com.opdcode.engine.provider.Target
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Request

/** A tool the model may call. [schema] is a plain JSON Schema object. */
data class ToolSpec(val name: String, val description: String, val schema: JsonObject)

/** A finished tool call. [arguments] is the text the model wrote; it may not be valid JSON. */
data class ToolCall(val id: String, val name: String, val arguments: String)

class ImageData(val mediaType: String, val base64: String)

sealed interface Message {
    data class User(val text: String, val images: List<ImageData> = emptyList()) : Message

    /**
     * An earlier answer. [raw] is the provider's own form of it, sent back unchanged because hidden
     * reasoning is signed; without it only [text] is sent. [keepReasoning] is false once the
     * conversation before it has changed: Anthropic refuses signed reasoning after that. The other
     * formats do not tie reasoning to the conversation and ignore it.
     */
    data class Assistant(val text: String, val raw: JsonElement? = null, val keepReasoning: Boolean = true) : Message

    data class ToolResults(val results: List<Result>) : Message
    data class Result(val callId: String, val name: String, val text: String, val failed: Boolean)
}

data class ChatRequest(
    val model: ModelInfo,
    val system: String,
    val messages: List<Message>,
    val tools: List<ToolSpec> = emptyList(),
    /** Null leaves the choice to the provider. */
    val effort: Effort? = null,
)

@Serializable
data class TokenUsage(
    /** Everything the model read, cached or not. */
    val input: Long = 0,
    val output: Long = 0,
    /** The part of [input] that came from the provider's cache. */
    val cached: Long = 0,
    /** US dollars, when the provider sent the price along with the answer. */
    val cost: Double? = null,
) {
    operator fun plus(other: TokenUsage) =
        TokenUsage(
            input + other.input, output + other.output, cached + other.cached,
            if (cost == null && other.cost == null) null else (cost ?: 0.0) + (other.cost ?: 0.0),
        )
}

enum class StopReason { END, TOOL_USE, LENGTH, REFUSED, PAUSED, OTHER }

/** The one stream every protocol is turned into. It always ends with [Finished] or [Failed]. */
sealed interface ChatEvent {
    data class Text(val delta: String) : ChatEvent
    data class Reasoning(val delta: String) : ChatEvent
    data class CallStarted(val index: Int, val id: String, val name: String) : ChatEvent
    data class CallArguments(val index: Int, val delta: String) : ChatEvent
    data class CallFinished(val index: Int, val call: ToolCall) : ChatEvent
    data class Usage(val usage: TokenUsage) : ChatEvent
    data class Finished(val stop: StopReason, val raw: JsonElement?) : ChatEvent
    data class Failed(val error: ApiError) : ChatEvent
}

/** Turns one response stream into [ChatEvent]s. An instance serves a single response. */
interface StreamReader {
    fun read(event: SseEvent): List<ChatEvent>

    /** Called when the server closed the stream; reports a drop if nothing had finished the answer. */
    fun close(): List<ChatEvent>
}

interface ChatProtocol {
    fun chat(target: Target, request: ChatRequest): Request
    fun reader(target: Target): StreamReader
    fun models(target: Target, page: String?): Request
    fun readModels(target: Target, body: JsonElement): ModelPage

    companion object {
        fun of(protocol: Protocol): ChatProtocol = when (protocol) {
            Protocol.ANTHROPIC -> AnthropicProtocol
            Protocol.RESPONSES -> ResponsesProtocol
            Protocol.GEMINI -> GeminiProtocol
            Protocol.CHAT -> CompletionsProtocol
        }
    }
}
