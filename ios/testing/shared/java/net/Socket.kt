@file:OptIn(ExperimentalForeignApi::class)

package java.net

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import mockwebserver3.FAMILY
import mockwebserver3.QUIET

/** Enough of a connection for a test that plays the browser: to this computer only, whatever [host] says. */
class Socket(@Suppress("UNUSED_PARAMETER") host: String, port: Int) : Closeable {
    private val socket = platform.posix.socket(platform.posix.AF_INET, platform.posix.SOCK_STREAM, 0)

    init {
        val name = ByteArray(16)
        FAMILY.copyInto(name)
        name[2] = (port shr 8).toByte()
        name[3] = port.toByte()
        byteArrayOf(127, 0, 0, 1).copyInto(name, 4)
        if (name.usePinned { platform.posix.connect(socket, it.addressOf(0).reinterpret(), name.size.convert()) } != 0) throw ConnectException("Failed to connect")
    }

    fun getInputStream(): InputStream = object : InputStream() {
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            if (length == 0) 0 else buffer.usePinned { platform.posix.recv(socket, it.addressOf(offset), length.convert(), 0) }.toInt().let { if (it <= 0) -1 else it }
    }

    fun getOutputStream(): OutputStream = object : OutputStream() {
        override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (length > 0) buffer.usePinned { platform.posix.send(socket, it.addressOf(offset), length.convert(), QUIET) }
        }
    }

    override fun close() {
        platform.posix.close(socket)
    }
}
