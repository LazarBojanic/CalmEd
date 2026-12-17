@file:OptIn(
    ExperimentalForeignApi::class,
    UnsafeNumber::class,
    BetaInteropApi::class
)

package com.calmed.calmedtics.database

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryCreate
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSLock
import platform.Foundation.create
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecDuplicateItem
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecAttrSynchronizable
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecRandomDefault
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy

internal class IosDatabaseKeyStore(
    private val service: String = SERVICE,
    private val account: String = ACCOUNT
) {

    fun getOrCreate(
        allowCreate: Boolean
    ): ByteArray {

        LOCK.lock()

        try {
            readKey()?.let {
                return it
            }

            check(allowCreate) {
                "Encrypted database exists but its Keychain key is missing."
            }

            val key = ByteArray(KEY_SIZE)

            try {
                val status = key.usePinned { pinned ->
                    SecRandomCopyBytes(
                        kSecRandomDefault,
                        KEY_SIZE.convert(),
                        pinned.addressOf(0)
                    )
                }

                check(status == errSecSuccess) {
                    "Secure database key generation failed."
                }

                val addStatus = addKey(key)

                if (addStatus == errSecDuplicateItem) {
                    key.fill(0)

                    return checkNotNull(readKey()) {
                        "Existing database key is unavailable."
                    }
                }

                check(addStatus == errSecSuccess) {
                    "Keychain database key storage failed: $addStatus"
                }

                return key

            } catch (e: Throwable) {
                key.fill(0)
                throw e
            }

        } finally {
            LOCK.unlock()
        }
    }

    private fun readKey(): ByteArray? = memScoped {

        val cfService = CFBridgingRetain(service)
        val cfAccount = CFBridgingRetain(account)

        try {
            val query = databaseKeyDictionaryOf(
                kSecClass to kSecClassGenericPassword,
                kSecAttrService to cfService,
                kSecAttrAccount to cfAccount,
                kSecAttrSynchronizable to kCFBooleanFalse,
                kSecReturnData to kCFBooleanTrue,
                kSecMatchLimit to kSecMatchLimitOne
            )

            try {
                val result = alloc<CFTypeRefVar>()

                val status = SecItemCopyMatching(
                    query,
                    result.ptr
                )

                if (status == errSecItemNotFound) {
                    return@memScoped null
                }

                check(status == errSecSuccess) {
                    "Keychain database key read failed: $status"
                }

                val data =
                    CFBridgingRelease(result.value) as? NSData
                        ?: error("Invalid Keychain database key data.")

                check(data.length == KEY_SIZE.toULong()) {
                    "Invalid Keychain database key length."
                }

                ByteArray(KEY_SIZE).apply {
                    usePinned { pinned ->
                        memcpy(
                            pinned.addressOf(0),
                            checkNotNull(data.bytes),
                            KEY_SIZE.convert()
                        )
                    }
                }

            } finally {
                CFBridgingRelease(query)
            }

        } finally {
            CFBridgingRelease(cfService)
            CFBridgingRelease(cfAccount)
        }
    }

    private fun addKey(
        key: ByteArray
    ): Int = memScoped {

        require(key.size == KEY_SIZE)

        val cfService = CFBridgingRetain(service)
        val cfAccount = CFBridgingRetain(account)

        val data = key.usePinned { pinned ->
            NSData.create(
                bytes = pinned.addressOf(0),
                length = key.size.toULong()
            )
        }

        val cfData = CFBridgingRetain(data)

        try {
            val query = databaseKeyDictionaryOf(
                kSecClass to kSecClassGenericPassword,
                kSecAttrService to cfService,
                kSecAttrAccount to cfAccount,
                kSecAttrSynchronizable to kCFBooleanFalse,
                kSecAttrAccessible to
                        kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
                kSecValueData to cfData
            )

            try {
                SecItemAdd(query, null)
            } finally {
                CFBridgingRelease(query)
            }

        } finally {
            CFBridgingRelease(cfData)
            CFBridgingRelease(cfService)
            CFBridgingRelease(cfAccount)
        }
    }

    private companion object {

        val LOCK = NSLock()

        const val KEY_SIZE = 32

        const val SERVICE =
            "com.calmed.calmedtics.database"

        const val ACCOUNT =
            "sqlcipher_key_v1"
    }
}

internal fun MemScope.databaseKeyDictionaryOf(
    vararg items: Pair<CFStringRef?, CFTypeRef?>
): CFDictionaryRef? {

    val map = mapOf(*items)

    val keys = allocArrayOf(
        *map.keys.toTypedArray()
    )

    val values = allocArrayOf(
        *map.values.toTypedArray()
    )

    return CFDictionaryCreate(
        kCFAllocatorDefault,
        keys.reinterpret(),
        values.reinterpret(),
        map.size.convert(),
        null,
        null
    )
}