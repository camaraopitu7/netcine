package com.lumen.app.ui

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.Artwork
import com.lumen.app.BuildConfig
import com.lumen.app.Meta
import com.lumen.app.Recs
import com.lumen.app.SearchRank
import com.lumen.app.dedupeMetas
import com.lumen.app.genrePt
import com.lumen.app.metaKey
import com.lumen.app.metaStateKey
import com.lumen.app.searchCardInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

private class SearchRow(val title: String, val items: List<Meta>, val titleMeta: Meta? = null)

/**
 * Monta as categorias dos resultados, como na Netflix: primeiro o que combina com o que foi digitado,
 * depois listas relacionadas (mesmos gêneros, parecidos, mais séries, mais filmes).
 * A ordem de relevância vem pronta do SearchRank; aqui só separamos as fileiras e
 * garantimos que nenhuma obra apareça de novo nas listas relacionadas.
 */
private fun buildRows(results: List<Meta>, pool: List<Meta>): List<SearchRow> {
    if (results.isEmpty()) return emptyList()
    val ranked = dedupeMetas(results)
    if (ranked.isEmpty()) return emptyList()
    // A lista completa é canônica: os primeiros `ranked.size` itens são as
    // versões juntadas dos resultados. Assim as chaves de exclusão são sempre
    // calculadas sobre o mesmo registro que será exibido nas fileiras.
    val all = SearchRank.suppressUnbackedHomonyms(
        dedupeMetas(ranked + pool).distinctBy { metaKey(it) },
    )
    if (all.isEmpty()) return emptyList()
    val topCount = minOf(12, ranked.size, all.size)
    val top = all.take(topCount)
    val rows = ArrayList<SearchRow>()
    rows += SearchRow("Principais sugestões", top)
    // Exclusão por chave canônica já calculada, em O(1) por item. A lista `all`
    // acabou de passar pelo dedupe (que junta ids/grafias diferentes da mesma
    // obra), então a chave de estado identifica cada título sem repetir trabalho.
    // Antes cada comparação chamava sameTitle, que recalcula nome localizado e
    // variantes: com ~1.300 títulos no catálogo eram centenas de milhares de
    // comparações e a busca ficava minutos "carregando" sem mostrar nada.
    val shown = HashSet<String>(256)
    top.forEach { shown += metaKey(it) }
    fun fresh(list: List<Meta>, limit: Int): List<Meta> {
        val out = ArrayList<Meta>(limit)
        for (c in list) {
            if (out.size >= limit) break
            if (metaKey(c) !in shown) out += c
        }
        return out
    }
    fun mark(list: List<Meta>) { list.forEach { shown += metaKey(it) } }
    val best = top.first()

    // Mesmos gêneros do melhor resultado, separados em séries e filmes.
    best.genres.take(3).forEach { g ->
        listOf("series" to "Séries de", "movie" to "Filmes de").forEach { (type, label) ->
            val list = fresh(all.filter { it.type == type && g in it.genres }, 15)
            if (list.size >= 4) {
                rows += SearchRow("$label ${genrePt(g).lowercase()}", list)
                mark(list)
            }
        }
    }
    val like = Recs.similar(
        best,
        all.filter { metaKey(it) !in shown },
        15,
        alreadyUnique = true,
    )
    if (like.size >= 4) {
        rows += SearchRow("Parecidos com", like, titleMeta = best)
        mark(like)
    }

    val rest = all.drop(topCount).filter { metaKey(it) !in shown }
    val moreSeries = fresh(rest.filter { it.type == "series" }, 20)
    if (moreSeries.size >= 3) {
        rows += SearchRow("Mais séries", moreSeries)
        mark(moreSeries)
    }
    val moreMovies = fresh(rest.filter { it.type == "movie" }, 20)
    if (moreMovies.size >= 3) rows += SearchRow("Mais filmes", moreMovies)
    return rows
}

