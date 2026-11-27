package com.kettletile.wear.kettle

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KettleKeyStore(private val context: Context) {
    private val preferences = context.getSharedPreferences("kettle_secret", Context.MODE_PRIVATE)

    fun hasKey(): Boolean = preferences.contains(CIPHERTEXT) && preferences.contains(IV)

    fun saveHex(value: String) = save(decodeHex(value.trim()))

    fun save(key: ByteArray) {
        require(key.size == 16) { "The kettle key must contain exactly 32 hexadecimal characters." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        preferences.edit()
            .putString(CIPHERTEXT, Base64.encodeToString(cipher.doFinal(key), Base64.NO_WRAP))
            .putString(IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun load(): ByteArray? {
        val encrypted = preferences.getString(CIPHERTEXT, null) ?: return null
        val iv = preferences.getString(IV, null) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        return cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP))
    }

    fun clear() {
        preferences.edit().remove(CIPHERTEXT).remove(IV).apply()
    }

    private fun encryptionKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    companion object {
        private const val ALIAS = "kettletile_cosori_registration_key"
        private const val CIPHERTEXT = "ciphertext"
        private const val IV = "iv"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        fun decodeHex(value: String): ByteArray {
            require(value.matches(Regex("^[0-9a-fA-F]{32}$"))) {
                "The kettle key must contain exactly 32 hexadecimal characters."
            }
            return value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }
    }
}
