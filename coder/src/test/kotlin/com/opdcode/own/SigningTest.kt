package com.opdcode.own

import com.android.apksig.ApkVerifier
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SigningTest {
    @get:Rule val temp = TemporaryFolder()
    private val mine = HeldCertificate.Builder().commonName("mine").rsa2048().build()
    private val other = HeldCertificate.Builder().commonName("other").rsa2048().build()
    private val password = "correct horse".toCharArray()

    private fun file(vararg held: Pair<String, HeldCertificate>): ByteArray {
        val store = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        held.forEach { (name, it) -> store.setKeyEntry(name, it.keyPair.private, password, arrayOf(it.certificate)) }
        return ByteArrayOutputStream().also { store.store(it, password) }.toByteArray()
    }

    private val wanted = fingerprint(mine.certificate.encoded)

    private fun refused(file: ByteArray, with: CharArray = password): String = try {
        Signing.open(file, with, wanted)
        fail("it opened")
        ""
    } catch (e: IllegalArgumentException) {
        e.message.orEmpty()
    }

    @Test fun `the key of the installed app is found among others`() {
        assertEquals(mine.certificate, Signing.open(file("other" to other, "mine" to mine), password, wanted).certificate)
    }

    @Test fun `a wrong password, another app's key and something else are told apart`() {
        assertTrue(refused(file("mine" to mine), "wrong".toCharArray()).startsWith("This did not open."))
        assertTrue(refused(file("other" to other)).startsWith("The key that signed this copy"))
        assertTrue(refused("no key file".encodeToByteArray()).startsWith("This did not open."))
    }

    @Test fun `a signed app verifies with that key, and a changed one does not`() {
        val app = File(temp.root, "app.apk")
        ZipOutputStream(app.outputStream()).use { zip -> listOf("AndroidManifest.xml", "classes.dex").forEach { zip.putNextEntry(ZipEntry(it)); zip.write(ByteArray(5_000) { 7 }) } }
        val signed = File(temp.root, "signed.apk")
        Signing.sign(app, signed, Signing.open(file("mine" to mine), password, wanted))
        val result = ApkVerifier.Builder(signed).setMinCheckedPlatformVersion(29).build().verify()
        assertTrue(result.errors.toString(), result.isVerified && result.isVerifiedUsingV3Scheme)
        assertEquals(mine.certificate, result.signerCertificates.single())
        val bytes = signed.readBytes()
        bytes[60] = (bytes[60] + 1).toByte()
        signed.writeBytes(bytes)
        assertFalse(ApkVerifier.Builder(signed).setMinCheckedPlatformVersion(29).build().verify().isVerified)
    }
}
