package com.lumen.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.lumen.app.AppViewModel
import com.lumen.app.BuildConfig
import com.lumen.app.TrailerClip
import com.lumen.app.TrailerSound
import com.lumen.app.TrailerSources
import com.lumen.app.genrePt
import com.lumen.app.typeLabelSingular
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Feed vertical de destaques, um por tela: o trailer toca sozinho quando o título aparece. */
@Composable
fun ClipsScreen(vm: AppViewModel) {
    val u = vm.user ?: return
    // O feed curado só é montado quando esta aba abre (a Home não espera por trailers).
    LaunchedEffect(Unit) { vm.ensureClipFeed() }
    // Sem teto fixo: o feed cresce conforme os trailers são confirmados e a
    // paginação acompanha a lista inteira (o próximo clipe já vem pré-aquecido).
    val picks = remember(vm.clipFeed) {
        vm.clipFeed.filter { it.poster != null || it.background != null }
    }
    val loading = vm.homeLoading || vm.clipsLoading
    val retryFocus = remember { FocusRequester() }

    if (picks.isEmpty()) {
        if (BuildConfig.TV) {
            LaunchedEffect(loading) {
                if (!loading) {
                    delay(120)
                    runCatching { retryFocus.requestFocus() }
                }
            }
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (loading) {
                CircularProgressIndicator(color = Gold)
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Não consegui carregar os destaques agora.", color = Muted)
                    Text(
                        "Tentar de novo",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .then(if (BuildConfig.TV) Modifier.focusRequester(retryFocus) else Modifier)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xFF2B2B2B))
                            .bounceClick { vm.retryClips() }
                            .padding(horizontal = 20.dp, vertical = 11.dp),
                    )
                }
            }
        }
        return
    }
    val state = rememberPagerState(pageCount = { picks.size })
    val scope = rememberCoroutineScope()
    val listFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val shareFocus = remember { FocusRequester() }
    val posterFocus = remember { FocusRequester() }
    val soundFocus = remember { FocusRequester() }
    var focusedAction by remember { mutableStateOf(if (BuildConfig.TV) "play" else "sound") }
    // Com o player nativo não há regra de autoplay: na sessão o som acompanha o
    // estado dos trailers (ligado continua ligado ao trocar de título), mas volta
    // desligado quando o app é aberto de novo.
    val sound = TrailerSound.enabled
    var appOn by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { appOn = false }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { appOn = true }
    val covered = vm.detail != null || (vm.playing != null || vm.playerOpening) || !appOn
    if (BuildConfig.TV) {
        // Abre com "Assistir" em foco e devolve o foco ao fechar detalhes ou o player.
        LaunchedEffect(covered) {
            if (!covered) {
                delay(100)
                focusedAction = "play"
                runCatching { playFocus.requestFocus() }
            }
        }
    }

    // Pré-carrega só a página atual e as duas seguintes (rodada curta, em segundo
    // plano). A chave usa os ids dessa janela: quando o feed cresce no fim, o
    // efeito não reinicia nem cancela o trabalho que já está em andamento.
    val preloadItems = remember(picks, state.currentPage) {
        (state.currentPage..state.currentPage + 3).mapNotNull { picks.getOrNull(it) }
    }
    val preloadKey = preloadItems.joinToString("|") { it.id }
    LaunchedEffect(preloadKey) {
        vm.preloadClips(preloadItems)
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).then(
            if (BuildConfig.TV) Modifier.onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || covered) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionUp -> {
                        if (ev.nativeKeyEvent.repeatCount == 0 && state.currentPage > 0) {
                            scope.launch { state.animateScrollToPage(state.currentPage - 1) }
                        }
                        true
                    }
                    Key.DirectionDown -> {
                        if (ev.nativeKeyEvent.repeatCount == 0 && state.currentPage < picks.lastIndex) {
                            scope.launch { state.animateScrollToPage(state.currentPage + 1) }
                        }
                        true
                    }
                    Key.DirectionLeft, Key.DirectionRight -> {
                        if (ev.nativeKeyEvent.repeatCount == 0) {
                            val order = listOf("sound", "list", "share", "play", "poster")
                            val cur = order.indexOf(focusedAction).coerceAtLeast(0)
                            val step = if (ev.key == Key.DirectionLeft) -1 else 1
                            val next = order[(cur + step + order.size) % order.size]
                            focusedAction = next
                            runCatching {
                                when (next) {
                                    "sound" -> soundFocus.requestFocus()
                                    "list" -> listFocus.requestFocus()
                                    "share" -> shareFocus.requestFocus()
                                    "play" -> playFocus.requestFocus()
                                    else -> posterFocus.requestFocus()
                                }
                            }
                        }
                        true
                    }
                    else -> false
                }
            } else Modifier,
        ),
    ) {
        VerticalPager(
            state = state,
            modifier = Modifier.fillMaxSize(),
            // Mantém composta a página vizinha (como na 1.1.8): o player do
            // próximo clipe já entra preparado no swipe, sem congelar a tela.
            beyondViewportPageCount = 1,
            key = { picks.getOrNull(it)?.id ?: it },
        ) { page ->
            val m = picks.getOrNull(page) ?: return@VerticalPager
            val current = page == state.currentPage
            val near = abs(page - state.currentPage) <= 1
            var userPaused by remember(m.id) { mutableStateOf(false) }
            // A página atual já nasce ativa durante o gesto (padrão da 1.1.8):
            // o próximo player está preparado e assume sem esperar o swipe assentar.
            val active = current && !covered && !userPaused && vm.autoPreview
            val clip = vm.trailerClip(m)
            val ctl = remember(m.id) { TrailerController() }
            var shown by remember(m.id, clip?.id) { mutableStateOf(false) }
            val cover by animateFloatAsState(if (shown) 0f else 1f, tween(Motion.FadeInMs, easing = Motion.Decel), label = "cover")
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                // Vídeo em tela cheia (cortando as sobras) e capa com zoom lento
                // enquanto o endereço do trailer ainda é resolvido.
                Box(
                    Modifier.fillMaxSize().pointerInput(m.id) {
                        detectTapGestures(onTap = { userPaused = !userPaused })
                    },
                ) {
                    if (clip == null || cover > 0.01f) {
                        Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (clip == null) 1f else cover }) {
                            MovingCover(
                                m.poster ?: m.background, vm.title(m), m.id, Modifier.fillMaxSize(),
                                animate = current && !covered,
                            )
                        }
                    }
                    if (clip != null && near) {
                        TrailerPlayer(
                            clip = clip, sound = sound, playing = active,
                            controller = ctl,
                            audioLang = vm.preferredAudioLang(),
                            zoom = true,
                            onShown = { shown = true },
                            onFailed = { vm.trailerFailed(m, clip) },
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (current && !covered) LaunchedEffect(m.id) { vm.trailerSeen(m) }
                    }
                    if (clip == null && current && vm.trailerPending(m)) {
                        CircularProgressIndicator(
                            color = Color.White.copy(alpha = 0.8f),
                            strokeWidth = 2.dp,
                            modifier = Modifier.align(Alignment.Center).size(28.dp),
                        )
                    }
                    // Clipe pausado: escurece de leve o quadro e mostra o triângulo de
                    // play branco, sem consumir o toque que retoma a reprodução.
                    if (userPaused && current && !covered) {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.12f)))
                            LIcon(
                                "play",
                                Color.White,
                                56.dp,
                                stroke = 2f,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .offset(x = (-5).dp, y = maxHeight * 0.40f - 28.dp),
                            )
                        }
                    }
                }
                // Leve escurecida nas bordas para os textos ficarem legíveis sem
                // esconder o vídeo.
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.18f),
                            0.35f to Color.Transparent,
                            0.62f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.78f),
                        ),
                    ),
                )
                // Sem trailer para este título: passa sozinho para o próximo, sem parar a pessoa numa tela vazia.
                if (current && clip == null && !vm.trailerPending(m)) {
                    // Reage só quando passa a existir um próximo clipe (não a cada
                    // item novo publicado no fim do feed).
                    val hasNext = page + 1 < picks.size
                    LaunchedEffect(m.id, hasNext) {
                        delay(1_500)
                        if (state.currentPage == page && page + 1 < state.pageCount) {
                            state.animateScrollToPage(page + 1)
                        }
                    }
                }
                // Bloco de informações no canto inferior esquerdo: título, gêneros,
                // sinopse em uma linha e barra de progresso arrastável.
                Column(
                    Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(start = 17.dp, end = 111.dp, bottom = 82.dp),
                ) {
                    var descExpanded by remember(m.id) { mutableStateOf(false) }
                    var descOverflow by remember(m.id) { mutableStateOf(false) }
                    val synopsis = vm.synopsis(m)
                    fun toggleDesc() {
                        if (synopsis.isNotBlank() && (descExpanded || descOverflow)) descExpanded = !descExpanded
                    }
                    Text(
                        vm.title(m),
                        color = Color.White,
                        fontSize = 21.sp,
                        lineHeight = 25.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.quietClick { vm.openDetail(m) },
                    )
                    val genreLine = (m.genres.take(3).map { genrePt(it) } + typeLabelSingular(m.type)).joinToString(" • ")
                    Text(
                        genreLine,
                        color = Color.White,
                        fontSize = 13.5.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp).quietClick(
                            enabled = synopsis.isNotBlank() && (descExpanded || descOverflow),
                        ) { toggleDesc() },
                    )
                    if (synopsis.isNotBlank()) {
                        ClipsSynopsis(
                            text = synopsis,
                            expanded = descExpanded,
                            overflow = descOverflow,
                            onToggle = { toggleDesc() },
                            onOverflow = { descOverflow = it },
                            modifier = Modifier.padding(top = 7.dp),
                        )
                    }
                    if (current && clip == null && !vm.trailerPending(m)) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 6.dp)) {
                            Text("Sem trailer disponível para este título.", color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
                            Text(
                                "Tentar de novo",
                                color = Color.White.copy(alpha = 0.9f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.bounceClick { vm.retryTrailer(m) },
                            )
                        }
                    }
                    Box(Modifier.padding(top = 10.dp)) {
                        ClipsProgressRow(ctl, m.id, clip)
                    }
                }
                // Bloco da capa redonda + título condensado, logo acima da barra.
                Column(
                    Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 16.dp, bottom = 107.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(84.dp)
                            .then(
                                if (BuildConfig.TV) Modifier
                                    .focusRequester(posterFocus)
                                    .onFocusChanged { if (it.isFocused) focusedAction = "poster" }
                                else Modifier,
                            )
                            .clip(CircleShape)
                            .border(1.5.dp, Color.White.copy(alpha = 0.42f), CircleShape)
                            .quietClick { vm.openDetail(m) },
                    ) {
                        Cover(
                            m.poster ?: m.background, vm.title(m), Modifier.fillMaxSize(),
                            id = m.id, kind = "poster",
                            plainDark = com.lumen.app.Artwork.isLive(m.id),
                        )
                    }
                    Text(
                        vm.title(m).uppercase(Locale("pt", "BR")).replace(" ", "."),
                        color = Color.White,
                        fontSize = 12.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .padding(top = 3.dp)
                            .graphicsLayer { scaleX = 0.82f }
                            .quietClick { vm.openDetail(m) },
                    )
                }
            }
        }
        // Botões fixos do clipe atual: ficam fora do paginador para o foco não se perder ao trocar de vídeo.
        val currentPick = picks.getOrNull(state.currentPage)
        if (currentPick != null) {
            val inList = vm.inList(currentPick)
            Column(
                Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 32.dp, bottom = 214.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GlassCircleButton(
                    icon = if (sound) "volume" else "mute",
                    focus = if (BuildConfig.TV) soundFocus else null,
                    onFocused = { focusedAction = "sound" },
                ) { TrailerSound.toggle() }
                GlassCircleButton(
                    icon = if (inList) "check" else "plus",
                    focus = if (BuildConfig.TV) listFocus else null,
                    onFocused = { focusedAction = "list" },
                ) { vm.toggleList(currentPick) }
                GlassCircleButton(
                    icon = "share",
                    focus = if (BuildConfig.TV) shareFocus else null,
                    onFocused = { focusedAction = "share" },
                ) { vm.share(currentPick) }
                if (BuildConfig.TV) {
                    GlassCircleButton(
                        icon = "play",
                        focus = playFocus,
                        onFocused = { focusedAction = "play" },
                    ) { vm.quickPlay(currentPick) }
                }
            }
        }
    }
}

