@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.cinterop.BetaInteropApi::class
)

package com.calmed.calmedtics.settings

import com.russhwolf.settings.Settings
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import platform.Foundation.*
import platform.posix.memcpy

internal class IosPrivateAppPreferences(
    private val legacySettings: Settings,
    private val directory: String = privatePreferencesDirectory()
) : PrivateAppPreferences {

    private val fileManager = NSFileManager.defaultManager

    private val filePath = "$directory/preferences.json"

    init {
        locked {
            prepareDirectory()

            if (fileManager.fileExistsAtPath(filePath)) {
                protectPath(filePath)
            }

            migrateLegacyPreferences()
        }
    }

    override fun remove(key: String) {
        locked {
            require(isBooleanKey(key) || isStringKey(key))
            val values = readValues().toMutableMap()
            if (values.remove(key) != null) writeValues(values)
            legacySettings.remove(key)
        }
    }

    override fun getBoolean(
        key: String,
        defaultValue: Boolean
    ): Boolean = locked {

        require(isBooleanKey(key))

        readValues()[key]?.toBooleanStrict()
            ?: defaultValue
    }

    override fun putBoolean(
        key: String,
        value: Boolean
    ) {
        locked {
            require(isBooleanKey(key))

            val values = readValues().toMutableMap()

            values[key] = value.toString()

            writeValues(values)
        }
    }

    override fun getString(
        key: String,
        defaultValue: String
    ): String = locked {

        require(isStringKey(key))

        readValues()[key] ?: defaultValue
    }

    override fun putString(
        key: String,
        value: String
    ) {
        locked {
            require(isStringKey(key))

            val values = readValues().toMutableMap()

            values[key] = value

            writeValues(values)
        }
    }

    private fun prepareDirectory() {

        check(
            fileManager.createDirectoryAtPath(
                directory,
                withIntermediateDirectories = true,
                attributes = mapOf<Any?, Any?>(
                    NSFileProtectionKey to
                            NSFileProtectionCompleteUntilFirstUserAuthentication
                ),
                error = null
            )
        ) {
            "Unable to prepare private preferences directory."
        }

        protectPath(directory)
    }

    private fun protectPath(path: String) {

        check(
            fileManager.setAttributes(
                mapOf<Any?, Any?>(
                    NSFileProtectionKey to
                            NSFileProtectionCompleteUntilFirstUserAuthentication
                ),
                ofItemAtPath = path,
                error = null
            )
        ) {
            "Unable to apply private preferences protection."
        }

        val url = NSURL.fileURLWithPath(path)

        check(
            url.setResourceValue(
                true,
                forKey = NSURLIsExcludedFromBackupKey,
                error = null
            )
        ) {
            "Unable to exclude private preferences from backup."
        }
    }

    private fun readValues(): Map<String, String> {

        if (!fileManager.fileExistsAtPath(filePath)) {
            return emptyMap()
        }

        val data = checkNotNull(
            fileManager.contentsAtPath(filePath)
        ) {
            "Unable to read private preferences."
        }

        check(
            data.length > 0uL &&
                    data.length <= MAX_FILE_SIZE.toULong()
        ) {
            "Invalid private preferences file."
        }

        val bytes = ByteArray(data.length.toInt())

        try {
            bytes.usePinned { pinned ->
                memcpy(
                    pinned.addressOf(0),
                    checkNotNull(data.bytes),
                    bytes.size.convert()
                )
            }

            val values = Json.decodeFromString<Map<String, String>>(
                bytes.decodeToString(
                    throwOnInvalidSequence = true
                )
            )

            check(
                values.all { (key, value) ->
                    when {
                        isBooleanKey(key) ->
                            value == "true" || value == "false"

                        isStringKey(key) -> true

                        else -> false
                    }
                }
            ) {
                "Invalid private preferences content."
            }

            return values

        } finally {
            bytes.fill(0)
        }
    }

    private fun writeValues(
        values: Map<String, String>
    ) {

        prepareDirectory()

        val bytes = Json.encodeToString(values)
            .encodeToByteArray()

        try {

            check(bytes.size <= MAX_FILE_SIZE) {
                "Private preferences exceed allowed size."
            }

            val data = bytes.usePinned { pinned ->

                NSData.create(
                    bytes = pinned.addressOf(0),
                    length = bytes.size.toULong()
                )
            }

            check(
                data.writeToFile(
                    filePath,
                    options = NSDataWritingAtomic or
                            NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication,
                    error = null
                )
            ) {
                "Unable to save private preferences."
            }

            protectPath(filePath)

        } finally {
            bytes.fill(0)
        }
    }

    private fun migrateLegacyPreferences() {

        val keysToMigrate = legacySettings.keys.filter {
            isBooleanKey(it) || isStringKey(it)
        }

        if (keysToMigrate.isEmpty()) {
            return
        }

        val values = readValues().toMutableMap()

        keysToMigrate.forEach { key ->

            if (key !in values) {

                val oldValue = when {

                    isBooleanKey(key) ->
                        legacySettings.getBooleanOrNull(key)
                            ?.toString()

                    isStringKey(key) ->
                        legacySettings.getStringOrNull(key)

                    else -> null
                }

                if (oldValue != null) {
                    values[key] = oldValue
                }
            }
        }

        writeValues(values)

        check(readValues() == values) {
            "Private preferences migration verification failed."
        }

        keysToMigrate
            .filter { it in values }
            .forEach { key ->
                legacySettings.remove(key)
            }
    }

    private fun isBooleanKey(key: String): Boolean =
        key == "reminders_enabled" ||
                key.startsWith("reminders_enabled:") ||
                key == "showWelcomeVideo" ||
                key.startsWith("showWelcomeVideo:") ||
                key == "showCourseOverview" ||
                key.startsWith("showCourseOverview:")

    private fun isStringKey(key: String): Boolean =
        key == "morning_reminder_time" ||
                key == "evening_reminder_time" ||
                key == "reminder_session_owner" ||
                key.startsWith("morning_reminder_time:") ||
                key.startsWith("evening_reminder_time:")

    private fun <T> locked(block: () -> T): T {

        LOCK.lock()

        try {
            return block()
        } finally {
            LOCK.unlock()
        }
    }

    private companion object {

        val LOCK = NSLock()

        const val MAX_FILE_SIZE = 1024 * 1024
    }
}

private fun privatePreferencesDirectory(): String {

    val url = NSFileManager.defaultManager.URLForDirectory(
        directory = NSApplicationSupportDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = true,
        error = null
    )

    val path = checkNotNull(url?.path) {
        "Application Support directory is unavailable."
    }

    return "$path/CalmedPrivatePreferences"
}