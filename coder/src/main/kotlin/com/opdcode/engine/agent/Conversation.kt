package com.opdcode.engine.agent

import com.opdcode.engine.protocol.TokenUsage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** A picture sent with a message, stored next to the chat and named by its content. */
@Serializable
data class ImageRef(val name: String, val mediaType: String)

/** One entry of the chat file. The file only ever grows, until the person starts a new chat. */
@Serializable
sealed interface Turn {
    val id: Long
    val time: Long

    @Serializable
    @SerialName("user")
    data class User(
        override val id: Long,
        override val time: Long,
        val text: String,
        val images: List<ImageRef> = emptyList(),
        /** Written by the app to keep the model going; the chat shows it as a small note or not at all. */
        val automatic: Boolean = false,
        /** What goes to the model beside [text]: the skills called with a slash command, as they were then. */
        val skills: String = "",
        /** The chat that wrote this instead of the person: a thread that reports to its project, or the project that writes to a thread. */
        val sender: String? = null,
    ) : Turn

    @Serializable
    @SerialName("assistant")
    data class Assistant(
        override val id: Long,
        override val time: Long,
        val text: String,
        val reasoning: String = "",
        val calls: List<CallRecord> = emptyList(),
        /** The provider's own form of this answer, for replay to the same [origin]. */
        val raw: JsonElement? = null,
        val origin: String = "",
        /** Identifies the instructions and history this answer was made with; see [HistoryView]. */
        val epoch: String = "",
        val modelName: String = "",
        val usage: TokenUsage? = null,
        val costUsd: Double? = null,
        /** The project version saved after the run that ended with this answer. */
        val version: Long? = null,
        val stopped: Boolean = false,
    ) : Turn
}

/** The tools whose only purpose is to change the project's files. */
val FILE_CHANGES = setOf("write_file", "edit_file", "delete_file", "rename_file")

@Serializable
data class CallRecord(
    val id: String,
    val name: String,
    val arguments: String,
    /** Null while the call still has to run, which is how an interrupted run picks up again. */
    val result: String? = null,
    val failed: Boolean = false,
    /** One line for the chat, such as "Wrote css/site.css". */
    val summary: String = "",
    /** The thread this call started, for the chat to lead there. */
    val thread: String? = null,
    /** What the subagents of this call used, which no answer of this chat counts. */
    val usage: TokenUsage? = null,
    val costUsd: Double? = null,
)

@Serializable
data class ChatLog(
    val turns: List<Turn> = emptyList(),
    /** Turns before this id are sent as short notes instead of in full. */
    val compactedBefore: Long = 0,
    /** A request is not finished: set when a run starts and cleared only when it ends well. */
    val open: Boolean = false,
) {
    val nextId: Long get() = (turns.lastOrNull()?.id ?: 0) + 1
}
