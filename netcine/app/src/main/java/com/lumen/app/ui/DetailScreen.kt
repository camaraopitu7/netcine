package com.lumen.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.border
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.Artwork
import com.lumen.app.BuildConfig
import com.lumen.app.DetailState
import com.lumen.app.Meta
import com.lumen.app.ProfilePrefs
import com.lumen.app.Recs
import com.lumen.app.Synopsis
import com.lumen.app.TrailerClip
import com.lumen.app.TrailerSound
import com.lumen.app.Video
import com.lumen.app.dedupeMetas
import com.lumen.app.genrePt
import com.lumen.app.runtimeShort

internal fun remainingLabel(posMs: Long, durMs: Long): String {
    val m = ((durMs - posMs) / 60000L).coerceAtLeast(1L)
    return if (m >= 60) {
        val h = m / 60
        val r = m % 60
        if (r == 0L) "${h}h" else "${h}h ${r}m"
    } else "${m}m"
}

/** Cinza neutro dos textos de apoio, como na referência (#B3B3B3). */
private val RefGray = Color(0xFFB3B3B3)
/** Cinza mais escuro de "3 temporadas" e do trilho da barra (#999999). */
private val RefSubtle = Color(0xFF999999)
/** Branco levemente suavizado dos títulos de seção e abas (#E5E5E5). */
private val RefNearWhite = Color(0xFFE5E5E5)
/** Fundo dos botões secundários (#242424). */
private val RefButton = Color(0xFF242424)

/**
 * Linha do andamento ("T2:E6 ...") igual à referência: barra fina longa à esquerda
 * (parte assistida em vermelho, restante em cinza) e o tempo em duas linhas,
 * alinhado à direita ("Tempo" / "restante: 51m").
 */
