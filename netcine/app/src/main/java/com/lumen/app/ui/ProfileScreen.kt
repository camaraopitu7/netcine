package com.lumen.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.Artwork
import com.lumen.app.BuildConfig
import com.lumen.app.toMeta
import kotlinx.coroutines.delay

@Composable
fun ProfileScreen(vm: AppViewModel) {
    if (vm.user == null) return
    // Entrar e sair das telas internas (Configurações, Add-ons...) desliza lateralmente.
    AnimatedContent(
        targetState = vm.page,
        transitionSpec = {
            val forward = vm.pageForward && targetState != null
            val spec = if (forward) {
                slideInHorizontally(tween(320, easing = LinearOutSlowInEasing)) { it }
                    .togetherWith(slideOutHorizontally(tween(320, easing = LinearOutSlowInEasing)) { -it / 5 } + fadeOut(tween(320)))
            } else {
                (slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { -it / 5 } + fadeIn(tween(260)))
                    .togetherWith(slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { it })
            }
            spec.targetContentZIndex = if (forward) 1f else -1f
            spec
        },
        label = "profilePages",
    ) { pg ->
        Box(Modifier.fillMaxSize().background(Color.Black)) { ProfileScreenBody(vm, pg) }
    }
}

@Composable
private fun ProfileScreenBody(vm: AppViewModel, page: String?) {
    val u = vm.user ?: return
    // Downloads tem tela própria, com o atalho de TV e o convite para ativar.
    if (page == "downloads") {
        DownloadsScreen(vm) { vm.backPage() }
        return
    }
    if (page == "prefs") { if (BuildConfig.TV) TvPreferences(vm) else SettingsScreen(vm); return }
    if (page == "settings") { SettingsScreen(vm); return }
    if (page == "doacao") { DonationScreen(vm); return }
    if (page == "list") { ListPage(vm); return }
    if (page != null) {
        val title = when (page) {
            "list" -> "Minha lista"
            "hist" -> "Histórico"
            "addons" -> "Add-ons"
            "conta" -> "Conta"
            "ajuda" -> "Ajuda"
            else -> "Preferências"
        }
        val backFocus = remember { FocusRequester() }
        val blocked = vm.detail != null || vm.playing != null || vm.downloadsOpen || vm.showProfileSheet
        if (BuildConfig.TV) {
            LaunchedEffect(page, blocked) {
                if (!blocked) {
                    delay(80)
                    runCatching { backFocus.requestFocus() }
                }
            }
        }
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(38.dp).clip(CircleShape).background(Panel2)
                        .then(if (BuildConfig.TV) Modifier.focusRequester(backFocus) else Modifier)
                        .clickable { vm.backPage() },
                    contentAlignment = Alignment.Center,
                ) { LIcon("back", Color.White, 20.dp) }
                Text(title, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(start = 12.dp))
            }
            Box(Modifier.weight(1f)) {
                when (page) {
                    "list" -> ListPage(vm)
                    "hist" -> HistoryPage(vm)
                    "addons" -> AddonsScreen(vm)
                    "conta" -> AccountPage(vm)
                    "ajuda" -> HelpPage(vm)
                    else -> PrefsPage(vm)
                }
            }
        }
        return
    }

    if (BuildConfig.TV) TvMyNetcine(vm) else MinhaNetcineHome(vm)
}

@Composable
internal fun MenuRow(icon: String, label: String, count: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LIcon(icon, Gold, 22.dp)
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 14.dp))
        if (count.isNotEmpty()) Text(count, color = Muted)
    }
}

