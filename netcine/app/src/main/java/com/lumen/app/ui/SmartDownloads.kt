package com.lumen.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lumen.app.AppViewModel
import com.lumen.app.Artwork
import com.lumen.app.Meta
import com.lumen.app.dedupeMetas
import com.lumen.app.toMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val SmartBlue = Color(0xFF0071EB)
private val SmartLinkBlue = Color(0xFF0077FF)
private val SmartMuted = Color(0xFFA1A1A1)
private val SmartStepBg = Color(0xFF333333)

/**
 * Primeira configuração do "Downloads para você": explica o recurso, mostra os
 * pôsteres, deixa escolher o espaço reservado de 0,5 em 0,5 GB e ativa no fim.
 */
@Composable
fun SmartStartScreen(vm: AppViewModel, onBack: () -> Unit) {
    val name = vm.user?.name.orEmpty()
    var maxGbState by remember(name) { mutableStateOf<Float?>(null) }
    var freeGbState by remember(name) { mutableStateOf<Float?>(null) }
    var gbState by remember(name) { mutableStateOf<Float?>(2.5f) }
    LaunchedEffect(name) {
        val othersGb = vm.smartOthersGb(name)
        val max = withContext(Dispatchers.IO) { vm.smartMaxGbFor(othersGb).coerceAtLeast(0f) }
        val free = withContext(Dispatchers.IO) {
            vm.freeBytes() / (1024f * 1024f * 1024f) - othersGb
        }
        val ceil = (max * 2).toInt() / 2f
        val saved = vm.smartGb(name)
        maxGbState = max
        freeGbState = free.coerceAtLeast(0f)
        gbState = if (ceil < 0.5f) 0f else {
            val start = if (saved > 0f) saved else 2.5f
            start.coerceIn(0.5f, ceil)
        }
    }
    val maxGb = maxGbState
    val ceilGb = ((maxGb ?: 0f) * 2).toInt() / 2f
    val gb = gbState ?: 0f
    val canAdjust = maxGb != null && ceilGb >= 0.5f
    val freeGb = freeGbState ?: 0f
    val remaining = (freeGb - gb).coerceAtLeast(0f)

    Column(
        Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().padding(start = 8.dp, top = 14.dp, end = 8.dp)) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).bounceClick(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) { LIcon("close", Color.White, 27.dp, stroke = 2.4f) }
        }
        Text(
            "Vamos começar",
            color = Color.White, fontSize = 29.sp, fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            "Escolha quantos GB de filmes e séries você quer baixar. Atualize sua preferência quando quiser em Configurações > Smart Downloads.",
            color = SmartMuted, fontSize = 16.sp, lineHeight = 20.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp),
        )
        SmartFan(vm, Modifier.padding(top = 10.dp))
        Row(
            Modifier.fillMaxWidth().padding(top = 20.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SmartStepButton("minus", enabled = canAdjust && gb > 0.5f + 0.001f) {
                val units = ((gb * 2f).roundToInt() - 1).coerceAtLeast(1)
                gbState = units / 2f
            }
            Text(
                fmtGb(gb),
                color = Color.White, fontSize = 52.sp, fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
                modifier = Modifier.width(86.dp),
            )
            SmartStepButton("plus", enabled = canAdjust && gb + 0.25f < ceilGb) {
                val units = ((gb * 2f).roundToInt() + 1).coerceAtMost((ceilGb * 2f).roundToInt())
                gbState = units / 2f
            }
        }
        Text(
            "GB SERÃO USADOS",
            color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold,
            letterSpacing = 0.15.sp, modifier = Modifier.padding(top = 8.dp),
        )
        Box(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 26.dp).fillMaxWidth()
                .height(1.dp).background(Color(0xFF353535)),
        )
        val hoursTxt = fmtSmartHours(gb * 4f)
        val explain = buildAnnotatedString {
            withStyle(SpanStyle(color = SmartLinkBlue, fontWeight = FontWeight.SemiBold)) {
                append(fmtGb(gb)); append(" GB")
            }
            append(" equivalem a ")
            withStyle(SpanStyle(color = SmartLinkBlue, fontWeight = FontWeight.SemiBold)) {
                append(hoursTxt)
            }
            append(" horas de séries e filmes. Os downloads só são feitos quando você está em uma rede Wi-Fi.")
        }
        Text(
            explain,
            color = Color(0xFFD4D4D4), fontSize = 15.sp, lineHeight = 19.5.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(start = 34.dp, end = 34.dp, top = 22.dp),
        )
        Box(
            Modifier.padding(start = 19.dp, end = 19.dp, top = 38.dp).fillMaxWidth().height(40.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (canAdjust) SmartBlue else DlSoft)
                .clickable(enabled = canAdjust) {
                    vm.smartActivate(gb)
                    onBack()
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "ATIVAR", color = if (canAdjust) Color.White else SmartMuted,
                fontSize = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.3.sp,
            )
        }
        Canvas(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp).height(8.dp),
        ) {
            val h = 3.dp.toPx()
            val cy = size.height / 2f
            val radius = h / 2f
            drawRoundRect(
                Color(0xFF7F7F7F), Offset(0f, cy - radius), Size(size.width, h), CornerRadius(radius),
            )
            val fillW = size.width * (gb / 16f).coerceIn(0f, 1f)
            if (fillW > 0f) {
                drawRoundRect(
                    Color.White, Offset(0f, cy - radius), Size(fillW.coerceAtLeast(h), h), CornerRadius(radius),
                )
            }
            val mw = 4.dp.toPx()
            val mx = fillW.coerceIn(mw, size.width - mw)
            drawRoundRect(
                SmartBlue, Offset(mx - mw / 2f, cy - h), Size(mw, h * 2f), CornerRadius(mw / 2f),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).background(SmartBlue))
                Text(
                    "${fmtGb(gb)} GB • Downloads para você",
                    color = Color(0xFFE0E0E0), fontSize = 13.sp, lineHeight = 17.sp,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (freeGbState == null) "…" else "${fmtGb(remaining)} GB • Espaço restante",
                    color = Color(0xFFE0E0E0), fontSize = 13.sp, lineHeight = 17.sp,
                    textAlign = TextAlign.End, modifier = Modifier.weight(1f),
                )
                Box(Modifier.padding(start = 8.dp).size(7.dp).background(Color(0xFF666666)))
            }
        }
        Box(Modifier.height(24.dp))
    }
}

