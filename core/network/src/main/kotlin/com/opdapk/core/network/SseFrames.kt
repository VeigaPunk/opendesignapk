package com.opdapk.core.network

import com.opdapk.core.model.OdEvent
import java.io.InputStream

/**
 * The one reader for the server-sent event streams this app parses by hand.
 *
 * It reads frames from [input] until the stream ends or [onFrame] returns false. `event:`, `data:`
 * and `id:` are kept, multi-line data is joined with `\n`, and comments, `retry`, unknown fields
 * and frames without data are skipped.
 *
 * A frame whose data is longer than [maxDataChars] is never handed over and never fully buffered;
 * [onOversized] is called in its place and may throw to end the stream.
 *
 * A stream can end in the middle of a frame. [deliverUnterminated] hands that last frame over; a
 * caller that resumes with `Last-Event-ID` leaves it out, because the server sends it again.
 */
fun readSseFrames(
    input: InputStream,
    maxDataChars: Int,
    deliverUnterminated: Boolean = true,
    onOversized: () -> Unit = {},
    onFrame: (OdEvent) -> Boolean,
) {
    val reader = input.bufferedReader(Charsets.UTF_8)
    val data = StringBuilder()
    var event: String? = null
    var id: String? = null
    var hasData = false
    var oversized = false

    fun dispatch(): Boolean {
        val frame = if (hasData && !oversized) OdEvent(event = event, data = data.toString(), id = id) else null
        val dropped = oversized
        event = null
        id = null
        data.setLength(0)
        hasData = false
        oversized = false
        if (dropped) onOversized()
        return frame == null || onFrame(frame)
    }

    while (true) {
        val line = reader.readLine() ?: break
        if (line.isEmpty()) {
            if (!dispatch()) return
            continue
        }
        if (line.startsWith(':')) continue
        val field = line.substringBefore(':')
        val value = line.substringAfter(':', "").removePrefix(" ")
        when (field) {
            "event" -> event = value
            "id" -> if ('\u0000' !in value) id = value
            "data" -> {
                val joined = data.length + value.length + if (hasData) 1 else 0
                if (oversized || joined > maxDataChars) {
                    oversized = true
                    data.setLength(0)
                } else {
                    if (hasData) data.append('\n')
                    data.append(value)
                }
                hasData = true
            }
        }
    }
    if (deliverUnterminated) dispatch()
}
