@file:OptIn(ExperimentalForeignApi::class)

// Enough of OkHttp's test server for the tests of the Android app.
package mockwebserver3

import java.util.concurrent.TimeUnit
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8

class MockResponse internal constructor(internal val code: Int, internal val headers: List<Pair<String, String>>, internal val body: ByteString, internal val holdMillis: Long, internal val cut: Boolean, internal val pieces: Pair<Int, Long>?, internal val silent: SocketEffect?) {
    class Builder {
        private var code = 200
        private val headers = mutableListOf<Pair<String, String>>()
        private var body = ByteString.EMPTY
        private var hold = 0L
        private var cut = false
        private var pieces: Pair<Int, Long>? = null
        private var silent: SocketEffect? = null
        fun throttleBody(bytes: Long, period: Long, unit: TimeUnit) = apply { pieces = bytes.toInt() to unit.toMillis(period) }
        fun code(value: Int) = apply { code = value }
        fun addHeader(name: String, value: String) = apply { headers += name to value }
        fun setHeader(name: String, value: String) = apply {
            headers.removeAll { it.first.equals(name, true) }
            headers += name to value
        }
        fun body(value: String) = apply { body = value.encodeUtf8() }
        fun body(value: Buffer) = apply { body = value.readByteString() }
        fun headersDelay(amount: Long, unit: TimeUnit) = apply { hold = unit.toMillis(amount) }
        fun onResponseBody(@Suppress("UNUSED_PARAMETER") effect: SocketEffect) = apply { cut = true }
        fun onResponseStart(effect: SocketEffect) = apply { silent = effect }
        fun onRequestBody(effect: SocketEffect) = apply { silent = effect }
        fun build() = MockResponse(code, headers.toList(), body, hold, cut, pieces, silent)
    }
}

sealed interface SocketEffect {
    class ShutdownConnection : SocketEffect
    class CloseSocket : SocketEffect
    data object Stall : SocketEffect
}

class RecordedRequest internal constructor(val method: String, val target: String, val headers: Headers, val body: ByteString?, server: MockWebServer) {
    val url: HttpUrl = server.url(target)
}

/** Answers each request itself, in the place of the answers in a row. */
abstract class Dispatcher {
    abstract fun dispatch(request: RecordedRequest): MockResponse
}

class MockWebServer : AutoCloseable {
    var dispatcher: Dispatcher? = null
    private val answers = ArrayDeque<MockResponse>()
    private val seen = ArrayDeque<RecordedRequest>()
    private var listener = -1
    @kotlin.concurrent.Volatile private var closed = false
    @kotlin.concurrent.Volatile private var gone = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var port = 0
        private set
    val requestCount: Int get() = count
    private var count = 0

    fun start() {
        platform.posix.signal(platform.posix.SIGPIPE, platform.posix.SIG_IGN)
        listener = platform.posix.socket(platform.posix.AF_INET, platform.posix.SOCK_STREAM, 0)
        for (attempt in 0..50) {
            port = kotlin.random.Random.nextInt(20000, 60000)
            val name = ByteArray(16)
            FAMILY.copyInto(name)
            name[2] = (port shr 8).toByte()
            name[3] = port.toByte()
            byteArrayOf(127, 0, 0, 1).copyInto(name, 4)
            if (name.usePinned { platform.posix.bind(listener, it.addressOf(0).reinterpret(), 16.convert()) } == 0) break
        }
        platform.posix.listen(listener, 20)
        val listening = listener
        scope.launch {
            // The listener belongs to this loop alone: closed from elsewhere, its number could already be the next server's.
            while (!closed) {
                if (!readable(listening)) continue
                val socket = platform.posix.accept(listening, null, null)
                if (socket >= 0) launch { serve(socket) }
            }
            platform.posix.close(listening)
            gone = true
        }
    }

    private fun readable(socket: Int): Boolean = memScoped {
        val asked = alloc<platform.posix.pollfd>()
        asked.fd = socket
        asked.events = platform.posix.POLLIN.convert()
        platform.posix.poll(asked.ptr, 1.convert(), 50) > 0
    }

    fun url(path: String): HttpUrl = "http://localhost:$port$path".toHttpUrl()
    fun enqueue(response: MockResponse) = opd.jvm.synchronized(this) { answers += response }

    fun takeRequest(amount: Long, unit: TimeUnit): RecordedRequest? {
        repeat((unit.toMillis(amount) / 10).toInt() + 1) {
            opd.jvm.synchronized(this) { seen.removeFirstOrNull() }?.let { return it }
            opd.jvm.Thread.sleep(10)
        }
        return null
    }
    fun takeRequest(): RecordedRequest = checkNotNull(takeRequest(5, TimeUnit.SECONDS))

    override fun close() {
        closed = true
        while (listener >= 0 && !gone) opd.jvm.Thread.sleep(5)
    }

    private fun serve(socket: Int) {
        val got = Buffer()
        fun fill(): Boolean {
            val bytes = ByteArray(8192)
            val count = bytes.usePinned { platform.posix.recv(socket, it.addressOf(0), bytes.size.convert(), 0) }.toInt()
            if (count > 0) got.write(bytes, 0, count)
            return count > 0
        }
        while (got.indexOf("\r\n\r\n".encodeUtf8()) < 0) if (!fill()) return platform.posix.close(socket).let { }
        val (method, target) = got.readUtf8LineStrict().split(' ')
        val headers = Headers.Builder()
        while (true) {
            val line = got.readUtf8LineStrict()
            if (line.isEmpty()) break
            headers.add(line.substringBefore(':'), line.substringAfter(':').trim())
        }
        val all = headers.build()
        val length = all["Content-Length"]?.toLong() ?: 0
        while (got.size < length) if (!fill()) break
        val request = RecordedRequest(method, target, all, if (method == "GET") null else got.readByteString(length), this)
        opd.jvm.synchronized(this) {
            count++
            seen += request
        }
        var answer: MockResponse? = null
        dispatcher?.let { answer = it.dispatch(request) }
        if (answer == null) for (wait in 0..500) {
            answer = opd.jvm.synchronized(this) { answers.removeFirstOrNull() }
            if (answer != null) break
            opd.jvm.Thread.sleep(10)
        }
        // Says nothing until the other side goes away.
        if (answer?.silent == SocketEffect.Stall) while (fill()) Unit
        if (answer != null && answer.silent == null) {
            opd.jvm.Thread.sleep(answer.holdMillis)
            val out = Buffer().writeUtf8("HTTP/1.1 ${answer.code} Mock Response\r\n")
            answer.headers.forEach { out.writeUtf8("${it.first}: ${it.second}\r\n") }
            out.writeUtf8("Content-Length: ${answer.body.size}\r\n\r\n")
            out.write(if (answer.cut) answer.body.substring(0, answer.body.size / 2) else answer.body)
            val bytes = out.readByteArray()
            var at = 0
            while (at < bytes.size) {
                val size = minOf(bytes.size - at, answer.pieces?.first ?: Int.MAX_VALUE)
                answer.pieces?.let { opd.jvm.Thread.sleep(it.second) }
                val count = bytes.usePinned { platform.posix.send(socket, it.addressOf(at), size.convert(), QUIET) }.toInt()
                if (count <= 0) break
                at += count
            }
        }
        platform.posix.shutdown(socket, platform.posix.SHUT_RDWR)
        platform.posix.close(socket)
    }
}
