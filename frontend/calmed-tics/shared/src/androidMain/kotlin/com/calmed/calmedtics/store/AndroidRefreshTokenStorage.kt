package com.calmed.calmedtics.store

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AndroidRefreshTokenStorage(context: Context) : RefreshTokenStorage {

	private val prefs: SharedPreferences =
		context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

	override fun read(): String? {
		val encoded = prefs.getString(KEY_REFRESH, null) ?: return null
		return runCatching { decrypt(encoded) }
			.onFailure { resetStorage() }
			.getOrNull()
	}

	override fun write(refreshToken: String) {
		check(refreshToken.isNotBlank()) { "Refresh token must not be blank" }
		runCatching { writeInternal(refreshToken) }
			.recoverCatching {
				resetStorage()
				writeInternal(refreshToken)
			}
			.getOrThrow()
	}

	override fun clear() {
		prefs.edit().remove(KEY_REFRESH).commit()
	}

	private fun writeInternal(refreshToken: String) {
		val editor = prefs.edit().putString(KEY_REFRESH, encrypt(refreshToken))
		check(editor.commit()) { "Failed to persist refresh token" }
	}

	private fun encrypt(value: String): String {
		val cipher = Cipher.getInstance(TRANSFORMATION)
		cipher.init(Cipher.ENCRYPT_MODE, secretKey())
		val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
		val iv = cipher.iv
		val payload = ByteArray(1 + iv.size + ciphertext.size)
		payload[0] = FORMAT_VERSION
		iv.copyInto(payload, destinationOffset = 1)
		ciphertext.copyInto(payload, destinationOffset = 1 + iv.size)
		return Base64.encodeToString(payload, Base64.NO_WRAP)
	}

	private fun decrypt(encoded: String): String {
		val payload = Base64.decode(encoded, Base64.NO_WRAP)
		require(payload.size > 1 + IV_SIZE) { "Invalid encrypted token payload" }
		require(payload[0] == FORMAT_VERSION) { "Unsupported token payload version" }
		val iv = payload.copyOfRange(1, 1 + IV_SIZE)
		val ciphertext = payload.copyOfRange(1 + IV_SIZE, payload.size)
		val cipher = Cipher.getInstance(TRANSFORMATION)
		cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
		return cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
	}

	private fun secretKey(): SecretKey {
		val keyStore = androidKeyStore()
		val existing = runCatching { keyStore.getKey(KEY_ALIAS, null) as? SecretKey }.getOrNull()
		if (existing != null) return existing

		if (keyStore.containsAlias(KEY_ALIAS)) {
			keyStore.deleteEntry(KEY_ALIAS)
		}

		val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
		generator.init(
			KeyGenParameterSpec.Builder(
				KEY_ALIAS,
				KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
			)
				.setBlockModes(KeyProperties.BLOCK_MODE_GCM)
				.setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
				.setKeySize(KEY_SIZE_BITS)
				.build()
		)
		return generator.generateKey()
	}

	private fun resetStorage() {
		prefs.edit().clear().commit()
		runCatching {
			val keyStore = androidKeyStore()
			if (keyStore.containsAlias(KEY_ALIAS)) {
				keyStore.deleteEntry(KEY_ALIAS)
			}
		}
	}

	private fun androidKeyStore(): KeyStore =
		KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }

	private companion object {
		const val PREFS_NAME = "calmed_secure_refresh_token"
		const val KEYSTORE_PROVIDER = "AndroidKeyStore"
		const val KEY_ALIAS = "calmed_refresh_token_key"
		const val TRANSFORMATION = "AES/GCM/NoPadding"
		const val KEY_REFRESH = "refresh_token"
		const val KEY_SIZE_BITS = 256
		const val IV_SIZE = 12
		const val TAG_BITS = 128
		const val FORMAT_VERSION: Byte = 1
	}
}
