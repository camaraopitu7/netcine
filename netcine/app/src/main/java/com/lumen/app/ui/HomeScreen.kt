package com.lumen.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lumen.app.AppViewModel
import com.lumen.app.Artwork
import com.lumen.app.BuildConfig
import com.lumen.app.HomeCurator
import com.lumen.app.Meta
import com.lumen.app.Recs
import com.lumen.app.WatchEntry
import com.lumen.app.dedupeMetas
import com.lumen.app.genrePt
import com.lumen.app.metaKey
import com.lumen.app.toMeta

@Composable
fun HomeScreen(vm: AppViewModel) {
    val u = vm.user ?: return
    // O catálogo bruto continua sendo o pool (busca, filtros, recomendações);
    // as fileiras exibidas vêm da curadoria híbrida (homeFeed).
    // parentalVersion entra nas chaves para editar o controle parental refiltrar na hora.
    val parentalKey = vm.parentalVersion to vm.parentalSetting()
    val catalogRows = remember(vm.homeRows, u.name, parentalKey) { vm.allowedRows(vm.homeRows) }
    val rows = remember(vm.homeFeed, u.name, parentalKey) { vm.allowedRows(vm.homeFeed) }
    // homeRows já sai canônico (sem repetidos e com nomes em pt-BR) do loadHome;
    // refazer o dedupe aqui na thread principal era um dos picos do ANR.
    val pool = remember(catalogRows) { catalogRows.flatMap { it.items } }
    // Recomendações estáveis da sessão: só mudam por consumo, busca, lista ou avaliação.
    val ranked = remember(vm.recs, u.name, parentalKey) { vm.allowedMetas(vm.recs) }
    val hasTaste = Recs.hasTaste(u)
    // O destaque só é trocado quando os catálogos terminam de chegar: antes cada
    // linha que carregava já trocava o título em cena e a abertura parecia quebrada.
    // O destaque e as sugestões ficam no ViewModel: trocar de aba não recria
    // a abertura nem apaga a linha "Porque você...".
    // Enquanto o feed curado não está pronto, as linhas já guardadas/em cache aparecem
    // na hora (dados locais primeiro); quando a curadoria termina, o feed a substitui.
    val feedRows = remember(rows, catalogRows, vm.homeFeedReady) {
        if (rows.isNotEmpty() || vm.homeFeedReady) rows else catalogRows
    }
    LaunchedEffect(feedRows, ranked, vm.homeLoading, vm.homeFeedReady, hasTaste) {
        if (feedRows.isEmpty() && ranked.isEmpty()) return@LaunchedEffect
        // Perfil novo: o destaque é o primeiro título real de "Em alta".
        // Com sinais de gosto: o primeiro das escolhas personalizadas.
        val pick = if (!hasTaste) {
            feedRows.firstOrNull { HomeCurator.isTrending(it) }
                ?.items?.firstOrNull { !Artwork.isChannel(it) }
                ?: feedRows.firstNotNullOfOrNull { row -> row.items.firstOrNull { !Artwork.isChannel(it) } }
                ?: ranked.firstOrNull { !Artwork.isChannel(it) }
        } else {
            // O destaque precisa de um fundo bonito de verdade: nada de canal de TV nem capa só vertical.
            ranked.firstOrNull { !Artwork.isChannel(it) && !it.background.isNullOrBlank() }
                ?: ranked.firstOrNull { !Artwork.isChannel(it) && (it.poster != null || it.background != null) }
                ?: ranked.firstOrNull()
                ?: feedRows.firstOrNull { HomeCurator.isTrending(it) }
                    ?.items?.firstOrNull { !Artwork.isChannel(it) }
                ?: feedRows.firstNotNullOfOrNull { row -> row.items.firstOrNull { !Artwork.isChannel(it) } }
        }
        if (pick != null) {
            val settled = !vm.homeLoading && (vm.homeFeedReady || feedRows.isEmpty())
            // Com a Home já carregando em segundo plano, não troca o destaque já visível a cada lote.
            if (vm.homeHero == null || settled) vm.updateHomeHero(pick)
        }
    }
    val featured = vm.homeHero?.takeIf { vm.allowsMeta(it) }
    val tint = featured?.let { hueColor(it.name, 0.25f) } ?: Color.Black
    val filter = vm.homeFilter

    // Estas contas varrem histórico e catálogos: antes rodavam a cada recomposição
    // dentro da lista (travando a rolagem); agora só quando os dados mudam.
    val picks = remember(vm.homePicks, parentalKey) { vm.allowedMetas(vm.homePicks) }
    val cont = remember(u.history, parentalKey) { vm.continueList() }
    val loved = remember(u.ratings, u.list, ranked, parentalKey) {
        Recs.lovedBase(u)?.takeIf { vm.allowsMeta(it) }
    }
    // As semelhanças varrem o catálogo inteiro: saem da thread principal para a
    // abertura ficar fluida mesmo com histórico e lista grandes.
    val likeLoved = vm.homeLikeLoved
    LaunchedEffect(loved, ranked) {
        if (loved == null) {
            if (likeLoved.isNotEmpty()) vm.updateHomeLikeLoved(emptyList())
        } else {
            vm.updateHomeLikeLoved(withContext(Dispatchers.Default) { Recs.similar(loved, ranked, 14, alreadyUnique = true) })
        }
    }
    val lw = remember(u.history, parentalKey) {
        Recs.lastWatched(u)?.takeIf { vm.allowsMeta(it.toMeta()) }
    }
    // Filtros e fileiras sem repetição mudam pouco; não precisam ser refeitos a
    // cada recomposição (ex.: a cada progresso salvo pelo player).
    val contUnique = remember(cont) { cont.distinctBy { it.key } }
    // Fileiras podem repetir o mesmo título (catálogos diferentes). A chave ganha um
    // sufixo por ocorrência para a LazyColumn não descartar nenhuma delas.
    val rowKeys = remember(feedRows) {
        val seen = HashMap<String, Int>()
        feedRows.map { row ->
            val n = (seen[row.title] ?: 0) + 1
            seen[row.title] = n
            (row.title + "#" + n) to row
        }
    }
    val shown = remember(filter, pool, u.list, parentalKey) {
        when (filter) {
            null -> emptyList()
            "list" -> vm.allowedMetas(dedupeMetas(u.list.map { it.toMeta() }))
            else -> pool.filter { it.type == filter }
        }
    }
    // Dividir em linhas da grade é barato, mas não precisa ser refeito a cada recomposição.
    val gridChunks = remember(shown) { shown.chunked(if (BuildConfig.TV) 6 else 3) }
    val sim = vm.homeSimilar
    LaunchedEffect(lw, pool) {
        if (lw == null) {
            if (sim.isNotEmpty()) vm.updateHomeSimilar(emptyList())
        } else if (pool.isNotEmpty()) {
            vm.updateHomeSimilar(withContext(Dispatchers.Default) { Recs.similar(lw.toMeta(), pool, alreadyUnique = true) })
        }
    }
    HomePreload(feedRows, ranked)

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(260.dp).background(Brush.verticalGradient(listOf(tint, Color.Black))))
        Column(Modifier.fillMaxSize()) {
            // Cabeçalho do Início: a marca do Netcine e o nome da aba, como na referência.
            // O perfil continua disponível em Minha Netcine, na barra de baixo.
            Row(
                Modifier.statusBarsPadding().fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NetcineMark(height = 26.dp)
                Text(
                    "Início",
                    color = Color.White,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 9.dp),
                )
                Box(Modifier.weight(1f))
                CastButton(25.dp)
                Box(
                    Modifier.clip(RoundedCornerShape(50)).clickable { vm.downloadsOpen = true }.padding(9.dp),
                ) { LIcon("download", Color.White, 25.dp, stroke = 1.8f) }
                Box(Modifier.clip(CircleShape).clickable { vm.openNotifications() }.padding(9.dp)) {
                    LIcon("bell", Color.White, 25.dp, stroke = 1.8f)
                    if (vm.hasNotifications()) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 2.dp)
                                .size(7.dp).clip(CircleShape).background(Gold),
                        )
                    }
                }
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 130.dp)) {
            // A estrutura (cabeçalho/abas e o que já existe localmente) aparece na hora;
            // só os blocos sem dados ainda mostram esqueleto, sem esconder a Home inteira.
            item(key = "chips") { Chips(vm) }

            if (filter != null) {
                // "Continuar assistindo" não some só porque um chip de filtro está ativo.
                if (cont.isNotEmpty()) continueRow(contUnique, vm, "filtered")
                if (shown.isEmpty() && !vm.homeLoading) {
                    item(key = "grid_empty") {
                        Text(
                            if (filter == "list") "Sua lista está vazia. Toque em “Minha lista” em qualquer título."
                            else "Nada para mostrar ainda.",
                            color = Muted, modifier = Modifier.padding(24.dp),
                        )
                    }
                }
                gridRows(gridChunks, vm)
            } else {
                when {
                    featured != null -> item(key = "hero") { HeroCard(featured, vm) }
                    vm.homeLoading || !vm.homeFeedReady -> item(key = "hero_loading") { HeroSkeleton() }
                }

                if (cont.isNotEmpty()) continueRow(contUnique, vm, "home")
                // Perfil novo não tem fileira personalizada nem "Em alta no Netcine":
                // o destaque e as primeiras fileiras já são o catálogo editorial real.
                if (hasTaste && picks.isNotEmpty()) {
                    item { SectionTitle("Escolhas para você") }
                    item { PosterRow(picks, vm) }
                    if (loved != null && likeLoved.size >= 4) {
                        item { SectionTitle("Porque você gostou de ${vm.title(loved)}") }
                        item { PosterRow(likeLoved, vm) }
                    }
                    if (lw != null && sim.isNotEmpty()) {
                        item { SectionTitle("Porque você assistiu ${vm.title(lw.name, lw.id)}") }
                        item { PosterRow(sim, vm) }
                    }
                }
                if (feedRows.isNotEmpty()) {
                    items(rowKeys, key = { it.first }, contentType = { "row" }) { (_, row) ->
                        Column {
                            SectionTitle(row.title)
                            PosterRow(row.items, vm)
                        }
                    }
                } else if (vm.homeLoading || !vm.homeFeedReady) {
                    item(key = "rows_loading") { HomeRowsSkeleton() }
                }
                if (!vm.homeLoading && vm.homeFeedReady && rows.isEmpty() && feedRows.isEmpty()) item(key = "empty") {
                    Text(
                        when {
                            catalogRows.isEmpty() -> "Não consegui carregar os catálogos agora. Os servidores dos add-ons podem estar fora do ar — puxe para atualizar ou instale outro add-on em Minha Netcine > Add-ons."
                            vm.homeFeed.isNotEmpty() -> "Nada disponível para a classificação deste perfil. Ajuste o controle parental em Minha Netcine."
                            else -> "Você já viu tudo por aqui. Descubra novidades na aba Buscar."
                        },
                        color = Muted, modifier = Modifier.padding(24.dp),
                    )
                }
            }
            }
        }
    }
}

