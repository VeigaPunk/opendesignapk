package com.opdcode.data

import opd.jvm.Sealer

/** Seals provider keys for storage. */
interface SecretCipher {
    fun encrypt(plain: String): String

    /** Returns null when the sealed value cannot be opened (wrong key, tampered bytes, bad format). */
    fun decrypt(sealed: String): String?
}

/** Seals with a [master] key, which the app keeps in the iPhone's Keychain. */
class SealingCipher(master: ByteArray) : SecretCipher {
    private val sealer = Sealer(master, "opdcode")
    override fun encrypt(plain: String): String = sealer.seal(plain)
    override fun decrypt(sealed: String): String? = sealer.open(sealed)

    companion object {
        const val KEY_LENGTH = Sealer.KEY_LENGTH
        fun newKey(): ByteArray = Sealer.newKey()
    }
}