@Composable
private fun SmartStepButton(icon: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(CircleShape)
            .background(if (enabled) SmartStepBg else Color(0xFF222222))
            .bounceClick(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        LIcon(icon, if (enabled) Color.White else Color(0xFF6E6E6E), 20.dp, stroke = 2.3f)
    }
}

@Composable
private fun SmartFan(vm: AppViewModel, modifier: Modifier = Modifier) {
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
    Box(modifier.fillMaxWidth().height(188.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(104.dp).clip(CircleShape).background(SmartStepBg))
        if (picked.size >= 3) {
            SmartPoster(vm, picked[0], -11f, (-62).dp, 4.dp, 106.dp)
            SmartPoster(vm, picked[2], 11f, 62.dp, 4.dp, 106.dp)
            SmartPoster(vm, picked[1], 0f, 0.dp, 2.dp, 112.dp)
        } else if (picked.isNotEmpty()) {
            SmartPoster(vm, picked[0], 0f, 0.dp, 0.dp, 112.dp)
        }
    }
}

@Composable
private fun SmartPoster(vm: AppViewModel, m: Meta, angle: Float, dx: Dp, dy: Dp, width: Dp) {
    Box(
        Modifier.graphicsLayer {
            translationX = dx.toPx(); translationY = dy.toPx(); rotationZ = angle
        }.width(width).aspectRatio(1f / 1.38f).clip(RoundedCornerShape(7.dp)),
    ) {
        Cover(
            m.poster, vm.title(m), Modifier.fillMaxSize(),
            fallbackUrl = m.background, id = m.id, kind = "poster",
        )
    }
}

