@file:OptIn(ExperimentalForeignApi::class)

/**
 * What the JVM gives every Kotlin file without an import. `tools/port.py` adds an import of this package
 * to the Android sources, so that they compile for iPhone as they are.
 */
package opd.jvm

import kotlin.reflect.KClass
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import platform.posix.PTHREAD_MUTEX_RECURSIVE
import platform.posix.pthread_mutex_init
import platform.posix.pthread_mutex_lock
import platform.posix.pthread_mutex_t
import platform.posix.pthread_mutex_unlock
import platform.posix.pthread_mutexattr_init
import platform.posix.pthread_mutexattr_settype
import platform.posix.pthread_mutexattr_t
import platform.posix.usleep

typealias Volatile = kotlin.concurrent.Volatile
typealias SecurityException = opd.jvm.AccessException

class AccessException(message: String? = null) : RuntimeException(message)

fun interface Runnable {
    fun run()
}

object System {
    fun currentTimeMillis(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

    private val start = kotlin.time.TimeSource.Monotonic.markNow()

    fun nanoTime(): Long = start.elapsedNow().inWholeNanoseconds
}

object Thread {
    fun sleep(millis: Long) {
        usleep((millis * 1000).toUInt())
    }
}

object Charsets {
    val UTF_8 = Charset
}

object Charset

fun String.toByteArray(@Suppress("UNUSED_PARAMETER") charset: Charset = Charset): ByteArray = encodeToByteArray()

@Suppress("FunctionName", "UNUSED_PARAMETER")
fun String(bytes: ByteArray, charset: Charset = Charset): String = bytes.decodeToString()

@Suppress("FunctionName", "UNUSED_PARAMETER")
fun String(bytes: ByteArray, offset: Int, length: Int, charset: Charset = Charset): String = bytes.decodeToString(offset, offset + length)

/** `Object.getClass()`, as far as it is used: the name for a log or a message. */
val Any.javaClass: JavaClass get() = JavaClass(this::class)

class JavaClass(private val type: KClass<*>) {
    val simpleName: String get() = type.simpleName.orEmpty()
    val name: String get() = type.qualifiedName.orEmpty()
}

/**
 * One lock for all monitors. Two locks can be taken in two orders and one cannot, and what the apps do
 * under a lock is short.
 */
object Monitor {
    private val mutex: pthread_mutex_t = nativeHeap.alloc<pthread_mutex_t>().also { mutex ->
        memScoped {
            val attributes = alloc<pthread_mutexattr_t>()
            pthread_mutexattr_init(attributes.ptr)
            pthread_mutexattr_settype(attributes.ptr, PTHREAD_MUTEX_RECURSIVE.toInt())
            pthread_mutex_init(mutex.ptr, attributes.ptr)
        }
    }

    fun enter() {
        pthread_mutex_lock(mutex.ptr)
    }

    fun exit() {
        pthread_mutex_unlock(mutex.ptr)
    }
}

@OptIn(kotlin.contracts.ExperimentalContracts::class)
inline fun <T> synchronized(@Suppress("UNUSED_PARAMETER") lock: Any, block: () -> T): T {
    kotlin.contracts.contract { callsInPlace(block, kotlin.contracts.InvocationKind.EXACTLY_ONCE) }
    Monitor.enter()
    try {
        return block()
    } finally {
        Monitor.exit()
    }
}

fun <K : Comparable<K>, V> sortedMapOf(vararg pairs: Pair<K, V>): java.util.TreeMap<K, V> = java.util.TreeMap<K, V>().also { it.putAll(pairs) }

fun String.byteInputStream(): java.io.InputStream = java.io.ByteArrayInputStream(encodeToByteArray())
fun java.io.InputStream.bufferedReader(@Suppress("UNUSED_PARAMETER") charset: Charset = Charset): java.io.BufferedReader = java.io.BufferedReader(this)
fun ByteArray.inputStream(): java.io.InputStream = java.io.ByteArrayInputStream(this)

fun StringBuilder.delete(start: Int, end: Int): StringBuilder = deleteRange(start, minOf(end, length))

fun Double.toBigDecimal(): java.math.BigDecimal = java.math.BigDecimal.of(this)

/** A pair of surrogates is one code point. */
fun String.codePointCount(start: Int, end: Int): Int = end - start - (start + 1 until end).count { this[it].isLowSurrogate() && this[it - 1].isHighSurrogate() }

fun String.offsetByCodePoints(start: Int, count: Int): Int {
    var at = start
    repeat(count) { at += if (this[at].isHighSurrogate() && at + 1 < length && this[at + 1].isLowSurrogate()) 2 else 1 }
    return at
}
