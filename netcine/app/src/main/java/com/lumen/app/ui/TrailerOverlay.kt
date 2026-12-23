package com.lumen.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.BuildConfig
import java.util.Locale

/**
 * Controles do trailer ao tocar no vídeo: escurece o vídeo de leve e mostra o botão
 * central de pausar/continuar, o som, a barra de progresso arrastável e o tempo
 * atual no canto direito (ex.: 00:30). Sem toque, some sozinho enquanto o vídeo toca.
 */
@Composable
fun TrailerOverlay(
    controller: TrailerController,
    paused: Boolean,
    controlsShown: Boolean,
    soundOn: Boolean,
    onTap: () -> Unit,
    onTogglePause: () -> Unit,
    onToggleSound: () -> Unit,
    onSeek: (Long) -> Unit,
    onInteract: () -> Unit,
    onPlayFocusChanged: (Boolean) -> Unit = {},
    /** Capa à mostra (fora de foco ou antes de iniciar): o botão com anel aparece sobre ela. */
    cover: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val tap by rememberUpdatedState(onTap)
    var scrubMs by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(controlsShown) { if (!controlsShown) scrubMs = null }

    // O toque de fundo fica na raiz (pai dos botões): os controles consomem o
    // próprio toque, então tocar em pausar/continuar nunca esconde os controles.
    Box(
        modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures { tap() }
        },
    ) {
        AnimatedVisibility(
            visible = controlsShown,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize(),
        ) {
            // A posição do trailer muda 10 vezes por segundo e é lida só onde aparece
            // (barra e relógio): os controles não recompoem o overlay inteiro a cada passo.
            val duration = controller.durationMs
            // Escurecida leve só sobre o trailer para os controles se destacarem.
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.34f))) {
                // Com os controles à mostra (tocando ou pausado na mão em foco), o
                // botão central é o de sempre: só o ícone branco de pausar/continuar,
                // sem anel. Sobre a capa quem aparece é o botão com anel (abaixo).
                if (!cover) {
                    Box(
                        Modifier.align(Alignment.Center)
                            .size(if (BuildConfig.TV) 96.dp else 76.dp)
                            .clip(CircleShape)
                            .tvFocusRing(CircleShape)
                            .playAction(onTogglePause, onPlayFocusChanged),
                        contentAlignment = Alignment.Center,
                    ) {
                        LIcon(
                            if (paused) "play" else "pause",
                            Color.White,
                            if (BuildConfig.TV) 60.dp else 42.dp,
                        )
                    }
                }

                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .padding(horizontal = if (BuildConfig.TV) 26.dp else 16.dp)
                        .padding(bottom = if (BuildConfig.TV) 16.dp else 8.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).tvFocusRing(CircleShape)
                                .tapAction(onToggleSound),
                            contentAlignment = Alignment.Center,
                        ) {
                            LIcon(if (soundOn) "volume" else "mute", Color.White, if (BuildConfig.TV) 26.dp else 22.dp, stroke = 1.8f)
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TrailerSeekBar(
                            fraction = {
                                val ms = scrubMs ?: controller.positionMs
                                if (duration > 0L) (ms.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
                            },
                            enabled = duration > 0L,
                            onStart = { f ->
                                if (duration > 0L) scrubMs = (f * duration).toLong()
                                onInteract()
                            },
                            onMove = { f ->
                                if (duration > 0L) scrubMs = (f * duration).toLong()
                                onInteract()
                            },
                            onEnd = { f ->
                                val target = if (duration > 0L) (f * duration).toLong() else 0L
                                scrubMs = null
                                if (duration > 0L) onSeek(target)
                                onInteract()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        TrailerClock(
                            controller = controller,
                            scrubMs = { scrubMs },
                            modifier = Modifier.width(if (BuildConfig.TV) 54.dp else 44.dp).padding(start = 8.dp),
                        )
                    }
                }
            }
        }

        // Capa à mostra (fora de foco ao rolar ou com a prévia automática desligada
        // antes de iniciar): o botão central com anel fica sempre presente sobre a
        // capa, sem sumir com os controles. Pausado na mão em foco o anel NÃO entra:
        // fica o frame parado do trailer e, com os controles abertos, o botão normal.
        if (cover) {
            Box(
                Modifier.align(Alignment.Center)
                    .size(if (BuildConfig.TV) 84.dp else 62.dp)
                    .clip(CircleShape)
                    .tvFocusRing(CircleShape)
                    .playAction(onTogglePause, onPlayFocusChanged),
                contentAlignment = Alignment.Center,
            ) {
                PlayCircle(
                    size = if (BuildConfig.TV) 76.dp else 58.dp,
                    ring = Color.White.copy(alpha = 0.84f),
                    ringWidth = if (BuildConfig.TV) 2.2.dp else 1.8.dp,
                    fill = 0.16f,
                    fillColor = Color.Black,
                    icon = "play",
                    iconScale = 0.48f,
                )
            }
        }
    }
}