/** Clique sem ondulação, para textos sobre o vídeo não piscarem ao tocar. */
@Composable
private fun Modifier.quietClick(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
}

/** Botão circular de vidro escuro, com aro claro e brilho suave no topo. */
@Composable
private fun GlassCircleButton(
    icon: String,
    focus: FocusRequester? = null,
    onFocused: () -> Unit = {},
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(52.dp)
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    listOf(Color(0x663A3A3A), Color(0x66191919)),
                ),
            )
            .border(
                1.dp,
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.06f))),
                CircleShape,
            )
            .bounceClick(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        LIcon(icon, Color.White, 26.dp)
    }
}

/**
 * Linha da barra de progresso: trilha arrastável + tempo do clipe. Enquanto a
 * pessoa arrasta, aparece acima do indicador uma prévia com o quadro exato
 * daquele instante (folha de miniaturas do provedor) e o tempo correspondente.
 */
@Composable
private fun ClipsProgressRow(ctl: TrailerController, resetKey: Any?, clip: TrailerClip?) {
    var scrub by remember(resetKey) { mutableStateOf<Float?>(null) }
    val duration = ctl.durationMs
    val preview = if (clip != null) TrailerSources.cached(clip.id)?.preview else null
    var sheet by remember(preview?.url) { mutableStateOf<Bitmap?>(null) }
    val scrubFrac = scrub
    val showPreview = scrubFrac != null
    // A folha de miniaturas só é baixada quando a barra é realmente arrastada:
    // páginas que talvez nem sejam tocadas não gastam rede/decodificação à toa.
    LaunchedEffect(preview?.url, showPreview) {
        if (showPreview && preview != null && sheet == null) {
            sheet = TrailerSources.loadFilmstrip(preview)
        }
    }
    val totalDur = if (duration > 0L) duration else preview?.durationMs ?: 0L
    // Só o segundo exibido recompõe o texto; a barra acompanha a posição na
    // fase de desenho (sem recompor a linha a cada atualização de 100 ms).
    val positionSec by remember(ctl) { derivedStateOf { (ctl.positionMs / 1000L).coerceAtLeast(0L) } }
    val shownSec = if (scrubFrac != null && totalDur > 0L) {
        (scrubFrac * totalDur).toLong() / 1000L
    } else {
        positionSec
    }
    val time = "%d:%02d".format(shownSec / 60L, shownSec % 60L)
    val track = Color(0xFF4D4D4D)
    val previewDur = if (totalDur > 0L) totalDur else (preview?.durationMs ?: 1L)
    val previewMs = if (scrubFrac != null && totalDur > 0L) (scrubFrac * totalDur).toLong() else 0L
    val frameIdx = ((previewMs.toFloat() / previewDur.toFloat().coerceAtLeast(1f)) * 100f)
        .toInt().coerceIn(0, 99)
    val frame = remember(sheet, frameIdx, showPreview) {
        if (showPreview && sheet != null) TrailerSources.frameOf(sheet, frameIdx) else null
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(44.dp)) {
        val timeW = 46.dp
        val canvasW = (maxWidth - timeW).coerceAtLeast(1.dp)
        val thumbPad = 4.dp
        val trackW = (canvasW - thumbPad * 2).coerceAtLeast(1.dp)
        val thumbX = scrubFrac?.let { thumbPad + trackW * it }
        Row(
            Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(duration, resetKey) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (duration <= 0L) return@awaitEachGesture
                            var f = (down.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            scrub = f
                            down.consume()
                            drag(down.id) { change ->
                                f = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                scrub = f
                                change.consume()
                            }
                            scrub = null
                            ctl.seekTo((f * duration).toLong())
                        }
                    },
            ) {
                val frac = scrubFrac ?: if (totalDur > 0L) {
                    (ctl.positionMs.toFloat() / totalDur.toFloat()).coerceIn(0f, 1f)
                } else 0f
                val cy = size.height / 2f
                val lineW = 3.dp.toPx()
                val pad = 4.dp.toPx()
                val w = (size.width - pad * 2f).coerceAtLeast(1f)
                val x0 = pad
                val x = x0 + w * frac
                drawLine(track, Offset(x0, cy), Offset(x0 + w, cy), strokeWidth = lineW, cap = StrokeCap.Round)
                if (frac > 0f) {
                    drawLine(Color.White, Offset(x0, cy), Offset(x, cy), strokeWidth = lineW, cap = StrokeCap.Round)
                }
                drawCircle(Color.White, radius = 3.6.dp.toPx(), center = Offset(x, cy))
            }
            Text(
                time,
                color = Color(0xFF909090),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                textAlign = TextAlign.End,
                modifier = Modifier.width(timeW).padding(start = 8.dp),
            )
        }
        if (scrubFrac != null && thumbX != null) {
            val popupW = 132.dp
            val left = (thumbX - popupW / 2).coerceIn(0.dp, (maxWidth - popupW).coerceAtLeast(0.dp))
            Column(
                Modifier.align(Alignment.TopStart).offset(x = left, y = (-100).dp).width(popupW),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    time,
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xE6000000))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
                if (frame != null) {
                    Image(
                        bitmap = frame.asImageBitmap(),
                        contentDescription = "Prévia em $time",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .width(128.dp)
                            .height(72.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(6.dp)),
                    )
                }
            }
        }
    }
}

