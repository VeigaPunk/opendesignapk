package com.opdcode.own

import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import com.android.apksig.ApkSigner
import com.android.apksig.KeyConfig
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate

class SigningPair(val key: PrivateKey, val certificate: X509Certificate)

internal fun fingerprint(certificate: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(certificate).joinToString("") { "%02x".format(it) }

/** Reads key files and signs apps. Nothing in here needs Android. */
object Signing {
    /** The key in a PKCS12 file whose certificate has the [wanted] fingerprint. Throws with words for the person. */
    fun open(file: ByteArray, password: CharArray, wanted: String): SigningPair {
        val store = try {
            KeyStore.getInstance("PKCS12").apply { load(file.inputStream(), password) }
        } catch (e: IOException) {
            throw IllegalArgumentException("This did not open. Check the password, and that it is a .p12 file.")
        } catch (e: GeneralSecurityException) {
            throw IllegalArgumentException("This phone cannot read that kind of key file.")
        }
        for (alias in store.aliases()) {
            val certificate = store.getCertificate(alias) as? X509Certificate ?: continue
            if (fingerprint(certificate.encoded) != wanted) continue
            val key = try {
                store.getKey(alias, password) as? PrivateKey
            } catch (e: GeneralSecurityException) {
                throw IllegalArgumentException("The key inside has another password than the file.")
            } ?: continue
            return SigningPair(key, certificate)
        }
        throw IllegalArgumentException("The key that signed this copy of the app is not in that file, so Android would refuse its updates.")
    }

    /** Signs the way the releases are signed, for Android 10 and newer. */
    fun sign(app: File, target: File, with: SigningPair) {
        val signer = ApkSigner.SignerConfig.Builder("opd-code", KeyConfig.Jca(with.key), listOf(with.certificate)).build()
        ApkSigner.Builder(listOf(signer)).setInputApk(app).setOutputApk(target).setMinSdkVersion(29)
            .setV1SigningEnabled(false).setV2SigningEnabled(true).setV3SigningEnabled(true).setV4SigningEnabled(false)
            .build().sign()
    }
}

/**
 * The key this app's updates are signed with, inside the Android Keystore. It goes in once and can only be used from then
 * on: neither this app nor one built from changed source can read it out again.
 */
class SigningKey(private val context: Context) {
    /** The fingerprint of the certificate that signed the installed copy. */
    val installed: String by lazy {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()?.let(::fingerprint).orEmpty()
    }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Null when there is none, or only one that did not sign the installed copy. */
    fun load(): SigningPair? = try {
        val store = store()
        val certificate = store.getCertificate(ALIAS) as? X509Certificate
        val key = store.getKey(ALIAS, null) as? PrivateKey
        if (certificate != null && key != null && fingerprint(certificate.encoded) == installed) SigningPair(key, certificate) else null
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: IOException) {
        null
    }

    /** Returns what is wrong with the file, or null when the key is in. */
    fun import(file: ByteArray, password: String): String? = try {
        val pair = Signing.open(file, password.toCharArray(), installed)
        val use = KeyProtection.Builder(KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1).build()
        store().setEntry(ALIAS, KeyStore.PrivateKeyEntry(pair.key, arrayOf(pair.certificate)), use)
        null
    } catch (e: IllegalArgumentException) {
        e.message
    } catch (e: GeneralSecurityException) {
        "This phone's secure storage did not take the key. ${e.message.orEmpty()}".trim()
    }

    fun remove() {
        runCatching { store().deleteEntry(ALIAS) }
    }

    private companion object {
        const val ALIAS = "opdcode.own.signing"
    }
}
