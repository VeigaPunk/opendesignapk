package com.opdcode.data

import com.opdcode.engine.provider.Protocol
import java.io.File
import java.util.Base64
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val SECRET = "sk-ant-0123456789-secret-wxyz"

fun testCipher() = AesGcm(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())

class KeyRingTest {
    @get:Rule val temp = TemporaryFolder()
    private val cipher = testCipher()
    private val ring by lazy { KeyRing(temp.root, cipher) }

    private fun draft(preset: String = "anthropic", address: String = "https://api.anthropic.com", secret: String = SECRET, id: String? = null, label: String = "") =
        KeyDraft(id, preset, label, Protocol.ANTHROPIC, address, secret)

    private fun opened(id: String) = (ring.open(id) as OpenedKey.Ready).target

    @Test fun `the cipher round-trips and rejects anything else`() {
        val sealed = cipher.encrypt(SECRET)
        assertEquals(SECRET, cipher.decrypt(sealed))
        assertNotEquals("every seal has its own IV", sealed, cipher.encrypt(SECRET))
        val bytes = Base64.getDecoder().decode(sealed)
        bytes[bytes.lastIndex] = (bytes.last() + 1).toByte()
        assertNull(cipher.decrypt(Base64.getEncoder().encodeToString(bytes)))
        assertNull(cipher.decrypt("not base64!"))
        assertNull(testCipher().decrypt(sealed))
    }

    @Test fun `a key is stored sealed and survives a restart`() {
        val key = ring.save(draft())
        val file = File(temp.root, "keys.json").readText()
        assertFalse(SECRET in file)
        assertFalse("no part of it but the hint", "0123456789" in file)
        assertEquals("wxyz", key.hint)
        val again = KeyRing(temp.root, cipher)
        assertEquals(SECRET, (again.open(key.id) as OpenedKey.Ready).target.secret)
        assertFalse(SECRET in again.keys.value.toString())
        assertFalse(SECRET in opened(key.id).toString())
    }

    @Test fun `several keys of one provider keep apart`() {
        val first = ring.save(draft())
        val second = ring.save(draft(secret = "sk-ant-other-0123456789"))
        assertEquals(listOf("Anthropic", "Anthropic 2"), ring.keys.value.map { it.label })
        ring.setEnabled(first.id, false)
        ring.delete(second.id)
        assertEquals(listOf(false), ring.keys.value.map { it.enabled })
        assertEquals(OpenedKey.Missing, ring.open(second.id))
    }

    @Test fun `a saved key never follows a changed address`() {
        val key = ring.save(draft())
        val path = ring.save(draft(id = key.id, address = "https://api.anthropic.com/proxy", secret = ""))
        assertEquals("same server, so the key stays", SECRET, opened(path.id).secret)
        listOf("https://evil.example", "https://api.anthropic.com:8443", "https://api.anthropic.com.evil.example").forEach { address ->
            val problem = assertThrows(KeyProblem::class.java) { ring.save(draft(id = key.id, address = address, secret = "")) }
            assertEquals(KeyField.SECRET, problem.field)
            assertThrows(KeyProblem::class.java) { ring.target(draft(id = key.id, address = address, secret = "")) }
        }
        assertEquals("https://api.anthropic.com/proxy", ring.keys.value.single().baseUrl)
    }

    @Test fun `bad input is refused with the field it is about`() {
        fun field(draft: KeyDraft) = assertThrows(KeyProblem::class.java) { ring.save(draft) }.field
        assertEquals(KeyField.SECRET, field(draft(secret = "")))
        assertEquals("OkHttp would throw on this header", KeyField.SECRET, field(draft(secret = "sk-ключ")))
        assertEquals(KeyField.SECRET, field(draft(secret = "two words")))
        assertEquals(KeyField.ADDRESS, field(draft(address = "http://api.anthropic.com")))
        assertTrue(ring.keys.value.isEmpty())
    }

    @Test fun `a local server needs no key`() {
        val key = ring.save(KeyDraft(null, "ollama", "Desk", Protocol.CHAT, "192.168.1.5:11434", ""))
        assertEquals("http://192.168.1.5:11434/v1", key.baseUrl)
        assertNull(key.sealed)
        assertEquals("", opened(key.id).secret)
    }

    @Test fun `a lost sealing key asks for the key again`() {
        val key = ring.save(draft())
        val other = KeyRing(temp.root, testCipher())
        assertEquals(OpenedKey.Unreadable, other.open(key.id))
        val problem = assertThrows(KeyProblem::class.java) { other.save(draft(id = key.id, secret = "")) }
        assertTrue("Enter it again" in problem.message)
        other.save(draft(id = key.id))
        assertTrue(other.open(key.id) is OpenedKey.Ready)
    }

    @Test fun `an unreadable file is set aside, not overwritten`() {
        File(temp.root, "keys.json").writeText("{ broken")
        assertTrue(ring.keys.value.isEmpty())
        ring.save(draft())
        assertEquals("{ broken", File(temp.root, "keys.json.unreadable").readText())
    }

    @Test
    fun `an unnamed key for a server of one's own is called after the server`() {
        ring.save(draft("custom-openai", "http://192.168.1.20:8000/v1"))
        ring.save(draft("custom-anthropic", "https://models.example.org"))
        assertEquals(listOf("192.168.1.20:8000", "models.example.org"), ring.keys.value.map { it.label })
    }
}
