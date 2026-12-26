package com.lumen.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.Artwork
import com.lumen.app.BuildConfig
import com.lumen.app.Meta
import com.lumen.app.Recs
import com.lumen.app.WatchEntry
import com.lumen.app.dedupeMetas
import com.lumen.app.metaKey
import com.lumen.app.metaStateKey
import com.lumen.app.normalizeStateKey
import com.lumen.app.toMeta

private val Hairline = Color(0xFF8E8E93)
private val Blue = Color(0xFF4A5DF0)
private val Card = Color(0xFF17171A)
private val CardLine = Color(0xFF2A2A2E)

/** Na televisão a tela é larga: sem teto, 30% da largura viraria capa gigante. */
private fun tvWidth(maxWidth: Dp, frac: Float, tvMax: Dp): Dp =
    if (BuildConfig.TV) minOf(maxWidth * frac, tvMax) else maxWidth * frac

/** Proporção padrão das capas em pé: a mesma em todas as fileiras, como na referência. */
private const val POSTER_RATIO = 1.45f
private const val CONTINUE_RATIO = 1.35f
private const val RECENT_RATIO = 16f / 9f

/**
 * Tela "Minha Netcine", na ordem e no estilo do print de referência:
 * cabeçalho do perfil, Downloads, Continuar assistindo, Curtiu, Minha lista,
 * Trailers assistidos, Assistidos recentemente, bastidores e convite aos downloads.
 */
