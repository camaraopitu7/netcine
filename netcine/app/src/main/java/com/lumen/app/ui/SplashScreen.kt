package com.lumen.app.ui

import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private val LogoRed = Color(0xFFE00612)

// Proporções do logo em unidades de altura das letras: traço, espaço entre
// letras e largura de cada letra de "NETCINE" (N E T C I N E). No total o
// conjunto fica com 3,73 de largura por 1 de altura, como o logo de referência.
private const val STROKE = 0.155f
private const val LETTER_GAP = 0.135f
private val LETTER_WIDTHS = floatArrayOf(0.50f, 0.42f, 0.49f, 0.44f, 0.15f, 0.50f, 0.42f)
private const val LOGO_UNITS = 0.50f + 0.42f + 0.49f + 0.44f + 0.15f + 0.50f + 0.42f + LETTER_GAP * 6f

// Direções dos traços que crescem.
private const val LTR = 0 // esquerda → direita
private const val RTL = 1 // direita → esquerda
private const val TTB = 2 // topo → base
private const val BTT = 3 // base → topo

// Tempos (ms) da abertura, no ritmo do vídeo de referência (~1,8 s para montar).
private const val SLIDE_MS = 1540f
private const val TIMELINE_MS = 1860f
private const val START_SHIFT = 0.43f // deslocamento inicial para a direita (fração da largura)
// Depois que o logo/vídeo termina, espera no máximo isto pela primeira capa: a imagem
// remota nunca segura a abertura (a tela de perfis entra com o degradê e a capa chega logo).
private const val BANNER_GRACE_MS = 450L

private val SlideEase = CubicBezierEasing(0.33f, 0f, 0.25f, 1f)
private val RevealEase = CubicBezierEasing(0.22f, 0.61f, 0.36f, 1f)

/**
 * Abertura: fundo preto e "NETCINE" em vermelho montado traço a traço, no estilo
 * da referência. O N entra pela direita enquanto o conjunto desliza para a
 * esquerda; E, T, C, I, N e E surgem em seguida. Segura por um instante e some
 * com um fade, deixando a tela de perfis entrar.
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

    val time = remember { Animatable(0f) }
    val fade = remember { Animatable(1f) }

    // Com vídeo: ele termina no logo; segura o último quadro até a primeira capa estar pronta e some.
    LaunchedEffect(introDone) {
        if (!introDone || !hasVideo) return@LaunchedEffect
        withTimeoutOrNull(BANNER_GRACE_MS) { snapshotFlow { StartupGate.bannerReady }.first { it } }
        // TV: a escolha de perfil já começa a entrar enquanto o preto some (cruzamento suave e rápido).
        onHandoff()
        fade.animateTo(0f, tween(380, easing = FastOutSlowInEasing))
        onDone()
    }

    LaunchedEffect(Unit) {
        if (hasVideo) return@LaunchedEffect
        delay(60)
        time.animateTo(TIMELINE_MS, tween(TIMELINE_MS.toInt(), easing = LinearEasing))
        // segura o logo no máximo um instante pela primeira capa; se a rede demorar, a tela de perfis abre mesmo assim
        withTimeoutOrNull(BANNER_GRACE_MS) { snapshotFlow { StartupGate.bannerReady }.first { it } }
        // A escolha de perfil já começa a entrar enquanto o preto some
        // (cruzamento suave, sem piscar a tela de perfis depois). No celular,
        // deixamos os perfis começarem a subir um instante antes do fade: o
        // logo some enquanto eles já estão se acomodando, em vez de revelar
        // uma tela ainda vazia.
        onHandoff()
        delay(70)
        fade.animateTo(0f, tween(460, easing = Motion.Decel))
        onDone()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .graphicsLayer { alpha = fade.value }
            .then(if (com.lumen.app.BuildConfig.TV) Modifier.focusProperties { canFocus = false } else Modifier)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { /* bloqueia toques */ },
        contentAlignment = Alignment.Center,
    ) {
        if (hasVideo) {
            IntroVideo(introRes) { introDone = true }
            return@Box
        }
        Canvas(Modifier.fillMaxSize()) {
            drawNetcine(time.value)
        }
    }
}

private fun DrawScope.drawNetcine(t: Float) {
    val slide = SlideEase.transform((t / SLIDE_MS).coerceIn(0f, 1f))
    val appear = (t / 140f).coerceIn(0f, 1f)
    val baseH = (size.width * 0.676f) / LOGO_UNITS
    val h = baseH * (0.95f + 0.05f * slide)
    val w = h * LOGO_UNITS
    val left = (size.width - w) / 2f + w * START_SHIFT * (1f - slide)
    val top = size.height * 0.494f - h / 2f
    val col = LogoRed.copy(alpha = appear)
    drawNetcineAt(left, top, h, col) { start, end ->
        RevealEase.transform(((t - start) / (end - start)).coerceIn(0f, 1f))
    }
}

