package com.lumen.app

/**
 * Limitação de tentativas de PIN: depois de [FREE_ATTEMPTS] erros seguidos, cada nova
 * tentativa só é aceita após um atraso que dobra até [MAX_LOCK_MS].
 * O estado (contagem e instante liberado) é persistido por perfil no ProfilePrefs.
 */
object PinLockout {
    const val FREE_ATTEMPTS = 5
    const val BASE_LOCK_MS = 30_000L
    const val MAX_LOCK_MS = 15 * 60_000L

    /** Tempo de bloqueio a aplicar depois da quantidade acumulada de falhas. */
    fun lockMsAfter(failures: Int): Long {
        if (failures < FREE_ATTEMPTS) return 0L
        val steps = (failures - FREE_ATTEMPTS).coerceIn(0, 5)
        return (BASE_LOCK_MS shl steps).coerceAtMost(MAX_LOCK_MS)
    }

    fun lockUntil(failures: Int, now: Long): Long {
        val ms = lockMsAfter(failures)
        return if (ms <= 0L) 0L else now + ms
    }

    fun remainingMs(lockedUntil: Long, now: Long): Long = (lockedUntil - now).coerceAtLeast(0L)
}

/** Resultado de uma verificação de PIN (inclui o bloqueio progressivo por tentativas). */
sealed interface PinResult {
    data object Ok : PinResult
    data object Wrong : PinResult
    data class Locked(val remainingMs: Long) : PinResult
}
