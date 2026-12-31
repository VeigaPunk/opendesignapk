package com.opdapk.core.data.token

import opd.jvm.Sealer
import opd.phone.Keychain

/**
 * Seals with a key that the Keychain keeps for this iPhone alone. A Keychain that cannot be read makes the
 * saved keys unreadable for now; it is never answered with a new key.
 */
class KeystoreTokenCipher(private val name: String = "master") : TokenCipher {
    private val chain = Keychain("com.opdapk.keys")
    private var ready: SealingTokenCipher? = null

    private fun cipher(): SealingTokenCipher = opd.jvm.synchronized(this) {
        ready ?: SealingTokenCipher(chain.get(name) ?: Sealer.newKey().also { chain.set(name, it) }).also { ready = it }
    }

    override fun encrypt(plain: String): String = cipher().encrypt(plain)
    override fun decrypt(sealed: String): String? = try {
        cipher().decrypt(sealed)
    } catch (e: IllegalStateException) {
        null
    }
}
