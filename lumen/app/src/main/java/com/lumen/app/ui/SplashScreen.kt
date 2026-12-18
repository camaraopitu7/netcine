package com.lumen.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private val NetRed = Color(0xFFE50914)

/**
 * Abertura: fundo preto e o nome NETCINE em vermelho, revelado da esquerda para a direita
 * (borda suave), com um leve aumento. Segura por um instante e some com um fade,
 * deixando a tela de perfis entrar.
 */
@Composable
fun SplashScreen(onDone: () -> Unit) {
    val reveal = remember { Animatable(0f) }
    val scale = remember { Animatable(0.94f) }
    val fade = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        delay(100)
        coroutineScope {
            val r = async { reveal.animateTo(1f, tween(1100, easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f))) }
            val s = async { scale.animateTo(1f, tween(1450, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))) }
            r.await()
            delay(380)
            // segura o logo até a primeira capa estar pronta, para não aparecer tela preta
            withTimeoutOrNull(2400) { snapshotFlow { StartupGate.bannerReady }.first { it } }
            fade.animateTo(0f, tween(420, easing = FastOutSlowInEasing))
            s.await()
        }
        onDone()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .alpha(fade.value)
            .then(if (com.lumen.app.BuildConfig.TV) Modifier.focusProperties { canFocus = false } else Modifier)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { /* bloqueia toques */ },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "NETCINE",
            modifier = Modifier
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value * 1.45f // letras altas e estreitas, como no logo de referência
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .drawWithContent {
                    drawContent()
                    val edge = size.width * 0.16f
                    val x = (size.width + edge) * reveal.value
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color.Black, Color.Transparent),
                            startX = x - edge,
                            endX = x,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                },
            style = TextStyle(
                color = NetRed,
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Black,
                fontSize = if (com.lumen.app.BuildConfig.TV) 92.sp else 54.sp,
                letterSpacing = 1.5.sp,
            ),
        )
    }
}