@Composable
private fun RemainingRow(frac: Float, label: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        ProgressLine(
            frac,
            Modifier.weight(1f),
            height = if (BuildConfig.TV) 3.dp else 2.dp,
            track = RefSubtle,
            color = Gold,
        )
        if (label.isNotBlank()) {
            // Cada linha é centralizada em relação à mais larga ("Tempo" em cima
            // de "restante: 51m"), como na referência.
            Column(
                Modifier.padding(start = if (BuildConfig.TV) 16.dp else 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                label.split('\n').forEach { line ->
                    Text(
                        line,
                        color = RefGray,
                        fontSize = if (BuildConfig.TV) 14.sp else 15.sp,
                        lineHeight = if (BuildConfig.TV) 18.sp else 19.sp,
                        fontWeight = FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/** Botão grande dos detalhes, igual à referência: branco (principal) ou cinza escuro. */
@Composable
private fun DetailButton(
    text: String,
    icon: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val fg = if (primary) Color.Black else Color.White
    Row(
        modifier.bounceClick(onClick = onClick).clip(RoundedCornerShape(3.dp))
            .background(if (primary) Color.White else RefButton)
            .padding(vertical = if (BuildConfig.TV) 14.dp else 13.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LIcon(icon, fg, if (primary) 22.dp else 20.dp, stroke = 2.1f)
        Text(
            text, color = fg, fontWeight = FontWeight.Bold,
            fontSize = if (BuildConfig.TV) 17.sp else 16.5.sp,
            letterSpacing = 0.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 9.dp),
        )
    }
}

/** Faixa preta no topo dos detalhes, como na inspiração: voltar à esquerda e transmitir à direita. */
@Composable
private fun DetailTopBar(onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Color.Black).statusBarsPadding()
            .height(34.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) { LIcon("arrowBack", Color.White, 24.dp, stroke = 2.1f) }
        Spacer(Modifier.weight(1f))
        CastButton(24.dp)
    }
}

@Composable
fun DetailScreen(vm: AppViewModel, d: DetailState) {
    val m = d.meta ?: d.seed
    val isSeries = m.type == "series"
    // Estes cálculos varrem histórico e episódios: ficam guardados enquanto nada muda.
    val uNow = vm.user
    val t = remember(m, uNow) { vm.target(m) }
    val seasons = remember(m) { vm.seasonsOf(m).filter { it > 0 } }
    val season = if (d.season > 0) d.season else ((t.video?.season ?: 0).takeIf { it > 0 } ?: seasons.firstOrNull() ?: 1)
    val pool = remember(vm.homeRows, vm.parentalVersion, vm.parentalSetting()) {
        vm.allowedMetas(vm.homeRows.flatMap { it.items })
    }
    // As sugestões cruzam o catálogo inteiro (e podem remover duplicatas): roda fora
    // da thread principal e mostra carregando até chegar, sem prender a abertura.
    var similar by remember(m.id) { mutableStateOf<List<Meta>?>(null) }
    // Trocar de título limpa a lista; uma nova leva de fileiras do Início só recalcula
    // em segundo plano, sem apagar as sugestões já visíveis (nada de rodinha piscando).
    LaunchedEffect(m.id) { similar = null }
    LaunchedEffect(m.id, pool) {
        if (pool.isEmpty()) {
            if (similar == null) similar = emptyList()
        } else {
            similar = try {
                withContext(Dispatchers.Default) { Recs.similar(m, pool, 9, alreadyUnique = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Uma falha ao montar sugestões não pode prender a tela em "carregando".
                emptyList()
            }
        }
    }
    var coll by remember(m.id) { mutableStateOf<List<Meta>?>(null) }
    LaunchedEffect(m.id) {
        if (coll == null) {
            coll = try {
                vm.collectionOf(m)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }
    val hasCollection = coll?.isNotEmpty() == true
    val tab = when {
        !isSeries && d.tab == 0 -> 1
        d.tab == 3 && !hasCollection -> 2
        else -> d.tab
    }
    // Posição da linha de botões lida só quando o balão de avaliação abre; guardar
    // num array comum evita acordar a composição a cada quadro de rolagem.
    val rowTop = remember { floatArrayOf(0f) }
    val inList = vm.inList(m)
    var castExpanded by remember(m.id) { mutableStateOf(false) }
    var seasonOpen by remember { mutableStateOf(false) }
    var rateOpen by remember { mutableStateOf(false) }
    val rating = vm.ratingOf(m)
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val sound = TrailerSound.enabled
    // O trailer já começa sozinho assim que o clipe principal chega (som
    // desligado por padrão). O player só é montado quando o clipe existe e o
    // autoplay está ligado no perfil.
    var trailerPaused by remember(m.id) { mutableStateOf(false) }
    var trailerStarted by remember(m.id) { mutableStateOf(false) }
    // O trailer começa limpo, sem overlay de pausa/barra: os controles só aparecem
    // (e somem) quando a pessoa toca na área do vídeo.
    var trailerControls by remember(m.id) { mutableStateOf(false) }
    var trailerTouch by remember(m.id) { mutableStateOf(0) }
    val trailerCtl = remember(m.id) { TrailerController() }
    var picked by remember(m.id) { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(m.id) {
        // Evita o teclado da busca continuar aberto por cima dos detalhes.
        focus.clearFocus()
        keyboard?.hide()
        // O trailer principal chega pelo caminho rápido e já começa sozinho.
        vm.loadTrailer(m)
    }
    val trailers = vm.trailersFor(m)
    val activeClip = trailers.firstOrNull { it.id == picked } ?: vm.trailerClip(m) ?: trailers.firstOrNull()
    val quickPending = vm.trailerPending(m)
    // A lista completa ("Trailers e mais") só é montada depois que os dados do
    // título e a busca rápida terminam — e em segundo plano, com uma pequena
    // folga para não competir com o buffer do primeiro trailer. Se a pessoa abrir
    // a aba, começa na hora.
    LaunchedEffect(m.id, m, d.loading, quickPending, tab) {
        if (d.loading || quickPending) return@LaunchedEffect
        if (tab != 2) delay(1200)
        vm.requestTrailers(m)
    }
    val autoPreviewOn = ProfilePrefs.autoPreview(vm.user?.name)
    val trailerOn = activeClip != null && vm.playing == null && !vm.playerOpening
    LaunchedEffect(activeClip?.id, trailerOn, autoPreviewOn) {
        trailerCtl.reset()
        trailerControls = false
        if (trailerOn && activeClip != null) {
            if (autoPreviewOn) {
                trailerStarted = true
                trailerPaused = false
            } else {
                // Prévia automática desligada: a capa padrão fica à mostra com o
                // botão de play; o player só é montado quando a pessoa mandar tocar.
                trailerStarted = false
                trailerPaused = true
            }
        } else {
            trailerStarted = false
            trailerPaused = true
        }
    }
    var headerPx by remember { mutableStateOf(1) }
    // derivedStateOf: só recompõe quando o trailer realmente entra ou sai do foco,
    // e não a cada pixel rolado. Para pausar basta o trailer perder 25% da altura;
    // para voltar a tocar ele precisa estar totalmente de volta no topo.
    val trailerNear by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 &&
                (headerPx <= 16 || listState.firstVisibleItemScrollOffset < (headerPx * 0.25f).toInt())
        }
    }
    val trailerAtTop by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        }
    }
    var trailerVisible by remember(m.id) { mutableStateOf(true) }
    LaunchedEffect(trailerNear, trailerAtTop, m.id, autoPreviewOn) {
        if (!trailerNear) {
            trailerVisible = false
            // Com a prévia automática desligada, sair do foco volta para a capa:
            // a pessoa toca no play para continuar, em vez de ver o quadro parado.
            if (!autoPreviewOn && trailerStarted) {
                trailerPaused = true
                trailerStarted = false
            }
        } else if (trailerAtTop) {
            trailerVisible = true
            // Com a prévia automática ligada, voltar ao topo retoma o trailer
            // sozinho — inclusive depois de uma pausa manual que mostrou a capa.
            if (autoPreviewOn && trailerOn && !trailerStarted) {
                trailerStarted = true
                trailerPaused = false
            }
        }
    }
    val trailerPlaying = trailerOn && trailerVisible
    // Marca "trailer visto" só quando o player foi iniciado pela pessoa e está tocando.
    LaunchedEffect(trailerOn, trailerStarted, trailerPaused, trailerPlaying, m.id) {
        if (trailerOn && trailerStarted && !trailerPaused && trailerPlaying) vm.trailerSeen(m)
    }
    // Os controles do trailer somem sozinhos depois de alguns segundos enquanto toca.
    // Na capa (fora de foco, prévia desligada ou pausa manual), quem fica na tela é
    // o botão com anel, fora deste bloco.
    LaunchedEffect(trailerControls, trailerPaused, trailerPlaying, trailerTouch, trailerVisible, trailerStarted) {
        if (trailerStarted && trailerControls && trailerPlaying) {
            delay(4000)
            trailerControls = false
        }
    }
    LaunchedEffect(trailerVisible) { if (!trailerVisible && trailerStarted) trailerControls = false }
    val eps = remember(m, season) { vm.sortedVideos(m).filter { it.season == season && season > 0 } }
    val seasonYear = eps.mapNotNull { it.released?.take(4)?.toIntOrNull() }.minOrNull()?.toString()
        ?: m.releaseInfo?.take(4)

    fun playMain() {
        if (isSeries && m.videos.isEmpty()) vm.quickPlay(m) else vm.playVideo(m, t.video)
    }

    fun touchTrailer() {
        trailerControls = true
        trailerTouch++
    }

    // Com a avaliação ou as temporadas abertas, a página de trás não pode rolar:
    // era isso que fazia a tela "tremer" e piscar branco ao arrastar.
    val overlayOpen = rateOpen || seasonOpen

    Box(Modifier.fillMaxSize().background(Color.Black).clickable(enabled = false) {}) {
        Column(Modifier.fillMaxSize()) {
            DetailTopBar { if (vm.preparing || vm.playerOpening) vm.cancelPreparing() else vm.closeDetail() }
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f), state = listState, userScrollEnabled = !overlayOpen,
                contentPadding = PaddingValues(bottom = 40.dp),
            ) {
                item {
                    Box(
                        Modifier.fillMaxWidth()
                            .then(if (BuildConfig.TV) Modifier.height(430.dp) else Modifier.aspectRatio(16f / 9f))
                            .background(Color.Black)
                            .onSizeChanged { headerPx = it.height },
                    ) {
                        Cover(
                            m.background ?: m.poster, vm.title(m), Modifier.fillMaxSize(),
                            fallbackUrl = if (Artwork.isChannel(m)) Artwork.background(m.background) else Artwork.poster(m.poster),
                            id = m.id, kind = "background",
                            fit = Artwork.isChannel(m) || m.background.isNullOrBlank(),
                            plainDark = Artwork.isChannel(m),
                        )
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.6f to Color.Transparent, 1f to Color.Black)))
                        // Enquanto o trailer principal é procurado, ou quando não há
                        // resultado, a capa ganha um aviso claro e um botão para tentar
                        // de novo em vez de ficar só como imagem parada.
                        if (activeClip == null) {
                            if (quickPending) {
                                CircularProgressIndicator(
                                    color = Color.White.copy(alpha = 0.85f),
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.align(Alignment.Center).size(30.dp),
                                )
                            } else {
                                Text(
                                    "Tentar trailer",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .clip(RoundedCornerShape(22.dp))
                                        .background(Color(0xAA1B1B1B))
                                        .bounceClick { vm.retryTrailer(m) }
                                        .padding(horizontal = 18.dp, vertical = 10.dp),
                                )
                            }
                        }
                        if (trailerOn && activeClip != null) {
                            val videoMod = if (BuildConfig.TV) Modifier.align(Alignment.Center).height(430.dp).aspectRatio(16f / 9f)
                            else Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(16f / 9f)
                            Box(videoMod) {
                                // Antes de apertar o play, a capa do título fica à mostra (nenhum
                                // player montado, então não existe retângulo preto nem autoplay).
                                if (trailerStarted) {
                                    TrailerPlayer(
                                        clip = activeClip, sound = sound,
                                        modifier = Modifier.fillMaxSize(),
                                        playing = trailerPlaying && !trailerPaused,
                                        controller = trailerCtl,
                                        onFailed = { vm.trailerFailed(m, activeClip) },
                                    )
                                    if (!trailerVisible) {
                                        // Fora de foco (ao rolar), o fundo volta a ser a arte padrão
                                        // do título; pausado na mão o player já saiu e a capa fica no lugar.
                                        Cover(
                                            m.background ?: m.poster, vm.title(m), Modifier.fillMaxSize(),
                                            fallbackUrl = if (Artwork.isChannel(m)) Artwork.background(m.background) else Artwork.poster(m.poster),
                                            id = m.id, kind = "background",
                                            fit = Artwork.isChannel(m) || m.background.isNullOrBlank(),
                                            plainDark = Artwork.isChannel(m),
                                        )
                                    }
                                    Box(
                                        Modifier.fillMaxSize().background(
                                            Brush.verticalGradient(0.72f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.55f)),
                                        ),
                                    )
                                }
                                TrailerOverlay(
                                    controller = trailerCtl,
                                    paused = trailerPaused || !trailerVisible,
                                    controlsShown = trailerControls,
                                    soundOn = sound,
                                    cover = !trailerStarted || !trailerVisible,
                                    onTap = {
                                        if (trailerStarted && trailerVisible) {
                                            if (trailerControls) trailerControls = false else touchTrailer()
                                        }
                                    },
                                    onTogglePause = {
                                        val actuallyPlaying = trailerStarted && trailerPlaying && !trailerPaused
                                        if (!trailerStarted) {
                                            trailerStarted = true
                                            trailerPaused = false
                                            trailerVisible = true
                                            touchTrailer()
                                        } else if (actuallyPlaying) {
                                            // Pausa manual: sai do trailer e mostra a capa padrão do título.
                                            trailerPaused = true
                                            trailerStarted = false
                                            trailerControls = false
                                        } else {
                                            trailerPaused = false
                                            trailerVisible = true
                                            touchTrailer()
                                        }
                                    },
                                    onToggleSound = {
                                        TrailerSound.toggle()
                                        touchTrailer()
                                    },
                                    onSeek = { ms -> trailerCtl.seekTo(ms) },
                                    onInteract = { trailerTouch++ },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }
            item {
                Column(
                    Modifier.padding(
                        start = if (BuildConfig.TV) 48.dp else 10.dp,
                        end = if (BuildConfig.TV) 48.dp else 10.dp,
                        top = 4.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        // Marca do Netcine em vermelho, compacta como o logo da
                        // referência, encostada no canto inferior do trailer.
                        Text(
                            "NETCINE",
                            color = Gold,
                            fontSize = if (BuildConfig.TV) 19.sp else 14.sp,
                            lineHeight = if (BuildConfig.TV) 22.sp else 16.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 0.2.sp,
                        )
                        Text(
                            vm.title(m),
                            color = Color.White,
                            fontSize = if (BuildConfig.TV) 34.sp else 28.sp,
                            lineHeight = if (BuildConfig.TV) 38.sp else 31.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = (-0.3).sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        seasonYear?.let { Text(it, color = RefGray, fontSize = 15.sp) }
                        m.ageRating?.let {
                            Text(
                                it, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.clip(RoundedCornerShape(2.dp)).background(Gold)
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        }
                        if (isSeries && seasons.isNotEmpty()) {
                            // Conta temporadas de verdade: se o add-on mandou só algumas, usa a maior.
                            val numbered = seasons.filter { it > 0 }
                            val seasonCount = numbered.maxOrNull()?.coerceAtLeast(numbered.size) ?: seasons.size
                            Text(if (seasonCount == 1) "1 temporada" else "$seasonCount temporadas", color = RefSubtle, fontSize = 15.sp)
                        }
                        if (!isSeries) m.runtime?.let { Text(it, color = RefSubtle, fontSize = 15.sp) }
                    }
                    DetailButton(
                        if (t.resume) "Continuar" else "Assistir", "play", true,
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                    ) { playMain() }
                    val dlKey = t.video?.id ?: m.id
                    val dlLook = vm.dlLookKey(dlKey)
                    val mainEp = t.video?.takeIf { isSeries && it.season > 0 && it.episode > 0 }
                    val dlBase = if (mainEp != null) "Baixar T${mainEp.season}:E${mainEp.episode}" else "Baixar"
                    val dlLabel = when (dlLook.state) {
                        DlState.Pending -> "Preparando download…"
                        DlState.Downloading -> if (dlLook.progress >= 0) "Baixando… ${dlLook.progress}%" else "Baixando…"
                        DlState.Waiting -> "Aguardando Wi-Fi"
                        DlState.Done -> if (mainEp != null) "T${mainEp.season}:E${mainEp.episode} baixado" else "Baixado"
                        else -> dlBase
                    }
                    val dlIcon = when (dlLook.state) {
                        DlState.Done -> "downloaded"
                        DlState.Waiting -> "clock"
                        else -> "download"
                    }
                    DetailButton(dlLabel, dlIcon, false, Modifier.fillMaxWidth()) { vm.download(m, t.video) }

                    if (isSeries && t.video != null && t.resume) {
                        val e = t.entry
                        val frac = if (t.isNext) 0f else if (e != null && e.dur > 0) e.pos.toFloat() / e.dur else 0f
                        // Igual à referência: episódio em destaque, barra fina mais longa e
                        // "Tempo / restante: 51m" em duas linhas à direita, sem cartão.
                        Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text(
                                "T${t.video.season}:E${t.video.episode} \"${vm.episodeTitle(m, t.video)}\"",
                                color = RefNearWhite,
                                fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 22.sp,
                            )
                            RemainingRow(
                                frac = frac,
                                label = when {
                                    t.isNext -> "Próximo\nepisódio"
                                    e != null -> "Tempo\nrestante: ${remainingLabel(e.pos, e.dur)}"
                                    else -> ""
                                },
                            )
                        }
                    } else if (!isSeries && t.resume) {
                        t.entry?.let { e ->
                            RemainingRow(
                                frac = if (e.dur > 0) e.pos.toFloat() / e.dur else 0f,
                                label = "Tempo\nrestante: ${remainingLabel(e.pos, e.dur)}",
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }

                    // Série já iniciada mostra a sinopse do episódio em destaque (e
                    // não a sinopse geral). Sem progresso ou sem sinopse do episódio,
                    // continua valendo a descrição geral da série/filme.
                    val startedEpisode = isSeries && t.video != null && t.resume
                    val epSynopsis = if (startedEpisode && t.video != null) vm.episodeSynopsis(m, t.video) else null
                    val synopsis = epSynopsis ?: vm.synopsis(m)
                    if (synopsis.isNotBlank()) Text(
                        synopsis, color = Color.White,
                        fontSize = if (BuildConfig.TV) 16.sp else 16.sp,
                        lineHeight = if (BuildConfig.TV) 22.sp else 20.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    // Elenco e criação/direção ficam juntos, em linhas seguidas.
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        if (m.cast.isNotEmpty()) {
                            // Como no print: até 3 nomes e "... mais" (toque expande/recolhe).
                            val expandable = m.cast.size > 3
                            val shownCast = if (castExpanded) m.cast else m.cast.take(3)
                            Text(
                                buildAnnotatedString {
                                    append("Estrelando: ")
                                    append(shownCast.joinToString(", "))
                                    if (expandable) {
                                        withStyle(SpanStyle(color = RefNearWhite)) {
                                            append(if (castExpanded) "... menos" else "... mais")
                                        }
                                    }
                                },
                                color = RefGray, fontSize = 14.sp, lineHeight = 19.sp,
                                modifier = Modifier.clickable(enabled = expandable) { castExpanded = !castExpanded },
                            )
                        }
                        // Só mostra criadores reais já verificados (TVmaze "Creator" ou
                        // campo explícito do add-on). Em séries nunca usa director/writer
                        // do add-on: esses campos costumam ser de episódios isolados.
                        if (isSeries) {
                            val creators = m.creators.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                            if (creators.isNotEmpty()) {
                                Text(
                                    "Criação: " + creators.joinToString(", "),
                                    color = RefGray, fontSize = 14.sp, lineHeight = 19.sp,
                                )
                            }
                        } else {
                            // Direção do filme: diretor verificado (Cinemeta/IMDb ou add-on).
                            // Se só houver "creators"/"creator" no add-on, usa como direção.
                            val rawDirector = m.director?.takeIf { it.isNotBlank() }
                                ?: m.creators.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                                    .joinToString(", ").takeIf { it.isNotBlank() }
                            if (!rawDirector.isNullOrBlank()) {
                                // Vários diretores vêm separados por vírgula; normaliza espaços
                                // e repete nomes sem duplicar.
                                val directors = rawDirector.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
                                Text(
                                    "Direção: " + directors.ifBlank { rawDirector },
                                    color = RefGray, fontSize = 14.sp, lineHeight = 19.sp,
                                )
                            }
                        }
                    }

                    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 14.dp).onGloballyPositioned { rowTop[0] = it.positionInRoot().y }, verticalAlignment = Alignment.Top) {
                        ActionButton(if (inList) "check" else "plus", "Minha lista", inList, Modifier.weight(1f)) { vm.toggleList(m) }
                        ActionButton("thumb", "Avaliar", rating != 0, Modifier.weight(1f), solid = rating != 0, rotate = if (rating == -1) 180f else 0f) { rateOpen = true }
                        ActionButton("share", "Compartilhe", false, Modifier.weight(1f)) { vm.share(m) }
                        // Filme não tem temporada: o único botão de baixar fica abaixo de "Assistir".
                        // Série mantém ao lado de Compartilhe o botão que baixa a temporada inteira.
                        if (isSeries && seasons.isNotEmpty()) {
                            val seasonLook = vm.dlSeasonLook(m, season)
                            val seasonText = when (seasonLook.state) {
                                DlState.Pending -> "Preparando\n…"
                                DlState.Downloading -> "Baixando\n" + if (seasonLook.progress >= 0) "${seasonLook.progress}%" else vm.seasonLabel(m, season)
                                DlState.Waiting -> "Aguardando\nWi-Fi"
                                DlState.Done -> "Baixado\n${vm.seasonLabel(m, season)}"
                                else -> "Baixar\n${vm.seasonLabel(m, season)}"
                            }
                            val seasonIcon = if (seasonLook.state == DlState.Done) "downloaded" else "download"
                            ActionButton(seasonIcon, seasonText, false, Modifier.weight(1f)) { vm.downloadSeason(m, season) }
                        }
                    }
                }
            }
            item {
                // A linha cinza fina fica na mesma altura do traço vermelho da aba escolhida.
                Box(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Box(
                        Modifier.fillMaxWidth().padding(top = 1.dp)
                            .height(if (BuildConfig.TV) 2.dp else 1.dp).background(Color(0xFF3A3A3A)),
                    )
                    // As abas rolam para o lado: nenhum nome é cortado nem quebra em duas linhas.
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        if (isSeries) TabLabel("Episódios", tab == 0) { d.tab = 0 }
                        // Coleção só aparece quando existe outra obra do mesmo universo/coleção.
                        if (coll?.isNotEmpty() == true) TabLabel("Coleção", tab == 3) { d.tab = 3 }
                        TabLabel("Trailers e mais", tab == 2) { d.tab = 2 }
                        TabLabel("Títulos semelhantes", tab == 1) { d.tab = 1 }
                    }
                }
            }
            if (tab == 0) {
                item { SeasonButton(vm.seasonLabel(m, season), seasons.size > 1 && !d.loading) { seasonOpen = true } }
                if (d.loading && eps.isEmpty()) {
                    item { EpisodesSkeleton() }
                } else if (eps.isEmpty() && isSeries) {
                    item {
                        Text("Nenhum episódio encontrado para esta temporada.", color = Muted, modifier = Modifier.padding(16.dp))
                    }
                }
                items(
                    count = eps.size,
                    key = { "ep_" + eps[it].id + "#" + it },
                    contentType = { "episode" },
                ) { i -> EpisodeRow(vm, m, eps[i], i + 1) }
            } else if (tab == 2) {
                if (trailers.isEmpty()) item {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            if (vm.trailerPending(m)) "Procurando trailers…" else "Nenhum trailer disponível para este título.",
                            color = Muted,
                        )
                        if (!vm.trailerPending(m)) {
                            Text(
                                "Tentar trailer",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(Color(0xFF2B2B2B))
                                    .bounceClick { vm.retryTrailer(m) }
                                    .padding(horizontal = 16.dp, vertical = 9.dp),
                            )
                        }
                    }
                }
                items(
                    count = trailers.size,
                    key = { "trailer_" + trailers[it].id + "#" + it },
                    contentType = { "trailer" },
                ) { i ->
                    val clip = trailers[i]
                    TrailerRow(clip, clip.id == activeClip?.id, m.background ?: m.poster) {
                        picked = clip.id
                        scope.launch { listState.animateScrollToItem(0) }
                    }
                }
            } else if (tab == 3) {
                val c = coll
                if (c == null) item {
                    Box(Modifier.fillMaxWidth().padding(30.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Gold) }
                } else if (c.isEmpty()) item {
                    Text("Nenhuma outra obra desta coleção foi encontrada.", color = Muted, modifier = Modifier.padding(16.dp))
                }
                val cols = if (BuildConfig.TV) 5 else 3
                val rows = (coll ?: emptyList()).chunked(cols)
                items(rows.size, contentType = { "collection_row" }) { i ->
                    val land = rows[i].count { Artwork.isChannel(it) } > rows[i].size / 2
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = if (BuildConfig.TV) 48.dp else 16.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (BuildConfig.TV) 16.dp else 10.dp),
                    ) {
                        rows[i].forEach { s -> PosterCard(s, Modifier.weight(1f), fixedLandscape = land, title = vm.title(s)) { vm.openDetail(s) } }
                        repeat(cols - rows[i].size) { Box(Modifier.weight(1f)) }
                    }
                }
            } else {
                val sim = similar
                if (sim == null) item(key = "similar_loading", contentType = "similar_status") {
                    Box(Modifier.fillMaxWidth().padding(30.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Gold) }
                } else if (sim.isEmpty()) item(key = "similar_empty", contentType = "similar_status") {
                    Text("Sem sugestões por enquanto.", color = Muted, modifier = Modifier.padding(16.dp))
                }
                val cols = if (BuildConfig.TV) 5 else 3
                val rows = (sim ?: emptyList()).chunked(cols)
                items(rows.size, key = { "similar_row_" + it }, contentType = { "similar_row" }) { i ->
                    val land = rows[i].count { Artwork.isChannel(it) } > rows[i].size / 2
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = if (BuildConfig.TV) 48.dp else 16.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (BuildConfig.TV) 16.dp else 10.dp),
                    ) {
                        rows[i].forEach { s -> PosterCard(s, Modifier.weight(1f), fixedLandscape = land, title = vm.title(s)) { vm.openDetail(s) } }
                        repeat(cols - rows[i].size) { Box(Modifier.weight(1f)) }
                    }
                }
            }
        }
        }

        AnimatedVisibility(
            visible = rateOpen,
            enter = fadeIn(androidx.compose.animation.core.tween(220)),
            exit = fadeOut(androidx.compose.animation.core.tween(180)),
        ) {
            RateOverlay(rating, rowTop[0], onPick = { vm.rate(m, it); rateOpen = false }, onClose = { rateOpen = false })
        }

        AnimatedVisibility(
            visible = seasonOpen,
            enter = fadeIn(androidx.compose.animation.core.tween(220)) +
                scaleIn(
                    androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                    initialScale = 0.94f,
                ),
            exit = fadeOut(androidx.compose.animation.core.tween(180)),
        ) {
            SeasonOverlay(
                labels = seasons.map { it to vm.seasonLabel(m, it) },
                current = season,
                loading = d.loading && seasons.size <= 1,
                onPick = { d.season = it; seasonOpen = false },
                onClose = { seasonOpen = false },
            )
        }
    }
}

