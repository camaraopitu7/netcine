package com.lumen.app

import java.net.URLDecoder

/**
 * Lê a data de expiração de links assinados quando o próprio endereço a informa
 * (parâmetros como `Expires`, `expires`, `exp` em segundos ou milissegundos).
 *
 * Serve para dois pontos que guardam URLs entre aberturas: o cache de fontes e
 * a última fonte lembrada do título. Antes, um link vencido continuava sendo
 * oferecido até o TTL do cache acabar, o que só terminava em falha e failover.
 *
 * URLs sem data (ou com token opaco) continuam válidas para esta política: não
 * há como saber pelo endereço, então a decisão segue com os TTLs existentes.
 */
object SignedUrlExpiryPolicy {
    private val EXPIRY_KEYS = setOf(
        "expires",
        "expire",
        "expires_at",
        "expiresat",
        "exp",
        "validuntil",
        "valid_until",
        "validto",
        "valid_to",
    )

    // Faixas plausíveis de timestamp absoluto (2001 até 2286). Valores menores
    // são tratados como duração/contador, não como data, e ignorados.
    private const val MIN_SECONDS = 1_000_000_000L
    private const val MAX_SECONDS = 9_999_999_999L
    private const val MIN_MILLIS = 1_000_000_000_000L
    private const val MAX_MILLIS = 9_999_999_999_999L

    /** Momento de expiração em milissegundos, ou null se a URL não informa uma data válida. */
    fun expiresAt(url: String): Long? {
        val query = url.substringBefore('#').substringAfter('?', "")
        if (query.isEmpty()) return null
        var earliest: Long? = null
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val key = decode(part.substring(0, eq)).trim().lowercase()
            if (key !in EXPIRY_KEYS) continue
            val raw = decode(part.substring(eq + 1)).trim()
            val at = parseTimestamp(raw) ?: continue
            if (earliest == null || at < earliest) earliest = at
        }
        return earliest
    }

    /** true quando o link já venceu segundo o próprio endereço. */
    fun isExpired(url: String, now: Long = System.currentTimeMillis()): Boolean {
        val at = expiresAt(url) ?: return false
        return now >= at
    }

    private fun parseTimestamp(raw: String): Long? {
        val value = raw.toLongOrNull() ?: return null
        return when (value) {
            in MIN_SECONDS..MAX_SECONDS -> value * 1000L
            in MIN_MILLIS..MAX_MILLIS -> value
            else -> null
        }
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