@Composable
fun MinhaNetcineHome(vm: AppViewModel) {
    val u = vm.user ?: return
    val parentalKey = vm.parentalVersion to vm.parentalSetting()
    val pool = remember(vm.homeRows, u.name, parentalKey) {
        vm.allowedMetas(vm.homeRows.flatMap { it.items }).filter { !Artwork.isChannel(it) }
    }
    // Listas derivadas do histórico só mudam quando o histórico muda de fato.
    val history = remember(u.history, parentalKey) { vm.historyList() }
    val cont = remember(u.history, parentalKey) { vm.continueList() }
    val contUnique = remember(cont) { cont.distinctBy { it.key } }
    val historyUnique = remember(history) { history.take(12).distinctBy { it.key } }

    // Títulos que o usuário curtiu ou amou (avaliação 1 ou 2), com capa de onde der para achar.
    val liked = remember(pool, u.ratedTitles, u.list, u.ratings, history, parentalKey) {
        val known = HashMap<String, Meta>()
        fun putKnown(m: Meta) {
            known.putIfAbsent(metaStateKey(m), m)
            known.putIfAbsent(normalizeStateKey(m.id), m)
        }
        pool.forEach { putKnown(it) }
        u.ratedTitles.forEach { putKnown(it.toMeta()) }
        u.list.forEach { putKnown(it.toMeta()) }
        history.forEach { putKnown(it.toMeta()) }
        vm.allowedMetas(dedupeMetas(
            u.ratings.filterValues { it > 0 }.keys
                .mapNotNull { known[normalizeStateKey(it)] ?: known[it] },
        ))
    }
    val saved = remember(u.list, parentalKey) { vm.allowedMetas(dedupeMetas(u.list.map { it.toMeta() })) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        // O cabeçalho do perfil fica fixo no topo; só o conteúdo abaixo rola.
        Header(vm, u.name)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 130.dp)) {
            DownloadsCard { vm.downloadsOpen = true }

            if (cont.isNotEmpty()) {
            Heading("Continuar assistindo")
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val w = tvWidth(maxWidth, 0.30f, 250.dp)
                LazyRow(contentPadding = PaddingValues(horizontal = 15.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    items(contUnique, key = { it.key }, contentType = { "continue" }) { e -> ContinueTile(vm, e, w) }
                }
            }
        }

        if (liked.isNotEmpty()) {
            Heading("Séries e filmes que você curtiu")
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val w = tvWidth(maxWidth, 0.30f, 240.dp)
                LazyRow(contentPadding = PaddingValues(horizontal = 15.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    items(liked, key = { metaKey(it) }, contentType = { "liked" }) { m ->
                        Column(Modifier.width(w)) {
                            PosterTile(m, w, vm.title(m)) { vm.openDetail(m) }
                            Row(
                                Modifier.fillMaxWidth().clickable { vm.share(m) }.padding(top = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LIcon("share", Color.White, 18.dp, stroke = 1.8f)
                                Text("Compartilhar", fontSize = 14.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
                            }
                        }
                    }
                }
            }
        }

        // Minha lista agora mora aqui, sempre visível. O "Ver tudo" abre a página completa.
        HeadingRow("Minha lista", onAll = { vm.openPage("list") })
        if (saved.isEmpty()) {
            Text(
                "Sua lista está vazia. Toque em “Minha lista” em qualquer título para guardar aqui.",
                color = Muted, fontSize = 15.sp, lineHeight = 21.sp,
                modifier = Modifier.padding(start = 15.dp, end = 15.dp, bottom = 4.dp),
            )
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val w = tvWidth(maxWidth, 0.40f, 280.dp)
                LazyRow(contentPadding = PaddingValues(horizontal = 15.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(saved, key = { metaKey(it) }, contentType = { "list" }) { m ->
                        PosterTile(m, w, vm.title(m)) { vm.openDetail(m) }
                    }
                }
            }
        }

        if (u.trailers.isNotEmpty()) {
            val trailers = remember(u.trailers) { dedupeMetas(u.trailers.map { it.toMeta() }) }
            Heading("Trailers assistidos")
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val w = tvWidth(maxWidth, 0.30f, 240.dp)
                LazyRow(contentPadding = PaddingValues(horizontal = 15.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    items(trailers, key = { metaKey(it) }, contentType = { "trailer" }) { m ->
                        PosterTile(m, w, vm.title(m)) { vm.openDetail(m) }
                    }
                }
            }
        }

        if (history.isNotEmpty()) {
            HeadingRow("Assistidos recentemente", onAll = { vm.openPage("hist") })
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val w = tvWidth(maxWidth, 0.56f, 380.dp)
                LazyRow(contentPadding = PaddingValues(horizontal = 15.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(historyUnique, key = { it.key }, contentType = { "recent" }) { e -> RecentTile(vm, e, w) }
                }
            }
        }

        val behind = remember(vm.recs, parentalKey) { vm.allowedMetas(vm.recs).take(6) }
        if (behind.isNotEmpty()) {
            Heading("Conheça os bastidores")
            Text(
                "Acesse conteúdo exclusivo, como prévias, novidades, vídeos extras e muito mais",
                color = Muted, fontSize = 17.sp, lineHeight = 25.sp,
                modifier = Modifier.padding(start = 15.dp, end = 15.dp, bottom = 12.dp),
            )
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val w = tvWidth(maxWidth, 0.31f, 240.dp)
                LazyRow(contentPadding = PaddingValues(horizontal = 15.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(behind, key = { metaKey(it) }, contentType = { "behind" }) { m ->
                        Column(Modifier.width(w).bounceClick { vm.openDetail(m) }.clip(RoundedCornerShape(4.dp)).background(Card)) {
                            Cover(
                                m.poster ?: m.background, vm.title(m), Modifier.fillMaxWidth().aspectRatio(1f / 1.1f),
                                id = m.id, kind = "poster",
                            )
                            Text("Saiba mais", fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp))
                        }
                    }
                }
            }
        }

        // Convite para os downloads, com os pôsteres em leque.
        Text("Ative o Downloads para você", fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 25.dp, end = 25.dp, top = 38.dp, bottom = 12.dp))
        Text(
            "Baixe filmes e séries para assistir sem internet, então sempre vai ter algo para assistir.",
            color = Muted, fontSize = 17.sp, lineHeight = 26.sp,
            modifier = Modifier.padding(start = 25.dp, end = 25.dp, bottom = 14.dp),
        )
        val fan = remember(pool) { pool.take(3) }
        if (fan.size == 3) {
            Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.align(Alignment.BottomCenter).size(240.dp).clip(CircleShape).background(Color(0xFF1C1C1F)))
                FanCard(fan[0], vm.title(fan[0]), -9f, (-72).dp, 104.dp)
                FanCard(fan[2], vm.title(fan[2]), 9f, 72.dp, 104.dp)
                FanCard(fan[1], vm.title(fan[1]), 0f, 0.dp, 126.dp)
            }
        }
        Box(
            Modifier.padding(horizontal = 25.dp, vertical = 20.dp).fillMaxWidth().height(50.dp).clip(RoundedCornerShape(4.dp))
                .background(Blue).clickable { vm.downloadsOpen = true },
            contentAlignment = Alignment.Center,
        ) { Text("Configurar", fontSize = 19.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

/** Cabeçalho: perfil à esquerda, atalhos de TV, downloads e notificações à direita. */
@Composable
private fun Header(vm: AppViewModel, name: String) {
    Row(
        Modifier.fillMaxWidth().padding(start = 15.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.clickable { vm.showProfileSheet = true }, verticalAlignment = Alignment.CenterVertically) {
            ProfileAvatar(name, 34.dp)
            Text(
                name,
                fontSize = 23.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 9.dp),
            )
            Box(Modifier.padding(start = 3.dp)) { LIcon("chev", Color.White, 16.dp, stroke = 2.4f) }
        }
        Box(Modifier.weight(1f))
        CastButton(25.dp)
        Box(Modifier.clip(CircleShape).clickable { vm.downloadsOpen = true }.padding(9.dp)) {
            LIcon("download", Color.White, 25.dp, stroke = 1.8f)
        }
        Box(Modifier.clip(CircleShape).clickable { vm.openNotifications() }.padding(9.dp)) {
            LIcon("bell", Color.White, 25.dp, stroke = 1.8f)
            // O pontinho vermelho aparece quando há novidades na página de notificações.
            if (vm.hasNotifications()) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 2.dp)
                        .size(7.dp).clip(CircleShape).background(Gold),
                )
            }
        }
    }
}

