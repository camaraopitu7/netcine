package com.lumen.app.cloud

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Cifra AES-256/GCM com chave gerada e guardada no Android Keystore (não exportável e
 * fora do backup do app). Valores antigos em texto puro (sem o prefixo) continuam sendo
 * lidos e são regravados cifrados no próximo save. Se o Keystore falhar, grava em texto
 * puro em vez de derrubar o login (a sessão continua utilizável e será cifrada depois).
 */
internal class KeystoreSecretCipher(
    private val alias: String = DEFAULT_ALIAS,
) : SecretCipher {

    private fun secretKey(): SecretKey? = synchronized(KEY_LOCK) {
        try {
            val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = store.getEntry(alias, null) as? KeyStore.SecretKeyEntry
            existing?.secretKey ?: generateKey()
        } catch (_: Throwable) {
            null
        }
    }

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    override fun encrypt(plain: String): String {
        if (plain.isEmpty()) return plain
        return try {
            val key = secretKey() ?: return plain
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + encrypted.size)
            combined[0] = iv.size.toByte()
            iv.copyInto(combined, 1)
            encrypted.copyInto(combined, 1 + iv.size)
            PREFIX + Base64.getEncoder().withoutPadding().encodeToString(combined)
        } catch (_: Throwable) {
            plain
        }
    }

    override fun decrypt(value: String): String? {
        if (value.isEmpty() || !value.startsWith(PREFIX)) return value
        return try {
            val combined = Base64.getDecoder().decode(value.substring(PREFIX.length))
            if (combined.size < 1 + MIN_IV_BYTES + GCM_TAG_BYTES) return null
            val ivLength = combined[0].toInt() and 0xFF
            if (ivLength < MIN_IV_BYTES || combined.size <= 1 + ivLength) return null
            val key = secretKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(GCM_TAG_BYTES * 8, combined, 1, ivLength),
            )
            String(
                cipher.doFinal(combined, 1 + ivLength, combined.size - 1 - ivLength),
                Charsets.UTF_8,
            )
        } catch (_: Throwable) {
            null
        }
    }

    private companion object {
        val KEY_LOCK = Any()
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PREFIX = "ks1:"
        const val DEFAULT_ALIAS = "netcine_session_v1"
        const val MIN_IV_BYTES = 12
        const val GCM_TAG_BYTES = 16
    }
}