private fun fmtSmartHours(v: Float): String {
    val tenths = (v * 10f).roundToInt()
    return if (tenths % 10 == 0) (tenths / 10).toString()
    else String.format(java.util.Locale("pt", "BR"), "%.1f", tenths / 10f)
}

/** Configurações do Smart Downloads: regras automáticas, espaço por perfil e rede. */
@Composable
fun SmartSettingsScreen(vm: AppViewModel, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        ScreenHeader("Smart Downloads", onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 130.dp)
                .padding(horizontal = 20.dp),
        ) {
            SectionTitle("Downloads automáticos")
            SmartSwitchRow(
                "Baixar o próximo episódio",
                "Ao terminar um episódio baixado e já visto, o próximo da série é baixado sozinho e o anterior é apagado.",
                vm.smartNext,
            ) { vm.smartSetNext(it) }
            SmartSwitchRow(
                "Downloads para você",
                "Baixamos filmes e séries para você assistir sem internet, sempre dentro do espaço reservado.",
                vm.smartForYou,
            ) { vm.smartSetForYou(it) }

            if (vm.smartForYou) {
                SectionTitle("Espaço reservado")
                val smartItems = vm.smartItems()
                var usedBytes by remember { mutableStateOf<Long?>(null) }
                LaunchedEffect(smartItems) {
                    usedBytes = withContext(Dispatchers.IO) {
                        smartItems.sumOf { d -> if (d.status == "waiting") 0L else vm.dlBytes(d.key) }
                    }
                }
                val usedGb = (usedBytes ?: 0L) / (1024f * 1024f * 1024f)
                val totalGb = vm.smartAllocatedGb()
                Text(
                    "Usando ${fmtGb(usedGb)} GB de ${fmtGb(totalGb)} GB reservados neste aparelho.",
                    color = Muted, fontSize = 14.sp, lineHeight = 21.sp,
                )
                val names = (vm.profiles + listOfNotNull(vm.user?.name)).distinctBy { it.trim().lowercase() }
                names.forEach { pName ->
                    ProfileSpaceRow(vm, pName)
                }
                if (names.isEmpty()) {
                    Text(
                        "Crie um perfil para reservar espaço aos downloads automáticos.",
                        color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp),
                    )
                }
            } else if (!vm.smartConfigured()) {
                Text(
                    "Ative o \"Downloads para você\" para reservar um espaço do aparelho aos downloads automáticos.",
                    color = Muted, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 8.dp),
                )
            }

            SectionTitle("Rede e espaço")
            SmartSwitchRow(
                "Baixar somente no Wi-Fi",
                "Evita gastar os dados do celular. No 4G ou 5G, você escolhe entre baixar na hora ou aguardar o Wi-Fi.",
                vm.dlWifiOnly,
            ) { vm.changeDlWifiOnly(it) }
            SmartSwitchRow(
                "Economizar espaço",
                "Baixa a versão mais leve disponível da fonte, em vez da melhor qualidade.",
                vm.dlSaver,
            ) { vm.changeDlSaver(it) }

            if (vm.smartNext || vm.smartForYou) {
                Text(
                    "Os downloads automáticos rodam em segundo plano, só no Wi-Fi e com bateria e espaço em condições normais — mesmo com o app fechado.",
                    color = Muted, fontSize = 13.sp, lineHeight = 20.sp,
                    modifier = Modifier.padding(top = 26.dp),
                )
            }
        }
    }
}

@Composable
private fun SmartSwitchRow(title: String, text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(text, color = Muted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            modifier = Modifier.tvFocusRing(RoundedCornerShape(50)),
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = DlBlue,
                uncheckedThumbColor = Muted, uncheckedTrackColor = DlSoft, uncheckedBorderColor = DlSoft,
            ),
        )
    }
}

