package com.lumen.app

/**
 * Ritmo da abertura do player: um spinner curto na tela preta enquanto a fonte
 * prepara e uma troca em fade para a reprodução, sem crescer a espera.
 */
object PlaybackOpening {
    /** Tempo mínimo (e máximo) do spinner inicial: cobre só o preparo do ExoPlayer. */
    const val MIN_SPINNER_MS = 300L

    /** Duração do fade entre o spinner inicial e a tela de reprodução. */
    const val FADE_MS = 220

    /** Quanto ainda falta segurar o spinner para completar o tempo mínimo. */
    fun remainingSpinnerMs(elapsedMs: Long): Long =
        (MIN_SPINNER_MS - elapsedMs.coerceAtLeast(0L)).coerceAtLeast(0L)
}
