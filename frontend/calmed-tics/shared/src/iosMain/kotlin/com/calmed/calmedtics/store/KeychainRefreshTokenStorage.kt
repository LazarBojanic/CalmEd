@file:OptIn(
	ExperimentalForeignApi::class,
	UnsafeNumber::class,
	BetaInteropApi::class,
)

package com.calmed.calmedtics.store

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.addressOf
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
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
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
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import kotlin.to

class KeychainRefreshTokenStorage : RefreshTokenStorage {

	override fun read(): String? = readValue(ACCOUNT_REFRESH)

	override fun write(refreshToken: String) {
		require(refreshToken.isNotBlank()) { "Refresh token must not be blank" }
		writeValue(ACCOUNT_REFRESH, refreshToken)
	}

	override fun clear() {
		deleteValue(ACCOUNT_REFRESH)
	}

	private fun readValue(account: String): String? = memScoped {
		val cfAccount = CFBridgingRetain(account)
		val cfService = CFBridgingRetain(SERVICE)
		val query = cfDictionaryOf(
			kSecClass to kSecClassGenericPassword,
			kSecAttrService to cfService,
			kSecAttrAccount to cfAccount,
			kSecAttrSynchronizable to kCFBooleanFalse,
			kSecReturnData to kCFBooleanTrue,
			kSecMatchLimit to kSecMatchLimitOne,
		)
		val result = alloc<CFTypeRefVar>()
		val status = SecItemCopyMatching(query, result.ptr)
		CFBridgingRelease(query)
		CFBridgingRelease(cfService)
		CFBridgingRelease(cfAccount)

		if (status == errSecItemNotFound) return@memScoped null
		check(status == errSecSuccess) { "Keychain read failed: $status" }
		val data = CFBridgingRelease(result.value) as? NSData ?: return@memScoped null
		NSString.create(data, NSUTF8StringEncoding)?.toKString()
	}

	private fun writeValue(account: String, value: String) {
		memScoped {
			val cfAccount = CFBridgingRetain(account)
			val cfService = CFBridgingRetain(SERVICE)
			val cfData = CFBridgingRetain(value.encodeToByteArray().toNSData())
			try {
				val updateQuery = cfDictionaryOf(
					kSecClass to kSecClassGenericPassword,
					kSecAttrService to cfService,
					kSecAttrAccount to cfAccount,
					kSecAttrSynchronizable to kCFBooleanFalse,
				)
				val attributes = cfDictionaryOf(kSecValueData to cfData)
				val updateStatus = SecItemUpdate(updateQuery, attributes)
				CFBridgingRelease(attributes)
				CFBridgingRelease(updateQuery)

				if (updateStatus == errSecItemNotFound) {
					val addQuery = cfDictionaryOf(
						kSecClass to kSecClassGenericPassword,
						kSecAttrService to cfService,
						kSecAttrAccount to cfAccount,
						kSecAttrSynchronizable to kCFBooleanFalse,
						kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
						kSecValueData to cfData,
					)
					val addStatus = SecItemAdd(addQuery, null)
					CFBridgingRelease(addQuery)
					check(addStatus == errSecSuccess) { "Keychain add failed: $addStatus" }
				} else {
					check(updateStatus == errSecSuccess) { "Keychain update failed: $updateStatus" }
				}
			} finally {
				CFBridgingRelease(cfData)
				CFBridgingRelease(cfService)
				CFBridgingRelease(cfAccount)
			}
		}
	}

	private fun deleteValue(account: String) = memScoped {
		val cfAccount = CFBridgingRetain(account)
		val cfService = CFBridgingRetain(SERVICE)
		val query = cfDictionaryOf(
			kSecClass to kSecClassGenericPassword,
			kSecAttrService to cfService,
			kSecAttrAccount to cfAccount,
			kSecAttrSynchronizable to kCFBooleanFalse,
		)
		val status = SecItemDelete(query)
		CFBridgingRelease(query)
		CFBridgingRelease(cfService)
		CFBridgingRelease(cfAccount)
		check(status == errSecSuccess || status == errSecItemNotFound) {
			"Keychain delete failed: $status"
		}
	}

	private fun ByteArray.toNSData(): NSData = usePinned { pinned ->
		NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
	}

	private companion object {
		const val SERVICE = "com.calmed.calmedtics.refresh_tokens"
		const val ACCOUNT_REFRESH = "refresh"
	}
}

@Suppress("CAST_NEVER_SUCCEEDS")
private fun NSString.toKString(): String = this as String

private fun MemScope.cfDictionaryOf(
	vararg items: Pair<CFStringRef?, CFTypeRef?>,
): CFDictionaryRef? {
	val map = mapOf(*items)
	val keys = allocArrayOf(*map.keys.toTypedArray())
	val values = allocArrayOf(*map.values.toTypedArray())
	return CFDictionaryCreate(
		kCFAllocatorDefault,
		keys.reinterpret(),
		values.reinterpret(),
		map.size.convert(),
		null,
		null,
	)
}
