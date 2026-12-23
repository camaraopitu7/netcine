package com.lumen.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.core.animateFloatAsState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import kotlin.math.abs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.BuildConfig
import com.lumen.app.Recs
import com.lumen.app.Synopsis
import com.lumen.app.TrailerSound
import com.lumen.app.TrailerSources
import com.lumen.app.genrePt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Feed vertical de destaques, um por tela: o trailer toca sozinho quando o título aparece. */
@Composable
fun ClipsScreen(vm: AppViewModel) {
    val u = vm.user ?: return
    val picks = remember(vm.clipFeed) {
        vm.clipFeed.filter { it.poster != null || it.background != null }.take(30)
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
    val infoFocus = remember { FocusRequester() }
    val soundFocus = remember { FocusRequester() }
    var focusedAction by remember { mutableStateOf("play") }
    // Com o player nativo não há regra de autoplay: na sessão o som acompanha o
    // estado dos trailers (ligado continua ligado ao trocar de título), mas volta
    // desligado quando o app é aberto de novo.
    val sound = TrailerSound.enabled
    var appOn by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { appOn = false }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { appOn = true }
    val covered = vm.detail != null || vm.playing != null || !appOn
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

    // Busca os trailers do título atual e dos próximos em paralelo e já resolve o
    // endereço do vídeo, para o próximo clipe começar sem espera.
    LaunchedEffect(state.currentPage, picks) {
        coroutineScope {
            for (i in state.currentPage..state.currentPage + 5) {
                val m = picks.getOrNull(i) ?: continue
                launch {
                    runCatching { vm.loadTrailer(m) }
                    vm.trailerClip(m)?.let { clip -> runCatching { TrailerSources.resolve(clip) } }
                }
            }
        }
    }

    Box(
        Modifier.fillMaxSize().then(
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
                            val order = listOf("list", "play", "info", "sound")
                            val cur = order.indexOf(focusedAction).coerceAtLeast(0)
                            val step = if (ev.key == Key.DirectionLeft) -1 else 1
                            val next = order[(cur + step + order.size) % order.size]
                            focusedAction = next
                            runCatching {
                                when (next) {
                                    "list" -> listFocus.requestFocus()
                                    "play" -> playFocus.requestFocus()
                                    "info" -> infoFocus.requestFocus()
                                    else -> soundFocus.requestFocus()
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
            beyondViewportPageCount = 1,
            key = { picks.getOrNull(it)?.id ?: it },
        ) { page ->
            val m = picks.getOrNull(page) ?: return@VerticalPager
            val current = page == state.currentPage
            val near = abs(page - state.currentPage) <= 1
            var userPaused by remember(m.id) { mutableStateOf(false) }
            val active = current && !covered && !userPaused
            val clip = vm.trailerClip(m)
            var shown by remember(m.id, clip?.id) { mutableStateOf(false) }
            val cover by animateFloatAsState(if (shown) 0f else 1f, tween(260), label = "cover")
            Box(
                Modifier.fillMaxSize().pointerInput(m.id) {
                    detectTapGestures(onTap = { userPaused = !userPaused })
                },
            ) {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (clip == null) 1f else cover }) {
                    MovingCover(m.poster ?: m.background, vm.title(m), m.id, Modifier.fillMaxSize())
                }
                // Enquanto o trailer é procurado/resolvido, mostra que algo está
                // acontecendo em vez de deixar a capa parada sem nenhum sinal.
                if (clip == null && current && vm.trailerPending(m)) {
                    CircularProgressIndicator(
                        color = Color.White.copy(alpha = 0.8f),
                        strokeWidth = 2.dp,
                        modifier = Modifier.align(Alignment.Center).size(28.dp),
                    )
                }
                if (clip != null && near) {
                    TrailerPlayer(
                        clip = clip, sound = sound, playing = active,
                        onShown = { shown = true },
                        onFailed = { vm.trailerFailed(m, clip) },
                        modifier = Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(16f / 9f),
                    )
                    if (current && !covered) LaunchedEffect(m.id) { vm.trailerSeen(m) }
                }
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.35f), 0.4f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.9f)),
                    ),
                )
                if (userPaused && current) {
                    Box(Modifier.align(Alignment.Center).size(72.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                        LIcon("play", Color.White, 40.dp)
                    }
                }
                // Sem trailer para este título: passa sozinho para o próximo, sem parar a pessoa numa tela vazia.
                if (current && clip == null && !vm.trailerPending(m)) {
                    LaunchedEffect(m.id) {
                        delay(1_500)
                        if (state.currentPage == page && page + 1 < picks.size) state.animateScrollToPage(page + 1)
                    }
                }
                Column(
                    Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(start = 16.dp, end = 90.dp, bottom = 120.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        vm.title(m),
                        fontSize = if (com.lumen.app.BuildConfig.TV) 38.sp else 28.sp,
                        lineHeight = if (com.lumen.app.BuildConfig.TV) 42.sp else 32.sp,
                        fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.quietClick { vm.openDetail(m) },
                    )
                    if (m.genres.isNotEmpty()) Text(m.genres.take(3).joinToString(" • ") { genrePt(it) }, color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
                    vm.pt(Synopsis.short(m.description))?.let { ExpandableSynopsis(it, m.id) }
                    if (current && clip == null && !vm.trailerPending(m)) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Sem trailer disponível para este título.", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                            Text(
                                "Tentar de novo",
                                color = Color.White.copy(alpha = 0.9f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.bounceClick { vm.retryTrailer(m) },
                            )
                        }
                    }
                }
            }
        }
        // Botões fixos do clipe atual: ficam fora do paginador para o foco não se perder ao trocar de vídeo.
        val currentPick = picks.getOrNull(state.currentPage)
        if (currentPick != null) {
            val inList = vm.inList(currentPick)
            Column(
                Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 14.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SideAction(
                    if (inList) "check" else "plus", "Lista",
                    focus = if (BuildConfig.TV) listFocus else null,
                    onFocused = { focusedAction = "list" },
                ) { vm.toggleList(currentPick) }
                SideAction(
                    "play", "Assistir",
                    focus = if (BuildConfig.TV) playFocus else null,
                    onFocused = { focusedAction = "play" },
                ) { vm.quickPlay(currentPick) }
                SideAction(
                    "info", "Detalhes",
                    focus = if (BuildConfig.TV) infoFocus else null,
                    onFocused = { focusedAction = "info" },
                ) { vm.openDetail(currentPick) }
            }
        }
        Box(
            Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(14.dp).size(40.dp)
                .then(if (BuildConfig.TV) Modifier.focusRequester(soundFocus).onFocusChanged { if (it.isFocused) focusedAction = "sound" } else Modifier)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.5f)).bounceClick { TrailerSound.toggle() },
            contentAlignment = Alignment.Center,
        ) { LIcon(if (sound) "volume" else "mute", Color.White, 22.dp) }
    }
}

