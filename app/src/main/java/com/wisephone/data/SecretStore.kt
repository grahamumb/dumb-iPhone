package com.wisephone.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores secrets (API keys, tokens) encrypted with an AES key that lives in the Android Keystore.
 * The key never leaves secure hardware; only ciphertext is written to disk.
 *
 * Never log the values returned from [get].
 */
class SecretStore(context: Context) {

    enum class Key { ANTHROPIC_API_KEY, MANAGEENGINE_TOKEN }

    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    fun get(key: Key): String? {
        val stored = prefs.getString(key.name, null) ?: return null
        return try {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val iv = bytes.copyOfRange(0, IV_SIZE)
            val cipherText = bytes.copyOfRange(IV_SIZE, bytes.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        } catch (e: Exception) {
            // Key was lost (e.g. app data partially cleared). Treat as "not set".
            null
        }
    }

    fun set(key: Key, value: String?) {
        if (value.isNullOrBlank()) {
            prefs.edit().remove(key.name).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val cipherText = cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        val combined = cipher.iv + cipherText
        prefs.edit().putString(key.name, Base64.encodeToString(combined, Base64.NO_WRAP)).apply()
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        /** Show only the last 4 characters of a secret in the UI. */
        fun mask(value: String?): String =
            if (value.isNullOrEmpty()) "Not set" else "••••••••" + value.takeLast(4)

        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "wisephone_secrets"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SIZE = 12
    }
}