@Composable
private fun DownloadsCard(onClick: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 15.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(Card).border(1.dp, CardLine, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LIcon("download", Color.White, 25.dp, stroke = 1.8f)
        Column(Modifier.weight(1f).padding(start = 13.dp, end = 10.dp)) {
            Text("Downloads", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text("Os filmes e séries baixados ficam aqui.", color = Muted, fontSize = 15.sp, modifier = Modifier.padding(top = 3.dp))
        }
        LIcon("chev", Color.White, 18.dp, stroke = 2f, rotate = -90f)
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 15.dp, end = 15.dp, top = 26.dp, bottom = 10.dp))
}

@Composable
private fun HeadingRow(text: String, onAll: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 15.dp, end = 12.dp, top = 26.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Row(Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onAll).padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ver tudo", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.padding(start = 2.dp)) { LIcon("chev", Color.White, 18.dp, stroke = 2.4f, rotate = -90f) }
        }
    }
}

@Composable
private fun PosterTile(m: Meta, w: Dp, title: String, onClick: () -> Unit) {
    // Mesma proporção para tudo na fileira; canal aparece inteiro (fit), com o
    // fundo desfocado preenchendo o retângulo — mesma altura dos vizinhos.
    Cover(
        m.poster ?: m.background, title,
        Modifier.width(w).aspectRatio(1f / POSTER_RATIO).clip(RoundedCornerShape(4.dp)).bounceClick(onClick = onClick),
        fallbackUrl = m.background, id = m.id, kind = if (Artwork.isChannel(m)) "background" else "poster",
        fit = Artwork.isChannel(m), plainDark = Artwork.isChannel(m),
    )
}

