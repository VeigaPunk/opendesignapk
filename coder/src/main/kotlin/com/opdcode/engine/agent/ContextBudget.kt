package com.opdcode.engine.agent

import com.opdcode.engine.protocol.ChatRequest
import com.opdcode.engine.protocol.Message
import com.opdcode.engine.provider.ModelInfo

/** Keeps a conversation inside a model's context by turning old turns into notes before it is full. */
object ContextBudget {
    private const val ASSUMED_CONTEXT = 128_000L
    // A local server cuts off silently at its own num_ctx, which the API does not report.
    private const val LOCAL_CONTEXT = 32_000L
    private const val IMAGE_TOKENS = 1_600L
    private const val CHARS_PER_TOKEN = 3.4
    private const val FILL = 0.75

    /** Rough size of a request. Real tokenizers differ, so the limit leaves a quarter of the room free. */
    fun estimate(request: ChatRequest): Long {
        val text = request.system.length + request.tools.sumOf { it.description.length + it.schema.toString().length } +
            request.messages.sumOf { size(it) }
        val images = request.messages.filterIsInstance<Message.User>().sumOf { it.images.size }
        return (text / CHARS_PER_TOKEN).toLong() + images * IMAGE_TOKENS
    }

    fun limit(model: ModelInfo, local: Boolean): Long {
        val context = model.contextTokens ?: ASSUMED_CONTEXT
        return ((if (local) minOf(context, LOCAL_CONTEXT) else context) * FILL).toLong()
    }

    private fun size(message: Message): Int = when (message) {
        is Message.User -> message.text.length
        is Message.Assistant -> message.raw?.toString()?.length ?: message.text.length
        is Message.ToolResults -> message.results.sumOf { it.text.length + 40 }
    }

    /**
     * Where to compact so that the last [keep] answers stay complete, or null when there is nothing
     * left to give up. Compaction starts at an answer, never between a call and its result.
     */
    fun compactBefore(log: ChatLog, keep: Int = 4): Long? {
        val open = log.turns.filterIsInstance<Turn.Assistant>().filter { it.id >= log.compactedBefore }
        if (open.isEmpty()) return null
        val from = open.getOrNull(open.size - keep) ?: open.last()
        return from.id.takeIf { open.first().id < it }
    }
}
