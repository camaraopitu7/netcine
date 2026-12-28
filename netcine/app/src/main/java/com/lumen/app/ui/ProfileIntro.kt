package com.lumen.app.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lumen.app.BuildConfig
import kotlin.math.roundToInt
import kotlin.math.sin

private const val DIAG = 0.70710677f

/** De onde o avatar chega ao centro ao entrar no perfil, conforme a posição dele (1º a 5º). */
enum class ProfileOrigin(val dx: Float, val dy: Float) {
    Left(-1f, 0f),
    UpLeft(-DIAG, -DIAG),
    Top(0f, -1f),
    UpRight(DIAG, -DIAG),
    Right(1f, 0f),
}

/** 1º esquerda, 2º diagonal superior esquerda, 3º topo, 4º diagonal superior direita, 5º direita. */
fun profileOriginFor(index: Int): ProfileOrigin = when (index.coerceAtLeast(0)) {
    0 -> ProfileOrigin.Left
    1 -> ProfileOrigin.UpLeft
    2 -> ProfileOrigin.Top
    3 -> ProfileOrigin.UpRight
    else -> ProfileOrigin.Right
}

/** Posição (centro), escala e opacidade do avatar voador num instante da linha do tempo. */
data class ProfileFlight(val cx: Float, val cy: Float, val scale: Float, val alpha: Float)

/** Ponto (centro) e escala em que o avatar animado pousa sobre o avatar fixo da barra. */
data class ProfileDestination(val x: Float, val y: Float, val scale: Float)

/**
 * Destino do avatar no avatar fixo do app: no celular, o 4º item da barra inferior
 * (avatar de 27dp); na TV, o avatar do topo esquerdo (30dp, 79dp/39dp do canto).
 * As medidas acompanham [com.lumen.app.MainActivity] (nav bar) e [com.lumen.app.ui.TvTopBar]
 * para o avatar animado terminar exatamente sobre o avatar real, sem pulo no fim.
 */
fun profileDestinationFor(
    width: Float,
    height: Float,
    navBottom: Float,
    unit: Float,
    tv: Boolean,
): ProfileDestination = if (tv) {
    ProfileDestination(
        x = 79f * unit,
        y = 39f * unit,
        scale = 30f / ProfileIntroTimeline.AvatarDp,
    )
} else {
    ProfileDestination(
        // Largura útil = width - 40dp (16dp de cada lado + 4dp de cada lado da Row),
        // dividida em 4 itens iguais; centro do 4º item = 20dp + 3,5 * item.
        x = width * 0.875f - 15f * unit,
        // Altura da barra (62dp) + 8dp de margem; coluna (27 + 3 + 13dp) centrada em 52dp.
        y = height - navBottom - 47f * unit,
        scale = 27f / ProfileIntroTimeline.AvatarDp,
    )
}

/**
 * Linha do tempo única da entrada/troca de perfil. Um só progresso (0..1), avançado em
 * tempo linear, comanda avatar, fundo preto e revelação do app: tudo é função pura do
 * mesmo relógio, então nada sai de sincronia (e as fases têm curvas próprias).
 *
 * 1) entrada: avatar parte da borda indicada pela origem do perfil e cresce até o centro
 *    enquanto a tela vira preto puro;
 * 2) pausa curta no centro (o perfil é autenticado no fim dela);
 * 3) saída: avatar encolhe voando até o avatar da barra (celular embaixo, TV no topo)
 *    enquanto o preto some e o app aparece atrás.
 */
object ProfileIntroTimeline {
    const val EnterMs = 420
    const val HoldMs = 240
    const val ExitMs = 660
    const val CancelMs = 240
    const val TotalMs = EnterMs + HoldMs + ExitMs

    /** Frações do progresso total em que cada fase começa/termina. */
    const val EnterEnd = EnterMs / TotalMs.toFloat()
    const val ExitStart = (EnterMs + HoldMs) / TotalMs.toFloat()

    const val AvatarDp = 78f
    const val CenterAvatarDp = 176f
    const val MidScale = CenterAvatarDp / AvatarDp

    private val EnterEase = Motion.Push
    private val ExitEase = CubicBezierEasing(0.37f, 0f, 0.12f, 1f)
    private val ScrimInEase = Motion.Decel
    private val ScrimOutEase = Motion.Push