@Composable
private fun ActionButton(
    icon: String, label: String, on: Boolean, modifier: Modifier = Modifier,
    solid: Boolean = false, rotate: Float = 0f, onClick: () -> Unit,
) {
    Column(
        modifier.pressCircle(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // O ícone troca com um pequeno "pop" (+ vira ✓, curtir enche, etc.).
        AnimatedContent(
            targetState = Triple(icon, solid, rotate),
            transitionSpec = {
                (fadeIn(androidx.compose.animation.core.tween(200)) +
                    scaleIn(
                        androidx.compose.animation.core.tween(
                            240,
                            easing = androidx.compose.animation.core.LinearOutSlowInEasing,
                        ),
                        initialScale = 0.55f,
                    ))
                    .togetherWith(fadeOut(androidx.compose.animation.core.tween(90)))
            },
            label = "actionIcon",
        ) { (ic, so, ro) ->
            LIcon(
                ic, Color.White, 27.dp,
                stroke = if (ic == "thumb") 1.6f else 2.1f,
                rotate = ro, solid = so,
            )
        }
        Text(
            label, color = RefGray, fontSize = 12.5.sp, lineHeight = 15.5.sp, fontWeight = FontWeight.Medium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Avaliação em três níveis, como na Netflix: não curti, curti, amei. */
/** Janelinha de avaliação: fundo escurecido, balão com três opções e o X no lugar do botão Avaliar. */
@Composable
private fun RateOverlay(current: Int, rowTop: Float, onPick: (Int) -> Unit, onClose: () -> Unit) {
    BackHandler { onClose() }
    val dens = LocalDensity.current
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            // Sem ripple no fundo inteiro: ele acendia a tela toda como um clarão.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose,
            )
            // Arrastar para cima ou para baixo fecha a avaliação.
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = { onClose() },
                    onVerticalDrag = { change, _ -> change.consume() },
                )
            },
    ) {
        // Balão acima da linha de botões, saindo da borda esquerda.
        Box(
            Modifier.layout { m, c ->
                val w = (c.maxWidth * 0.74f).toInt()
                val p = m.measure(androidx.compose.ui.unit.Constraints(minWidth = w, maxWidth = w))
                layout(c.maxWidth, c.maxHeight) {
                    p.place(-with(dens) { 24.dp.roundToPx() }, (rowTop - p.height - with(dens) { 8.dp.toPx() }).toInt().coerceAtLeast(0))
                }
            },
        ) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(48.dp)).background(RefButton)
                    .padding(start = 24.dp, end = 12.dp, top = 14.dp, bottom = 12.dp),
            ) {
                RateOption(-1, "Não é para mim", current, Modifier.weight(1f), onPick)
                RateOption(1, "Gostei", current, Modifier.weight(1f), onPick)
                RateOption(2, "Amei!", current, Modifier.weight(1f), onPick)
            }
        }
        // X redondo, no lugar do botão Avaliar (segunda coluna da linha de botões).
        Box(
            Modifier.layout { m, c ->
                val p = m.measure(androidx.compose.ui.unit.Constraints())
                val colW = (c.maxWidth - with(dens) { 32.dp.roundToPx() }) / 4f
                val cx = with(dens) { 16.dp.toPx() } + colW * 1.5f
                layout(c.maxWidth, c.maxHeight) { p.place((cx - p.width / 2f).toInt(), (rowTop + with(dens) { 2.dp.toPx() }).toInt()) }
            },
        ) {
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(Color(0xFF3C3C3C)).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) { LIcon("close", Color.White, 17.dp, stroke = 2.2f) }
        }
    }
}