/**
 * Sinopse curta dos Clipes: recolhida em uma linha com "… mais" no fim; tocar
 * no texto, em "mais" ou na linha de gêneros expande tudo com uma transição
 * suave, e tocar de novo recolhe.
 */
@Composable
private fun ClipsSynopsis(
    text: String,
    expanded: Boolean,
    overflow: Boolean,
    onToggle: () -> Unit,
    onOverflow: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedContent(
        targetState = expanded,
        transitionSpec = {
            (fadeIn(tween(220)) + slideInVertically(tween(280)) { it / 5 }) togetherWith
                (fadeOut(tween(140)) + slideOutVertically(tween(200)) { -it / 7 })
        },
        label = "clipsSynopsis",
        modifier = modifier.fillMaxWidth().clipToBounds(),
    ) { open ->
        if (open) {
            Column(
                Modifier.fillMaxWidth().quietClick { onToggle() },
            ) {
                Text(
                    text,
                    color = Color.White,
                    fontSize = 15.5.sp,
                    lineHeight = 21.sp,
                )
                Text(
                    "menos",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.End).padding(top = 2.dp),
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth().quietClick(enabled = overflow) { onToggle() },
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text,
                    color = Color.White,
                    fontSize = 15.5.sp,
                    lineHeight = 21.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { onOverflow(it.hasVisualOverflow) },
                    modifier = Modifier.weight(1f),
                )
                if (overflow) {
                    Text(
                        "… mais",
                        color = Color.White,
                        fontSize = 15.5.sp,
                        lineHeight = 21.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 3.dp),
                    )
                }
            }
        }
    }
}

/** Capa com um zoom lento e contínuo, para a tela nunca ficar parada enquanto o trailer carrega. */
@Composable
private fun MovingCover(url: String?, name: String, id: String, modifier: Modifier, animate: Boolean) {
    if (animate) {
        val t = rememberInfiniteTransition(label = "kenburns")
        val scale by t.animateFloat(
            initialValue = 1f, targetValue = 1.1f,
            animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Reverse),
            label = "scale",
        )
        Box(modifier.graphicsLayer { scaleX = scale; scaleY = scale }) {
            Cover(
                url, name, Modifier.fillMaxSize(),
                id = id, kind = "background", fit = com.lumen.app.Artwork.isLive(id),
                plainDark = com.lumen.app.Artwork.isLive(id),
            )
        }
    } else {
        Box(modifier) {
            Cover(
                url, name, Modifier.fillMaxSize(),
                id = id, kind = "background", fit = com.lumen.app.Artwork.isLive(id),
                plainDark = com.lumen.app.Artwork.isLive(id),
            )
        }
    }
}
