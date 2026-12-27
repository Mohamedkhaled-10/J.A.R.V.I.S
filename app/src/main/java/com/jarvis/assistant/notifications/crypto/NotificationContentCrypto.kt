package com.jarvis.assistant.notifications.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class EncryptedPayloadBlob(
    val iv: ByteArray,
    val ciphertext: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncryptedPayloadBlob) return false
        return iv.contentEquals(other.iv) && ciphertext.contentEquals(other.ciphertext)
    }

    override fun hashCode(): Int = 31 * iv.contentHashCode() + ciphertext.contentHashCode()
}

/**
 * Per-app AES-256-GCM encryption abstraction for stored notification text.
 *
 * Security invariants:
 * - Never stores or returns plaintext fallback on encryption/decryption failure.
 * - Uses fresh random IV per ciphertext and enforces GCM authentication tag verification.
 * - Supports deleting a single app's key when its "Save Full Notification Content" toggle is disabled.
 */
interface NotificationContentCrypto {
    fun encrypt(packageName: String, plaintext: String): EncryptedPayloadBlob?
    fun decrypt(packageName: String, blob: EncryptedPayloadBlob): String?
    fun deleteKeyForApp(packageName: String)
    fun deleteAllKeys()
    fun hasKeyForApp(packageName: String): Boolean
}

class AndroidKeyStoreContentCrypto : NotificationContentCrypto {
    private val lock = Any()

    override fun encrypt(packageName: String, plaintext: String): EncryptedPayloadBlob? = synchronized(lock) {
        if (plaintext.isEmpty()) return null
        return try {
            val key = getOrCreateKey(aliasForPackage(packageName))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv ?: return null
            val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            EncryptedPayloadBlob(iv = iv, ciphertext = ciphertext)
        } catch (_: Throwable) {
            null
        }
    }

    override fun decrypt(packageName: String, blob: EncryptedPayloadBlob): String? = synchronized(lock) {
        if (blob.iv.isEmpty() || blob.ciphertext.isEmpty()) return null
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val alias = aliasForPackage(packageName)
            val key = (keyStore.getKey(alias, null) as? SecretKey) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_BITS, blob.iv)
            cipher.init(Cipher.DECRYPT_MODE, key, spec)
            val decrypted = cipher.doFinal(blob.ciphertext)
            String(decrypted, StandardCharsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    override fun deleteKeyForApp(packageName: String) {
        synchronized(lock) {
            try {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                val alias = aliasForPackage(packageName)
                if (keyStore.containsAlias(alias)) {
                    keyStore.deleteEntry(alias)
                }
            } catch (_: Throwable) {
                // Safe best-effort cleanup
            }
        }
    }

    override fun deleteAllKeys() {
        synchronized(lock) {
            try {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                val aliases = keyStore.aliases().toList()
                aliases.filter { it.startsWith(ALIAS_PREFIX) }.forEach { alias ->
                    try {
                        keyStore.deleteEntry(alias)
                    } catch (_: Throwable) {
                        // Continue deleting remaining aliases
                    }
                }
            } catch (_: Throwable) {
                // Safe best-effort cleanup
            }
        }
    }

    override fun hasKeyForApp(packageName: String): Boolean = synchronized(lock) {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            keyStore.containsAlias(aliasForPackage(packageName))
        } catch (_: Throwable) {
            false
        }
    }

    private fun getOrCreateKey(alias: String): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val ALIAS_PREFIX = "jarvis_notif_"

        fun aliasForPackage(packageName: String): String {
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(packageName.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(24)
            return "$ALIAS_PREFIX$hash"
        }
    }
}

/**
 * Real AES-256-GCM symmetric encryptor for Robolectric/JVM unit tests where AndroidKeyStore
 * hardware keystore provider is absent. Uses genuine JCA AES/GCM/NoPadding with fresh 12-byte IV
 * and 128-bit GCM auth tags.
 */
class AesGcmInMemoryContentCrypto : NotificationContentCrypto {
    private val keys = ConcurrentHashMap<String, SecretKey>()
    private val random = SecureRandom()

    override fun encrypt(packageName: String, plaintext: String): EncryptedPayloadBlob? {
        if (plaintext.isEmpty()) return null
        return try {
            val key = keys.getOrPut(packageName) {
                val generator = KeyGenerator.getInstance("AES")
                generator.init(256)
                generator.generateKey()
            }
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            EncryptedPayloadBlob(iv = iv, ciphertext = ciphertext)
        } catch (_: Throwable) {
            null
        }
    }

    override fun decrypt(packageName: String, blob: EncryptedPayloadBlob): String? {
        if (blob.iv.isEmpty() || blob.ciphertext.isEmpty()) return null
        val key = keys[packageName] ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.iv))
            val plain = cipher.doFinal(blob.ciphertext)
            String(plain, StandardCharsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    override fun deleteKeyForApp(packageName: String) {
        keys.remove(packageName)
    }

    override fun deleteAllKeys() {
        keys.clear()
    }

    override fun hasKeyForApp(packageName: String): Boolean = keys.containsKey(packageName)
}
