package com.lumen.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.Artwork
import com.lumen.app.BuildConfig
import com.lumen.app.DlItem
import com.lumen.app.Meta
import com.lumen.app.dedupeMetas
import com.lumen.app.metaStateKey
import com.lumen.app.toMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

internal val DlBlue = Color(0xFF3B6CF0)
internal val DlSoft = Color(0xFF2A2A2E)
private val DlWaitBlue = Color(0xFF3B82F6)

/** Estado de download de um título, temporada ou episódio (para o botão e os indicadores). */
enum class DlState { None, Pending, Waiting, Downloading, Done, Failed }

data class DlLook(val state: DlState = DlState.None, val progress: Int = 0)

/** Traduz um item de download (e se o pedido ainda está buscando a fonte) em estado de tela. */
fun dlLook(item: DlItem?, pending: Boolean): DlLook = when {
    pending -> DlLook(DlState.Pending)
    item == null -> DlLook(DlState.None)
    item.status == "done" -> DlLook(DlState.Done, 100)
    item.status == "downloading" -> DlLook(DlState.Downloading, item.progress)
    item.status == "waiting" -> DlLook(DlState.Waiting)
    else -> DlLook(DlState.Failed)
}

/** Estado conjunto de vários episódios (ex.: uma temporada inteira). */
fun dlLookOf(items: List<DlLook>): DlLook {
    if (items.isEmpty()) return DlLook()
    val active = items.filter { it.state == DlState.Downloading || it.state == DlState.Pending }
    if (active.isNotEmpty()) {
        val measured = active.filter { it.state == DlState.Downloading && it.progress >= 0 }
        if (measured.isEmpty()) return DlLook(DlState.Pending)
        return DlLook(DlState.Downloading, measured.sumOf { it.progress } / measured.size)
    }
    if (items.any { it.state == DlState.Waiting }) return DlLook(DlState.Waiting)
    if (items.any { it.state == DlState.Downloading }) return DlLook(DlState.Downloading, -1)
    if (items.all { it.state == DlState.Done }) return DlLook(DlState.Done, 100)
    if (items.any { it.state == DlState.Done }) return DlLook(DlState.None)
    if (items.all { it.state == DlState.Failed }) return DlLook(DlState.Failed)
    return DlLook()
}

/** Todos os downloads de um mesmo título (episódios ou o filme), pela identidade canônica. */
internal data class DlGroup(val id: String, val name: String, val rep: DlItem, val items: List<DlItem>)

internal fun groupDownloads(list: List<DlItem>): List<DlGroup> =
    list.groupBy { metaStateKey(it.toMeta()) }.map { (key, v) ->
        val rep = v.maxByOrNull { it.updatedAt }!!
        DlGroup(key, rep.name, rep, v.sortedWith(compareBy({ it.season }, { it.episode })))
    }.sortedByDescending { it.rep.updatedAt }

internal fun countLabel(items: List<DlItem>): String {
    val n = items.size
    return if (items.any { it.isEpisode }) (if (n == 1) "1 episódio" else "$n episódios") else (if (n == 1) "1 filme" else "$n filmes")
}

internal fun fmtSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1000.0) String.format(Locale("pt", "BR"), "%.1f GB", mb / 1024.0)
    else String.format(Locale("pt", "BR"), "%d MB", mb.toLong().coerceAtLeast(if (bytes > 0) 1L else 0L))
}

internal fun fmtGb(v: Float): String = String.format(Locale("pt", "BR"), "%.1f", v)

/**
 * Tela de Downloads: gear do Smart Downloads, lápis para editar, os títulos baixados
 * agrupados com a contagem de episódios e o tamanho, e o convite ao "Downloads para você".
 */
