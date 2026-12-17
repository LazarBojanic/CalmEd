@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.cinterop.BetaInteropApi::class
)

package com.calmed.calmedtics.database

import kotlinx.cinterop.memScoped
import platform.CoreFoundation.kCFBooleanFalse
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSUUID
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecAttrSynchronizable
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith

class IosDatabaseKeyStoreTest {

    @Test
    fun databaseKeyIsPersistedAndCanBeRecovered() {

        withTestIdentity { service, account ->

            val first = IosDatabaseKeyStore(
                service = service,
                account = account
            ).getOrCreate(
                allowCreate = true
            )

            try {
                assertEquals(32, first.size)

                val recovered = IosDatabaseKeyStore(
                    service = service,
                    account = account
                ).getOrCreate(
                    allowCreate = false
                )

                try {
                    assertEquals(32, recovered.size)

                    assertTrue(
                        first.contentEquals(recovered),
                        "Recovered database key differs."
                    )

                } finally {
                    recovered.fill(0)
                }

                val reopened = IosDatabaseKeyStore(
                    service = service,
                    account = account
                ).getOrCreate(
                    allowCreate = false
                )

                try {
                    assertTrue(
                        first.contentEquals(reopened),
                        "Stored database key changed."
                    )
                } finally {
                    reopened.fill(0)
                }

            } finally {
                first.fill(0)
            }
        }
    }

    @Test
    fun missingKeyIsNotCreatedWhenCreationIsForbidden() {

        withTestIdentity { service, account ->

            val store = IosDatabaseKeyStore(
                service = service,
                account = account
            )

            repeat(2) {

                val exception =
                    assertFailsWith<IllegalStateException> {

                        store.getOrCreate(
                            allowCreate = false
                        )
                    }

                assertEquals(
                    "Encrypted database exists but its Keychain key is missing.",
                    exception.message
                )
            }

            val key = store.getOrCreate(
                allowCreate = true
            )

            try {
                assertEquals(32, key.size)
            } finally {
                key.fill(0)
            }
        }
    }

    @Test
    fun separateKeychainRecordsHaveDifferentKeys() {

        withTestIdentity { firstService, firstAccount ->

            withTestIdentity { secondService, secondAccount ->

                val first = IosDatabaseKeyStore(
                    service = firstService,
                    account = firstAccount
                ).getOrCreate(
                    allowCreate = true
                )

                try {
                    val second = IosDatabaseKeyStore(
                        service = secondService,
                        account = secondAccount
                    ).getOrCreate(
                        allowCreate = true
                    )

                    try {
                        assertEquals(32, first.size)
                        assertEquals(32, second.size)

                        assertFalse(
                            first.contentEquals(second),
                            "Independent database keys must differ."
                        )

                    } finally {
                        second.fill(0)
                    }

                } finally {
                    first.fill(0)
                }
            }
        }
    }

    private fun withTestIdentity(
        action: (String, String) -> Unit
    ) {
        val service =
            "com.calmed.calmedtics.database.test.${NSUUID().UUIDString}"

        val account = "isolated-test-key"

        try {
            action(service, account)

        } finally {
            deleteTestKey(service, account)
        }
    }

    private fun deleteTestKey(
        service: String,
        account: String
    ) = memScoped {

        require(
            service.startsWith(
                "com.calmed.calmedtics.database.test."
            )
        )

        require(account == "isolated-test-key")

        val cfService = CFBridgingRetain(service)
        val cfAccount = CFBridgingRetain(account)

        try {
            val query = databaseKeyDictionaryOf(
                kSecClass to kSecClassGenericPassword,
                kSecAttrService to cfService,
                kSecAttrAccount to cfAccount,
                kSecAttrSynchronizable to kCFBooleanFalse
            )

            try {
                val status = SecItemDelete(query)

                assertTrue(
                    status == errSecSuccess ||
                            status == errSecItemNotFound,
                    "Test Keychain cleanup failed: $status"
                )

            } finally {
                CFBridgingRelease(query)
            }

        } finally {
            CFBridgingRelease(cfService)
            CFBridgingRelease(cfAccount)
        }
    }
}