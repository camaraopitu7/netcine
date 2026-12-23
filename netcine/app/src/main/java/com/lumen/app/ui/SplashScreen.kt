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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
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
fun SplashScreen(onHandoff: () -> Unit = {}, onDone: () -> Unit) {
    // Só na TV: antes do nome, toca o vídeo de abertura (res/raw/intro_tv.mp4, existe só na edição de TV).
    val context = LocalContext.current
    val introRes = remember {
        if (com.lumen.app.BuildConfig.TV) context.resources.getIdentifier("intro_tv", "raw", context.packageName) else 0
    }
    var introDone by remember { mutableStateOf(introRes == 0) }
    val hasVideo = introRes != 0

    val reveal = remember { Animatable(0f) }
    val scale = remember { Animatable(0.94f) }
    val fade = remember { Animatable(1f) }

    // Com vídeo: ele termina no logo; segura o último quadro até a primeira capa estar pronta e some.
    LaunchedEffect(introDone) {
        if (!introDone || !hasVideo) return@LaunchedEffect
        withTimeoutOrNull(2400) { snapshotFlow { StartupGate.bannerReady }.first { it } }
        // TV: a escolha de perfil já começa a entrar enquanto o preto some (cruzamento suave e rápido).
        onHandoff()
        fade.animateTo(0f, tween(380, easing = FastOutSlowInEasing))
        onDone()
    }

    LaunchedEffect(introDone) {
        if (!introDone || hasVideo) return@LaunchedEffect
        delay(100)
        coroutineScope {
            val r = async { reveal.animateTo(1f, tween(1100, easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f))) }
            val s = async { scale.animateTo(1f, tween(1450, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))) }
            r.await()
            delay(380)
            // segura o logo até a primeira capa estar pronta, para não aparecer tela preta
            withTimeoutOrNull(2400) { snapshotFlow { StartupGate.bannerReady }.first { it } }
            // A escolha de perfil já começa a entrar enquanto o preto some
            // (cruzamento suave, sem piscar a tela de perfis depois).
            onHandoff()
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
        if (hasVideo) {
            IntroVideo(introRes) { introDone = true }
            return@Box
        }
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


/**
 * Vídeo de abertura da TV, exatamente como foi gravado, em tela cheia. Ao terminar, o último
 * quadro (o logo) fica na tela. Para nunca travar a entrada no app: se o vídeo não começar a
 * rodar em 4 s, ou der erro, ou passar muito da duração, segue em frente.
 */
@Composable
private fun IntroVideo(rawRes: Int, onEnd: () -> Unit) {
    val context = LocalContext.current
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.parse("android.resource://${context.packageName}/$rawRes")))
            repeatMode = Player.REPEAT_MODE_OFF
            playWhenReady = true
            prepare()
        }
    }
    var started by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) started = true
                if (state == Player.STATE_ENDED) onEnd()
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { onEnd() }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(Unit) {
        delay(4_000)
        if (!started) onEnd()
    }
    LaunchedEffect(Unit) {
        delay(10_000) // o vídeo tem 5,6 s
        onEnd()
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                isFocusable = false
                this.player = player
            }
        },
    )
}