@Composable
private fun RateOption(value: Int, label: String, current: Int, modifier: Modifier, onPick: (Int) -> Unit) {
    val on = current == value
    Column(
        modifier.bounceClick { onPick(value) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.height(30.dp), contentAlignment = Alignment.Center) {
            when (value) {
                -1 -> LIcon("thumb", Color.White, 26.dp, stroke = 1.5f, rotate = 180f, solid = on)
                1 -> LIcon("thumb", Color.White, 26.dp, stroke = 1.5f, solid = on)
                else -> Box(Modifier.size(32.dp)) {
                    Box(Modifier.align(Alignment.BottomStart)) { LIcon("thumb", Color.White, 21.dp, stroke = 1.4f, solid = on) }
                    Box(Modifier.align(Alignment.TopEnd)) { LIcon("thumb", Color.White, 21.dp, stroke = 1.4f, solid = on) }
                }
            }
        }
        Text(
            label, fontSize = 12.5.sp, lineHeight = 16.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = Color.White,
        )
    }
}

@Composable
private fun TabLabel(text: String, on: Boolean, onClick: () -> Unit) {
    // A linha vermelha precisa acompanhar exatamente a largura da aba (inclusive
    // dentro da fileira que rola para o lado); sem IntrinsicSize.Max ela zera.
    // Na televisão a aba em foco acende em vermelho, para o controle remoto ser visível.
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier.width(IntrinsicSize.Max)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = if (BuildConfig.TV) 18.dp else 10.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(3.dp).background(if (on || focused) Gold else Color.Transparent))
        Text(
            text, fontWeight = FontWeight.Bold,
            fontSize = if (BuildConfig.TV) 21.sp else 17.sp,
            maxLines = 1, softWrap = false,
            color = if (focused && !on) Gold else Color.White,
            modifier = Modifier.padding(vertical = 13.dp),
        )
    }
}