/** Plano B: se a montagem das fileiras falhar, os resultados ainda aparecem numa lista só. */
private fun fallbackRows(results: List<Meta>): List<SearchRow> {
    val list = runCatching {
        SearchRank.suppressUnbackedHomonyms(dedupeMetas(results))
    }.getOrDefault(results)
        .distinctBy { metaKey(it) }.take(40)
    return if (list.isEmpty()) emptyList() else listOf(SearchRow("Resultados", list))
}

private const val SEARCH_HINT = "Busque séries, filmes, jogos..."

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(vm: AppViewModel) {
    val u = vm.user ?: return
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val parentalKey = vm.parentalVersion to vm.parentalSetting()
    val pool = remember(vm.homeRows, u.name, parentalKey) {
        vm.allowedMetas(vm.homeRows.flatMap { it.items }).filter { !Artwork.isChannel(it) }
    }
    // Recomendações estáveis da sessão, adaptadas ao consumo/buscas recentes.
    // Lista ampliada (era 12): mais que o dobro para rolar sem parar cedo.
    val suggestions = remember(vm.recs, u.name, parentalKey) { vm.allowedMetas(vm.recs).take(28) }
    val visibleResults = remember(vm.results, u.name, parentalKey) { vm.allowedMetas(vm.results) }
    // Monta as fileiras fora da thread principal: dedupe e localização de títulos
    // são custosos e não podem travar a digitação nem a rolagem.
    val rows by produceState(
        initialValue = emptyList<SearchRow>(),
        key1 = visibleResults,
        key2 = pool,
    ) {
        // Cada add-on responde em um instante; espera as respostas se assentarem
        // por um instante antes de montar as fileiras, em vez de refazer tudo a
        // cada uma delas. A falha de um caso isolado nunca deixa a tela vazia.
        delay(120)
        value = withContext(Dispatchers.Default) {
            runCatching { buildRows(visibleResults, pool) }.getOrElse { fallbackRows(visibleResults) }
        }
    }
    // A lista já sai sem títulos repetidos; guardar evita refazer o distinct a
    // cada recomposição enquanto a pessoa digita ou rola.
    val uniqueRows = remember(rows) { rows.distinctBy { it.titleMeta?.id ?: it.title } }

    // Título "Buscar" e botão de transmitir ficam recolhidos enquanto o teclado está
    // aberto ou enquanto a pessoa rola o conteúdo para baixo. Reaparecem com uma
    // animação leve ao fechar o teclado (voltar) ou ao puxar a lista para baixo.
    val autoFocusOnOpen = remember { vm.searchFocusPending }
    var headerVisible by remember { mutableStateOf(!autoFocusOnOpen) }
    val imeVisible = WindowInsets.isImeVisible
    var lastIme by remember { mutableStateOf(imeVisible) }
    var suppressImeShow by remember { mutableStateOf(false) }
    val imeNow by rememberUpdatedState(imeVisible)

    // Primeira abertura ou volta pelo "voltar": já foca o campo e abre o teclado.
    // Se o usuário fechou o teclado e trocou de aba manualmente, não reabre.
    LaunchedEffect(Unit) {
        if (vm.consumeSearchFocus()) {
            headerVisible = false
            delay(220)
            runCatching { focusRequester.requestFocus() }
            delay(70)
            keyboard?.show()
        }
    }
    LaunchedEffect(imeVisible) {
        val wasVisible = lastIme
        lastIme = imeVisible
        if (imeVisible) {
            headerVisible = false
        } else if (wasVisible) {
            // Se o teclado saiu por causa de uma rolagem, a direção do gesto é
            // quem manda no cabeçalho; ao sair pelo "voltar", ele reaparece.
            if (suppressImeShow) suppressImeShow = false else headerVisible = true
        }
    }
    DisposableEffect(Unit) {
        onDispose { keyboard?.hide() }
    }

    val scrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val y = available.y
                if (y < -1f || y > 1f) {
                    if (imeNow) {
                        suppressImeShow = true
                        focus.clearFocus(force = true)
                        keyboard?.hide()
                    }
                    headerVisible = y > 0f
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                val y = available.y
                if (y < -1f) headerVisible = false
                else if (y > 1f) headerVisible = true
                return Offset.Zero
            }
        }
    }

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotEmpty()) {
                vm.onQuery(spoken)
                focus.clearFocus(force = true)
                keyboard?.hide()
                headerVisible = true
            }
        }
    }
    val launchVoice: () -> Unit = {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PROMPT, SEARCH_HINT)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try {
            voiceLauncher.launch(intent)
        } catch (_: Exception) {
            vm.toast("Reconhecimento de voz indisponível neste aparelho.")
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().nestedScroll(scrollConnection)) {
        AnimatedVisibility(
            visible = headerVisible,
            enter = fadeIn(tween(180)) + expandVertically(tween(220), expandFrom = Alignment.Top) +
                slideInVertically(tween(220)) { -it / 3 },
            exit = fadeOut(tween(120)) + shrinkVertically(tween(200), shrinkTowards = Alignment.Top) +
                slideOutVertically(tween(200)) { -it / 3 },
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Buscar",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                CastButton(size = 25.dp)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth()
                .height(46.dp)
                .background(Color(0xFF2B2B2D)).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LIcon("search", Color(0xFFB3B3B8), 24.dp, stroke = 1.8f)
            Box(Modifier.weight(1f).padding(start = 14.dp)) {
                if (vm.query.isEmpty()) {
                    Text(
                        SEARCH_HINT,
                        color = Color(0xFFB3B3B8),
                        fontSize = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = vm.query,
                    onValueChange = vm::onQuery,
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 17.sp),
                    cursorBrush = SolidColor(Color.White),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                )
            }
            if (vm.query.isEmpty()) {
                Box(
                    Modifier.clip(CircleShape).clickable(onClick = launchVoice).padding(7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LIcon("mic", Color(0xFFB3B3B8), 24.dp, stroke = 1.8f)
                }
            } else {
                Box(Modifier.clickable { vm.onQuery("") }.padding(4.dp)) {
                    LIcon("close", Color(0xFFD0D0D4), 24.dp, stroke = 1.8f)
                }
            }
        }

        // Sugestões e resultados vivem em cenas separadas para o voltar limpar a
        // pesquisa com uma transição suave (resultados saem pela direita, sugestões
        // entram pela esquerda), em vez de trocar o conteúdo de repente.
        AnimatedContent(
            targetState = vm.query.isBlank(),
            transitionSpec = {
                if (targetState) {
                    (fadeIn(tween(200)) + slideInHorizontally(tween(260, easing = Motion.Push)) { -it / 9 }) togetherWith
                        (fadeOut(tween(140)) + slideOutHorizontally(tween(190)) { it / 9 })
                } else {
                    (fadeIn(tween(200)) + slideInHorizontally(tween(260, easing = Motion.Push)) { it / 9 }) togetherWith
                        (fadeOut(tween(140)) + slideOutHorizontally(tween(190)) { -it / 9 })
                }
            },
            modifier = Modifier.fillMaxSize(),
            label = "searchMode",
        ) { showSuggestions ->
            if (showSuggestions) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 130.dp)) {
                    item {
                        Text(
                            if (Recs.hasTaste(u)) "Sugestões para você" else "Séries e filmes recomendados",
                            fontWeight = FontWeight.Bold, fontSize = 19.sp,
                            modifier = Modifier.padding(start = 13.dp, top = 22.dp, bottom = 8.dp),
                        )
                    }
                    if (suggestions.isEmpty()) item { Text("Carregando sugestões…", color = Muted, modifier = Modifier.padding(13.dp)) }
                    items(suggestions, key = { "g_" + metaKey(it) }, contentType = { "suggestion" }) { m ->
                        Box(Modifier.padding(horizontal = 13.dp)) { TitleRow(m, { vm.openDetail(m) }, { vm.quickPlay(m) }, title = vm.title(m)) }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 130.dp)) {
                    if (vm.searching && visibleResults.isEmpty()) item {
                        Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Gold) }
                    }
                    if (vm.searched && !vm.searching && visibleResults.isEmpty()) item {
                        Text("Nada encontrado para “${vm.query}”.", color = Muted, modifier = Modifier.padding(13.dp).padding(top = 12.dp))
                    }
                    items(uniqueRows, key = { "row_" + it.title }, contentType = { "category" }) { row ->
                        CategoryRow(row, vm, vm.query)
                    }
                }
            }
        }
    }
}

