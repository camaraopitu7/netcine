package com.lumen.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lumen.app.AppViewModel
import com.lumen.app.Artwork
import com.lumen.app.BuildConfig
import com.lumen.app.DetailState
import com.lumen.app.HomeCurator
import com.lumen.app.HomeRow
import com.lumen.app.Meta
import com.lumen.app.Recs
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import com.lumen.app.Synopsis
import com.lumen.app.TrailerDetailPolicy
import com.lumen.app.TrailerSound
import com.lumen.app.Video
import com.lumen.app.dedupeMetas
import com.lumen.app.genrePt
import com.lumen.app.metaKey
import com.lumen.app.ratingFor
import com.lumen.app.runtimeShort
import com.lumen.app.toMeta
import androidx.compose.ui.text.withStyle
import androidx.compose.material3.LocalContentColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/*
 * Interface da edição de TV, feita para o controle remoto: barra de navegação no topo,
 * destaque grande no Início, busca com teclado na lateral, Minha Netcine em fileiras,
 * Preferências em lista e detalhes com elenco e episódios. Tudo navegável pelas setas.
 */

private val TvCard = Color(0xFF1A1A1C)
private val TvSoft = Color(0xFFB8B8BF)
private const val TV_SIDE = 48

// ---------------------------------------------------------------- peças

@Composable
private fun TvButton(
    label: String,
    icon: String?,
    primary: Boolean,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var f by remember { mutableStateOf(false) }
    val bg = when {
        f -> Color.White
        primary -> Color.White.copy(alpha = 0.92f)
        else -> Color.White.copy(alpha = 0.22f)
    }
    val fg = if (primary || f) Color.Black else Color.White
    Row(
        modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { f = it.isFocused }
            .graphicsLayer { val s = if (f) 1.07f else 1f; scaleX = s; scaleY = s }
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) LIcon(icon, fg, 20.dp, stroke = 2.2f)
        Text(label, color = fg, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(start = if (icon != null) 8.dp else 0.dp))
    }
}

@Composable
private fun TvCircleButton(icon: String, active: Boolean = false, rotate: Float = 0f, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Box(
        Modifier
            .onFocusChanged { f = it.isFocused }
            .graphicsLayer { val s = if (f) 1.12f else 1f; scaleX = s; scaleY = s }
            .size(46.dp)
            .clip(CircleShape)
            .background(if (f) Color.White else Color.Black.copy(alpha = 0.45f))
            .border(1.5.dp, if (f) Color.White else Color.White.copy(alpha = 0.55f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        LIcon(icon, if (f) Color.Black else Color.White, 22.dp, stroke = 2f, rotate = rotate, solid = active && icon == "thumb")
    }
}

@Composable
private fun TvRowTitle(text: String) {
    Text(
        text, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = TV_SIDE.dp, top = 18.dp, bottom = 8.dp),
    )
}

private fun typeLabel(m: Meta) = if (m.type == "series") "Série" else if (m.type == "movie") "Filme" else "TV"

private fun metaLine(m: Meta): String = buildList {
    add(typeLabel(m))
    m.genres.take(2).forEach { add(genrePt(it)) }
    m.releaseInfo?.take(4)?.takeIf { it.isNotBlank() }?.let { add(it) }
    m.ageRating?.takeIf { it.isNotBlank() }?.let { add(it) }
}.joinToString("  •  ")

// ---------------------------------------------------------------- barra superior

@Composable
fun TvTopBar(vm: AppViewModel, modifier: Modifier = Modifier) {
    val tab = vm.tab
    val filter = vm.homeFilter
    // 0 busca, 1 início, 2 séries, 3 filmes, 4 minha netcine, 5 clipes
    val sel = when {
        tab == 2 -> 0
        tab == 0 && filter == "series" -> 2
        tab == 0 && filter == "movie" -> 3
        tab == 0 -> 1
        tab == 3 -> 4
        tab == 1 -> 5
        else -> -1
    }
    Row(
        modifier
            .fillMaxWidth()
            .background(remember { Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.94f), 0.7f to Color.Black.copy(alpha = 0.7f), 1f to Color.Transparent) })
            .padding(start = TV_SIDE.dp, end = TV_SIDE.dp, top = 16.dp, bottom = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Perfil: troca de perfil na tela "Quem está assistindo?".
        val intro = LocalProfileIntro.current
        DisposableEffect(intro) { onDispose { intro.clearDestination() } }
        TvNavItem(selected = false, onClick = { vm.signOut() }) {
            ProfileAvatar(
                vm, 30.dp, corner = 0.2f,
                modifier = Modifier.onGloballyPositioned { intro.noteDestination(it.boundsInRoot()) },
            )
            Text("▾", color = TvSoft, fontSize = 11.sp, modifier = Modifier.padding(start = 5.dp))
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                TvNavItem(selected = sel == 0, onClick = { vm.selectTab(2) }) {
                    LIcon("search", LocalContentColor.current, 20.dp, stroke = 2.2f)
                    if (tab == 2 && vm.query.isNotBlank()) {
                        Text(vm.query, fontSize = 15.sp, maxLines = 1, modifier = Modifier.padding(start = 8.dp).width(150.dp))
                    }
                }
                TvNavItem(selected = sel == 1, onClick = { vm.homeFilter = null; vm.selectTab(0) }) { TvNavText("Início", sel == 1) }
                TvNavItem(selected = sel == 2, onClick = { vm.homeFilter = "series"; vm.selectTab(0) }) { TvNavText("Séries", sel == 2) }
                TvNavItem(selected = sel == 3, onClick = { vm.homeFilter = "movie"; vm.selectTab(0) }) { TvNavText("Filmes", sel == 3) }
                TvNavItem(selected = sel == 5, onClick = { vm.selectTab(1) }) { TvNavText("Clipes", sel == 5) }
                TvNavItem(selected = sel == 4, onClick = { vm.selectTab(3) }) { TvNavText("Minha Netcine", sel == 4) }
            }
        }
        NetcineMark(height = 30.dp)
    }
}

