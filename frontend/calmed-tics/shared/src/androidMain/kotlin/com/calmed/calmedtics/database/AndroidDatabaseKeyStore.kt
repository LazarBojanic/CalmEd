package com.calmed.calmedtics.database

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class AndroidDatabaseKeyStore(context: Context) {

    private val baseFile = File(
        context.applicationContext.noBackupFilesDir,
        "calmed_database_key.v1"
    )

    private val keyFile = AtomicFile(baseFile)

    fun getOrCreate(
        allowCreate: Boolean
    ): ByteArray = synchronized(LOCK) {

        val existing = try {
            keyFile.readFully()
        } catch (e: FileNotFoundException) {
            if (
                baseFile.exists() ||
                File("${baseFile.path}.bak").exists()
            ) {
                throw e
            }

            null
        }

        if (existing != null) {
            return@synchronized decrypt(existing)
        }

        check(allowCreate) {
            "Encrypted database exists but its key is missing."
        }

        val databaseKey = ByteArray(DATABASE_KEY_SIZE)

        SecureRandom().nextBytes(databaseKey)

        try {
            val encrypted = encrypt(databaseKey)

            persist(encrypted)

            databaseKey
        } catch (e: Throwable) {
            databaseKey.fill(0)
            throw e
        }
    }

    private fun encrypt(value: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)

        cipher.init(
            Cipher.ENCRYPT_MODE,
            wrappingKey(allowCreate = true)
        )

        check(cipher.iv.size == IV_SIZE) {
            "Unexpected database key IV size."
        }

        cipher.updateAAD(AAD)

        val ciphertext = cipher.doFinal(value)

        return byteArrayOf(FORMAT_VERSION) +
                cipher.iv +
                ciphertext
    }

    private fun decrypt(payload: ByteArray): ByteArray {
        require(payload.size == PAYLOAD_SIZE) {
            "Invalid encrypted database key format."
        }

        require(payload[0] == FORMAT_VERSION) {
            "Unsupported database key format."
        }

        val iv = payload.copyOfRange(
            1,
            1 + IV_SIZE
        )

        val ciphertext = payload.copyOfRange(
            1 + IV_SIZE,
            payload.size
        )

        val cipher = Cipher.getInstance(TRANSFORMATION)

        cipher.init(
            Cipher.DECRYPT_MODE,
            wrappingKey(allowCreate = false),
            GCMParameterSpec(TAG_BITS, iv)
        )

        cipher.updateAAD(AAD)

        val databaseKey = cipher.doFinal(ciphertext)

        check(databaseKey.size == DATABASE_KEY_SIZE) {
            "Invalid database key size."
        }

        return databaseKey
    }

    private fun persist(payload: ByteArray) {
        val output = keyFile.startWrite()

        try {
            output.write(payload)
            output.fd.sync()
            keyFile.finishWrite(output)
        } catch (e: Throwable) {
            keyFile.failWrite(output)
            throw e
        }

        check(keyFile.readFully().contentEquals(payload)) {
            "Database key persistence verification failed."
        }
    }

    private fun wrappingKey(
        allowCreate: Boolean
    ): SecretKey {

        val keyStore = KeyStore
            .getInstance(KEYSTORE_PROVIDER)
            .apply {
                load(null)
            }

        if (keyStore.containsAlias(KEY_ALIAS)) {
            return checkNotNull(
                keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            ) {
                "Database wrapping key is unavailable."
            }
        }

        check(allowCreate) {
            "Database wrapping key is missing."
        }

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            KEYSTORE_PROVIDER
        )

        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or
                        KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(
                    KeyProperties.BLOCK_MODE_GCM
                )
                .setEncryptionPaddings(
                    KeyProperties.ENCRYPTION_PADDING_NONE
                )
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )

        return generator.generateKey()
    }

    private companion object {

        val LOCK = Any()

        const val KEYSTORE_PROVIDER = "AndroidKeyStore"

        const val KEY_ALIAS = "calmed_database_wrapping_key_v1"

        const val TRANSFORMATION = "AES/GCM/NoPadding"

        const val DATABASE_KEY_SIZE = 32

        const val IV_SIZE = 12

        const val TAG_BITS = 128

        const val FORMAT_VERSION: Byte = 1

        const val PAYLOAD_SIZE =
            1 + IV_SIZE + DATABASE_KEY_SIZE + TAG_BITS / 8

        val AAD = "calmed-database-key-v1"
            .toByteArray(Charsets.UTF_8)
    }
}