/** Esqueleto só do destaque enquanto nenhum dado local/de rede chegou. */
@Composable
private fun HeroSkeleton() {
    Box(
        Modifier.fillMaxWidth()
            .padding(horizontal = if (BuildConfig.TV) 48.dp else 16.dp, vertical = if (BuildConfig.TV) 18.dp else 16.dp)
            .aspectRatio(if (BuildConfig.TV) 16f / 6.5f else 4f / 5f)
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.055f)),
    )
}

/** Esqueleto das primeiras fileiras quando ainda não há catálogo em cache. */
@Composable
private fun HomeRowsSkeleton() {
    Column {
        Box(
            Modifier.padding(start = if (BuildConfig.TV) 48.dp else 16.dp, top = 12.dp, bottom = 12.dp)
                .width(150.dp).height(18.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.White.copy(alpha = 0.08f)),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = if (BuildConfig.TV) 48.dp else 16.dp),
            horizontalArrangement = Arrangement.spacedBy(if (BuildConfig.TV) 16.dp else 10.dp),
        ) {
            items(4) {
                Box(
                    Modifier.width(if (BuildConfig.TV) 196.dp else 118.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.07f)),
                )
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.continueRow(
    contUnique: List<WatchEntry>,
    vm: AppViewModel,
    keyPrefix: String,
) {
    item(key = "${keyPrefix}_continue_title") { SectionTitle("Continuar assistindo") }
    item(key = "${keyPrefix}_continue_row") {
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(contUnique, key = { it.key }, contentType = { "continue" }) { e -> ContinueCard(e, vm) }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.gridRows(chunks: List<List<Meta>>, vm: AppViewModel) {
    // Três colunas feitas com linhas, para continuar dentro da mesma lista rolável.
    // Na televisão cabem seis colunas. A fileira inteira usa uma só geometria
    // (deitada quando canal é maioria): nada de retângulo alto ao lado de um baixo.
    val cols = if (BuildConfig.TV) 6 else 3
    items(chunks.size, key = { i -> "grid$i" }, contentType = { "grid" }) { i ->
        val land = chunks[i].count { Artwork.isChannel(it) } > chunks[i].size / 2
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = if (BuildConfig.TV) 48.dp else 16.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(if (BuildConfig.TV) 16.dp else 10.dp),
        ) {
            chunks[i].forEach { m ->
                PosterCard(
                    m, Modifier.weight(1f), fixedLandscape = land, title = vm.title(m),
                    onFocused = { vm.preloadClip(m) },
                ) { vm.openDetail(m) }
            }
            repeat(cols - chunks[i].size) { Box(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun Chips(vm: AppViewModel) {
    val opts = listOf("Séries" to "series", "Filmes" to "movie", "Minha lista" to "list")
    Row(
        Modifier.horizontalScroll(rememberScrollState())
            .padding(horizontal = if (BuildConfig.TV) 48.dp else 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(if (BuildConfig.TV) 12.dp else 8.dp),
    ) {
        if (vm.homeFilter != null) {
            Box(
                Modifier.clip(RoundedCornerShape(50)).border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(50))
                    .clickable { vm.homeFilter = null }.padding(horizontal = 12.dp, vertical = 8.dp),
            ) { LIcon("close", Color.White, 16.dp) }
        }
        opts.forEach { (label, key) ->
            val on = vm.homeFilter == key
            Box(
                Modifier.bounceClick(onClick = { vm.homeFilter = if (on) null else key })
                    .clip(RoundedCornerShape(50))
                    .background(if (on) Color.White else Color.Black.copy(alpha = 0.3f))
                    .border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(50))
                    .padding(horizontal = if (BuildConfig.TV) 22.dp else 16.dp, vertical = if (BuildConfig.TV) 12.dp else 8.dp),
            ) { Text(label, color = if (on) Color.Black else Color.White, fontWeight = FontWeight.SemiBold, fontSize = if (BuildConfig.TV) 17.sp else 14.sp) }
        }
    }
}

@Composable
private fun HeroCard(m: Meta, vm: AppViewModel) {
    val t = vm.target(m)
    val inList = vm.inList(m)
    if (BuildConfig.TV) {
        HeroCardTv(m, vm, t.resume, inList)
        return
    }
    Box(
        Modifier.fillMaxWidth().padding(16.dp).aspectRatio(4f / 5f).clip(RoundedCornerShape(18.dp))
            .clickable { vm.openDetail(m) },
    ) {
        // Usa o fundo de tela do catálogo quando existe: a capa vertical costuma ter
        // o título grande desenhado embaixo e ele ficava atrás dos gêneros e botões.
        Cover(m.background ?: m.poster, vm.title(m), Modifier.fillMaxSize(), fallbackUrl = m.poster, id = m.id, kind = "background")
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.10f),
                    0.45f to Color.Transparent,
                    0.68f to Color.Black.copy(alpha = 0.72f),
                    1f to Color.Black.copy(alpha = 0.96f),
                ),
            ),
        )
        // Título, gêneros e botões ocupam a largura toda, centralizados: a capa
        // nunca fica "torta" nem deslocada para um lado.
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                vm.title(m),
                color = Color.White,
                fontSize = 25.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.Black,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            if (m.genres.isNotEmpty()) {
                Text(
                    m.genres.take(3).joinToString(" • ") { genrePt(it) }, color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // Estilo do streaming: Assistir em cima e Minha lista embaixo (largura toda).
            val playLabel = when {
                t.resume -> "Continuar"
                m.type == "series" -> "Assistir à série"
                else -> "Assistir"
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(top = 2.dp)) {
                BigButton(playLabel, "play", true, Modifier.fillMaxWidth()) { vm.quickPlay(m) }
                BigButton("Minha lista", if (inList) "check" else "plus", false, Modifier.fillMaxWidth()) { vm.toggleList(m) }
            }
        }
    }
}

/** Destaque da edição de TV: faixa larga 16:7 com o título à esquerda, como
 *  nos grandes streamings de televisão — legível de longe e sem desperdiçar a tela. */
@Composable
private fun HeroCardTv(m: Meta, vm: AppViewModel, resume: Boolean, inList: Boolean) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 48.dp, vertical = 18.dp)
            .aspectRatio(16f / 6.5f).clip(RoundedCornerShape(18.dp))
            .clickable { vm.openDetail(m) },
    ) {
        Cover(m.background ?: m.poster, vm.title(m), Modifier.fillMaxSize(), fallbackUrl = m.poster, id = m.id, kind = "background")
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    0f to Color.Black.copy(alpha = 0.88f),
                    0.55f to Color.Black.copy(alpha = 0.45f),
                    1f to Color.Transparent,
                ),
            ),
        )
        Column(
            Modifier.align(Alignment.CenterStart).fillMaxWidth(0.66f).padding(start = 36.dp, end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Como na TV dos grandes streamings: o logotipo do título em vez do texto.
            Cover(
                m.logo, vm.title(m), Modifier.width(440.dp).height(92.dp),
                id = m.id, kind = "logo", fit = true,
                placeholder = {
                    Text(
                        vm.title(m),
                        color = Color.White,
                        fontSize = 40.sp,
                        lineHeight = 44.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
            if (m.genres.isNotEmpty()) {
                Text(
                    m.genres.take(3).joinToString(" • ") { genrePt(it) },
                    color = Color.White.copy(alpha = 0.9f), fontSize = 17.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 6.dp)) {
                BigButton(if (resume) "Continuar" else "Assistir", "play", true, Modifier.width(250.dp)) { vm.quickPlay(m) }
                BigButton("Minha lista", if (inList) "check" else "plus", false, Modifier.width(250.dp)) { vm.toggleList(m) }
            }
        }
    }
}

@Composable
fun BigButton(text: String, icon: String, primary: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.bounceClick(onClick = onClick).clip(RoundedCornerShape(10.dp))
            .background(if (primary) Color.White else Color.White.copy(alpha = 0.22f))
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LIcon(icon, if (primary) Color.Black else Color.White, 20.dp)
        Text(text, color = if (primary) Color.Black else Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun PosterRow(list: List<Meta>, vm: AppViewModel) {
    // Uma geometria só por fileira, decidida pela maioria: canal de TV ao lado
    // de filme/série nunca fica menor nem maior que os vizinhos.
    // Todas as listas recebidas aqui já são canônicas (fileiras do Início ou
    // resultado de Recs.similar), então não precisa deduplicar na composição.
    val distinct = list
    val channels = remember(distinct) { distinct.count { Artwork.isChannel(it) } > distinct.size / 2 }
    val cardWidth = when {
        BuildConfig.TV && channels -> 320.dp
        BuildConfig.TV -> 230.dp
        channels -> 162.dp
        else -> 118.dp
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = if (BuildConfig.TV) 48.dp else 16.dp),
        horizontalArrangement = Arrangement.spacedBy(if (BuildConfig.TV) 20.dp else 10.dp),
    ) {
        items(distinct, key = { metaKey(it) }, contentType = { "poster" }) { m ->
            PosterCard(
                m, Modifier.width(cardWidth), fixedLandscape = channels, title = vm.title(m),
                onFocused = { vm.preloadClip(m) },
            ) { vm.openDetail(m) }
        }
    }
}

@Composable
private fun ContinueCard(e: WatchEntry, vm: AppViewModel) {
    val frac = if (e.dur > 0) e.pos.toFloat() / e.dur else 0f
    val hasArt = !e.background.isNullOrBlank() || !e.poster.isNullOrBlank() || Artwork.posterFallbacks(e.id).isNotEmpty()
    Column(Modifier.bounceClick { vm.quickPlay(e.toMeta()) }.width(if (BuildConfig.TV) 300.dp else 210.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))) {
            Cover(
                e.background ?: e.poster,
                vm.title(e.name, e.id), Modifier.fillMaxSize(),
                fallbackUrl = Artwork.poster(e.poster), id = e.id, kind = "thumb",
            )
            if (hasArt) Box(Modifier.align(Alignment.Center)) { PlayCircle(40.dp) }
            ProgressLine(frac, Modifier.align(Alignment.BottomCenter))
        }
        Text(
            if (e.type == "series" && e.season > 0) "${vm.title(e.name, e.id)} · T${e.season}:E${e.episode}" else vm.title(e.name, e.id),
            color = Muted, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
