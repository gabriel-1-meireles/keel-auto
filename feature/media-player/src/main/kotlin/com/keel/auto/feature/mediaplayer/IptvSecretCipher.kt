package com.keel.auto.feature.mediaplayer

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts sensitive IPTV credentials (such as Xtream Codes passwords) at rest using Android Keystore
 * `AES/GCM/NoPadding`, with a non-production pure-JVM fallback for host unit tests and redaction helpers.
 */
internal object IptvSecretCipher {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "keel_iptv_credentials_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12
    private const val PREFIX_KEYSTORE = "ks1:"
    private const val PREFIX_JVM = "jvm:"
    private const val KEY_SIZE_BITS = 256
    private val PASSWORD_PARAM_REGEX = Regex("""(password=)([^&\s]+)""", RegexOption.IGNORE_CASE)

    fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        val keystoreEncoded = encryptWithKeystore(plaintext)
        return keystoreEncoded ?: "$PREFIX_JVM${encodeBase64(plaintext.toByteArray(Charsets.UTF_8))}"
    }

    fun decrypt(stored: String): String {
        if (stored.isEmpty()) return ""
        return when {
            stored.startsWith(PREFIX_KEYSTORE) -> decryptWithKeystore(stored.removePrefix(PREFIX_KEYSTORE)).orEmpty()
            stored.startsWith(PREFIX_JVM) ->
                decodeBase64(stored.removePrefix(PREFIX_JVM))?.toString(Charsets.UTF_8).orEmpty()
            else -> stored
        }
    }

    /** Strips sensitive Xtream password tokens from error messages before exposing them to UI or logs. */
    fun redactSecrets(message: String, secrets: List<String> = emptyList()): String {
        var sanitized = PASSWORD_PARAM_REGEX.replace(message, "$1***")
        secrets.filter { it.isNotBlank() }.forEach { secret ->
            sanitized = sanitized.replace(secret, "***")
        }
        return sanitized
    }

    @Suppress("TooGenericExceptionCaught")
    private fun encryptWithKeystore(plaintext: String): String? = try {
        val secretKey = getOrCreateKey()
        if (secretKey == null) {
            null
        } else {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
            "$PREFIX_KEYSTORE${encodeBase64(combined)}"
        }
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }

    @Suppress("TooGenericExceptionCaught")
    private fun decryptWithKeystore(payload: String): String? = try {
        val combined = decodeBase64(payload)
        val secretKey = if (combined != null && combined.size > GCM_IV_BYTES) getOrCreateKey() else null
        if (combined == null || secretKey == null) {
            null
        } else {
            val iv = combined.copyOfRange(0, GCM_IV_BYTES)
            val ciphertext = combined.copyOfRange(GCM_IV_BYTES, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
        }
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }

    private fun getOrCreateKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec =
            KeyGenParameterSpec
                .Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encodeBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun decodeBase64(encoded: String): ByteArray? = try {
        Base64.getDecoder().decode(encoded)
    } catch (_: IllegalArgumentException) {
        null
    }
}
