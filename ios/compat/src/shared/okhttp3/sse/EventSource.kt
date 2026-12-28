package okhttp3.sse

import java.io.IOException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

interface EventSource {
    fun request(): Request
    fun cancel()

    fun interface Factory {
        fun newEventSource(request: Request, listener: EventSourceListener): EventSource
    }
}

abstract class EventSourceListener {
    open fun onOpen(eventSource: EventSource, response: Response) = Unit
    open fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) = Unit
    open fun onClosed(eventSource: EventSource) = Unit
    open fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) = Unit
}

object EventSources {
    fun createFactory(client: OkHttpClient) = EventSource.Factory { request, listener ->
        val asked = if (request.header("Accept") == null) request.newBuilder().header("Accept", "text/event-stream").build() else request
        Reader(client.newCall(asked), listener).also { it.start() }
    }
}

private class Reader(private val call: Call, private val listener: EventSourceListener) : EventSource, Callback {
    fun start() = call.enqueue(this)
    override fun request() = call.request()
    override fun cancel() = call.cancel()
    override fun onFailure(call: Call, e: IOException) = listener.onFailure(this, e, null)

    override fun onResponse(call: Call, response: Response) = response.use {
        if (!response.isSuccessful) return@use listener.onFailure(this, null, response)
        val type = response.body.contentType()
        if (type == null || type.type != "text" || type.subtype != "event-stream") {
            return@use listener.onFailure(this, IllegalStateException("Invalid content-type: $type"), response)
        }
        try {
            listener.onOpen(this, response)
            read(response)
        } catch (e: IOException) {
            return@use listener.onFailure(this, if (call.isCanceled()) IOException("canceled", e) else e, response)
        }
        if (call.isCanceled()) listener.onFailure(this, IOException("canceled"), response) else listener.onClosed(this)
    }

    private fun read(response: Response) {
        val source = response.body.source()
        var id: String? = null
        var name: String? = null
        val data = StringBuilder()
        var hasData = false
        while (true) {
            val line = source.readUtf8Line() ?: return
            if (line.isEmpty()) {
                if (hasData) listener.onEvent(this, id, name, data.toString())
                name = null
                hasData = false
                data.setLength(0)
                continue
            }
            val value = line.substringAfter(':', "").removePrefix(" ")
            when (line.substringBefore(':')) {
                "data" -> {
                    if (hasData) data.append('\n')
                    data.append(value)
                    hasData = true
                }
                "event" -> name = value.ifEmpty { null }
                "id" -> if ('\u0000' !in value) id = value
            }
        }
    }
}