@Composable
private fun SeasonButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = if (BuildConfig.TV) 48.dp else 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.clip(RoundedCornerShape(3.dp)).background(RefButton)
                .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            if (enabled) { Box(Modifier.padding(start = 8.dp)) { LIcon("chev", Color.White, 16.dp) } }
        }
        Box(Modifier.weight(1f))
        LIcon("info", Color(0xFFA0A0A0), 24.dp, stroke = 1.7f)
    }
}

/** Um trailer na lista "Trailers e mais", com a miniatura entregue pela própria fonte. */
@Composable
private fun TrailerRow(clip: TrailerClip, active: Boolean, fallback: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().bounceClick(onClick = onClick)
            .padding(horizontal = if (BuildConfig.TV) 48.dp else 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(if (BuildConfig.TV) 220.dp else 142.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp))) {
            Cover(clip.poster, clip.title, Modifier.fillMaxSize(), fallbackUrl = fallback)
            Box(Modifier.align(Alignment.Center)) { PlayCircle(32.dp) }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                clip.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 21.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            val info = ArrayList<String>()
            clip.duration?.takeIf { it.isNotBlank() }?.let { info += it }
            clip.source?.takeIf { it.isNotBlank() }?.let { info += it }
            clip.season?.let { s ->
                if (!clip.title.contains("Temporada", ignoreCase = true)) info += "Temporada $s"
            }
            clip.sourceTitle?.takeIf { it.isNotBlank() && !it.equals(clip.title, true) }?.let { info += it }
            if (info.isNotEmpty()) {
                Text(
                    info.joinToString(" • "), color = Muted, fontSize = 12.sp, lineHeight = 16.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (active) Text("Tocando no topo", color = Muted, fontSize = 12.sp)
        }
    }
}

