package com.aether.controlcenter.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore AES-256-GCM encryption for tokens, subscription URLs,
 * credentials and local secrets. Ciphertexts are stored as v1:base64(iv):base64(ct).
 */
object KeystoreCipher {
    private const val ALIAS = "aether_master_aes_v1"
    private const val PREFIX = "v1:"
    private val random = SecureRandom()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        require(plain.isNotEmpty()) { "Refusing to encrypt empty secret" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // Android Keystore keys are non-exportable and do not allow caller-provided IVs on many
        // devices (throws "Caller-provided IV not permitted"). Let the Keystore generate the IV
        // and read it back from cipher.iv after init.
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key())
        } catch (e: Exception) {
            throw IllegalStateException("Keystore encryption init failed: ${e.message}", e)
        }
        val iv = cipher.iv ?: throw IllegalStateException("Keystore cipher returned no IV")
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    fun decrypt(value: String): String {
        if (!value.startsWith(PREFIX)) throw IllegalArgumentException("Unrecognized ciphertext format")
        val parts = value.removePrefix(PREFIX).split(':')
        require(parts.size == 2) { "Malformed ciphertext" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ct = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    fun decryptOrNull(value: String?): String? =
        if (value.isNullOrBlank()) null else runCatching { decrypt(value) }.getOrNull()

    fun encryptNullable(value: String?): String = if (value.isNullOrBlank()) "" else encrypt(value)

    fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun redact(secret: String?): String {
        if (secret.isNullOrBlank()) return ""
        return if (secret.length <= 8) "****" else secret.take(3) + "…" + secret.takeLast(2)
    }
}