@Composable
private fun TvNavText(text: String, selected: Boolean) {
    Text(text, fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
}

@Composable
private fun TvNavItem(selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    var f by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    CompositionLocalProviderText(if (f) Color.Black else Color.White) {
        Row(
            Modifier
                .onFocusChanged { f = it.isFocused }
                .graphicsLayer { val s = if (f) 1.06f else 1f; scaleX = s; scaleY = s }
                .clip(shape)
                .background(
                    when {
                        f -> Color.White
                        selected -> Color.White.copy(alpha = 0.2f)
                        else -> Color.Transparent
                    },
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { content() }
    }
}

@Composable
private fun CompositionLocalProviderText(color: Color, content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.material3.LocalContentColor provides color,
        content = content,
    )
}

// ---------------------------------------------------------------- Início / Séries / Filmes

private fun tvHomeType(vm: AppViewModel): String? = vm.homeFilter?.takeIf { it == "series" || it == "movie" }

@Composable
fun TvHomeScreen(vm: AppViewModel) {
    if (vm.user == null) return
    // Troca Início / Séries / Filmes com o mesmo fade de antes. Cada versão da lista tem o
    // seu próprio destaque, memória de foco e rolagem, e a que está saindo fica sem foco.
    AnimatedContent(
        targetState = tvHomeType(vm),
        transitionSpec = { fadeIn(tween(260, delayMillis = 40)).togetherWith(fadeOut(tween(140))) },
        label = "tvHomeType",
    ) { t -> TvHomeBody(vm, t, active = t == tvHomeType(vm)) }
}

@Composable
private fun TvHomeBody(vm: AppViewModel, type: String?, active: Boolean) {
    val u = vm.user ?: return
    val parentalKey = vm.parentalVersion to vm.parentalSetting()
    // Fileiras exibidas = curadoria híbrida; homeRows segue como pool na busca etc.
    val rows = remember(vm.homeFeed, u.name, parentalKey) { vm.allowedRows(vm.homeFeed) }
    val editorialRows = remember(vm.homeRows, u.name, parentalKey) { vm.allowedRows(vm.homeRows) }
    val shownRows = remember(rows, type) {
        if (type == null) rows.filter { r -> r.items.any { !Artwork.isChannel(it) } || r.items.isEmpty() }
        else rows.map { HomeRow(it.title, it.items.filter { m -> m.type == type }) }.filter { it.items.size >= 4 }
    }
    val ranked = remember(vm.recs, type, u.name, parentalKey) {
        vm.allowedMetas(vm.recs).filter { type == null || it.type == type }
    }
    val hasTaste = Recs.hasTaste(u)
    val hero = remember(ranked, shownRows, hasTaste) {
        val editorial = shownRows.firstOrNull { HomeCurator.isTrending(it) }
            ?.items?.firstOrNull { !Artwork.isChannel(it) }
            ?: shownRows.firstNotNullOfOrNull { r -> r.items.firstOrNull { !Artwork.isChannel(it) } }
        if (!hasTaste) {
            // Perfil novo: "Em alta" real primeiro.
            editorial ?: ranked.firstOrNull { !Artwork.isChannel(it) }
        } else {
            ranked.firstOrNull { !Artwork.isChannel(it) && !it.background.isNullOrBlank() }
                ?: ranked.firstOrNull { !Artwork.isChannel(it) }
                ?: editorial
        }
    }
    val cont = remember(u.history, type, parentalKey) { vm.continueList().filter { type == null || it.type == type } }
    val contUnique = remember(cont) { cont.distinctBy { it.key } }
    val next = remember(vm.homePicks, type, parentalKey) {
        vm.allowedMetas(vm.homePicks).filter { type == null || it.type == type }.take(18)
    }
    val feedPending = !vm.homeFeedReady && editorialRows.isNotEmpty()
    HomePreload(rows, ranked)
    // Chaves únicas por fileira (dois add-ons podem ter fileiras com o mesmo nome).
    // Sem o número da posição na chave, uma fileira nova chegando no meio da lista não
    // recria as de baixo — e o foco do controle não se perde no meio da navegação.
    val rowKeys = remember(shownRows) {
        val count = HashMap<String, Int>()
        shownRows.map { r ->
            val n = (count[r.title] ?: 0) + 1
            count[r.title] = n
            if (n == 1) r.title else "${r.title}#$n"
        }
    }
    val memory = remember { TvFocusMemory() }
    val heroFocus = remember { FocusRequester() }
    // Foco do controle:
    //  - primeira abertura e troca Séries/Filmes: vai para o destaque;
    //  - ao fechar detalhes, player, downloads ou perfil: volta ao cartão em que estava.
    // O foco só é pedido nessas mudanças. Antes ele era pedido de novo toda vez que o
    // destaque mudava (catálogos chegando), e a seleção "pulava" no meio da navegação.
    val blocked = vm.detail != null || (vm.playing != null || vm.playerOpening) || vm.downloadsOpen || vm.showProfileSheet
    if (BuildConfig.TV) {
        LaunchedEffect(hero != null, blocked, active) {
            if (!active || blocked || hero == null) return@LaunchedEffect
            delay(70)
            if (!memory.restore()) runCatching { heroFocus.requestFocus() }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().tvFocusGate(!active),
        contentPadding = PaddingValues(top = 78.dp, bottom = 48.dp),
    ) {
        if ((vm.homeLoading || feedPending) && shownRows.isEmpty()) {
            item {
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = TV_SIDE.dp).height(330.dp)
                        .clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = 0.06f)),
                )
            }
        } else {
            if (hero != null) item(key = "hero") { TvHero(hero, vm, heroFocus) }
            if (cont.isNotEmpty()) {
                item(key = "cont") {
                    Column {
                        TvRowTitle("Continuar assistindo")
                        LazyRow(contentPadding = PaddingValues(horizontal = TV_SIDE.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(contUnique, key = { it.key }, contentType = { "continue" }) { e -> TvContinueCard(e, vm, memory, "cont") }
                        }
                    }
                }
            }
            // Só com sinais de gosto: perfil novo vê o catálogo editorial real
            // (inclusive "Em alta") sem fileira genérica personalizada.
            if (hasTaste && next.isNotEmpty()) {
                item(key = "next") {
                    Column {
                        TvRowTitle("Sua próxima sessão")
                        TvPosterRow(next, vm, memory, "next")
                    }
                }
            }
            items(shownRows.size, key = { i -> rowKeys.getOrElse(i) { "row$i" } }, contentType = { "row" }) { i ->
                val row = shownRows[i]
                Column {
                    TvRowTitle(row.title)
                    TvPosterRow(row.items, vm, memory, rowKeys.getOrElse(i) { "row$i" })
                }
            }
            if (!vm.homeLoading && vm.homeFeedReady && shownRows.isEmpty() && hero == null) item {
                Text(
                    if (editorialRows.isEmpty()) {
                        "Não consegui carregar os catálogos agora. Instale ou verifique os add-ons em Minha Netcine > Preferências."
                    } else {
                        "Você já viu tudo por aqui. Descubra novidades na Busca."
                    },
                    color = TvSoft, modifier = Modifier.padding(TV_SIDE.dp),
                )
            }
        }
    }
}