@Composable
private fun ProfileSpaceRow(vm: AppViewModel, name: String) {
    val allNames = (vm.profiles + listOfNotNull(vm.user?.name)).distinctBy { it.trim().lowercase() }
    val othersSig = allNames.filter { !it.trim().equals(name.trim(), true) }
        .joinToString("|") { it.trim().lowercase() + "=" + vm.smartGb(it) }
    val othersGb = vm.smartOthersGb(name)
    var maxGbState by remember(name) { mutableStateOf<Float?>(null) }
    LaunchedEffect(name, othersSig, othersGb) {
        maxGbState = withContext(Dispatchers.IO) { vm.smartMaxGbFor(othersGb).coerceAtLeast(0f) }
    }
    val maxGb = maxGbState
    val current = vm.smartGb(name).let { v -> if (maxGb != null) v.coerceIn(0f, maxGb.coerceAtLeast(0f)) else v.coerceAtLeast(0f) }
    val ceilGb = ((maxGb ?: 0f) * 2).toInt() / 2f
    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProfileAvatar(name, 30.dp, corner = 0.15f)
            Text(
                name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).padding(start = 10.dp),
            )
            Text("${fmtGb(current)} GB", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = DlBlue)
        }
        if (maxGb != null && ceilGb >= 0.5f) {
            Slider(
                value = current.coerceIn(0f, ceilGb),
                onValueChange = { vm.smartSetGb(name, (it * 2).roundToInt() / 2f) },
                valueRange = 0f..ceilGb,
                steps = ((ceilGb * 2).toInt() - 1).coerceAtLeast(0),
                colors = SliderDefaults.colors(
                    thumbColor = DlBlue, activeTrackColor = DlBlue, inactiveTrackColor = DlSoft,
                ),
                modifier = Modifier.fillMaxWidth().tvFocusRing(RoundedCornerShape(50)),
            )
        }
    }
}

/** Pergunta "Baixar agora" ou "Aguardar Wi-Fi" quando o pedido é feito em dados móveis. */
@Composable
fun WifiPromptDialog(vm: AppViewModel) {
    val p = vm.wifiPrompt ?: return
    val what = when {
        p.season > 0 -> "${vm.seasonLabel(p.m, p.season)} de ${vm.title(p.m)}"
        p.video != null && p.video.season > 0 -> "${vm.title(p.m)} · T${p.video.season}:E${p.video.episode}"
        else -> vm.title(p.m)
    }
    Dialog(
        onDismissRequest = { vm.wifiPromptWait() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f))
                    .clickable { vm.wifiPromptWait() },
            )
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .background(Color(0xFF17171B)).navigationBarsPadding()
                    .padding(horizontal = 22.dp, vertical = 22.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LIcon("clock", Color.White, 24.dp, stroke = 1.8f)
                    Text(
                        "Aguardando Wi-Fi", fontSize = 21.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
                Text(
                    what, color = Color(0xFFD4D4D8), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 14.dp),
                )
                Text(
                    "Você está usando dados móveis. Quer baixar agora mesmo ou prefere aguardar o Wi-Fi? Se aguardar, o download começa sozinho quando o Wi-Fi conectar.",
                    color = Muted, fontSize = 14.sp, lineHeight = 21.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Box(
                    Modifier.fillMaxWidth().padding(top = 20.dp).height(50.dp)
                        .clip(RoundedCornerShape(6.dp)).background(DlBlue)
                        .clickable { vm.wifiPromptNow() },
                    contentAlignment = Alignment.Center,
                ) { Text("Baixar agora", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                Box(
                    Modifier.fillMaxWidth().padding(top = 10.dp).height(50.dp)
                        .clip(RoundedCornerShape(6.dp)).background(DlSoft)
                        .clickable { vm.wifiPromptWait() },
                    contentAlignment = Alignment.Center,
                ) { Text("Aguardar Wi-Fi", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White) }
            }
        }
    }
}