/** Esqueleto claro das linhas de episódio enquanto os dados da série não chegam. */
@Composable
private fun EpisodesSkeleton() {
    // Esqueleto estático: não gasta quadros com animação enquanto os dados chegam.
    val bar = Color.White.copy(alpha = 0.11f)
    val barSoft = Color.White.copy(alpha = 0.07f)
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp)) {
        repeat(5) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = if (BuildConfig.TV) 48.dp else 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.width(if (BuildConfig.TV) 220.dp else 142.dp).aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(4.dp)).background(barSoft),
                )
                Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.fillMaxWidth(0.72f).height(14.dp).clip(RoundedCornerShape(4.dp)).background(bar))
                    Box(Modifier.fillMaxWidth(0.28f).height(11.dp).clip(RoundedCornerShape(4.dp)).background(barSoft))
                    Box(Modifier.fillMaxWidth(0.94f).height(10.dp).clip(RoundedCornerShape(4.dp)).background(barSoft))
                    Box(Modifier.fillMaxWidth(0.68f).height(10.dp).clip(RoundedCornerShape(4.dp)).background(barSoft))
                }
            }
        }
    }
}

/** Lista de temporadas em tela cheia, com fundo escurecido e botão de fechar. */
@Composable
private fun SeasonOverlay(
    labels: List<Pair<Int, String>>, current: Int, loading: Boolean,
    onPick: (Int) -> Unit, onClose: () -> Unit,
) {
    BackHandler { onClose() }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.9f))
            // A tela de trás não recebe mais o toque: só o X (ou escolher uma
            // temporada) fecha a lista, como deve ser.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            // Arrastar não fecha nem deixa a página de trás rolar: o gesto é
            // consumido aqui. A lista de temporadas continua rolando se precisar.
            .pointerInput(Unit) { detectDragGestures { change, _ -> change.consume() } },
    ) {
        Column(
            Modifier.align(Alignment.Center).fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (loading) {
                Text("Carregando temporadas…", color = Color(0xFFB5B5BC), fontSize = 17.sp, modifier = Modifier.padding(vertical = 18.dp))
            } else {
                labels.forEach { (s, name) ->
                    Text(
                        name,
                        fontSize = if (s == current) 26.sp else 21.sp,
                        fontWeight = if (s == current) FontWeight.ExtraBold else FontWeight.Medium,
                        color = if (s == current) Color.White else Color(0xFFB5B5BC),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().clickable { onPick(s) }.padding(vertical = 12.dp, horizontal = 24.dp),
                    )
                }
            }
        }
        Box(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 28.dp).size(60.dp).clip(CircleShape)
                .background(Color.White).clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) { LIcon("close", Color.Black, 26.dp) }
    }
}