/** Clique sem ondulação, para textos sobre o vídeo não piscarem ao tocar. */
@Composable
private fun Modifier.quietClick(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
}

/**
 * Sinopse curta dos Clipes: recolhida em 2 linhas com "... mais" no fim da
 * segunda linha; tocar no texto ou em "mais" expande tudo com animação suave,
 * e tocar de novo recolhe.
 */
@Composable
private fun ExpandableSynopsis(text: String, resetKey: Any?) {
    var expanded by remember(resetKey, text) { mutableStateOf(false) }
    var overflow by remember(resetKey, text) { mutableStateOf(false) }
    val body = Color.White.copy(alpha = 0.8f)
    Box(
        Modifier.fillMaxWidth()
            .clipToBounds()
            .animateContentSize(tween(280))
            .quietClick(enabled = expanded || overflow) { expanded = !expanded },
    ) {
        if (expanded) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text,
                    color = body,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                )
                Text(
                    "menos",
                    color = Color.White,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.End).padding(top = 2.dp),
                )
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Text(
                    text,
                    color = body,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { overflow = it.hasVisualOverflow },
                    modifier = Modifier.weight(1f),
                )
                if (overflow) {
                    Text(
                        "mais",
                        color = Color.White,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
        }
    }
}

/** Capa com um zoom lento e contínuo, para a tela nunca ficar parada enquanto o trailer carrega. */
@Composable
private fun MovingCover(url: String?, name: String, id: String, modifier: Modifier) {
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
}

@Composable
private fun SideAction(
    icon: String,
    label: String,
    focus: FocusRequester? = null,
    onFocused: () -> Unit = {},
    onClick: () -> Unit,
) {
    Column(
        Modifier
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .bounceClick(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LIcon(icon, Color.White, 28.dp)
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
    }
}
