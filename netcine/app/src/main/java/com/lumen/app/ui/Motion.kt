package com.lumen.app.ui

import androidx.compose.animation.core.CubicBezierEasing

/**
 * Curvas e tempos de animação do app inteiro, para tudo ter o mesmo "jeito" de mexer:
 * telas empurradas entram com desaceleração longa (como na Netflix e no iOS) e saem
 * mais rápido; fades e toques usam tempos curtos.
 */
object Motion {
    /** Entrada de telas deslizando: começa rápido e assenta devagar. */
    val Push = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

    /** Saída de telas: acelera de forma suave, sem arrancada. */
    val Pop = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

    /** Aparecer (fade/escala) com desaceleração. */
    val Decel = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    const val EnterMs = 340
    const val ExitMs = 260
    const val FadeInMs = 200
    const val FadeOutMs = 110

    /** Falso quando o sistema pede para remover animações (escala de animação em 0). */
    fun enabled(): Boolean = runCatching { android.animation.ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)
}
