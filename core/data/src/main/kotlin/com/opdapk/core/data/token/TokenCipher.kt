package com.opdapk.core.data.token

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals the per-device gateway token for storage.
 *
 * The envelope is `0x01 || 12-byte IV || ciphertext || 16-byte GCM tag`, encoded with the standard
 * Base64 alphabet and no line wrapping (the Android equivalent of `android.util.Base64.NO_WRAP`).
 * The version
 * byte leaves room for a future key or format migration without guessing at the old layout.
 */
interface TokenCipher {
    fun encrypt(plain: String): String

    /** Returns null when the sealed value cannot be opened (wrong key, tampered bytes, bad format). */
    fun decrypt(sealed: String): String?
}

/**
 * AES-256-GCM with a caller-supplied key. Pure JVM, so the envelope format is unit-testable without
 * an Android runtime; the app uses [KeystoreTokenCipher] instead.
 */
class AesGcm(private val secretKey: SecretKey) : TokenCipher {

    override fun encrypt(plain: String): String = AesEnvelope.seal(secretKey, plain.toByteArray(Charsets.UTF_8))

    override fun decrypt(sealed: String): String? = AesEnvelope.open(secretKey, sealed)

    companion object {
        /** First byte of every sealed value. */
        const val VERSION: Byte = AesEnvelope.VERSION

        /** GCM nonce length; 96 bits is the size every provider handles without re-randomising the IV. */
        const val IV_LENGTH: Int = AesEnvelope.IV_LENGTH
    }
}

/**
 * Keeps the token key inside the Android keystore: an AES-256 GCM key under [alias], created on
 * first use, never exported, and usable without a user-authentication prompt (the app already
 * requires the device to be unlocked to show its UI).
 *
 * [decrypt] returns null when the key is gone (app data restored to a new device, key invalidated
 * by a lock-screen change, keystore reset) or when the tag does not verify. Callers treat null as
 * "this device is no longer paired" and clear the stored pairing.
 */
class KeystoreTokenCipher(
    private val alias: String = ALIAS,
) : TokenCipher {

    private val lock = Any()

    override fun encrypt(plain: String): String {
        val bytes = plain.toByteArray(Charsets.UTF_8)
        val key = synchronized(lock) { existingKey() ?: createKey() }
        return try {
            AesEnvelope.sealWithKeystoreKey(key, bytes)
        } catch (e: KeyPermanentlyInvalidatedException) {
            // The key can never be used again; replace it so a fresh pairing can be stored.
            synchronized(lock) {
                deleteKey()
                AesEnvelope.sealWithKeystoreKey(createKey(), bytes)
            }
        }
    }

    override fun decrypt(sealed: String): String? = synchronized(lock) { existingKey() }?.let { key ->
        AesEnvelope.open(key, sealed)
    }

    private fun existingKey(): SecretKey? = try {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        store.getKey(alias, null) as? SecretKey
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: java.io.IOException) {
        null
    }

    private fun createKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(KEY_BITS)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private fun deleteKey() {
        runCatching {
            KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(alias)
        }
    }

    companion object {
        /** Keystore entry holding the token key; stable across app updates. */
        const val ALIAS = "opdapk.gateway.token"

        private const val PROVIDER = "AndroidKeyStore"
        private const val KEY_BITS = 256
    }
}

/** The shared envelope codec used by both [AesGcm] and [KeystoreTokenCipher]. */
private object AesEnvelope {
    const val VERSION: Byte = 0x01
    const val IV_LENGTH = 12

    private const val VERSION_BYTES = 1
    private const val TAG_BITS = 128
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private val random = SecureRandom()

    fun seal(key: SecretKey, plain: ByteArray): String {
        val iv = ByteArray(IV_LENGTH).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return envelope(cipher.iv, cipher.doFinal(plain))
    }

    /**
     * Android keys refuse a caller-supplied IV on encrypt ("Caller-provided IV not permitted"), so
     * the provider picks it and [Cipher.getIv] reports it. The stored layout is identical to [seal].
     */
    fun sealWithKeystoreKey(key: SecretKey, plain: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv.size == IV_LENGTH) { "Unexpected IV length ${iv.size}." }
        return envelope(iv, cipher.doFinal(plain))
    }

    private fun envelope(iv: ByteArray, ciphertext: ByteArray): String {
        val out = ByteArray(VERSION_BYTES + IV_LENGTH + ciphertext.size)
        out[0] = VERSION
        iv.copyInto(out, VERSION_BYTES)
        ciphertext.copyInto(out, VERSION_BYTES + IV_LENGTH)
        return Base64.getEncoder().encodeToString(out)
    }

    fun open(key: SecretKey, sealed: String): String? {
        val envelope = try {
            Base64.getDecoder().decode(sealed)
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (envelope.size <= VERSION_BYTES + IV_LENGTH || envelope[0] != VERSION) return null
        val iv = envelope.copyOfRange(VERSION_BYTES, VERSION_BYTES + IV_LENGTH)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            val plain = cipher.doFinal(envelope, VERSION_BYTES + IV_LENGTH, envelope.size - VERSION_BYTES - IV_LENGTH)
            String(plain, Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            null
        }
    }
}
