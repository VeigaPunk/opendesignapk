package com.opdapk.core.connect

import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Doorway

/** Listens on this phone, for this phone only, for the browser to come back from a sign-in page. */
class Loopback private constructor(private val door: Doorway) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var closed = false
    private var waited = false
    val port: Int get() = door.port

    /**
     * Waits for the one request to [path] that carries [state] and gives back what it was asked. Anything
     * else gets a short refusal and changes nothing, so that no other app can end a sign-in.
     */
    suspend fun await(path: String, state: String, appName: String): Map<String, String> = suspendCancellableCoroutine { waiting ->
        var answered = false
        fun first(): Boolean = opd.jvm.synchronized(lock) { !answered.also { answered = true } }
        fun over() = if (first() && waiting.isActive) waiting.resumeWithException(ServiceException(Problem.FAILED, "The sign-in could not wait for its answer on this phone. Try again.")) else Unit
        if (opd.jvm.synchronized(lock) { closed.also { waited = true } }) return@suspendCancellableCoroutine over()
        waiting.invokeOnCancellation { close() }
        scope.launch {
            // The loop alone closes the door: closed from elsewhere, its number could already belong to something else.
            while (!opd.jvm.synchronized(lock) { closed }) {
                val visitor = door.next(WAIT_MILLIS) ?: continue
                // Browsers like to open a connection ahead of the one they use, and it must not hold up that one.
                launch {
                    val asked = visitor.use {
                        SignInPage.read(it.firstLine(READ_LIMIT, LINE_LIMIT), path, state).also { asked -> it.answer(SignInPage.answer(asked, appName)) }
                    }
                    if (asked != null && first() && waiting.isActive) waiting.resume(asked)
                }
            }
            door.close()
            over()
        }
    }

    override fun close() {
        val alone = opd.jvm.synchronized(lock) { !closed.also { closed = true } && !waited }
        if (alone) door.close()
    }

    companion object {
        private const val WAIT_MILLIS = 100
        private const val PATIENCE = 10
        private const val READ_LIMIT = 10_000L
        private const val LINE_LIMIT = 16_384

        /** [port] 0 takes any free one. */
        suspend fun open(port: Int = 0): Loopback = withContext(Dispatchers.IO) {
            // The door of the sign-in before this one closes a moment after it ended.
            repeat(PATIENCE) {
                Doorway.open(port)?.let { return@withContext Loopback(it) }
                delay(WAIT_MILLIS.toLong())
            }
            throw ServiceException(Problem.FAILED, "Another app is using the address this sign-in needs. Close other apps that are signing in and try again.")
        }
    }
}
