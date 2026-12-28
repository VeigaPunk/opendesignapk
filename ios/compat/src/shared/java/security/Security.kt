package java.security

import java.io.File
import okio.ByteString.Companion.toByteString

open class GeneralSecurityException(message: String? = null) : Exception(message)

class MessageDigest private constructor(private val name: String) {
    private val kept = okio.Buffer()

    fun update(bytes: ByteArray) {
        kept.write(bytes)
    }

    fun update(bytes: ByteArray, offset: Int, length: Int) {
        kept.write(bytes, offset, length)
    }

    fun digest(bytes: ByteArray): ByteArray {
        update(bytes)
        return digest()
    }

    fun digest(): ByteArray {
        val hash = if (name == "SHA-256") kept.sha256() else kept.md5()
        kept.clear()
        return hash.toByteArray()
    }

    companion object {
        fun getInstance(name: String): MessageDigest {
            require(name == "SHA-256" || name == "MD5") { name }
            return MessageDigest(name)
        }
    }
}

/** Bytes from the system's generator for keys. */
class SecureRandom {
    fun nextBytes(bytes: ByteArray) {
        java.io.FileInputStream(File("/dev/urandom")).use { source ->
            var at = 0
            while (at < bytes.size) at += source.read(bytes, at, bytes.size - at)
        }
    }

    fun nextInt(bound: Int): Int {
        val bytes = ByteArray(8).also(::nextBytes)
        return (bytes.fold(0L) { sum, byte -> (sum shl 8) or (byte.toLong() and 0xFF) } and Long.MAX_VALUE).rem(bound).toInt()
    }
}
