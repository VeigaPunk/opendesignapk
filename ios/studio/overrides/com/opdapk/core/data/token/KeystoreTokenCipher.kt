package com.opdapk.core.data.token

import opd.jvm.Sealer
import opd.phone.Keychain

/**
 * Seals with a key that the Keychain keeps for this iPhone alone. A Keychain that cannot be read makes the
 * saved keys unreadable for now; it is never answered with a new key.
 */
class KeystoreTokenCipher : TokenCipher {
    private val chain = Keychain("com.opdapk.keys")
    private var ready: SealingTokenCipher? = null

    private fun cipher(): SealingTokenCipher = opd.jvm.synchronized(this) {
        ready ?: SealingTokenCipher(chain.get(NAME) ?: Sealer.newKey().also { chain.set(NAME, it) }).also { ready = it }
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
