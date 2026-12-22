package com.lumen.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lumen.app.AppViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Primeira configuração do "Downloads para você": explica o recurso e reserva
 * um espaço do aparelho para o perfil atual. Termina em "Vamos começar".
 */
@Composable
fun SmartStartScreen(vm: AppViewModel, onBack: () -> Unit) {
    val name = vm.user?.name.orEmpty()
    var maxGbState by remember(name) { mutableStateOf<Float?>(null) }
    var gbState by remember(name) { mutableStateOf<Float?>(null) }
    LaunchedEffect(name) {
        val othersGb = vm.smartOthersGb(name)
        val max = withContext(Dispatchers.IO) { vm.smartMaxGbFor(othersGb).coerceAtLeast(0f) }
        maxGbState = max
        val ceil = (max * 2).toInt() / 2f
        gbState = minOf(3f, ceil).coerceAtLeast(if (ceil >= 0.5f) 0.5f else 0f)
    }
    val maxGb = maxGbState
    val ceilGb = ((maxGb ?: 0f) * 2).toInt() / 2f
    val gb = gbState ?: 0f

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        ScreenHeader("Downloads para você", onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 130.dp)
                .padding(horizontal = 24.dp),
        ) {
            Text(
                "Vamos baixar filmes e séries especialmente para você, então sempre vai ter algo para assistir — mesmo sem internet.",
                color = Color(0xFFD4D4D8), fontSize = 18.sp, lineHeight = 27.sp,
                modifier = Modifier.padding(top = 12.dp),
            )
            Text(
                "Reserve um espaço do aparelho",
                fontSize = 23.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 30.dp),
            )
            Text(
                "Escolha quanto espaço o Netcine pode usar para os downloads automáticos. Quando esse limite for atingido, os títulos mais antigos dão lugar aos novos.",
                color = Muted, fontSize = 16.sp, lineHeight = 24.sp,
                modifier = Modifier.padding(top = 10.dp),
            )

            Row(
                Modifier.fillMaxWidth().padding(top = 26.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileAvatar(name, 36.dp, corner = 0.15f)
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Text(name.ifBlank { "Este perfil" }, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("Espaço reservado para este perfil", color = Muted, fontSize = 13.sp)
                }
                Text(
                    "${fmtGb(gb)} GB",
                    fontSize = 22.sp, fontWeight = FontWeight.Black, color = DlBlue,
                )
            }

            if (maxGb == null) {
                Text(
                    "Calculando o espaço disponível…",
                    color = Muted, fontSize = 15.sp, lineHeight = 22.sp,
                    modifier = Modifier.padding(top = 22.dp),
                )
            } else if (ceilGb < 0.5f) {
                Text(
                    "Não há espaço livre suficiente neste aparelho para reservar agora. Libere espaço em Downloads ou em Configurações e volte aqui.",
                    color = Muted, fontSize = 15.sp, lineHeight = 22.sp,
                    modifier = Modifier.padding(top = 22.dp),
                )
            } else {
                Slider(
                    value = gb.coerceIn(0f, ceilGb),
                    onValueChange = { gbState = (it * 2).roundToInt() / 2f },
                    valueRange = 0f..ceilGb,
                    steps = ((ceilGb * 2).toInt() - 1).coerceAtLeast(0),
                    colors = SliderDefaults.colors(
                        thumbColor = DlBlue,
                        activeTrackColor = DlBlue,
                        inactiveTrackColor = DlSoft,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(top = 22.dp).tvFocusRing(RoundedCornerShape(50)),
                )
                Text(
                    "Disponível para reservar: ${fmtGb(ceilGb)} GB",
                    color = Muted, fontSize = 14.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            Text(
                "Os downloads automáticos só acontecem no Wi-Fi, com bateria suficiente e espaço livre, e cabem sempre dentro do espaço reservado.",
                color = Muted, fontSize = 14.sp, lineHeight = 21.sp,
                modifier = Modifier.padding(top = 24.dp),
            )

            Box(
                Modifier.fillMaxWidth().padding(top = 28.dp).height(54.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (maxGb != null && ceilGb >= 0.5f) DlBlue else DlSoft)
                    .clickable(enabled = maxGb != null && ceilGb >= 0.5f) {
                        vm.smartActivate(gb.coerceIn(0f, ceilGb))
                        onBack()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text("Vamos começar", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
    }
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
                val smartItems = vm.downloadItems().filter { it.smart }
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
        p.season > 0 -> "${vm.seasonLabel(p.m, p.season)} de ${vm.title(p.m.name)}"
        p.video != null && p.video.season > 0 -> "${vm.title(p.m.name)} · T${p.video.season}:E${p.video.episode}"
        else -> vm.title(p.m.name)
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