@Composable
fun DownloadsScreen(vm: AppViewModel, onBack: () -> Unit) {
    // A permissão de notificação é pedida no contexto certo (ao abrir Downloads),
    // não em toda abertura do app; sem ela o download continua, só não avisa.
    val ctx = LocalContext.current
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    // Subpáginas deslizam como as outras telas do app (entram pela direita, voltam pela esquerda).
    AnimatedContent(
        targetState = vm.dlSub,
        transitionSpec = {
            fun depth(sub: String?): Int = when {
                sub == null -> 0
                sub.startsWith("title:") -> 2
                else -> 1
            }
            val from = depth(initialState)
            val to = depth(targetState)
            val forward = to > from || (to == from && targetState != null)
            val spec = if (forward) {
                slideInHorizontally(tween(Motion.EnterMs, easing = Motion.Push)) { it }
                    .togetherWith(slideOutHorizontally(tween(Motion.EnterMs, easing = Motion.Push)) { -it / 5 } + fadeOut(tween(Motion.EnterMs)))
            } else {
                (slideInHorizontally(tween(Motion.ExitMs, easing = Motion.Pop)) { -it / 5 } + fadeIn(tween(Motion.ExitMs)))
                    .togetherWith(slideOutHorizontally(tween(Motion.ExitMs, easing = Motion.Pop)) { it })
            }
            spec.targetContentZIndex = if (forward) 1f else -1f
            spec.using(SizeTransform(clip = false))
        },
        label = "downloadsPages",
    ) { sub ->
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            when {
                sub == "smart" -> SmartSettingsScreen(vm) { vm.dlSub = null }
                sub == "start" -> SmartStartScreen(vm) { vm.dlSub = null }
                sub != null && sub.startsWith("title:") -> TitleDownloads(vm, sub.removePrefix("title:")) { vm.dlSub = null }
                else -> DownloadsMain(vm, onBack)
            }
        }
    }
}

@Composable
internal fun ScreenHeader(title: String, onBack: () -> Unit, cast: Boolean = true, focus: FocusRequester? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.clip(CircleShape).then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
                .clickable { onBack() }.padding(horizontal = 12.dp, vertical = 12.dp),
        ) { LIcon("back", Color.White, 26.dp, stroke = 2f) }
        Text(
            title, fontSize = 25.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 8.dp),
        )
        if (cast) CastButton(26.dp)
    }
}

