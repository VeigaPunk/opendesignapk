@file:OptIn(ExperimentalForeignApi::class)

package opd.phone

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/** Small secrets in the iPhone's Keychain, which never leave this device. */
class Keychain(private val service: String) {
    private fun <T> query(name: String, more: (CFMutableDictionaryRef?) -> Unit = {}, use: (CFMutableDictionaryRef?) -> T): T {
        val kept = listOf(CFBridgingRetain(service), CFBridgingRetain(name))
        val query = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
        CFDictionaryAddValue(query, kSecAttrService, kept[0])
        CFDictionaryAddValue(query, kSecAttrAccount, kept[1])
        more(query)
        try {
            return use(query)
        } finally {
            CFRelease(query)
            kept.forEach { CFRelease(it) }
        }
    }

    /** Null when there is none. Throws when there may be one that cannot be read now, so that nobody replaces it. */
    fun get(name: String): ByteArray? = query(name, { CFDictionaryAddValue(it, kSecReturnData, kCFBooleanTrue) }) { query ->
        memScoped {
            val found = alloc<CFTypeRefVar>()
            when (val status = SecItemCopyMatching(query, found.ptr)) {
                errSecSuccess -> (CFBridgingRelease(found.value) as NSData).toBytes()
                errSecItemNotFound -> null
                else -> throw IllegalStateException("The Keychain answered $status")
            }
        }
    }

    fun set(name: String, bytes: ByteArray) {
        delete(name)
        val data = CFBridgingRetain(bytes.toData())
        val status = query(name, {
            CFDictionaryAddValue(it, kSecValueData, data)
            CFDictionaryAddValue(it, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
        }) { SecItemAdd(it, null) }
        CFRelease(data)
        check(status == errSecSuccess) { "The Keychain answered $status" }
    }

    fun delete(name: String) {
        query(name) { SecItemDelete(it) }
    }
}