/** Wordmark "NETCINE" estático (mesmo desenho da abertura) para cabeçalhos das telas de conta. */
@Composable
internal fun NetcineLogo(modifier: Modifier = Modifier, height: Dp = 24.dp) {
    Canvas(modifier.height(height).width(height * LOGO_UNITS)) {
        drawNetcineAt(0f, 0f, size.height, LogoRed) { _, _ -> 1f }
    }
}

private fun DrawScope.drawNetcineAt(
    left: Float,
    top: Float,
    h: Float,
    col: Color,
    progress: (start: Float, end: Float) -> Float,
) {
    fun u(v: Float) = v * h

    fun prog(start: Float, end: Float): Float = progress(start, end).coerceIn(0f, 1f)

    fun bar(x: Float, y: Float, bw: Float, bh: Float, f: Float, dir: Int) {
        val p = f.coerceIn(0f, 1f)
        if (p <= 0f) return
        val l = left + u(x)
        val tp = top + u(y)
        val ww = u(bw)
        val hh = u(bh)
        when (dir) {
            LTR -> drawRect(col, Offset(l, tp), Size(ww * p, hh))
            RTL -> drawRect(col, Offset(l + ww * (1f - p), tp), Size(ww * p, hh))
            TTB -> drawRect(col, Offset(l, tp), Size(ww, hh * p))
            BTT -> drawRect(col, Offset(l, tp + hh * (1f - p)), Size(ww, hh * p))
        }
    }

    fun n(x: Float, fL: Float, fR: Float, fD: Float) {
        val lw = LETTER_WIDTHS[0]
        bar(x, 0f, STROKE, 1f, fL, BTT)
        bar(x + lw - STROKE, 0f, STROKE, 1f, fR, TTB)
        val p = fD.coerceIn(0f, 1f)
        if (p <= 0f) return
        val path = Path().apply {
            moveTo(left + u(x), top)
            lineTo(left + u(x + STROKE), top)
            lineTo(left + u(x + lw), top + u(1f))
            lineTo(left + u(x + lw - STROKE), top + u(1f))
            close()
        }
        clipRect(
            left = left + u(x),
            top = top,
            right = left + u(x + lw),
            bottom = top + u(1f) * p,
        ) { drawPath(path, col) }
    }

    fun e(x: Float, fB: Float, fS: Float, fT: Float, fM: Float) {
        val wE = LETTER_WIDTHS[1]
        bar(x, 1f - STROKE, wE, STROKE, fB, RTL)              // barra inferior: dir → esq
        bar(x, 0f, STROKE, 1f, fS, BTT)                        // haste: sobe
        bar(x, 0f, wE, STROKE, fT, LTR)                        // barra superior: esq → dir
        bar(x, (1f - STROKE) / 2f, wE * 0.85f, STROKE, fM, LTR) // barra média
    }

    fun tee(x: Float, fT: Float, fS: Float) {
        val wT = LETTER_WIDTHS[2]
        bar(x, 0f, wT, STROKE, fT, LTR)                        // barra superior
        bar(x + (wT - STROKE) / 2f, 0f, STROKE, 1f, fS, TTB)   // haste desce
    }

    fun c(x: Float, fT: Float, fS: Float, fB: Float) {
        val wC = LETTER_WIDTHS[3]
        bar(x, 0f, wC, STROKE, fT, RTL)                        // barra superior: dir → esq
        bar(x, 0f, STROKE, 1f, fS, TTB)                        // haste desce
        bar(x, 1f - STROKE, wC, STROKE, fB, LTR)               // barra inferior: esq → dir
    }

    fun i(x: Float, f: Float) {
        bar(x, 0f, LETTER_WIDTHS[4], 1f, f, BTT)               // haste cresce de baixo para cima
    }

    var cx = 0f
    val xs = FloatArray(LETTER_WIDTHS.size)
    for (k in LETTER_WIDTHS.indices) {
        xs[k] = cx
        cx += LETTER_WIDTHS[k] + LETTER_GAP
    }

    // N inicial: já completo, desliza junto com o conjunto.
    n(xs[0], 1f, 1f, 1f)
    // E: barra inferior, haste, barra superior e barra média.
    e(xs[1], prog(0f, 170f), prog(140f, 300f), prog(280f, 410f), prog(360f, 500f))
    // T: barra superior e haste.
    tee(xs[2], prog(270f, 500f), prog(460f, 720f))
    // C: barra superior, haste e barra inferior.
    c(xs[3], prog(520f, 720f), prog(700f, 880f), prog(860f, 1010f))
    // I: haste.
    i(xs[4], prog(900f, 1120f))
    // N: haste esquerda sobe, diagonal e haste direita descem.
    n(xs[5], prog(1010f, 1150f), prog(1160f, 1320f), prog(1120f, 1320f))
    // E final.
    e(xs[6], prog(1160f, 1280f), prog(1260f, 1360f), prog(1340f, 1440f), prog(1400f, 1500f))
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
