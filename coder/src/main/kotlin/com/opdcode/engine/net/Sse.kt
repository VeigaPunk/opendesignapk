package com.opdcode.engine.net

import okio.BufferedSource

/** One server-sent event. [name] is empty when the server only sends data lines. */
data class SseEvent(val name: String, val data: String)

/** Reads events until the server closes the stream. Comments and unknown fields are skipped. */
fun BufferedSource.sseEvents(): Sequence<SseEvent> = sequence {
    var name = ""
    val data = StringBuilder()
    var hasData = false
    while (true) {
        val line = readUtf8Line()
        if (line.isNullOrEmpty()) {
            if (hasData) yield(SseEvent(name, data.toString()))
            name = ""
            data.setLength(0)
            hasData = false
            if (line == null) break
            continue
        }
        val field = line.substringBefore(':')
        val value = line.substringAfter(':', "").removePrefix(" ")
        when (field) {
            "event" -> name = value
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }
        }
    }
}