/** Cartão de "Continuar assistindo": pôster com play, barra fina e os botões de detalhes e opções. */
@Composable
private fun ContinueTile(vm: AppViewModel, e: WatchEntry, w: Dp) {
    val frac = if (e.dur > 0) (e.pos.toFloat() / e.dur).coerceIn(0f, 1f) else 0f
    val art = e.poster ?: e.background
    val hasArt = !art.isNullOrBlank() || Artwork.posterFallbacks(e.id).isNotEmpty()
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.width(w).clip(RoundedCornerShape(6.dp)).background(Color(0xFF1B1B1E))) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f / CONTINUE_RATIO).bounceClick { vm.quickPlay(e.toMeta()) }) {
            Cover(
                e.poster, vm.title(e.name, e.id), Modifier.fillMaxSize(),
                fallbackUrl = e.background, id = e.id, kind = "poster",
            )
            // Sem capa de verdade, a bolinha de play solta no vazio parecia um erro.
            if (hasArt) {
                Box(Modifier.align(Alignment.Center)) { PlayCircle(w * 0.36f, ring = Color.White, ringWidth = 2.dp, fill = 0.5f) }
            }
        }
        Box(Modifier.fillMaxWidth().height(3.dp).background(Color(0xFF5A5A5E))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(Gold))
        }
        Row(Modifier.fillMaxWidth().height(42.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).fillMaxHeight().clickable { vm.openDetail(e.toMeta()) }, contentAlignment = Alignment.Center) {
                LIcon("info", Color.White, 28.dp, stroke = 1.5f)
            }
            Box(Modifier.width(1.dp).height(19.dp).background(Hairline.copy(alpha = 0.5f)))
            Box(Modifier.weight(1f).fillMaxHeight().clickable { menu = true }, contentAlignment = Alignment.Center) {
                LIcon("kebab", Color.White, 24.dp, stroke = 1.6f)
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Remover de Continuar assistindo") }, onClick = { menu = false; vm.removeFromHistory(e.toMeta()) })
                }
            }
        }
    }
}

/** Cartão de "Assistidos recentemente": capa 16:9 com compartilhar e opções, e a legenda do episódio embaixo. */
@Composable
private fun RecentTile(vm: AppViewModel, e: WatchEntry, w: Dp) {
    var menu by remember { mutableStateOf(false) }
    val caption = if (e.type == "series" && e.season > 0) "T${e.season}:E${e.episode} ${vm.title(e.epTitle)}".trim() else vm.title(e.name, e.id)
    Column(Modifier.width(w)) {
        Box(Modifier.fillMaxWidth().aspectRatio(RECENT_RATIO).clip(RoundedCornerShape(4.dp)).bounceClick { vm.openDetail(e.toMeta()) }) {
            Cover(
                e.background, vm.title(e.name, e.id), Modifier.fillMaxSize(),
                fallbackUrl = e.poster, id = e.id, kind = "background",
            )
            Row(Modifier.align(Alignment.BottomEnd).padding(end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.clickable { vm.share(e.toMeta()) }.padding(8.dp)) { LIcon("share", Color.White, 24.dp, stroke = 1.8f) }
                Box(Modifier.clickable { menu = true }.padding(8.dp)) {
                    LIcon("kebab", Color.White, 24.dp, stroke = 1.8f)
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Remover do histórico") }, onClick = { menu = false; vm.removeFromHistory(e.toMeta()) })
                    }
                }
            }
        }
        Text(
            caption, color = Muted, fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun FanCard(m: Meta, title: String, angle: Float, dx: Dp, w: Dp) {
    Box(
        Modifier.graphicsLayer { translationX = dx.toPx(); rotationZ = angle }
            .width(w).aspectRatio(1f / POSTER_RATIO).clip(RoundedCornerShape(6.dp)),
    ) {
        Cover(m.poster ?: m.background, title, Modifier.fillMaxSize(), id = m.id, kind = "poster")
    }
}
