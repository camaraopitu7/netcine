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
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.blur.materials.HazeMaterials
import dev.chrisbanes.haze.glass.hazeGlass

/**
 * Vidro líquido de verdade, com o fundo desfocado de trás.
 *
 * - Android 13+ (API 33): efeito Glass do Haze (refração e desfoque).
 * - Android 12 (API 31/32): desfoque real do fundo.
 * - Abaixo disso o Haze desenha um vidro fosco simples, sem desfoque.
 *
 * O fundo vem de `Modifier.hazeSource(state)` aplicado ao conteúdo que fica atrás.
 * Todo o uso do Haze fica neste arquivo, então qualquer ajuste de versão é feito só aqui.
 */
@Composable
fun Modifier.liquidGlass(state: HazeState, shape: Shape): Modifier {
    val rim = Brush.verticalGradient(
        listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.08f)),
    )
    return if (Build.VERSION.SDK_INT >= 33) {
        this
            .clip(shape)
            .hazeGlass(input = HazeInput.Sources(state))
            .border(1.dp, rim, shape)
    } else {
        this
            .clip(shape)
            .hazeBlur(input = HazeInput.Sources(state), style = HazeMaterials.thin())
            .border(1.dp, rim, shape)
    }
}

/**
 * Mesmo vidro líquido, agora com uma tonalização translúcida por cima do desfoque.
 * O desfoque continua sendo o do Haze; a cor entra como uma camada semitransparente
 * para a barra ficar legível sobre qualquer capa sem perder o brilho de vidro.
 */
@Composable
fun Modifier.liquidGlass(state: HazeState, shape: Shape, tint: Brush): Modifier {
    val rim = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = 0.20f),
            Color.White.copy(alpha = 0.07f),
            Color.White.copy(alpha = 0.10f),
        ),
    )
    return if (Build.VERSION.SDK_INT >= 33) {
        this
            .clip(shape)
            .hazeGlass(input = HazeInput.Sources(state))
            .background(tint, shape)
            .border(1.dp, rim, shape)
    } else {
        this
            .clip(shape)
            .hazeBlur(input = HazeInput.Sources(state), style = HazeMaterials.thin())
            .background(tint, shape)
            .border(1.dp, rim, shape)
    }
}