@Composable
private fun EpisodeRow(vm: AppViewModel, m: Meta, v: Video, n: Int) {
    val e = vm.entryFor(v, m)
    val frac = when {
        e == null -> 0f
        e.done -> 1f
        e.dur > 0 -> e.pos.toFloat() / e.dur
        else -> 0f
    }
    val side = if (BuildConfig.TV) 48.dp else 10.dp
    Column(Modifier.fillMaxWidth().pressRipple { vm.playVideo(m, v) }) {
        Row(
            Modifier.fillMaxWidth().padding(start = side, end = 14.dp, top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(if (BuildConfig.TV) 220.dp else 142.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp))) {
                Cover(
                    v.thumbnail ?: m.background, v.title, Modifier.fillMaxSize(),
                    fallbackUrl = Artwork.poster(m.poster), id = v.id, kind = "background",
                )
                Box(Modifier.align(Alignment.Center)) { PlayCircle(if (BuildConfig.TV) 34.dp else 32.dp) }
                if (frac > 0f) ProgressLine(
                    frac, Modifier.align(Alignment.BottomCenter),
                    height = 2.dp, track = Color(0xFF989898), color = Gold,
                )
            }
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    "${if (v.episode > 0) v.episode else n}. ${vm.episodeTitle(m, v)}",
                    color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 21.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                // Só a duração real do episódio (nunca a duração média da série).
                runtimeShort(v.runtime)?.let { Text(it, color = RefGray, fontSize = 14.5.sp) }
            }
            val dl = vm.dlLookKey(v.id)
            Box(Modifier.bounceClick { vm.download(m, v) }.padding(12.dp)) {
                when (dl.state) {
                    DlState.Done -> LIcon("downloaded", Color.White, 24.dp, stroke = 2.2f)
                    DlState.Waiting -> LIcon("clock", Color(0xFF3B82F6), 24.dp, stroke = 1.8f)
                    DlState.Downloading -> {
                        val frac = if (dl.progress >= 0) dl.progress / 100f else 0.3f
                        CircularProgressIndicator(
                            progress = { frac.coerceIn(0f, 1f) },
                            color = Gold,
                            trackColor = Color.White.copy(alpha = 0.22f),
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    DlState.Pending -> LIcon("clock", Muted, 24.dp, stroke = 1.8f)
                    else -> LIcon("download", Color.White, 24.dp, stroke = 2f)
                }
            }
        }
        val overview = vm.episodeSynopsis(m, v) ?: Synopsis.fallbackEpisode(m, v.season, v.episode)
        if (overview.isNotBlank()) Text(
            overview, color = RefGray, fontSize = 15.sp, lineHeight = 20.sp,
            modifier = Modifier.padding(start = side, end = if (BuildConfig.TV) 48.dp else 44.dp, top = 8.dp, bottom = 16.dp),
        )
    }
}
