package com.lumen.app

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Hash de PIN de perfil com PBKDF2-HMAC-SHA256.
 *
 * O formato antigo (SHA-256 de salt+PIN, sem alongamento) continua sendo aceito
 * uma única vez e é atualizado sozinho para PBKDF2 no próximo login válido.
 */
object PinHasher {
    private const val SCHEME = "pbkdf2-sha256"
    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private val random = SecureRandom()

    data class Check(val ok: Boolean, val needsUpgrade: Boolean)

    fun newSalt(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return Base64.getEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun pbkdf2(pin: String, salt: String, iterations: Int): String {
        val chars = pin.toCharArray()
        val spec = PBEKeySpec(chars, salt.toByteArray(Charsets.UTF_8), iterations, KEY_BITS)
        try {
            val out = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return out.joinToString("") { "%02x".format(it) }
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    /** Formato novo: `pbkdf2-sha256$<iterações>$<hex>`. */
    fun encode(pin: String, salt: String, iterations: Int = ITERATIONS): String =
        "$SCHEME\$$iterations\$${pbkdf2(pin, salt, iterations)}"

    /** Formato legado (somente para verificar e migrar). */
    fun legacyHash(salt: String, pin: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest((salt + pin).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun verify(stored: String, salt: String, pin: String): Check {
        val parts = stored.split('$')
        if (parts.size == 3 && parts[0] == SCHEME) {
            val iterations = parts[1].toIntOrNull() ?: return Check(false, false)
            if (iterations < 1 || iterations > 2_000_000) return Check(false, false)
            val expected = parts[2]
            val actual = pbkdf2(pin, salt, iterations)
            val ok = MessageDigest.isEqual(expected.toByteArray(), actual.toByteArray())
            return Check(ok, ok && iterations < ITERATIONS)
        }
        val actual = legacyHash(salt, pin)
        val ok = MessageDigest.isEqual(stored.toByteArray(), actual.toByteArray())
        return Check(ok, ok)
    }
}
