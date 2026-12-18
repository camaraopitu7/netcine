package com.lumen.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max

/**
 * Botões de ação (Minha lista, Avaliar, Compartilhe, Baixar): ao segurar, um círculo
 * cinza cresce atrás do ícone; ao soltar ele desaparece. Se o dedo sair de cima do botão
 * (a "puxadinha" para o lado), o círculo some e nada é executado.
 */
fun Modifier.pressCircle(onClick: () -> Unit): Modifier =
    if (com.lumen.app.BuildConfig.TV) this.bounceClick(onClick = onClick) else pressCircleTouch(onClick)

private fun Modifier.pressCircleTouch(onClick: () -> Unit): Modifier = composed {
    val scale = remember { Animatable(0.3f) }
    val alpha = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val action by rememberUpdatedState(onClick)
    this
        .drawBehind {
            if (alpha.value > 0.001f) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.5f * alpha.value),
                    radius = 44.dp.toPx() * scale.value,
                    center = center,
                )
            }
        }
        .pointerInput(Unit) {
            detectTapGestures(
                onPress = {
                    scope.launch { scale.snapTo(0.3f); scale.animateTo(1f, tween(170, easing = LinearOutSlowInEasing)) }
                    scope.launch { alpha.snapTo(0f); alpha.animateTo(1f, tween(110)) }
                    tryAwaitRelease()
                    scope.launch { alpha.animateTo(0f, tween(260, easing = FastOutSlowInEasing)) }
                },
                onTap = { action() },
            )
        }
}

/**
 * Linhas de episódio: ao tocar/segurar, um brilho cinza se espalha a partir do ponto do
 * dedo por toda a linha e some ao soltar. Arrastar para rolar cancela o efeito.
 */
fun Modifier.pressRipple(onClick: () -> Unit): Modifier =
    if (com.lumen.app.BuildConfig.TV) tvFocusRow(onClick) else pressRippleTouch(onClick)

/** Na TV a linha recebe o foco das setas: fundo claro ao focar e OK executa. */
private fun Modifier.tvFocusRow(onClick: () -> Unit): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    this
        .onFocusChanged { focused = it.isFocused }
        .background(if (focused) Color.White.copy(alpha = 0.14f) else Color.Transparent)
        .clickable(onClick = onClick)
}

private fun Modifier.pressRippleTouch(onClick: () -> Unit): Modifier = composed {
    var origin by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val grow = remember { Animatable(0f) }
    val fade = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val action by rememberUpdatedState(onClick)
    this
        .onSizeChanged { size = it }
        .clipToBounds()
        .drawWithContent {
            drawContent()
            if (fade.value > 0.001f) {
                val r = hypot(
                    max(origin.x, size.width - origin.x),
                    max(origin.y, size.height - origin.y),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.15f * fade.value),
                    radius = r * grow.value,
                    center = origin,
                )
            }
        }
        .pointerInput(Unit) {
            detectTapGestures(
                onPress = { offset ->
                    origin = offset
                    scope.launch { grow.snapTo(0f); grow.animateTo(1f, tween(340, easing = FastOutSlowInEasing)) }
                    scope.launch { fade.snapTo(1f) }
                    tryAwaitRelease()
                    scope.launch { fade.animateTo(0f, tween(280)) }
                },
                onTap = { action() },
            )
        }
}