@Composable
private fun DownloadsMain(vm: AppViewModel, onBack: () -> Unit) {
    // Observa o mapa de downloads: só recompõe quando algum item realmente muda.
    val all by remember { derivedStateOf { vm.visibleDownloadItems() } }
    val manual = remember(all) { groupDownloads(all.filter { !it.smart }) }
    val smart = remember(all) { groupDownloads(all.filter { it.smart }) }
    var editing by remember { mutableStateOf(false) }
    val backFocus = remember { FocusRequester() }
    val blocked = vm.detail != null || (vm.playing != null || vm.playerOpening) || vm.showProfileSheet
    if (BuildConfig.TV) {
        LaunchedEffect(Unit, blocked) {
            if (!blocked) {
                delay(80)
                runCatching { backFocus.requestFocus() }
            }
        }
    }
    val name = vm.user?.name.orEmpty()
    fun openSmart() { vm.dlSub = "smart" }

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        ScreenHeader("Downloads", onBack, focus = backFocus)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 130.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { openSmart() }.padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LIcon("cog", Color.White, 30.dp, stroke = 1.7f)
                    Text("Smart Downloads", fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 14.dp))
                }
                if (all.isNotEmpty()) {
                    Box(Modifier.clip(CircleShape).clickable { editing = !editing }.padding(10.dp)) {
                        if (editing) Text("Concluir", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        else LIcon("edit", Color.White, 26.dp, stroke = 1.8f)
                    }
                }
            }

            if (manual.isNotEmpty()) {
                Row(
                    Modifier.padding(start = 20.dp, top = 30.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ProfileAvatar(name, 28.dp, corner = 0.1f)
                    Text(name, fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 12.dp))
                }
                manual.forEach { g -> GroupRow(vm, g, editing) }
            }

            if (vm.smartForYou) {
                Row(
                    Modifier.padding(start = 20.dp, end = 20.dp, top = 36.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LIcon("dlsmart", Color.White, 30.dp, stroke = 1.8f)
                    Column(Modifier.padding(start = 14.dp)) {
                        Text("Downloads para você", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                            LIcon("clock", Muted, 18.dp, stroke = 1.8f)
                            Text(updatedText(vm.smartUpdatedAt), color = Muted, fontSize = 17.sp, modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                }
                if (smart.isEmpty()) {
                    Text(
                        "Estamos escolhendo filmes e séries para você. Os downloads começam quando você estiver em uma rede Wi-Fi.",
                        color = Muted, fontSize = 16.sp, lineHeight = 23.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                }
                smart.forEach { g -> GroupRow(vm, g, editing) }
            }

            if (!vm.smartForYou) {
                if (manual.isNotEmpty()) {
                    Box(Modifier.padding(horizontal = 24.dp).padding(top = 38.dp).fillMaxWidth().height(1.dp).background(Color(0xFF2E2E31)))
                }
                Text(
                    "Ative o Downloads para você",
                    fontSize = 23.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 24.dp).padding(top = if (manual.isNotEmpty()) 26.dp else 40.dp),
                )
                Text(
                    "Vamos baixar filmes e séries especialmente para você, então sempre vai ter algo para assistir.",
                    color = Muted, fontSize = 18.sp, lineHeight = 28.sp,
                    modifier = Modifier.padding(horizontal = 24.dp).padding(top = 12.dp),
                )
                Fan(vm)
                Box(
                    Modifier.padding(start = 24.dp, end = 24.dp, top = 22.dp).fillMaxWidth().height(54.dp)
                        .clip(RoundedCornerShape(4.dp)).background(DlBlue)
                        .clickable { vm.dlSub = "start" },
                    contentAlignment = Alignment.Center,
                ) { Text("Configurar", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White) }
            }

            Box(Modifier.fillMaxWidth().padding(top = if (vm.smartForYou) 48.dp else 22.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.clip(RoundedCornerShape(4.dp)).background(DlSoft)
                        .clickable { vm.goHome() }.padding(horizontal = 38.dp, vertical = 15.dp),
                ) {
                    Text(
                        "Encontre mais títulos para baixar", fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                        color = Color.White, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun updatedText(t: Long): String {
    if (t <= 0L) return "Aguardando o primeiro download"
    val min = (System.currentTimeMillis() - t) / 60_000L
    return when {
        min < 2 -> "Atualizada agora mesmo"
        min < 60 -> "Atualizada há $min min"
        min < 60 * 24 -> "Atualizada há ${min / 60} h"
        else -> "Atualizada há ${min / (60 * 24)} d"
    }
}

/** Linha de um título: miniatura 16:9, nome, "N episódios | X MB" e a seta para os episódios. */
@Composable
private fun GroupRow(vm: AppViewModel, g: DlGroup, editing: Boolean) {
    // Tamanho em disco/parcial: medir arquivos é I/O e sai da thread principal.
    // O valor anterior fica na tela enquanto o novo é medido, sem piscar.
    var bytes by remember(g.id) { mutableStateOf<Long?>(null) }
    LaunchedEffect(g.items) {
        bytes = withContext(Dispatchers.IO) { g.items.sumOf { vm.dlBytes(it.key) } }
    }
    val downloading = g.items.filter { it.status == "downloading" }
    val waiting = g.items.count { it.status == "waiting" }
    Row(
        Modifier.fillMaxWidth().clickable { if (!editing) vm.dlSub = "title:${g.id}" }
            .padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(150.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(3.dp)).background(Color(0xFF1C1C1C))) {
            Cover(
                g.rep.background ?: g.rep.poster, vm.title(g.rep.name, g.rep.id), Modifier.fillMaxSize(),
                fallbackUrl = g.rep.poster, id = g.id, kind = "background",
            )
        }
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 6.dp)) {
            Text(vm.title(g.rep.name, g.rep.id), fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                countLabel(g.items) + (bytes?.let { " | ${fmtSize(it)}" } ?: ""),
                color = Muted, fontSize = 17.sp, modifier = Modifier.padding(top = 2.dp),
            )
            when {
                downloading.isNotEmpty() -> {
                    val idx = g.items.indexOfFirst { it.status == "downloading" }.coerceAtLeast(0)
                    Text("Baixando ${idx + 1} de ${g.items.size}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 5.dp))
                }
                waiting > 0 -> Text("Aguardando Wi-Fi", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = DlWaitBlue, modifier = Modifier.padding(top = 5.dp))
            }
        }
        if (editing) {
            Box(Modifier.clip(CircleShape).clickable { vm.deleteDownloads(g.items.map { it.key }) }.padding(10.dp)) {
                LIcon("trash", Color.White, 26.dp, stroke = 1.8f)
            }
        } else {
            LIcon("chev", Color.White, 24.dp, stroke = 2.2f, rotate = -90f, modifier = Modifier.padding(end = 8.dp))
        }
    }
}

/** Episódios (ou o filme) baixados de um título. */
@Composable
private fun TitleDownloads(vm: AppViewModel, id: String, onBack: () -> Unit) {
    val items by remember(id) {
        derivedStateOf {
            vm.visibleDownloadItems().filter { it.id == id || metaStateKey(it.toMeta()) == id }
                .sortedWith(compareBy({ it.season }, { it.episode }))
        }
    }
    LaunchedEffect(items.isEmpty()) { if (items.isEmpty()) onBack() }
    val title = items.firstOrNull()?.let { vm.title(it.name, it.id) } ?: ""
    val doneItems = items.filter { it.status == "done" }
    var sizes by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    LaunchedEffect(doneItems) {
        sizes = withContext(Dispatchers.IO) { doneItems.associate { it.key to vm.dlBytes(it.key) } }
    }
    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        ScreenHeader(title, onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 130.dp)) {
            items.forEach { d ->
                val done = d.status == "done"
                Row(
                    Modifier.fillMaxWidth().clickable {
                        if (done) vm.playDownloaded(d) else if (d.status == "failed") vm.openDetail(d.toMeta())
                    }.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(150.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(3.dp)).background(Color(0xFF1C1C1C))) {
                        Cover(
                            d.background ?: d.poster, vm.title(d.name, d.id), Modifier.fillMaxSize(),
                            fallbackUrl = d.poster, id = d.id, kind = "background",
                        )
                        if (done) Box(Modifier.align(Alignment.Center)) { PlayCircle(30.dp) }
                        if (d.status == "downloading") {
                            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(Color(0x66000000))) {
                                val f = if (d.progress >= 0) d.progress / 100f else 0.3f
                                Box(Modifier.fillMaxWidth(f.coerceIn(0f, 1f)).fillMaxSize().background(Gold))
                            }
                        }
                    }
                    Column(Modifier.weight(1f).padding(start = 14.dp, end = 6.dp)) {
                        val t = if (d.isEpisode) "${d.episode}. ${vm.title(d.epTitle).ifBlank { "Episódio ${d.episode}" }}" else vm.title(d.name, d.id)
                        Text(t, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val sub = when (d.status) {
                            "done" -> (if (d.isEpisode) "T${d.season} | " else "") + (sizes[d.key]?.let { fmtSize(it) } ?: "Baixado")
                            "downloading" -> if (d.progress >= 0) "Baixando… ${d.progress}%" else "Baixando…"
                            "waiting" -> "Aguardando Wi-Fi"
                            else -> d.message ?: "Download não concluído"
                        }
                        Text(
                            sub, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = if (d.status == "waiting") DlWaitBlue else Muted,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Box(Modifier.clip(CircleShape).clickable { vm.deleteDownload(d.key) }.padding(10.dp)) {
                        LIcon("trash", Muted, 24.dp, stroke = 1.8f)
                    }
                }
            }
        }
    }
}

/** Três pôsteres em leque sobre o círculo. */
@Composable
internal fun Fan(vm: AppViewModel, scale: Float = 1f) {
    val parentalKey = vm.parentalVersion to vm.parentalSetting()
    val pool = remember(vm.homeRows, vm.recs, parentalKey) {
        vm.allowedMetas(dedupeMetas((vm.recs + vm.homeRows.flatMap { it.items }).filter { !Artwork.isChannel(it) && it.poster != null }))
    }
    val picked: List<Meta> = remember(pool, vm.user?.list, vm.user?.history, parentalKey) {
        if (pool.size >= 3) pool.take(3) else {
            val extra = vm.allowedMetas(dedupeMetas(
                (vm.user?.list.orEmpty().map { it.toMeta() } + vm.historyList().map { it.toMeta() })
                    .filter { !Artwork.isChannel(it) && it.poster != null },
            ))
            dedupeMetas(pool + extra).take(3)
        }
    }
    Box(Modifier.fillMaxWidth().height((270 * scale).dp).padding(top = 10.dp), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.align(Alignment.BottomCenter).size((250 * scale).dp).clip(CircleShape).background(Color(0xFF2A2A2D)))
        if (picked.size >= 3) {
            FanPoster(vm, picked[0], -9f, (-72 * scale).dp, (110 * scale).dp)
            FanPoster(vm, picked[2], 9f, (72 * scale).dp, (110 * scale).dp)
            FanPoster(vm, picked[1], 0f, 0.dp, (132 * scale).dp)
        }
    }
}

@Composable
private fun FanPoster(vm: AppViewModel, m: Meta, angle: Float, dx: Dp, w: Dp) {
    Box(
        Modifier.graphicsLayer { translationX = dx.toPx(); rotationZ = angle }
            .width(w).aspectRatio(1f / 1.45f).clip(RoundedCornerShape(6.dp)),
    ) {
        Cover(
            m.poster, vm.title(m), Modifier.fillMaxSize(),
            fallbackUrl = m.background, id = m.id, kind = "poster",
        )
    }
}