@Composable
private fun ListPage(vm: AppViewModel) {
    val saved = vm.user?.list ?: emptyList()
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(520); loaded = true }
    var filter by remember { mutableStateOf<String?>(null) }
    var sort by remember { mutableStateOf(0) }
    var sortMenu by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf(false) }
    val started = vm.historyList().map { it.id }.toSet()
    val sortNames = listOf("Sugeridos", "A a Z", "Adicionados primeiro")
    var shown = saved.reversed()
    shown = when (filter) {
        "new" -> shown.filter { it.id !in started }
        "started" -> shown.filter { it.id in started }
        "series" -> shown.filter { it.type == "series" }
        "movie" -> shown.filter { it.type == "movie" }
        else -> shown
    }
    shown = when (sort) {
        1 -> shown.sortedBy { it.name.lowercase() }
        2 -> shown.reversed()
        else -> shown
    }
    val thumbW = if (BuildConfig.TV) 220.dp else 150.dp
    val backFocus = remember { FocusRequester() }
    val sortFirst = remember { FocusRequester() }
    if (BuildConfig.TV) {
        val blocked = vm.detail != null || vm.playing != null || vm.downloadsOpen || vm.showProfileSheet
        LaunchedEffect(blocked) {
            if (!blocked) {
                delay(80)
                runCatching { backFocus.requestFocus() }
            }
        }
        LaunchedEffect(sortMenu) {
            if (sortMenu) {
                delay(80)
                runCatching { sortFirst.requestFocus() }
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(38.dp).clip(CircleShape)
                    .then(if (BuildConfig.TV) Modifier.focusRequester(backFocus) else Modifier)
                    .clickable { vm.backPage() },
                contentAlignment = Alignment.Center,
            ) {
                LIcon("back", Color.White, 22.dp)
            }
            Text("Minha lista", fontSize = 21.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f).padding(start = 12.dp))
            if (saved.isNotEmpty()) {
                Box(Modifier.size(38.dp).clip(CircleShape).clickable { edit = !edit }, contentAlignment = Alignment.Center) {
                    LIcon(if (edit) "check" else "edit", Color.White, 22.dp)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.12f)))
        Column(Modifier.padding(start = 16.dp)) {
            Column(Modifier.width(IntrinsicSize.Max)) {
                Text("Séries e filmes", fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 10.dp))
                Box(Modifier.fillMaxWidth().height(3.dp).background(Gold))
            }
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("new" to "Não iniciados", "started" to "Iniciados", "series" to "Séries", "movie" to "Filmes").forEach { (k, label) ->
                val on = filter == k
                Text(
                    label,
                    color = if (on) Color.Black else Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (on) Color.White else Color.Transparent)
                        .border(1.dp, if (on) Color.White else Color.White.copy(alpha = 0.35f), RoundedCornerShape(50))
                        .clickable { filter = if (on) null else k }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
        Text("Ordenar por", color = Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 16.dp))
        Box(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 10.dp)) {
            Row(Modifier.clickable { sortMenu = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(sortNames[sort], fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("  ▾", fontSize = 14.sp, color = Muted)
            }
            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                sortNames.forEachIndexed { i, n ->
                    DropdownMenuItem(
                        modifier = Modifier
                            .then(if (BuildConfig.TV && i == 0) Modifier.focusRequester(sortFirst) else Modifier)
                            .tvFocusRing(RoundedCornerShape(8.dp)),
                        text = { Text(n) },
                        onClick = { sort = i; sortMenu = false },
                    )
                }
            }
        }

        AnimatedContent(
            targetState = loaded,
            transitionSpec = { fadeIn(tween(320)).togetherWith(fadeOut(tween(160))) },
            label = "listLoad",
            modifier = Modifier.weight(1f),
        ) { ready ->
            if (!ready) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(7) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(thumbW).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp)).background(Color(0xFF1C1C1C)))
                            Box(Modifier.padding(start = 14.dp).weight(1f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(Color(0xFF161616)))
                        }
                    }
                }
            } else if (shown.isEmpty()) {
                Text(
                    if (saved.isEmpty()) "Nada por aqui ainda. Toque em “Minha lista” nos títulos que quiser ver depois."
                    else "Nenhum título com esse filtro.",
                    color = Muted, modifier = Modifier.padding(24.dp),
                )
            } else {
                LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 130.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(shown, key = { it.id }) { sv ->
                        val m = sv.toMeta()
                        Row(
                            Modifier.fillMaxWidth().clickable { if (!edit) vm.openDetail(m) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.width(thumbW).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp)).background(Color(0xFF1C1C1C))) {
                                Cover(
                                    sv.background ?: sv.poster, sv.name, Modifier.fillMaxSize(),
                                    fallbackUrl = Artwork.poster(sv.poster), id = sv.id, kind = "background",
                                )
                            }
                            Text(
                                sv.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(horizontal = 14.dp),
                            )
                            Box(
                                Modifier.size(38.dp).clip(CircleShape)
                                    .border(1.5.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                                    .clickable { if (edit) vm.toggleList(m) else vm.openDetail(m) },
                                contentAlignment = Alignment.Center,
                            ) { LIcon(if (edit) "close" else "play", Color.White, 18.dp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryPage(vm: AppViewModel) {
    val hist = vm.historyList()
    if (hist.isEmpty()) {
        Text("Seu histórico aparece aqui depois que você assistir alguma coisa.", color = Muted, modifier = Modifier.padding(24.dp))
        return
    }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 130.dp)) {
        items(hist, key = { it.id }) { e ->
            val frac = if (e.dur > 0) e.pos.toFloat() / e.dur else 0f
            Row(
                Modifier.fillMaxWidth().clickable { vm.openDetail(e.toMeta()) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(120.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp))) {
                    Cover(
                        e.background, e.name, Modifier.fillMaxSize(),
                        fallbackUrl = Artwork.poster(e.poster), id = e.id, kind = "background",
                    )
                    ProgressLine(if (e.done) 1f else frac, Modifier.align(Alignment.BottomCenter))
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(e.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = (if (e.type == "series" && e.season > 0) "T${e.season}:E${e.episode} · " else "") +
                        (if (e.done) "Assistido" else "${(frac * 100).toInt()}% assistido")
                    Text(sub, color = Muted, fontSize = 12.5.sp)
                }
                Box(Modifier.clickable { vm.removeFromHistory(e.id) }.padding(8.dp)) { LIcon("close", Muted, 18.dp) }
            }
        }
    }
}

@Composable
private fun AccountPage(vm: AppViewModel) {
    val u = vm.user ?: return
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Panel).padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProfileAvatar(u.name, 72.dp)
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(u.name, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("Perfil local", color = Muted, fontSize = 13.sp)
                Text(
                    "${vm.profiles.size} de 5 perfis neste aparelho",
                    color = Muted, fontSize = 12.5.sp, modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(16.dp)) {
            Text("Seus dados", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text(
                "Minha lista, histórico, avaliações e preferências ficam salvos só neste aparelho, separados por perfil. " +
                    "Nada é enviado para servidores do Netcine.",
                color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp),
            )
        }
        Button(
            onClick = { vm.showProfileSheet = true },
            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.White),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().tvFocusRing(RoundedCornerShape(12.dp)),
        ) { Text("Trocar ou gerenciar perfis", fontWeight = FontWeight.Bold) }
        Button(
            onClick = { vm.signOut() },
            colors = ButtonDefaults.buttonColors(containerColor = Panel2, contentColor = Color.White),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().tvFocusRing(RoundedCornerShape(12.dp)),
        ) { Text("Sair do perfil", fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun HelpPage(vm: AppViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HelpBlock(
            "Instalar add-ons",
            "Em Minha Netcine > Add-ons, pesquise no catálogo ou cole o link do manifest.json. " +
                "Também funciona colar a página do add-on: o Netcine encontra o manifest dentro dela.",
        )
        HelpBlock(
            "Importar arquivo do add-on",
            "Baixe o arquivo no navegador e toque em “Importar arquivo do add-on”. " +
                "Aceita o .json do add-on, backup do Stremio, página salva (.html) ou um .txt com os links.",
        )
        HelpBlock(
            "Alguns add-ons não tocam",
            "O Netcine toca links diretos (MP4, MKV, WebM, HLS). Add-ons que só entregam torrent não conseguem tocar. " +
                "Se o add-on pedir configuração, use o botão “Configurar no site” e instale de novo o link gerado.",
        )
        HelpBlock(
            "Downloads",
            "Os downloads aparecem na notificação do Android e ficam disponíveis mesmo sem internet.",
        )
        HelpBlock(
            "Perfis",
            "Cada perfil tem a própria lista, histórico e preferências. Dá para criar até 5 perfis e trocar a qualquer momento.",
        )
        Button(
            onClick = { vm.showProfileSheet = true },
            colors = ButtonDefaults.buttonColors(containerColor = Panel2, contentColor = Color.White),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().tvFocusRing(RoundedCornerShape(12.dp)),
        ) { Text("Abrir Perfil", fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun HelpBlock(title: String, text: String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(16.dp)) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text(text, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun PrefsPage(vm: AppViewModel) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel)) {
            MenuRow("puzzle", "Add-ons", (vm.addons.size - 1).coerceAtLeast(0).toString()) { vm.openPage("addons") }
            MenuRow("list", "Minha lista", (vm.user?.list?.size ?: 0).toString()) { vm.openPage("list") }
            MenuRow("clock", "Histórico", vm.historyList().size.toString()) { vm.openPage("hist") }
            MenuRow("download", "Downloads", vm.downloadsList().size.toString()) { vm.openPage("downloads") }
            MenuRow("swap", "Perfis", vm.profiles.size.toString()) { vm.showProfileMenu() }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text("Audiodescrição", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    "Toca a faixa com narração das cenas quando existir. Ao ligar, o Netcine procura e instala sozinho um add-on com audiodescrição, se você ainda não tiver um.",
                    color = Muted, fontSize = 12.5.sp,
                )
            }
            Switch(
                checked = vm.adPreferred,
                onCheckedChange = { vm.setAdPreferred(it) },
                modifier = Modifier.tvFocusRing(RoundedCornerShape(50)),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White, checkedTrackColor = Gold,
                    uncheckedThumbColor = Muted, uncheckedTrackColor = Panel2, uncheckedBorderColor = Panel2,
                ),
            )
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(14.dp)) {
            Text("Legendas", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text(
                "Ficam desligadas por padrão. Se o áudio não estiver em português, o Netcine liga a legenda em português sozinho, quando houver.",
                color = Muted, fontSize = 12.5.sp,
            )
        }
    }
}
