package cox.mcp

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

internal actual fun osKeyring(service: String): Keyring = MacKeychain(service)

/**
 * Generic passwords in the login keychain, the entries the archive's `keyring` crate wrote: service `cox`, the
 * account as the entry's name. Every call runs on the IO dispatcher because the keychain may wait on a user prompt.
 */
@OptIn(ExperimentalForeignApi::class)
private class MacKeychain(
    private val service: String,
) : Keyring {
    override suspend fun get(account: String): String? =
        withContext(Dispatchers.IO) {
            memScoped {
                val query = query(account)
                CFDictionaryAddValue(query, kSecReturnData, kCFBooleanTrue)
                CFDictionaryAddValue(query, kSecMatchLimit, kSecMatchLimitOne)
                val found = alloc<CFTypeRefVar>()
                val status = SecItemCopyMatching(query, found.ptr)
                CFRelease(query)
                when (status) {
                    errSecSuccess -> found.value?.let(::text)
                    errSecItemNotFound -> null
                    else -> throw CredentialException(failed("read", status))
                }
            }
        }

    override suspend fun set(
        account: String,
        value: String,
    ) {
        withContext(Dispatchers.IO) {
            // A replace is a delete and an add: an update would keep the old item's access rules.
            remove(account)
            val query = query(account)
            val bytes = value.encodeToByteArray().asUByteArray()
            val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0), bytes.size.convert()) }
            CFDictionaryAddValue(query, kSecValueData, data)
            val status = SecItemAdd(query, null)
            CFRelease(data)
            CFRelease(query)
            if (status != errSecSuccess) throw CredentialException(failed("write", status))
        }
    }

    override suspend fun delete(account: String) {
        withContext(Dispatchers.IO) { remove(account) }
    }

    private fun remove(account: String) {
        val query = query(account)
        val status = SecItemDelete(query)
        CFRelease(query)
        if (status != errSecSuccess && status != errSecItemNotFound) {
            throw CredentialException(failed("delete", status))
        }
    }

    /** `class = generic password, service, account`; the caller releases it. */
    private fun query(account: String): CFMutableDictionaryRef? {
        val query =
            CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
        listOf(kSecAttrService to service, kSecAttrAccount to account).forEach { (key, text) ->
            val string = CFStringCreateWithCString(null, text, kCFStringEncodingUTF8)
            CFDictionaryAddValue(query, key, string)
            CFRelease(string)
        }
        return query
    }

    private fun text(found: CFTypeRef): String {
        val data: CFDataRef = found.reinterpret()
        val length = CFDataGetLength(data).toInt()
        val bytes = CFDataGetBytePtr(data)?.readBytes(length) ?: ByteArray(0)
        CFRelease(found)
        return bytes.decodeToString()
    }

    private fun failed(
        what: String,
        status: Int,
    ): String = "keychain $what failed (OSStatus $status)"
}
