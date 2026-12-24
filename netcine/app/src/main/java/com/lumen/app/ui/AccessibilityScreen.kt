package com.lumen.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.BuildConfig
import kotlinx.coroutines.delay

private val AccessRowBg = Color(0xFF212121)
private val AccessSubGray = Color(0xFFB3B3B3)

/** Tela "Acessibilidade": explica como ativar a audiodescrição no player. */
@Composable
fun AccessibilityScreen(vm: AppViewModel) {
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

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(44.dp).clip(CircleShape)
                    .then(if (BuildConfig.TV) Modifier.focusRequester(backFocus) else Modifier)
                    .tvFocusRing(CircleShape)
                    .clickable { vm.backPage() },
                contentAlignment = Alignment.Center,
            ) {
                LIcon("back", Color.White, 26.dp, stroke = 2f)
            }
            Text(
                "Acessibilidade",
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 15.dp).padding(bottom = 130.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Recursos de acessibilidade",
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 20.dp, bottom = 4.dp),
            )
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(AccessRowBg)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(36.dp)) { LIcon("access", Color.White, 26.dp, stroke = 1.6f) }
                Column(Modifier.weight(1f).padding(start = 4.dp, end = 8.dp)) {
                    Text("Audiodescrição", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (vm.adOn) {
                            "Ligada. O player procura faixas de audiodescrição reais e prioriza as obras que as oferecem. " +
                                "Fontes extras de terceiros ficam ativas só enquanto esta opção estiver ligada."
                        } else {
                            "Desligada. O player usa o áudio normal. Ao ligar, fontes extras de terceiros que podem " +
                                "oferecer audiodescrição são ativadas e saem de novo se você desligar."
                        },
                        color = AccessSubGray,
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                SwitchBlue(vm.adOn) { vm.changeAdMode(it) }
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(AccessRowBg)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(Modifier.width(36.dp).padding(top = 2.dp)) { LIcon("access", Color.White, 26.dp, stroke = 1.6f) }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text("Audiodescrição no player", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "A faixa de audiodescrição é escolhida no próprio player, em Idioma e legendas. " +
                            "Quando a fonte tem essa faixa, ela aparece como “Português - Audiodescrição” ao lado de “Português”. " +
                            "Ao aplicar, a escolha fica salva para o filme ou para todos os episódios da série.",
                        color = AccessSubGray,
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}