    /**
     * Ponto de partida do avatar, fora da tela na direção da origem. A distância é a
     * borda da tela naquela direção mais metade do avatar já no tamanho grande.
     */
    fun startPoint(
        centerX: Float, centerY: Float, width: Float, height: Float,
        basePx: Float, origin: ProfileOrigin,
    ): Pair<Float, Float> {
        val dx = origin.dx
        val dy = origin.dy
        val tx = when {
            dx > 0.001f -> (width - centerX) / dx
            dx < -0.001f -> centerX / -dx
            else -> Float.MAX_VALUE
        }
        val ty = when {
            dy > 0.001f -> (height - centerY) / dy
            dy < -0.001f -> centerY / -dy
            else -> Float.MAX_VALUE
        }
        val edge = minOf(tx, ty)
        val reach = edge + basePx * MidScale * 0.5f + basePx * 0.5f
        return (centerX + dx * reach) to (centerY + dy * reach)
    }

    fun flight(
        progress: Float,
        centerX: Float, centerY: Float, width: Float, height: Float,
        basePx: Float, origin: ProfileOrigin,
        destX: Float, destY: Float, destScale: Float,
    ): ProfileFlight {
        val t = progress.coerceIn(0f, 1f)
        return when {
            t < EnterEnd -> {
                val p = EnterEase.transform((t / EnterEnd).coerceIn(0f, 1f))
                val (sx, sy) = startPoint(centerX, centerY, width, height, basePx, origin)
                ProfileFlight(
                    cx = sx + (centerX - sx) * p,
                    cy = sy + (centerY - sy) * p,
                    scale = 1f + (MidScale - 1f) * p,
                    alpha = 1f,
                )
            }
            t < ExitStart -> {
                val v = ((t - EnterEnd) / (ExitStart - EnterEnd)).coerceIn(0f, 1f)
                // Respiração leve no centro para o avatar não parecer congelado.
                val breathe = 1f + 0.022f * sin(v * Math.PI).toFloat()
                ProfileFlight(centerX, centerY, MidScale * breathe, 1f)
            }
            else -> {
                val v = ((t - ExitStart) / (1f - ExitStart)).coerceIn(0f, 1f)
                val p = ExitEase.transform(v)
                val fade = (1f - ((v - 0.9f) / 0.1f).coerceIn(0f, 1f)).let { it * it * (3f - 2f * it) }
                ProfileFlight(
                    cx = centerX + (destX - centerX) * p,
                    cy = centerY + (destY - centerY) * p,
                    scale = MidScale + (destScale - MidScale) * p,
                    alpha = fade,
                )
            }
        }
    }

    /** Opacidade do fundo preto puro atrás do avatar (0..1). */
    fun scrim(progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        return when {
            t < EnterEnd -> ScrimInEase.transform((t / (EnterEnd * 0.62f)).coerceIn(0f, 1f))
            t < ExitStart -> 1f
            else -> {
                val v = ((t - ExitStart) / (1f - ExitStart)).coerceIn(0f, 1f)
                // Segura o preto para a folha/aba de origem terminar de sair; depois revela o app.
                val p = ((v - 0.17f) / (0.84f - 0.17f)).coerceIn(0f, 1f)
                1f - ScrimOutEase.transform(p)
            }
        }
    }
}

/** Pedido de entrada animada num perfil: [enter] roda no fim da pausa central. */
class ProfileIntroRequest internal constructor(
    internal val id: Long,
    val name: String,
    val index: Int,
    val enter: () -> Boolean,
    val onDone: () -> Unit,
    val onCancelled: () -> Unit,
)

/**
 * Controla a animação de entrada/troca de perfil compartilhada por todas as telas de
 * seleção. [progress] deve ser lido só em lambdas de desenho/posicionamento para a
 * animação não recompor a tela a cada quadro.
 */
class ProfileIntroController {
    var request by mutableStateOf<ProfileIntroRequest?>(null)
        internal set

    /** Verdadeiro depois que a entrada no perfil foi autorizada durante a animação. */
    var entered by mutableStateOf(false)
        internal set

    /** Progresso único (0..1) da linha do tempo; lido apenas na fase de desenho. */
    var progress by mutableFloatStateOf(0f)
        internal set

    internal var attached by mutableStateOf(false)
    private var seq = 0L

    /** True enquanto alguma entrada/troca animada está em curso. */
    val active: Boolean get() = request != null

    /**
     * Dispara a animação. Sem [ProfileIntroHost] montado (preview/teste), executa a
     * entrada na hora, para a tela nunca ficar presa esperando uma animação.
     */
    fun play(
        name: String,
        index: Int,
        enter: () -> Boolean,
        onDone: () -> Unit = {},
        onCancelled: () -> Unit = {},
    ) {
        if (request != null) {
            // Outra animação já está em curso: libera quem pediu para a tela não ficar presa.
            onCancelled()
            return
        }
        if (!attached) {
            val ok = runCatching(enter).getOrDefault(false)
            if (ok) onDone() else onCancelled()
            return
        }
        seq += 1
        progress = 0f
        entered = false
        request = ProfileIntroRequest(seq, name, index, enter, onDone, onCancelled)
    }
}

