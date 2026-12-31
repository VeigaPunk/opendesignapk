@file:OptIn(ExperimentalForeignApi::class)

package okhttp3

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.POLLIN
import platform.posix.SHUT_RDWR
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_RCVTIMEO
import platform.posix.SO_REUSEADDR
import platform.posix.accept
import platform.posix.bind
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.recv
import platform.posix.setsockopt
import platform.posix.shutdown
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.timeval

/** A port of 127.0.0.1 that other apps on this device can knock on, such as the browser at the end of a sign-in. */
class Doorway private constructor(private val listener: Int, val port: Int) : AutoCloseable {
    /** The next connection, or null when none came within [millis]. */
    fun next(millis: Int): Visitor? {
        val ready = memScoped {
            val asked = alloc<pollfd>()
            asked.fd = listener
            asked.events = POLLIN.convert()
            poll(asked.ptr, 1.convert(), millis) > 0
        }
        val socket = if (ready) accept(listener, null, null) else -1
        return if (socket < 0) null else Visitor(socket.also(::quieten))
    }

    override fun close() {
        platform.posix.close(listener)
    }

    class Visitor internal constructor(private val socket: Int) : AutoCloseable {
        /** What was sent up to the first line break, at most [longest] characters; what is there after [millis] of silence. */
        fun firstLine(millis: Long, longest: Int): String {
            memScoped {
                val time = alloc<timeval>()
                time.tv_sec = (millis / 1000).convert()
                time.tv_usec = 0.convert()
                setsockopt(socket, SOL_SOCKET, SO_RCVTIMEO, time.ptr, sizeOf<timeval>().convert())
            }
            val line = StringBuilder()
            val bytes = ByteArray(2048)
            while (line.length < longest) {
                val count = bytes.usePinned { recv(socket, it.addressOf(0), bytes.size.convert(), 0) }.toInt()
                if (count <= 0) break
                for (at in 0 until count) {
                    if (bytes[at] == '\n'.code.toByte()) return line.toString().trim()
                    line.append((bytes[at].toInt() and 0xFF).toChar())
                }
            }
            return line.toString().trim()
        }

        fun answer(bytes: ByteArray) {
            var at = 0
            while (at < bytes.size) {
                val count = bytes.usePinned { sendQuietly(socket, it.addressOf(at), bytes.size - at) }
                if (count <= 0) return
                at += count
            }
        }

        override fun close() {
            shutdown(socket, SHUT_RDWR)
            platform.posix.close(socket)
        }
    }

    companion object {
        /** [port] 0 takes any free one; null when another app has it. */
        fun open(port: Int): Doorway? {
            val listener = socket(AF_INET, SOCK_STREAM, 0)
            if (listener < 0) return null
            val name = ByteArray(16)
            family(AF_INET, name.size).copyInto(name)
            name[2] = (port shr 8).toByte()
            name[3] = port.toByte()
            byteArrayOf(127, 0, 0, 1).copyInto(name, 4)
            val fine = memScoped {
                val yes = alloc<IntVar>()
                yes.value = 1
                setsockopt(listener, SOL_SOCKET, SO_REUSEADDR, yes.ptr, sizeOf<IntVar>().convert())
                val size = alloc<socklen_tVar>()
                size.value = name.size.convert()
                name.usePinned {
                    bind(listener, it.addressOf(0).reinterpret(), name.size.convert()) == 0 && listen(listener, 4) == 0 && getsockname(listener, it.addressOf(0).reinterpret(), size.ptr) == 0
                }
            }
            if (!fine) {
                platform.posix.close(listener)
                return null
            }
            return Doorway(listener, ((name[2].toInt() and 0xFF) shl 8) or (name[3].toInt() and 0xFF))
        }
    }
}
