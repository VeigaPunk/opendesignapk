package com.opdcode.data

import opd.phone.Keychain

/**
 * Seals with a key that the Keychain keeps for this iPhone alone. It is read when first needed, and a
 * Keychain that cannot be read makes saved keys unreadable for now; it is never answered with a new key.
 */
class KeystoreSecretCipher : SecretCipher {
    private val chain = Keychain("com.opdcode.keys")
    private var ready: SealingCipher? = null

    private fun cipher(): SealingCipher = opd.jvm.synchronized(this) {
        ready ?: SealingCipher(chain.get(NAME) ?: SealingCipher.newKey().also { chain.set(NAME, it) }).also { ready = it }
    }

    override fun encrypt(plain: String): String = cipher().encrypt(plain)
    override fun decrypt(sealed: String): String? = try {
        cipher().decrypt(sealed)
    } catch (e: IllegalStateException) {
        null
    }

    private companion object {
        const val NAME = "master"
    }
}
