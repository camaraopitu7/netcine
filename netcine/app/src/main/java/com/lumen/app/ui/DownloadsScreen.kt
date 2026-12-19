package com.lumen.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lumen.app.AppViewModel
import com.lumen.app.Artwork
import com.lumen.app.BuildConfig
import com.lumen.app.DlItem
import com.lumen.app.Meta
import com.lumen.app.toMeta
import kotlinx.coroutines.delay

private val Accent = Color(0xFF4A5DF0)
private val Soft = Color(0xFF2A2A2E)

/**
 * Tela de Downloads com a mesma organização da inspiração: cabeçalho com voltar e
 * o atalho de TV, o acesso às configurações e, quando ainda não há nada baixado,
 * o convite para ativar os downloads com os pôsteres em leque.
 */
@Composable
fun DownloadsScreen(vm: AppViewModel, onBack: () -> Unit) {
    val saved = vm.downloadItems()
    var settings by remember { mutableStateOf(false) }
    val backFocus = remember { FocusRequester() }
    val blocked = vm.detail != null || vm.playing != null || vm.showProfileSheet
    if (BuildConfig.TV) {
        LaunchedEffect(Unit, blocked) {
            if (!blocked) {
                delay(80)
                runCatching { backFocus.requestFocus() }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.clip(CircleShape).focusRequester(backFocus).clickable { onBack() }.padding(horizontal = 10.dp, vertical = 12.dp),
            ) { LIcon("back", Color.White, 26.dp, stroke = 2f) }
            Text(
                "Downloads", fontSize = 25.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
            CastButton(26.dp)
        }

        if (saved.isNotEmpty()) {
            SavedDownloads(vm, saved) { settings = true }
            return@Column
        }

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(bottom = 120.dp),
        ) {
            // Atalho para as configurações de download.
            Row(
                Modifier.fillMaxWidth().clickable { settings = true }
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LIcon("cog", Color.White, 26.dp, stroke = 1.7f)
                Text(
                    "Smart Downloads", fontSize = 21.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 14.dp),
                )
            }

            Text(
                "Ative o Downloads para você",
                fontSize = 23.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 24.dp).padding(top = 24.dp),
            )
            Text(
                "Vamos baixar filmes e séries especialmente para você, então sempre vai ter algo para assistir.",
                color = Muted, fontSize = 17.sp, lineHeight = 26.sp,
                modifier = Modifier.padding(horizontal = 24.dp).padding(top = 12.dp),
            )

            Fan(vm)

            Box(
                Modifier.padding(start = 24.dp, end = 24.dp, top = 22.dp).fillMaxWidth().height(52.dp)
                    .clip(RoundedCornerShape(4.dp)).background(Accent).clickable { settings = true },
                contentAlignment = Alignment.Center,
            ) { Text("Configurar", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White) }

            Box(
                Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp).fillMaxWidth().height(52.dp)
                    .clip(RoundedCornerShape(4.dp)).background(Soft)
                    .clickable { vm.goHome() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Encontre mais títulos para baixar", fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    color = Color.White, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    if (settings) DownloadSettings(vm) { settings = false }
}

/** Lista dos títulos baixados ou baixando no armazenamento interno do aplicativo. */
@Composable
private fun ColumnScope.SavedDownloads(
    vm: AppViewModel,
    list: List<DlItem>,
    onSmart: () -> Unit,
) {
    Column(Modifier.weight(1f)) {
        Row(
            Modifier.fillMaxWidth().clickable { onSmart() }.padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LIcon("cog", Color.White, 24.dp, stroke = 1.7f)
            Text("Smart Downloads", fontSize = 19.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 12.dp))
        }
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 130.dp)) {
            items(list, key = { it.key }) { d ->
                val done = d.status == "done"
                Row(
                    Modifier.fillMaxWidth().clickable {
                        if (done) vm.playDownloaded(d) else if (d.status == "failed") vm.openDetail(d.toMeta())
                    }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(126.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)).background(Color(0xFF1C1C1C))) {
                        Cover(
                            d.background ?: d.poster, vm.title(d.name), Modifier.fillMaxSize(),
                            fallbackUrl = d.poster, id = d.id, kind = "background",
                        )
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        val title = if (d.isEpisode) "${vm.title(d.name)} · T${d.season}:E${d.episode}" else vm.title(d.name)
                        Text(
                            title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        val sub = when {
                            done -> "Baixado · disponível sem internet"
                            d.status == "downloading" -> if (d.progress >= 0) "Baixando… ${d.progress}%" else "Baixando…"
                            else -> d.message ?: "Download não concluído"
                        }
                        Text(sub, color = Muted, fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (d.status == "downloading") {
                            Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF2A2A2E))) {
                                val frac = if (d.progress >= 0) d.progress / 100f else 0.35f
                                Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).fillMaxSize().background(Accent))
                            }
                        }
                    }
                    if (done) {
                        LIcon("play", Color.White, 26.dp)
                    }
                    Box(Modifier.clickable { vm.deleteDownload(d.key) }.padding(8.dp)) {
                        LIcon("close", Muted, 18.dp)
                    }
                }
            }
        }
    }
}

