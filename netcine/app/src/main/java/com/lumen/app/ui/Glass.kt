package com.lumen.app.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur

/**
 * Vidro líquido sutil com desfoque real do fundo (Haze Blur).
 *
 * O Haze Blur usa o RenderEffect do Android 12+ (API 31): o que está atrás da barra
 * aparece desfocado e um pouco translúcido, sem ficar copiando o texto nítido.
 * Em aparelhos mais antigos o desfoque não existe, então fica só o tom translúcido.
 *
 * O fundo vem de `Modifier.hazeSource(state)` aplicado ao conteúdo que fica atrás.
 * Todo o uso do Haze fica neste arquivo, então qualquer ajuste de versão é feito só aqui.
 */
private val BlurStyle = HazeBlurStyle {
    blurEnabled(true)
    blurRadius(18.dp)
    noiseFactor(0.035f)
    backgroundColor(Color.Transparent)
    colorEffects(emptyList())
}

@Composable
private fun Modifier.glassBlur(state: HazeState, shape: Shape): Modifier =
    if (Build.VERSION.SDK_INT >= 31) {
        this.clip(shape).hazeBlur(input = HazeInput.Sources(state), style = BlurStyle)
    } else {
        this.clip(shape)
    }

/**
 * Vidro líquido com tonalização translúcida por cima do desfoque.
 * A cor entra como uma camada semitransparente para a barra ficar legível sobre qualquer
 * capa sem perder o brilho de vidro nem esconder o fundo desfocado.
 */
@Composable
fun Modifier.liquidGlass(state: HazeState, shape: Shape, tint: Brush): Modifier {
    val rim = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = 0.22f),
            Color.White.copy(alpha = 0.08f),
            Color.White.copy(alpha = 0.12f),
        ),
    )
    return this
        .glassBlur(state, shape)
        .background(tint, shape)
        .border(1.dp, rim, shape)
}

/** Mesmo vidro, sem tonalização própria (usado quando o chamador desenha o tom por cima). */
@Composable
fun Modifier.liquidGlass(state: HazeState, shape: Shape): Modifier {
    val rim = Brush.verticalGradient(
        listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.08f)),
    )
    return this
        .glassBlur(state, shape)
        .border(1.dp, rim, shape)
}
