package com.opdcode.ui.workspace

import com.opdcode.engine.agent.CallRecord
import com.opdcode.engine.net.at
import com.opdcode.engine.net.text
import com.opdcode.engine.protocol.ToolCall
import com.opdcode.engine.protocol.argumentsObject

/** The most that is put on the clipboard, in bytes. Android hands it over in one piece and fails above about a megabyte. */
const val MOST_COPIED = 500_000

/** What can be copied: everything but the line that says what a request used and the links to threads. */
fun List<ChatItem>.copyable(): List<ChatItem> = filter { it !is ChatItem.Summary && it !is ChatItem.Started }

/** One part of the chat as text. Answers keep their Markdown, so lists and code survive the paste. */
fun textOf(item: ChatItem): String = when (item) {
    is ChatItem.Said -> listOfNotNull(
        when (item.images.size) {
            0 -> null
            1 -> "[1 picture]"
            else -> "[${item.images.size} pictures]"
        },
        item.text.ifEmpty { null },
    ).joinToString("\n\n")
    is ChatItem.Answer -> item.text.trim() + if (item.stopped) "\n\n[Stopped here]" else ""
    is ChatItem.Steps -> item.calls.joinToString("\n", transform = ::lineOf)
    is ChatItem.Told -> item.text.trim()
    is ChatItem.Started -> ""
    is ChatItem.Summary -> ""
}

/** Several parts as one text that says who wrote what. One part alone is just its own words. */
fun transcript(items: List<ChatItem>): String {
    val parts = items.copyable()
    if (parts.size == 1) return textOf(parts.single())
    val out = StringBuilder()
    var yours: Boolean? = null
    parts.forEach { item ->
        val said = item is ChatItem.Said
        if (out.isNotEmpty()) out.append("\n\n")
        if (said != yours) out.append(if (said) "**You**" else "**OPD Code**").append("\n\n")
        yours = said
        out.append(textOf(item))
    }
    return out.toString()
}

private fun lineOf(call: CallRecord): String {
    val what = call.summary.ifEmpty { call.name }
    val question = if (call.name == "ask_user") ToolCall(call.id, call.name, call.arguments).argumentsObject().at("question").text else null
    val reason = if (call.failed) call.result?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(300) else null
    return "- " + listOfNotNull(question, what).joinToString(" ") + reason?.let { ": $it" }.orEmpty()
}
