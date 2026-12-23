package com.opdcode.engine.agent

import com.opdcode.engine.net.at
import com.opdcode.engine.net.text
import com.opdcode.engine.protocol.ImageData
import com.opdcode.engine.protocol.Message
import com.opdcode.engine.protocol.ToolCall
import com.opdcode.engine.protocol.argumentsObject

/**
 * Turns the chat file into what one provider can read.
 *
 * An answer goes back in its provider's own form only to the model that wrote it. Answers from another
 * model, and answers that were compacted away, become their words plus a note of what was done to the
 * files: tool-call ids, signatures and reasoning formats do not carry over, and the files themselves
 * are still there to be read.
 *
 * Signed reasoning is valid only while everything before it is unchanged, so it is kept for the last
 * unbroken run of answers made under the current epoch and dropped for the rest.
 */
class HistoryView(
    private val origin: String,
    private val epoch: String,
    private val loadImage: (ImageRef) -> ImageData?,
    private val vision: Boolean,
    private val dropReasoning: Boolean = false,
) {
    fun messages(log: ChatLog): List<Message> {
        val signedFrom = signedFrom(log)
        val out = mutableListOf<Message>()
        val notes = mutableListOf<String>()

        fun flushNotes() {
            if (notes.isEmpty()) return
            user(out, "[Earlier work in this project, already done: ${notes.joinToString("; ")}. Read a file again before changing it.]")
            notes.clear()
        }

        log.turns.forEach { turn ->
            when (turn) {
                is Turn.User -> {
                    flushNotes()
                    val compacted = turn.id < log.compactedBefore
                    val images = if (vision && !compacted) turn.images.mapNotNull(loadImage) else emptyList()
                    val missing = if (turn.images.size > images.size) "\n[${turn.images.size - images.size} attached image(s) not shown.]" else ""
                    user(out, turn.text + missing, images)
                }

                is Turn.Assistant -> {
                    val native = turn.raw != null && turn.origin == origin && turn.id >= log.compactedBefore
                    if (native) {
                        flushNotes()
                        out += Message.Assistant(turn.text, turn.raw, keepReasoning = !dropReasoning && turn.id >= signedFrom)
                        if (turn.calls.isNotEmpty()) out += Message.ToolResults(turn.calls.map(::result))
                    } else {
                        if (turn.text.isNotBlank()) {
                            flushNotes()
                            assistant(out, turn.text)
                        }
                        notes += turn.calls.filter { !it.failed && it.name in CHANGES }.map(::note)
                    }
                }
            }
        }
        flushNotes()
        return out
    }

    private fun signedFrom(log: ChatLog): Long {
        val answers = log.turns.filterIsInstance<Turn.Assistant>()
        return answers.takeLastWhile { it.epoch == epoch && it.origin == origin }.firstOrNull()?.id ?: Long.MAX_VALUE
    }

    private fun result(call: CallRecord) = Message.Result(
        callId = call.id, name = call.name,
        text = call.result ?: "This call did not run.", failed = call.failed || call.result == null,
    )

    /** Every provider accepts strictly alternating roles, so neighbours of one role are joined. */
    private fun user(out: MutableList<Message>, text: String, images: List<ImageData> = emptyList()) {
        val last = out.lastOrNull()
        if (last is Message.User) {
            out[out.lastIndex] = Message.User(last.text + "\n\n" + text, last.images + images)
        } else {
            out += Message.User(text, images)
        }
    }

    private fun assistant(out: MutableList<Message>, text: String) {
        val last = out.lastOrNull()
        when {
            last is Message.Assistant && last.raw == null -> out[out.lastIndex] = Message.Assistant(last.text + "\n\n" + text)
            // A conversation has to open with the person.
            last == null -> out += listOf(Message.User("Continue with this project."), Message.Assistant(text))
            else -> out += Message.Assistant(text)
        }
    }

    companion object {
        private val CHANGES = setOf("write_file", "edit_file", "delete_file", "rename_file")

        private fun note(call: CallRecord): String {
            val arguments = ToolCall(call.id, call.name, call.arguments).argumentsObject()
            val path = arguments.at("path").text ?: arguments.at("from").text ?: "a file"
            return when (call.name) {
                "write_file" -> "wrote $path"
                "edit_file" -> "edited $path"
                "delete_file" -> "deleted $path"
                else -> "renamed $path to ${arguments.at("to").text}"
            }
        }
    }
}
