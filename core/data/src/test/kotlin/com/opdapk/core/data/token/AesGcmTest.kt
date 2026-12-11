package com.opdapk.core.data.token

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

class AesGcmTest {

    private val key = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")

    @Test
    fun roundTripRecoversTheToken() {
        val cipher = AesGcm(key)
        val sealed = cipher.encrypt("gateway-token-123")
        assertEquals("gateway-token-123", cipher.decrypt(sealed))
    }

    @Test
    fun everySealUsesAFreshIv() {
        val cipher = AesGcm(key)
        assertNotEquals(cipher.encrypt("same"), cipher.encrypt("same"))
    }

    @Test
    fun envelopeStartsWithTheVersionByteAndANonce() {
        val sealed = AesGcm(key).encrypt("x")
        val raw = Base64.getDecoder().decode(sealed)
        assertEquals(0x01, raw[0].toInt())
        // 1 version byte + 12 IV bytes + 1 plaintext byte + 16 tag bytes.
        assertEquals(1 + 12 + 1 + 16, raw.size)
    }

    @Test
    fun tamperedCiphertextDecryptsToNull() {
        val cipher = AesGcm(key)
        val raw = Base64.getDecoder().decode(cipher.encrypt("gateway-token-123"))
        raw[raw.lastIndex] = (raw.last().toInt() xor 0xFF).toByte()
        assertNull(cipher.decrypt(Base64.getEncoder().encodeToString(raw)))
    }

    @Test
    fun malformedValuesDecryptToNull() {
        val cipher = AesGcm(key)
        assertNull(cipher.decrypt("not base64 !!"))
        assertNull(cipher.decrypt(""))
        assertNull(cipher.decrypt(Base64.getEncoder().encodeToString(byteArrayOf(0x02, 1, 2, 3))))
    }

    @Test
    fun anotherKeyCannotOpenTheValue() {
        val sealed = AesGcm(key).encrypt("gateway-token-123")
        val otherKey = SecretKeySpec(ByteArray(32) { (it + 99).toByte() }, "AES")
        assertNull(AesGcm(otherKey).decrypt(sealed))
    }
}
