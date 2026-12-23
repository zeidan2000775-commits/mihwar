package com.mihwar.browser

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
 * Hardware-backed Android Keystore (AES-256-GCM) store for sensitive browser settings
 * such as Secret Mode lock state, preventing plaintext tampering in SharedPreferences.
 */
interface SecureSettingsStore {
    fun saveSecureBool(key: String, value: Boolean)
    fun loadSecureBool(key: String, defaultVal: Boolean = false): Boolean
    fun saveSecureString(key: String, value: String) {}
    fun loadSecureString(key: String): String? = null
    fun removeSecureKey(key: String) {}
}

class SecurePrefsStore(context: Context) : SecureSettingsStore {
    companion object {
        private const val KEY_ALIAS = "mihwar_secure_prefs_aes_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LEN = 12
        private const val GCM_TAG_BITS = 128
    }

    private val prefs = context.getSharedPreferences("mihwar_secure_prefs_v1", Context.MODE_PRIVATE)

    override fun saveSecureBool(key: String, value: Boolean) {
        val payload = "mihwar:v1:$key=${if (value) "1" else "0"}"
        val encrypted = encrypt(payload) ?: return
        prefs.edit().putString(key, encrypted).apply()
    }


    override fun saveSecureString(key: String, value: String) {
        val encrypted = encrypt(value) ?: return
        prefs.edit().putString(key, encrypted).apply()
    }

    override fun loadSecureString(key: String): String? {
        val encoded = prefs.getString(key, null) ?: return null
        return decrypt(encoded)
    }

    override fun removeSecureKey(key: String) {
        prefs.edit().remove(key).apply()
    }

    override fun loadSecureBool(key: String, defaultVal: Boolean): Boolean {
        val encoded = prefs.getString(key, null) ?: return defaultVal
        val plain = decrypt(encoded) ?: return defaultVal
        val prefix = "mihwar:v1:$key="
        if (!plain.startsWith(prefix)) return defaultVal
        return plain.removePrefix(prefix) == "1"
    }

    /**
     * One-time safe migration of legacy plaintext sensitive flags from MihwarMemoryStore.
     */
    fun migrateLegacySecretLockFlag(legacyStore: KeyValueStore) {
        val legacyKey = "pref_secret_lock"
        if (legacyStore.contains(legacyKey)) {
            val oldVal = legacyStore.loadBool(legacyKey, false)
            saveSecureBool(legacyKey, oldVal)
            legacyStore.remove(legacyKey)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        kg.init(spec)
        return kg.generateKey()
    }

    private fun encrypt(plainText: String): String? = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
        Base64.encodeToString(combined, Base64.NO_WRAP)
    }.getOrNull()

    private fun decrypt(encoded: String): String? = runCatching {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        if (combined.size <= GCM_IV_LEN) return null
        val iv = combined.copyOfRange(0, GCM_IV_LEN)
        val cipherBytes = combined.copyOfRange(GCM_IV_LEN, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }.getOrNull()
}