@Composable
private fun Modifier.tapAction(onClick: () -> Unit): Modifier {
    val cur by rememberUpdatedState(onClick)
    return if (BuildConfig.TV) {
        // Na TV o botão de som responde ao toque/toque aéreo sem entrar na
        // navegação do controle remoto (o play é o único foco do trailer).
        this.pointerInput(Unit) { detectTapGestures { cur() } }
    } else {
        this.clickable { cur() }
    }
}

@Composable
private fun Modifier.playAction(onClick: () -> Unit, onFocus: (Boolean) -> Unit): Modifier {
    val cur by rememberUpdatedState(onClick)
    val focus by rememberUpdatedState(onFocus)
    return if (BuildConfig.TV) {
        // Na TV o play também é acionado pelo OK do controle remoto. A indicação
        // padrão fica desligada para não duplicar a borda desenhada por tvFocusRing.
        this
            .onFocusChanged { focus(it.isFocused) }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { cur() }
    } else {
        this.clickable { cur() }
    }
}

/** Relógio do trailer: única parte que recompoe a cada atualização de posição. */
@Composable
private fun TrailerClock(
    controller: TrailerController,
    scrubMs: () -> Long?,
    modifier: Modifier = Modifier,
) {
    Text(
        text = trailerClock(scrubMs() ?: controller.positionMs),
        color = Color.White,
        fontSize = if (BuildConfig.TV) 16.sp else 14.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        softWrap = false,
        textAlign = TextAlign.End,
        modifier = modifier,
    )
}

@Composable
private fun TrailerSeekBar(
    fraction: () -> Float,
    enabled: Boolean,
    onStart: (Float) -> Unit,
    onMove: (Float) -> Unit,
    onEnd: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val start by rememberUpdatedState(onStart)
    val move by rememberUpdatedState(onMove)
    val end by rememberUpdatedState(onEnd)
    Canvas(
        modifier.height(44.dp).pointerInput(enabled) {
            if (!enabled) return@pointerInput
            val pad = 10.dp.toPx()
            fun frac(x: Float): Float {
                val avail = (size.width - 2 * pad).coerceAtLeast(1f)
                return ((x - pad) / avail).coerceIn(0f, 1f)
            }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var last = frac(down.position.x)
                start(last)
                down.consume()
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) {
                        c.consume()
                        break
                    }
                    last = frac(c.position.x)
                    move(last)
                    c.consume()
                }
                end(last)
            }
        },
    ) {
        val f = fraction().coerceIn(0f, 1f)
        val pad = 10.dp.toPx()
        val w = (size.width - 2 * pad).coerceAtLeast(1f)
        val y = size.height / 2f
        val th = 3.dp.toPx()
        drawLine(Color.White.copy(alpha = 0.38f), Offset(pad, y), Offset(pad + w, y), strokeWidth = th, cap = StrokeCap.Round)
        if (f > 0f) drawLine(Gold, Offset(pad, y), Offset(pad + w * f, y), strokeWidth = th, cap = StrokeCap.Round)
        drawCircle(Gold, 8.5.dp.toPx(), Offset(pad + w * f, y))
    }
}

private fun trailerClock(ms: Long): String {
    val s = (ms / 1000L).coerceAtLeast(0L)
    val h = s / 3600L
    val m = (s % 3600L) / 60L
    val r = s % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, r)
    else String.format(Locale.US, "%02d:%02d", m, r)
}
