package com.opdapk.core.connect

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Listens on this phone, for this phone only, for the browser to come back from a sign-in page. */
class Loopback private constructor(private val server: ServerSocket) : Closeable {
    val port: Int get() = server.localPort

    /**
     * Waits for the one request to [path] that carries [state] and gives back what it was asked. Anything
     * else gets a short refusal and changes nothing, so that no other app can end a sign-in.
     */
    suspend fun await(path: String, state: String, appName: String): Map<String, String> = suspendCancellableCoroutine { waiting ->
        val answered = AtomicBoolean()
        waiting.invokeOnCancellation { close() }
        thread(name = "sign-in", isDaemon = true) {
            try {
                while (true) {
                    val socket = server.accept()
                    // Browsers like to open a connection ahead of the one they use, and it must not hold up that one.
                    thread(name = "sign-in answer", isDaemon = true) {
                        val answer = socket.use { serve(it, path, state, appName) }
                        if (answer != null && answered.compareAndSet(false, true) && waiting.isActive) waiting.resume(answer)
                    }
                }
            } catch (_: IOException) {
                // Closed, usually because the answer is here.
                if (answered.compareAndSet(false, true) && waiting.isActive) {
                    waiting.resumeWithException(ServiceException(Problem.FAILED, "The sign-in could not wait for its answer on this phone. Try again."))
                }
            }
        }
    }

    private fun serve(socket: Socket, path: String, state: String, appName: String): Map<String, String>? = try {
        socket.soTimeout = READ_LIMIT
        val asked = SignInPage.read(requestLine(socket.getInputStream()), path, state)
        socket.getOutputStream().apply {
            write(SignInPage.answer(asked, appName))
            flush()
        }
        asked
    } catch (_: IOException) {
        // One connection that broke off; the browser tries again.
        null
    }

    private fun requestLine(input: InputStream): String {
        val line = StringBuilder()
        while (line.length < LINE_LIMIT) {
            val next = input.read()
            if (next < 0 || next == '\n'.code) break
            line.append(next.toChar())
        }
        return line.toString().trim()
    }

    override fun close() = server.close()

    companion object {
        private const val READ_LIMIT = 10_000
        private const val LINE_LIMIT = 16_384

        private const val PATIENCE = 20
        private const val WAIT_MILLIS = 50L

        /** [port] 0 takes any free one. */
        suspend fun open(port: Int = 0): Loopback = withContext(Dispatchers.IO) {
            // The address of the sign-in before this one is free a moment after that one ended.
            repeat(PATIENCE) {
                listen(port)?.let { return@withContext Loopback(it) }
                delay(WAIT_MILLIS)
            }
            throw ServiceException(Problem.FAILED, "Another app is using the address this sign-in needs. Close other apps that are signing in and try again.")
        }

        private fun listen(port: Int): ServerSocket? {
            val server = ServerSocket()
            return try {
                server.reuseAddress = true
                server.bind(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port), 4)
                server
            } catch (_: IOException) {
                server.close()
                null
            }
        }
    }
}