@Composable
private fun TvPosterRow(list: List<Meta>, vm: AppViewModel, memory: TvFocusMemory? = null, rowKey: String = "") {
    // As listas das fileiras da TV já são canônicas; não refaz o dedupe a cada linha.
    val distinct = list
    val channels = remember(distinct) { distinct.count { Artwork.isChannel(it) } > distinct.size / 2 }
    LazyRow(contentPadding = PaddingValues(horizontal = TV_SIDE.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(distinct, key = { metaKey(it) }, contentType = { "poster" }) { m ->
            PosterCard(
                m, Modifier.width(if (channels) 230.dp else 150.dp), fixedLandscape = channels,
                focusMemory = memory, focusKey = "$rowKey:${metaKey(m)}", title = vm.title(m),
                onFocused = { vm.preloadClip(m) },
            ) { vm.openDetail(m) }
        }
    }
}

@Composable
private fun TvContinueCard(e: com.lumen.app.WatchEntry, vm: AppViewModel, memory: TvFocusMemory? = null, rowKey: String = "") {
    val frac = if (e.dur > 0) e.pos.toFloat() / e.dur else 0f
    val focusKey = "$rowKey:${e.key}"
    Column(
        Modifier
            .then(
                if (memory != null) {
                    Modifier
                        .focusRequester(memory.requester(focusKey))
                        .onFocusChanged { if (it.isFocused) memory.lastKey = focusKey }
                } else Modifier,
            )
            .bounceClick { vm.quickPlay(e.toMeta()) }
            .width(240.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))) {
            Cover(
                Artwork.background(e.background) ?: Artwork.poster(e.poster), vm.title(e.name, e.id), Modifier.fillMaxSize(),
                fallbackUrl = Artwork.poster(e.poster), id = e.id, kind = "thumb",
            )
            Box(Modifier.align(Alignment.Center)) { PlayCircle(38.dp) }
            ProgressLine(frac, Modifier.align(Alignment.BottomCenter))
        }
        Text(
            if (e.type == "series" && e.season > 0) "${vm.title(e.name, e.id)} · T${e.season}:E${e.episode}" else vm.title(e.name, e.id),
            color = TvSoft, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** Destaque grande do Início: arte, logotipo, informações, sinopse e botões. */
@Composable
private fun TvHero(m: Meta, vm: AppViewModel, focus: FocusRequester) {
    val t = remember(m, vm.user) { vm.target(m) }
    val inList = vm.inList(m)
    Box(
        Modifier.fillMaxWidth().padding(horizontal = TV_SIDE.dp).height(330.dp)
            .clip(RoundedCornerShape(20.dp)),
    ) {
        Cover(m.background ?: m.poster, vm.title(m), Modifier.fillMaxSize(), fallbackUrl = m.poster, id = m.id, kind = "background")
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    0f to Color.Black.copy(alpha = 0.88f),
                    0.5f to Color.Black.copy(alpha = 0.45f),
                    0.85f to Color.Transparent,
                ),
            ),
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.7f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.55f))))
        Column(
            Modifier.align(Alignment.CenterStart).fillMaxWidth(0.58f).padding(start = 34.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Text(
                if (m.type == "series") "SÉRIE" else "FILME",
                color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontWeight = FontWeight.Bold,
            )
            Cover(
                m.logo, vm.title(m), Modifier.width(300.dp).height(70.dp),
                id = m.id, kind = "logo", fit = true,
                placeholder = {
                    Text(vm.title(m), color = Color.White, fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
            )
            Text(metaLine(m), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            val synopsis = vm.synopsis(m).takeIf { it.isNotBlank() }
            if (synopsis != null) {
                Text(synopsis, color = Color.White.copy(alpha = 0.92f), fontSize = 14.sp, lineHeight = 20.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton(if (t.resume) "Continuar" else "Assistir", "play", true, focusRequester = focus) { vm.quickPlay(m) }
                TvButton("Mais informações", null, false) { vm.openDetail(m) }
                TvCircleButton(if (inList) "check" else "plus") { vm.toggleList(m) }
            }
        }
    }
}

// ---------------------------------------------------------------- Busca

@Composable
fun TvSearchScreen(vm: AppViewModel) {
    val parentalKey = vm.parentalVersion to vm.parentalSetting()
    val pool = remember(vm.homeRows, parentalKey) {
        vm.allowedMetas(vm.homeRows.flatMap { it.items }).filter { !Artwork.isChannel(it) }
    }
    val genres = remember(pool) {
        pool.flatMap { it.genres }.map { it.trim() }.filter { it.isNotEmpty() }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(14).map { it.key }.distinct()
    }
    // Guarda o gênero escolhido ao trocar de aba (e em mudanças de configuração).
    var genre by rememberSaveable { mutableStateOf("") }
    val query = vm.query
    val results = remember(vm.results, parentalKey) { vm.allowedMetas(vm.results) }
    val recs = remember(vm.recs, parentalKey) { vm.allowedMetas(vm.recs) }
    // Calculado só quando algo muda (antes refazia o filtro e o distinctBy a cada letra digitada).
    val shown: List<Meta> = remember(query, genre, pool, results, recs) {
        when {
            query.isNotBlank() -> results
            genre.isNotEmpty() -> pool.filter { m -> m.genres.any { it.equals(genre, true) } }
            else -> recs.take(32)
        }
    }
    val title = when {
        query.isNotBlank() -> "Resultados para “$query”"
        genre.isNotEmpty() -> genrePt(genre)
        else -> "Recomendações da sua busca"
    }
    val firstKey = remember { FocusRequester() }
    val memory = remember { TvFocusMemory() }
    val blocked = vm.detail != null || (vm.playing != null || vm.playerOpening) || vm.downloadsOpen || vm.showProfileSheet
    if (BuildConfig.TV) {
        LaunchedEffect(blocked) {
            if (!blocked) {
                delay(80)
                // Voltando dos detalhes: devolve o foco ao título em que estava.
                if (!memory.restore()) runCatching { firstKey.requestFocus() }
            }
        }
    }

    Row(Modifier.fillMaxSize().padding(top = 78.dp)) {
        Column(Modifier.width(260.dp).fillMaxHeight().padding(start = TV_SIDE.dp)) {
            TvKeyboard(
                onChar = { genre = ""; vm.onQuery(vm.query + it) },
                onDelete = { vm.onQuery(vm.query.dropLast(1)) },
                first = firstKey,
            )
            LazyColumn(Modifier.padding(top = 10.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
                items(genres, key = { it }, contentType = { "genre" }) { g ->
                    var f by remember { mutableStateOf(false) }
                    Text(
                        genrePt(g),
                        color = if (f) Color.Black else if (genre == g) Color.White else TvSoft,
                        fontSize = 15.sp,
                        fontWeight = if (genre == g) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { f = it.isFocused }
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (f) Color.White else Color.Transparent)
                            .clickable { vm.onQuery(""); genre = if (genre == g) "" else g }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight().padding(start = 24.dp, end = TV_SIDE.dp)) {
            Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 10.dp))
            if (shown.isEmpty()) {
                Text(
                    if (vm.searching) "Buscando…" else if (query.isNotBlank()) "Nenhum resultado para essa busca." else "Nada para mostrar ainda.",
                    color = TvSoft, fontSize = 15.sp,
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    contentPadding = PaddingValues(bottom = 40.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    gridItems(shown, key = { metaKey(it) }, contentType = { "poster" }) { m ->
                        PosterCard(m, Modifier.fillMaxWidth(), focusMemory = memory, focusKey = "s:${metaKey(m)}", title = vm.title(m), onFocused = { vm.preloadClip(m) }) { vm.openDetail(m) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvKeyboard(onChar: (String) -> Unit, onDelete: () -> Unit, first: FocusRequester) {
    val keys = remember { ("abcdefghijklmnopqrstuvwxyz1234567890").map { it.toString() } }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TvKey("espaço", Modifier.weight(1f).focusRequester(first)) { onChar(" ") }
            TvKey("⌫", Modifier.weight(1f)) { onDelete() }
        }
        keys.chunked(6).forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                line.forEach { k -> TvKey(k, Modifier.weight(1f)) { onChar(k) } }
                repeat(6 - line.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun TvKey(label: String, modifier: Modifier, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Box(
        modifier
            .height(34.dp)
            .onFocusChanged { f = it.isFocused }
            .clip(RoundedCornerShape(4.dp))
            .background(if (f) Color.White else Color(0xFF2A2A2D))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (f) Color.Black else Color.White, fontSize = if (label.length > 1) 12.sp else 15.sp, fontWeight = FontWeight.Medium)
    }
}

// ---------------------------------------------------------------- Minha Netcine

@Composable
fun TvMyNetcine(vm: AppViewModel) {
    val u = vm.user ?: return
    val parentalKey = vm.parentalVersion to vm.parentalSetting()
    val list = remember(u.list, parentalKey) { vm.allowedMetas(dedupeMetas(u.list.reversed().map { it.toMeta() })) }
    val cont = remember(u.history, parentalKey) { vm.continueList() }
    val hist = remember(u.history, parentalKey) { vm.historyList().take(20) }
    val liked = remember(u.ratedTitles, u.ratings) {
        u.ratedTitles.filter { u.ratingFor(it.toMeta()) > 0 }
    }
    val likedMetas = remember(liked, parentalKey) { dedupeMetas(vm.allowedMetas(liked.map { it.toMeta() })) }
    val contUnique = remember(cont) { cont.distinctBy { it.key } }
    val histUnique = remember(hist) { hist.distinctBy { it.key } }
    val first = remember { FocusRequester() }
    val memory = remember { TvFocusMemory() }
    val blocked = vm.detail != null || (vm.playing != null || vm.playerOpening) || vm.downloadsOpen || vm.showProfileSheet
    if (BuildConfig.TV) {
        LaunchedEffect(blocked) {
            if (!blocked) {
                delay(80)
                if (!memory.restore()) runCatching { first.requestFocus() }
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 78.dp, bottom = 48.dp)) {
        item {
            Row(
                Modifier.padding(horizontal = TV_SIDE.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ProfileAvatar(u.name, 54.dp, corner = 0.2f)
                Text(u.name, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 14.dp))
                TvButton("Preferências", "cog", false, focusRequester = first) { vm.openPage("prefs") }
                TvButton("Downloads", "download", false) { vm.openPage("downloads") }
                TvButton("Trocar perfil", "swap", false) { vm.signOut() }
            }
        }
        if (list.isNotEmpty()) {
            item(key = "mylist") {
                Column {
                    TvRowTitle("Minha lista")
                    LazyRow(contentPadding = PaddingValues(horizontal = TV_SIDE.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(list, key = { metaKey(it) }) { m ->
                            if (m == list.first()) PosterCard(m, Modifier.width(400.dp), fixedLandscape = true, focusMemory = memory, focusKey = "l:${metaKey(m)}", title = vm.title(m), onFocused = { vm.preloadClip(m) }) { vm.openDetail(m) }
                            else PosterCard(m, Modifier.width(150.dp), focusMemory = memory, focusKey = "l:${metaKey(m)}", title = vm.title(m), onFocused = { vm.preloadClip(m) }) { vm.openDetail(m) }
                        }
                    }
                    val f = list.first()
                    Text(
                        buildList {
                            add(if (f.type == "series") "Série" else "Filme")
                            f.genres.take(3).forEach { add(genrePt(it)) }
                        }.joinToString("  •  "),
                        color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = TV_SIDE.dp, top = 10.dp),
                    )
                }
            }
        } else {
            item {
                Text(
                    "Sua lista está vazia. Use “Minha lista” em qualquer título para guardá-lo aqui.",
                    color = TvSoft, fontSize = 15.sp, modifier = Modifier.padding(horizontal = TV_SIDE.dp, vertical = 18.dp),
                )
            }
        }
        if (cont.isNotEmpty()) item(key = "cont") {
            Column {
                TvRowTitle("Continuar assistindo")
                LazyRow(contentPadding = PaddingValues(horizontal = TV_SIDE.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(contUnique, key = { it.key }, contentType = { "continue" }) { e -> TvContinueCard(e, vm, memory, "mc") }
                }
            }
        }
        if (liked.isNotEmpty()) item(key = "liked") {
            Column {
                TvRowTitle("Títulos que você curtiu")
                TvPosterRow(likedMetas, vm, memory, "liked")
            }
        }
        if (hist.isNotEmpty()) item(key = "hist") {
            Column {
                TvRowTitle("Assistidos recentemente")
                LazyRow(contentPadding = PaddingValues(horizontal = TV_SIDE.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(histUnique, key = { it.key }, contentType = { "recent" }) { e ->
                        val m = e.toMeta()
                        PosterCard(m, Modifier.width(230.dp), fixedLandscape = true, focusMemory = memory, focusKey = "h:${e.key}", title = vm.title(m), onFocused = { vm.preloadClip(m) }) { vm.openDetail(m) }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Preferências

private class PrefItem(val icon: String, val title: String, val sub: String, val action: () -> Unit)

@Composable
fun TvPreferences(vm: AppViewModel) {
    var editProfile by remember { mutableStateOf(false) }
    var editPin by remember { mutableStateOf<String?>(null) }
    var askPin by remember { mutableStateOf(false) }
    val name = vm.user?.name ?: return
    val items = remember(vm.addons.size, vm.profiles.size, name) {
        listOf(
            PrefItem("lang", "Idiomas e legendas", "Áudio, legendas e aparência das legendas") {
                if (vm.profileNeedsPin(name)) askPin = true else { editPin = null; editProfile = true }
            },
            PrefItem("access", "Acessibilidade", "Recursos de acessibilidade") { vm.openPage("acessibilidade") },
            PrefItem("cog", "Configurações de reprodução", "Reprodução, downloads e atualizações") { vm.openPage("settings") },
            PrefItem("puzzle", "Add-ons", "${(vm.addons.size - 1).coerceAtLeast(0)} instalado(s), além do acervo livre") { vm.openPage("addons") },
            PrefItem("download", "Downloads", "Títulos baixados neste aparelho") { vm.openPage("downloads") },
            PrefItem("clock", "Histórico", "Tudo o que você já assistiu") { vm.openPage("hist") },
            PrefItem("heart", "Apoie o Netcine", "Doação via Pix para ajudar no desenvolvimento") { vm.openPage("doacao") },
            PrefItem("user", "Conta", "Dados do perfil e do aplicativo") { vm.openPage("conta") },
            PrefItem("help", "Ajuda", "Dúvidas frequentes") { vm.openPage("ajuda") },
        )
    }
    val first = remember { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(editProfile) {
            if (!editProfile) {
                delay(80)
                runCatching { first.requestFocus() }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize()
                .then(if (BuildConfig.TV) Modifier.tvFocusGate(editProfile) else Modifier)
                .padding(horizontal = 120.dp, vertical = 22.dp),
        ) {
            Text("Preferências", color = TvSoft, fontSize = 18.sp, modifier = Modifier.padding(bottom = 8.dp))
            LazyColumn(
                Modifier.clip(RoundedCornerShape(14.dp)).background(TvCard),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                items(items.size, key = { "pref_$it" }, contentType = { "pref" }) { i ->
                    val p = items[i]
                    var f by remember { mutableStateOf(false) }
                    Row(
                        Modifier
                            .then(if (i == 0) Modifier.focusRequester(first) else Modifier)
                            .fillMaxWidth()
                            .onFocusChanged { f = it.isFocused }
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (f) Color.White.copy(alpha = 0.16f) else Color.Transparent)
                            .border(if (f) 2.dp else 0.dp, if (f) Color.White else Color.Transparent, RoundedCornerShape(10.dp))
                            .clickable(onClick = p.action)
                            .padding(horizontal = 18.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(44.dp)) { LIcon(p.icon, Color.White, 24.dp, stroke = 1.8f) }
                        Column(Modifier.weight(1f)) {
                            Text(p.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text(p.sub, color = TvSoft, fontSize = 11.5.sp, modifier = Modifier.padding(top = 1.dp))
                        }
                        LIcon("chev", TvSoft, 20.dp, stroke = 2f)
                    }
                    if (i < items.size - 1) Box(Modifier.fillMaxWidth().padding(horizontal = 26.dp).height(1.dp).background(Color.White.copy(alpha = 0.08f)))
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = editProfile,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(180)),
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                key(name, editPin) {
                    EditProfileScreen(vm, name, pin = editPin, onBack = { editProfile = false })
                }
            }
        }
    }
    if (askPin) {
        ProfilePinDialog(
            vm = vm,
            name = name,
            onDismiss = { askPin = false },
            onOk = { pin -> askPin = false; editPin = pin; editProfile = true },
        )
    }
}

// ---------------------------------------------------------------- Detalhes

@Composable
fun TvDetailScreen(vm: AppViewModel, d: DetailState) {
    val m = d.meta ?: d.seed
    val isSeries = m.type == "series"
    val u = vm.user
    val t = remember(m, u) { vm.target(m) }
    val seasons = remember(m) { vm.seasonsOf(m).filter { it > 0 } }
    val season = if (d.season > 0) d.season else ((t.video?.season ?: 0).takeIf { it > 0 } ?: seasons.firstOrNull() ?: 1)
    val eps = remember(m, season) { vm.sortedVideos(m).filter { it.season == season && season > 0 } }
    val inList = vm.inList(m)
    val rating = vm.ratingOf(m)
    val pool = remember(vm.homeRows, vm.parentalVersion, vm.parentalSetting()) {
        vm.allowedMetas(vm.homeRows.flatMap { it.items })
    }
    // Semelhanças cruzam o catálogo: calcula fora da thread principal.
    var similar by remember(m.id) { mutableStateOf<List<Meta>?>(null) }
    LaunchedEffect(m.id, pool) {
        similar = null
        similar = withContext(Dispatchers.Default) { Recs.similar(m, pool, 12, alreadyUnique = true) }
    }
    val sound = TrailerSound.enabled
    // Na TV o trailer também começa sozinho assim que o clipe chega (som
    // desligado por padrão); o player só é montado quando ele existe.
    var trailerPaused by remember(m.id) { mutableStateOf(false) }
    var trailerStarted by remember(m.id) { mutableStateOf(false) }
    // Começa limpo na TV também: os controles só aparecem ao tocar/OK no vídeo.
    var trailerControls by remember(m.id) { mutableStateOf(false) }
    var trailerTouch by remember(m.id) { mutableStateOf(0) }
    var trailerPlayFocused by remember(m.id) { mutableStateOf(false) }
    val trailerCtl = remember(m.id) { TrailerController() }
    val play = remember { FocusRequester() }
    val memory = remember { TvFocusMemory() }
    val listState = rememberLazyListState()
    val headerPx = with(LocalDensity.current) { 400.dp.roundToPx() }

    LaunchedEffect(m.id) {
        // Só o trailer principal: a lista completa não é usada na TV e
        // atrasava a abertura com buscas extras.
        vm.loadTrailer(m)
    }
    if (BuildConfig.TV) {
        val blocked = (vm.playing != null || vm.playerOpening)
        LaunchedEffect(m.id, blocked) {
            if (!blocked) {
                delay(80)
                // Voltando do player: devolve o foco ao episódio que a pessoa acabou de ver.
                if (!memory.restore()) runCatching { play.requestFocus() }
            }
        }
    }
    val activeClip = vm.trailerClip(m)
    val quickPending = vm.trailerPending(m)
    val autoPreviewOn = vm.autoPreview
    val trailerOn = activeClip != null && vm.playing == null && !vm.playerOpening
    LaunchedEffect(activeClip?.id, trailerOn, autoPreviewOn) {
        trailerCtl.reset()
        trailerControls = false
        if (trailerOn && activeClip != null) {
            if (autoPreviewOn) {
                trailerStarted = true
                trailerPaused = false
            } else {
                trailerStarted = false
                trailerPaused = true
            }
        } else {
            trailerStarted = false
            trailerPaused = true
            trailerPlayFocused = false
        }
    }
    // Pausa automática ao rolar: basta o trailer perder 25% da altura; para
    // retomar sozinho ele precisa voltar ao topo (offset 0 e primeiro item).
    val trailerNear by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 &&
                listState.firstVisibleItemScrollOffset < (headerPx * 0.25f).toInt()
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
            // Mesmo comportamento do celular: com a prévia desligada, sair do
            // foco volta para a capa (o play é manual); com a prévia ligada,
            // sair só pausa e voltar ao topo retoma sozinho.
            if (!autoPreviewOn && trailerStarted) {
                trailerPaused = true
                trailerStarted = false
            }
        } else if (trailerAtTop) {
            trailerVisible = true
            if (autoPreviewOn && trailerOn && !trailerStarted) {
                trailerStarted = true
                trailerPaused = false
            }
        }
    }
    val trailerPlaying = trailerOn && trailerVisible && !trailerPaused
    // Marca "trailer visto" quando o player está realmente tocando no topo.
    LaunchedEffect(trailerOn, trailerStarted, trailerPaused, trailerPlaying, m.id) {
        if (trailerOn && trailerStarted && trailerPlaying) vm.trailerSeen(m)
    }
    // Se os controles sumirem com o foco no botão do trailer, o controle remoto pode
    // ficar sem alvo: devolve o foco ao botão principal antes de esconder.
    fun hideTrailerControls() {
        if (trailerPlayFocused) {
            trailerPlayFocused = false
            runCatching { play.requestFocus() }
        }
        trailerControls = false
    }
    // Controles somem sozinhos depois do tempo padrão, tocando ou pausado na mão.
    // Se o foco estiver no botão do trailer, hideTrailerControls() devolve o foco
    // ao botão principal antes de esconder; sobre a capa quem aparece é o botão com anel.
    LaunchedEffect(trailerControls, trailerPaused, trailerTouch, trailerStarted, trailerPlayFocused, trailerVisible) {
        if (trailerStarted && trailerControls && trailerVisible) {
            delay(4000)
            hideTrailerControls()
        }
    }
    LaunchedEffect(trailerVisible) {
        if (!trailerVisible && trailerStarted) hideTrailerControls()
    }

    fun playMain() {
        if (isSeries && m.videos.isEmpty()) vm.quickPlay(m) else vm.playVideo(m, t.video)
    }

    fun touchTrailer() {
        trailerControls = true
        trailerTouch++
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 48.dp)) {
            item {
                Box(Modifier.fillMaxWidth().height(400.dp).background(Color.Black).clipToBounds()) {
                    Cover(
                        m.background ?: m.poster, vm.title(m), Modifier.fillMaxSize(),
                        fallbackUrl = Artwork.poster(m.poster), id = m.id, kind = "background",
                        fit = Artwork.isChannel(m) || m.background.isNullOrBlank(),
                        plainDark = Artwork.isChannel(m),
                    )
                    when (TrailerDetailPolicy.state(quickPending, activeClip != null)) {
                        TrailerDetailPolicy.PreviewState.LOADING -> CircularProgressIndicator(
                            color = Color.White.copy(alpha = 0.85f),
                            strokeWidth = 2.dp,
                            modifier = Modifier.align(Alignment.Center).size(30.dp),
                        )
                        TrailerDetailPolicy.PreviewState.UNAVAILABLE -> TvButton(
                            "Tentar prévia", "replay", false,
                            modifier = Modifier.align(Alignment.Center),
                        ) { vm.retryTrailer(m) }
                        TrailerDetailPolicy.PreviewState.READY -> Unit
                    }
                    if (trailerOn && activeClip != null) {
                        Box(Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(16f / 9f)) {
                            // Antes de apertar o play, a capa do título fica à mostra (nenhum
                            // player montado, então não existe retângulo preto nem autoplay).
                            if (trailerStarted) {
                                TrailerPlayer(
                                    clip = activeClip, sound = sound,
                                    modifier = Modifier.fillMaxSize(),
                                    playing = trailerPlaying,
                                    controller = trailerCtl,
                                    audioLang = vm.preferredAudioLang(),
                                    onFailed = { vm.trailerFailed(m, activeClip) },
                                )
                                if (!trailerVisible) {
                                    // Capa só fora de foco; pausado na mão em foco fica o frame
                                    // parado do trailer no segundo em que pausou.
                                    Cover(
                                        m.background ?: m.poster, vm.title(m), Modifier.fillMaxSize(),
                                        fallbackUrl = Artwork.poster(m.poster), id = m.id, kind = "background",
                                        fit = Artwork.isChannel(m) || m.background.isNullOrBlank(),
                                        plainDark = Artwork.isChannel(m),
                                    )
                                }
                            }
                            TrailerOverlay(
                                controller = trailerCtl,
                                paused = trailerPaused || !trailerVisible,
                                controlsShown = trailerControls,
                                soundOn = sound,
                                cover = !trailerStarted || !trailerVisible,
                                onTap = {
                                    if (trailerStarted && trailerVisible) {
                                        if (trailerControls) hideTrailerControls() else touchTrailer()
                                    }
                                },
                                onTogglePause = {
                                    if (!trailerStarted) {
                                        trailerStarted = true
                                        trailerPaused = false
                                        trailerVisible = true
                                    } else if (trailerPlaying) {
                                        trailerPaused = true
                                    } else {
                                        trailerPaused = false
                                        trailerVisible = true
                                    }
                                    touchTrailer()
                                },
                                onToggleSound = {
                                    TrailerSound.toggle()
                                    touchTrailer()
                                },
                                onSeek = { ms -> trailerCtl.seekTo(ms) },
                                onInteract = { trailerTouch++ },
                                onPlayFocusChanged = { trailerPlayFocused = it },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color.Black)))
                    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.6f), 0.6f to Color.Transparent)))
                    Column(
                        Modifier.align(Alignment.BottomStart).padding(start = TV_SIDE.dp, bottom = 22.dp).fillMaxWidth(0.6f),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Cover(
                            m.logo, vm.title(m), Modifier.width(320.dp).height(84.dp),
                            id = m.id, kind = "logo", fit = true,
                            placeholder = {
                                Text(vm.title(m), color = Color.White, fontSize = 36.sp, lineHeight = 40.sp, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            TvButton(if (t.resume) "Continuar" else "Assistir", "play", true, focusRequester = play) { playMain() }
                            TvCircleButton(if (inList) "check" else "plus") { vm.toggleList(m) }
                            TvCircleButton("thumb", active = rating > 0) { vm.rate(m, 1) }
                            TvCircleButton("thumb", active = rating == -1, rotate = 180f) { vm.rate(m, -1) }
                            TvCircleButton(
                                if (vm.dlLookKey(t.video?.id ?: m.id).state == DlState.Done) "downloaded" else "download",
                            ) { vm.download(m, t.video) }
                            if (trailerOn) TvCircleButton(if (sound) "volume" else "mute") { TrailerSound.toggle() }
                        }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = TV_SIDE.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                    Column(Modifier.weight(1.6f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            (m.releaseInfo?.take(4))?.takeIf { it.isNotBlank() }?.let { Text(it, color = Color.White, fontSize = 14.sp) }
                            m.ageRating?.takeIf { it.isNotBlank() }?.let {
                                Text(
                                    it, color = Color.White, fontSize = 12.sp,
                                    modifier = Modifier.border(1.dp, Color(0xFF8A8A8F), RoundedCornerShape(3.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                            if (isSeries && seasons.isNotEmpty()) {
                                val numbered = seasons.filter { it > 0 }
                                val n = numbered.maxOrNull()?.coerceAtLeast(numbered.size) ?: seasons.size
                                Text(if (n == 1) "1 temporada" else "$n temporadas", color = Color.White, fontSize = 14.sp)
                            }
                            if (!isSeries) runtimeShort(m.runtime)?.let { Text(it, color = Color.White, fontSize = 14.sp) }
                        }
                        if (isSeries && t.video != null && t.resume) {
                            val e = t.entry
                            val frac = if (t.isNext) 0f else if (e != null && e.dur > 0) e.pos.toFloat() / e.dur else 0f
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "T${t.video.season}:E${t.video.episode} \"${vm.title(t.video.title)}\"",
                                    color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                TvRemainingRow(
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
                                TvRemainingRow(
                                    frac = if (e.dur > 0) e.pos.toFloat() / e.dur else 0f,
                                    label = "Tempo\nrestante: ${remainingLabel(e.pos, e.dur)}",
                                )
                            }
                        }
                        // Série já iniciada: a sinopse principal é a do episódio em
                        // destaque; sem episódio/sinopse, mantém a descrição geral.
                        val tvStartedEpisode = isSeries && t.video != null && t.resume
                        val tvEp = if (tvStartedEpisode && t.video != null) vm.episodeSynopsis(m, t.video) else null
                        val synopsis = tvEp ?: vm.synopsis(m)
                        if (synopsis.isNotBlank()) Text(synopsis, color = Color.White, fontSize = 15.sp, lineHeight = 22.sp)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (m.cast.isNotEmpty()) TvLabeled("Estrelando", m.cast.take(3).joinToString(", ") + if (m.cast.size > 3) "... mais" else "")
                        if (isSeries) {
                            val creators = m.creators.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                            if (creators.isNotEmpty()) TvLabeled("Criação", creators.joinToString(", "))
                        } else {
                            val rawDirector = m.director?.takeIf { it.isNotBlank() }
                                ?: m.creators.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                                    .joinToString(", ").takeIf { it.isNotBlank() }
                            if (!rawDirector.isNullOrBlank()) {
                                val directors = rawDirector.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
                                TvLabeled("Direção", directors.ifBlank { rawDirector })
                            }
                        }
                    }
                }
            }
            if (isSeries && eps.isNotEmpty()) {
                item {
                    Column(Modifier.padding(top = 22.dp)) {
                        Text("Episódios", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = TV_SIDE.dp))
                        if (seasons.size > 1) {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = TV_SIDE.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(seasons.distinct(), key = { it }) { s ->
                                    TvSeasonChip(vm.seasonLabel(m, s), s == season) { d.season = s }
                                }
                            }
                        }
                    }
                }
                items(eps.size, key = { i -> "${i}_${eps[i].id}" }, contentType = { "episode" }) { i -> TvEpisodeRow(vm, m, eps[i], i + 1, memory) }
            }
            val sim = similar
            if (!sim.isNullOrEmpty()) {
                item(key = "similar", contentType = "similar") {
                    Column(Modifier.padding(top = 20.dp)) {
                        TvRowTitle("Títulos semelhantes")
                        TvPosterRow(sim, vm)
                    }
                }
            }
        }
    }
}

@Composable
private fun TvRemainingRow(frac: Float, label: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        ProgressLine(frac, Modifier.weight(1f), height = 3.dp, track = Color(0xFF989898), color = Gold)
        if (label.isNotBlank()) {
            Column(
                Modifier.padding(start = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                label.split('\n').forEach { line ->
                    Text(
                        line, color = Color(0xFFB3B3B3), fontSize = 14.sp, lineHeight = 18.sp,
                        textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun TvLabeled(label: String, value: String) {
    Text(
        androidx.compose.ui.text.buildAnnotatedString {
            withStyle(androidx.compose.ui.text.SpanStyle(color = Color(0xFF8A8A8F))) { append("$label: ") }
            append(value)
        },
        color = Color.White, fontSize = 13.sp, lineHeight = 19.sp,
    )
}

@Composable
private fun TvSeasonChip(label: String, selected: Boolean, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Text(
        label,
        color = if (f) Color.Black else Color.White,
        fontSize = 14.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        modifier = Modifier
            .onFocusChanged { f = it.isFocused }
            .clip(RoundedCornerShape(50))
            .background(if (f) Color.White else if (selected) Color.White.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun TvEpisodeRow(vm: AppViewModel, m: Meta, v: Video, n: Int, memory: TvFocusMemory) {
    val e = vm.entryFor(v, m)
    val frac = when {
        e == null -> 0f
        e.done -> 1f
        e.dur > 0 -> e.pos.toFloat() / e.dur
        else -> 0f
    }
    var f by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp)
            .focusRequester(memory.requester(v.id))
            .onFocusChanged { f = it.isFocused; if (it.isFocused) memory.lastKey = v.id }
            .clip(RoundedCornerShape(10.dp))
            .background(if (f) Color.White.copy(alpha = 0.14f) else Color.Transparent)
            .border(if (f) 2.dp else 0.dp, if (f) Color.White else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable { vm.playVideo(m, v) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${if (v.episode > 0) v.episode else n}", color = Color.White, fontSize = 26.sp,
                textAlign = TextAlign.Center, modifier = Modifier.width(48.dp),
            )
            Box(Modifier.width(190.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(5.dp))) {
                Cover(v.thumbnail ?: m.background, v.title, Modifier.fillMaxSize(), fallbackUrl = Artwork.poster(m.poster), id = v.id, kind = "thumb")
                if (f) Box(Modifier.align(Alignment.Center)) { PlayCircle(34.dp) }
                if (frac > 0f) ProgressLine(frac, Modifier.align(Alignment.BottomCenter))
            }
            Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        vm.episodeTitle(m, v), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    runtimeShort(v.runtime)?.let { Text(it, color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(start = 12.dp)) }
                }
                val overview = vm.episodeSynopsis(m, v) ?: Synopsis.fallbackEpisode(m, v.season, v.episode)
                if (overview.isNotBlank()) Text(overview, color = TvSoft, fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 48.dp).height(1.dp).background(Color.White.copy(alpha = 0.08f)))
}
