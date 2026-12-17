@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.cinterop.BetaInteropApi::class
)

package com.calmed.calmedtics.database

import platform.Foundation.*
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class IosDatabaseFileProtectionTest {

    private val fileManager = NSFileManager.defaultManager

    @Test
    fun protectsLegacyEncryptedAndTemporaryDatabaseFiles() =
        isolatedTest { paths ->

            val files = listOf(
                paths.legacy,
                paths.encrypted,
                paths.temporary
            ).flatMap { path ->

                listOf(
                    path,
                    "$path-wal",
                    "$path-shm",
                    "$path-journal"
                )
            }

            files.forEach { path ->
                createTestFile(path)
            }

            IosDatabaseEncryption.protectDatabaseFiles(
                paths
            )

            assertProtected(paths.directory)

            files.forEach { path ->
                assertProtected(path)
            }
        }

    @Test
    fun protectionCanBeReappliedToNewDatabaseSidecars() =
        isolatedTest { paths ->

            IosDatabaseEncryption.protectDatabaseFiles(
                paths
            )

            assertProtected(paths.directory)

            val newFiles = listOf(
                paths.encrypted,
                "${paths.encrypted}-wal",
                "${paths.encrypted}-shm",
                "${paths.encrypted}-journal"
            )

            newFiles.forEach { path ->
                createTestFile(path)
            }

            IosDatabaseEncryption.protectDatabaseFiles(
                paths
            )

            newFiles.forEach { path ->
                assertProtected(path)
            }
        }

    private fun createTestFile(path: String) {

        assertTrue(
            fileManager.createFileAtPath(
                path,
                contents = null,
                attributes = null
            ),
            "Unable to create isolated test file."
        )
    }

    private fun assertProtected(path: String) {

        val url = NSURL.fileURLWithPath(path)

        val resources = checkNotNull(
            url.resourceValuesForKeys(
                listOf(NSURLIsExcludedFromBackupKey),
                error = null
            )
        )

        val excluded = resources[
            NSURLIsExcludedFromBackupKey
        ]

        assertTrue(
            excluded == true ||
                    (excluded as? NSNumber)?.boolValue == true,
            "Backup exclusion attribute is missing."
        )

        val attributes = checkNotNull(
            fileManager.attributesOfItemAtPath(
                path,
                error = null
            )
        )

        assertEquals(
            NSFileProtectionCompleteUntilFirstUserAuthentication,
            attributes[NSFileProtectionKey],
            "Unexpected iOS file protection level."
        )
    }

    private fun isolatedTest(
        action: (IosDatabasePaths) -> Unit
    ) {

        val root =
            NSTemporaryDirectory().trimEnd('/') +
                    "/calmed-protection-test-${NSUUID().UUIDString}"

        val legacyDirectory = "$root/Documents"

        val encryptedDirectory =
            "$root/CalmedDatabase"

        try {

            assertTrue(
                fileManager.createDirectoryAtPath(
                    legacyDirectory,
                    withIntermediateDirectories = true,
                    attributes = null,
                    error = null
                )
            )

            assertTrue(
                fileManager.createDirectoryAtPath(
                    encryptedDirectory,
                    withIntermediateDirectories = true,
                    attributes = null,
                    error = null
                )
            )

            val paths = IosDatabasePaths(
                directory = encryptedDirectory,
                legacy = "$legacyDirectory/calmed.db",
                encrypted =
                    "$encryptedDirectory/calmed-encrypted.db",
                temporary =
                    "$encryptedDirectory/calmed-encrypted.db.migrating"
            )

            action(paths)

        } finally {

            if (fileManager.fileExistsAtPath(root)) {

                assertTrue(
                    fileManager.removeItemAtPath(
                        root,
                        error = null
                    )
                )
            }
        }
    }
}