/**
 * Uma categoria: título e capas rolando para o lado. A fileira inteira usa uma
 * só proporção (deitada quando canal é maioria): canal de TV e filme/série
 * ficam exatamente do mesmo tamanho, lado a lado.
 */
@Composable
private fun CategoryRow(row: SearchRow, vm: AppViewModel, query: String) {
    val landscape = row.items.count { Artwork.isChannel(it) } > row.items.size / 2
    val listState = rememberLazyListState()
    val topKey = row.items.firstOrNull()?.let { metaKey(it) }.orEmpty()
    // A LazyRow guarda como âncora o item que estava visível. Quando os add-ons
    // respondem em etapas e um resultado mais relevante entra no começo, essa
    // âncora antiga fica no índice 0 e esconde o novo melhor resultado à esquerda.
    // Voltamos ao início nesses refinamentos, mas nunca durante uma rolagem manual.
    var userMoved by remember { mutableStateOf(false) }
    var autoScroll by remember { mutableStateOf(false) }
    var lastQuery by remember { mutableStateOf(query) }
    var lastTop by remember { mutableStateOf(topKey) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to listState.firstVisibleItemIndex }
            .collect { (scrolling, index) ->
                if (scrolling && !autoScroll) userMoved = true
                else if (!scrolling && index == 0) userMoved = false
            }
    }
    LaunchedEffect(query, topKey) {
        val queryChanged = query != lastQuery
        val topChanged = topKey != lastTop
        lastQuery = query
        lastTop = topKey
        if (queryChanged || (topChanged && !userMoved)) {
            if (queryChanged) userMoved = false
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                autoScroll = true
                try {
                    listState.scrollToItem(0)
                    // Deixa o snapshotFlow observar o fim da rolagem automática antes
                    // de voltar a tratar qualquer rolagem como gesto da pessoa.
                    withFrameNanos { }
                } finally {
                    autoScroll = false
                }
            }
            userMoved = false
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 22.dp)) {
        val heading = row.titleMeta?.let { "Parecidos com ${vm.title(it)}" } ?: row.title
        Text(
            heading, fontWeight = FontWeight.Bold,
            fontSize = if (BuildConfig.TV) 24.sp else 19.sp,
            modifier = Modifier.padding(start = if (BuildConfig.TV) 48.dp else 13.dp, bottom = 8.dp),
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val card = when {
                BuildConfig.TV && landscape -> 300.dp
                BuildConfig.TV -> 200.dp
                else -> maxWidth * 0.28f
            }
            LazyRow(
                state = listState,
                contentPadding = PaddingValues(horizontal = if (BuildConfig.TV) 48.dp else 13.dp),
                horizontalArrangement = Arrangement.spacedBy(if (BuildConfig.TV) 16.dp else 6.dp),
            ) {
                items(row.items, key = { metaKey(it) }, contentType = { "category_poster" }) { m ->
                    val ch = Artwork.isChannel(m)
                    Column(Modifier.width(card)) {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(if (landscape) 16f / 9f else 2f / 3f)
                                .clip(RoundedCornerShape(4.dp)).bounceClick { vm.openDetail(m) },
                        ) {
                            Cover(
                                m.poster ?: m.background, vm.title(m), Modifier.fillMaxSize(),
                                fallbackUrl = m.background, id = m.id,
                                kind = if (ch || landscape) "background" else "poster",
                                fit = ch, plainDark = ch,
                            )
                        }
                        // Ano e tipo logo abaixo da capa: títulos homônimos (ex.: "Os Vingadores"
                        // de 1961, 1998, 2012 e 2024) deixam de parecer repetidos.
                        val info = if (ch) "" else searchCardInfo(m)
                        if (info.isNotEmpty()) {
                            Text(
                                info, color = Muted, fontSize = 11.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