private val FallbackIntro = ProfileIntroController()

val LocalProfileIntro = staticCompositionLocalOf { FallbackIntro }

/**
 * Camada única (acima de todas as telas) que desenha o fundo preto puro e o avatar
 * voando na entrada/troca de perfil. Fica no topo da raiz do app; as telas de escolha
 * apenas chamam [ProfileIntroController.play].
 */
@Composable
fun ProfileIntroHost(controller: ProfileIntroController, modifier: Modifier = Modifier) {
    DisposableEffect(controller) {
        controller.attached = true
        onDispose { controller.attached = false }
    }
    val req = controller.request ?: return

    val density = LocalDensity.current
    val navBottom = WindowInsets.navigationBars.getBottom(density)
    val baseDp = ProfileIntroTimeline.AvatarDp.dp
    val basePx = with(density) { baseDp.toPx() }

    LaunchedEffect(req.id) {
        controller.progress = 0f
        controller.entered = false
        // Fases em tempo linear sobre o mesmo progresso; as curvas ficam na geometria.
        animate(
            0f, ProfileIntroTimeline.EnterEnd,
            animationSpec = tween(ProfileIntroTimeline.EnterMs, easing = LinearEasing),
        ) { v, _ ->
            controller.progress = v
        }
        animate(
            ProfileIntroTimeline.EnterEnd, ProfileIntroTimeline.ExitStart,
            animationSpec = tween(ProfileIntroTimeline.HoldMs, easing = LinearEasing),
        ) { v, _ ->
            controller.progress = v
        }
        val ok = runCatching { req.enter() }.getOrDefault(false)
        if (!ok) {
            // Recusou: volta a animação para o seletor em vez de deixar a tela preta.
            animate(
                controller.progress, 0f,
                animationSpec = tween(ProfileIntroTimeline.CancelMs, easing = Motion.Decel),
            ) { v, _ ->
                controller.progress = v
            }
            if (controller.request === req) {
                controller.request = null
                controller.entered = false
                controller.progress = 0f
            }
            req.onCancelled()
            return@LaunchedEffect
        }
        controller.entered = true
        animate(
            ProfileIntroTimeline.ExitStart, 1f,
            animationSpec = tween(ProfileIntroTimeline.ExitMs, easing = LinearEasing),
        ) { v, _ ->
            controller.progress = v
        }
        if (controller.request === req) {
            controller.request = null
            controller.entered = false
            controller.progress = 0f
        }
        req.onDone()
    }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            // Na TV, nenhuma tecla do controle remoto chega à tela de baixo enquanto o
            // avatar viaja (setas, OK e voltar ficam retidos na camada da animação).
            .then(if (BuildConfig.TV) Modifier.onPreviewKeyEvent { true } else Modifier)
            // Bloqueia toques na tela de baixo durante a animação.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { /* bloqueia o que está por baixo */ },
    ) {
        val wPx = with(density) { maxWidth.toPx() }
        val hPx = with(density) { maxHeight.toPx() }
        val centerX = wPx / 2f
        val centerY = if (BuildConfig.TV) hPx * 0.48f else hPx * 0.46f
        // Destino no avatar da barra: embaixo à direita no celular, topo à esquerda na TV.
        val unit = density.density
        val dest = remember(wPx, hPx, navBottom, unit) {
            profileDestinationFor(wPx, hPx, navBottom.toFloat(), unit, BuildConfig.TV)
        }
        val destX = dest.x
        val destY = dest.y
        val destScale = dest.scale
        val origin = remember(req.id, req.index) { profileOriginFor(req.index) }

        // Fundo preto puro atrás do avatar (lido só no desenho: nenhuma recomposição por quadro).
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    val a = ProfileIntroTimeline.scrim(controller.progress)
                    if (a > 0.001f) drawRect(Color.Black.copy(alpha = a))
                },
        )
        Box(
            Modifier
                .offset {
                    val f = ProfileIntroTimeline.flight(
                        controller.progress, centerX, centerY, wPx, hPx,
                        basePx, origin, destX, destY, destScale,
                    )
                    IntOffset((f.cx - basePx / 2f).roundToInt(), (f.cy - basePx / 2f).roundToInt())
                }
                .size(baseDp)
                .graphicsLayer {
                    val f = ProfileIntroTimeline.flight(
                        controller.progress, centerX, centerY, wPx, hPx,
                        basePx, origin, destX, destY, destScale,
                    )
                    scaleX = f.scale
                    scaleY = f.scale
                    alpha = f.alpha
                },
        ) { ProfileAvatar(req.name, baseDp) }
    }
}