/** Três pôsteres em leque sobre o círculo, como na referência. */
@Composable
private fun Fan(vm: AppViewModel) {
    val pool = remember(vm.homeRows) {
        vm.homeRows.flatMap { it.items }.filter { !Artwork.isChannel(it) }.distinctBy { it.id }
    }
    val fan = pool.filter { it.poster != null }.take(3)
    val picked: List<Meta> = if (fan.size == 3) fan else {
        val extra = (vm.user?.list.orEmpty().map { it.toMeta() } + vm.historyList().map { it.toMeta() })
            .filter { !Artwork.isChannel(it) && it.poster != null }
        (fan + extra).distinctBy { it.id }.take(3)
    }
    Box(Modifier.fillMaxWidth().height(270.dp).padding(top = 10.dp), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.align(Alignment.BottomCenter).size(250.dp).clip(CircleShape).background(Color(0xFF1D1D21)))
        if (picked.size >= 3) {
            FanPoster(picked[0], -9f, (-72).dp, 110.dp)
            FanPoster(picked[2], 9f, 72.dp, 110.dp)
            FanPoster(picked[1], 0f, 0.dp, 132.dp)
        }
    }
}

@Composable
private fun FanPoster(m: Meta, angle: Float, dx: Dp, w: Dp) {
    Box(
        Modifier.graphicsLayer { translationX = dx.toPx(); rotationZ = angle }
            .width(w).aspectRatio(1f / 1.45f).clip(RoundedCornerShape(6.dp)),
    ) {
        Cover(
            m.poster, m.name, Modifier.fillMaxSize(),
            fallbackUrl = m.background, id = m.id, kind = "poster",
        )
    }
}

/** Preferências de download que valem de verdade no aplicativo. */
@Composable
private fun DownloadSettings(vm: AppViewModel, onClose: () -> Unit) {
    val closeFocus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(Unit) {
            delay(100)
            runCatching { closeFocus.requestFocus() }
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
                    .then(if (BuildConfig.TV) Modifier.focusProperties { canFocus = false } else Modifier)
                    .clickable { onClose() },
            )
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .background(Color(0xFF17171B)).navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Downloads", fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Box(
                        Modifier.clip(CircleShape).focusRequester(closeFocus).clickable { onClose() }.padding(6.dp),
                    ) { LIcon("close", Color.White, 22.dp) }
                }
                SettingRow(
                    "Baixar somente no Wi-Fi",
                    "Evita gastar os dados do celular. Se estiver no 4G, o download só começa quando você voltar para o Wi-Fi.",
                    vm.dlWifiOnly,
                ) { vm.changeDlWifiOnly(it) }
                SettingRow(
                    "Economizar espaço",
                    "Baixa a versão mais leve disponível da fonte, em vez da melhor qualidade.",
                    vm.dlSaver,
                ) { vm.changeDlSaver(it) }
            }
        }
    }
}

@Composable
private fun SettingRow(title: String, text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
            Text(text, color = Muted, fontSize = 12.5.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            modifier = Modifier.tvFocusRing(RoundedCornerShape(50)),
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = Accent,
                uncheckedThumbColor = Muted, uncheckedTrackColor = Soft, uncheckedBorderColor = Soft,
            ),
        )
    }
}
