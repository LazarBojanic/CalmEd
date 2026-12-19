@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.cinterop.BetaInteropApi::class
)

package com.calmed.calmedtics.settings

import com.russhwolf.settings.NSUserDefaultsSettings
import com.russhwolf.settings.Settings
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.test.assertFails

class IosPrivateAppPreferencesTest {

    @Test
    fun migrationPreservesPrivatePreferences() =
        isolatedTest { legacy, directory ->

            legacy.putBoolean(
                "showWelcomeVideo:test-user",
                false
            )

            legacy.putBoolean(
                "showCourseOverview:test-user",
                true
            )

            legacy.putBoolean(
                "reminders_enabled",
                true
            )

            legacy.putString(
                "morning_reminder_time",
                "09:30"
            )

            legacy.putString(
                "evening_reminder_time",
                "19:15"
            )

            legacy.putString(
                "download_resolution",
                "480p"
            )

            val preferences = IosPrivateAppPreferences(
                legacy,
                directory
            )

            assertFalse(
                preferences.getBoolean(
                    "showWelcomeVideo:test-user",
                    true
                )
            )

            assertTrue(
                preferences.getBoolean(
                    "showCourseOverview:test-user",
                    false
                )
            )

            assertTrue(
                preferences.getBoolean(
                    "reminders_enabled",
                    false
                )
            )

            assertEquals(
                "09:30",
                preferences.getString(
                    "morning_reminder_time",
                    "08:00"
                )
            )

            assertEquals(
                "19:15",
                preferences.getString(
                    "evening_reminder_time",
                    "17:00"
                )
            )

            assertNull(
                legacy.getBooleanOrNull(
                    "showWelcomeVideo:test-user"
                )
            )

            assertNull(
                legacy.getBooleanOrNull(
                    "showCourseOverview:test-user"
                )
            )

            assertNull(
                legacy.getBooleanOrNull(
                    "reminders_enabled"
                )
            )

            assertNull(
                legacy.getStringOrNull(
                    "morning_reminder_time"
                )
            )

            assertNull(
                legacy.getStringOrNull(
                    "evening_reminder_time"
                )
            )

            assertEquals(
                "480p",
                legacy.getStringOrNull(
                    "download_resolution"
                )
            )
        }

    @Test
    fun preferencesPersistAfterReopening() =
        isolatedTest { legacy, directory ->

            val first = IosPrivateAppPreferences(
                legacy,
                directory
            )

            first.putBoolean(
                "reminders_enabled",
                true
            )

            first.putString(
                "morning_reminder_time",
                "10:15"
            )

            assertExcludedFromBackup(directory)

            assertExcludedFromBackup(
                "$directory/preferences.json"
            )

            val reopened = IosPrivateAppPreferences(
                legacy,
                directory
            )

            assertTrue(
                reopened.getBoolean(
                    "reminders_enabled",
                    false
                )
            )

            assertEquals(
                "10:15",
                reopened.getString(
                    "morning_reminder_time",
                    "08:00"
                )
            )

            reopened.putString(
                "evening_reminder_time",
                "20:00"
            )

            assertExcludedFromBackup(
                "$directory/preferences.json"
            )
        }

    @Test
    fun staleLegacyValuesDoNotOverwriteMigratedPreferences() =
        isolatedTest { legacy, directory ->

            val first = IosPrivateAppPreferences(
                legacy,
                directory
            )

            first.putString(
                "morning_reminder_time",
                "11:00"
            )

            legacy.putString(
                "morning_reminder_time",
                "08:00"
            )

            val reopened = IosPrivateAppPreferences(
                legacy,
                directory
            )

            assertEquals(
                "11:00",
                reopened.getString(
                    "morning_reminder_time",
                    "08:00"
                )
            )

            assertNull(
                legacy.getStringOrNull(
                    "morning_reminder_time"
                )
            )
        }

    @Test
    fun corruptedPreferencesDoNotDeleteLegacyValues() =
        isolatedTest { legacy, directory ->

            val first = IosPrivateAppPreferences(
                legacy,
                directory
            )

            first.putBoolean(
                "reminders_enabled",
                true
            )

            legacy.putString(
                "morning_reminder_time",
                "09:00"
            )

            val invalidBytes = "INVALID_JSON"
                .encodeToByteArray()

            val invalidData = invalidBytes.usePinned { pinned ->

                NSData.create(
                    bytes = pinned.addressOf(0),
                    length = invalidBytes.size.toULong()
                )
            }

            assertTrue(
                invalidData.writeToFile(
                    "$directory/preferences.json",
                    atomically = true
                )
            )

            assertFails {
                IosPrivateAppPreferences(
                    legacy,
                    directory
                )
            }

            assertEquals(
                "09:00",
                legacy.getStringOrNull(
                    "morning_reminder_time"
                )
            )
        }

    @Test
    fun scopedRemindersSurviveReopenAndDeleteOnlyTheirOwner() =
        isolatedTest { legacy, directory ->
            legacy.putBoolean("reminders_enabled", true)
            fun open() = ReminderPreferences(IosPrivateAppPreferences(legacy, directory))
            val first = open()
            first.discardLegacy()
            first.activate("A")
            assertFalse(first.enabled("A"))
            first.setEnabled("A", true)
            first.setMorning("A", "07:25")
            first.setEvening("A", "20:20")
            first.deactivate()
            val next = open()
            assertNull(next.owner())
            next.activate("B")
            assertFalse(next.enabled("B"))
            assertEquals("08:00", next.morning("B"))
            next.setEvening("B", "18:00")
            assertEquals("07:25", next.morning("A"))
            assertEquals("20:20", next.evening("A"))
            next.forget("A")
            val reopened = open()
            assertFalse(reopened.enabled("A"))
            assertEquals("08:00", reopened.morning("A"))
            assertEquals("17:00", reopened.evening("A"))
            assertEquals("18:00", reopened.evening("B"))
            assertEquals("B", reopened.owner())
        }

    private fun assertExcludedFromBackup(
        path: String
    ) {

        val url = NSURL.fileURLWithPath(path)

        val resources = checkNotNull(
            url.resourceValuesForKeys(
                listOf(NSURLIsExcludedFromBackupKey),
                error = null
            )
        )

        val value = resources[
            NSURLIsExcludedFromBackupKey
        ]

        assertTrue(
            value == true ||
                    (value as? NSNumber)?.boolValue == true,
            "File or directory is not excluded from backup."
        )
    }

    private fun isolatedTest(
        block: (Settings, String) -> Unit
    ) {

        val id = NSUUID().UUIDString

        val suiteName =
            "com.calmed.calmedtics.preferences.test.$id"

        val defaults = checkNotNull(
            NSUserDefaults(suiteName = suiteName)
        )

        val legacy = NSUserDefaultsSettings(defaults)

        val directory =
            NSTemporaryDirectory().trimEnd('/') +
                    "/calmed-preferences-test-$id"

        try {
            block(legacy, directory)
        } finally {

            defaults.removePersistentDomainForName(
                suiteName
            )

            val fileManager =
                NSFileManager.defaultManager

            if (
                fileManager.fileExistsAtPath(directory)
            ) {
                fileManager.removeItemAtPath(
                    directory,
                    error = null
                )
            }
        }
    }
}