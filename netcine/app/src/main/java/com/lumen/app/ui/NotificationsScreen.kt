package com.lumen.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.NotifItem

/**
 * Página de notificações: o que já foi baixado, o que dá para continuar
 * assistindo e os títulos que o "Downloads para você" deixou prontos.
 */
@Composable
fun NotificationsScreen(vm: AppViewModel, onBack: () -> Unit) {
    val items = vm.notificationList()
    val diretas = items.filter { !it.stacked }
    val novidades = items.filter { it.stacked }

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        ScreenHeader("Notificações", onBack)
        if (items.isEmpty()) {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 36.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
            ) {
                LIcon("bell", Muted, 54.dp, stroke = 1.6f)
                Text(
                    "Nada por aqui ainda",
                    fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 18.dp),
                )
                Text(
                    "Quando você baixar um título ou começar uma série, os avisos aparecem aqui.",
                    color = Muted, fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        } else {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 130.dp)) {
                if (diretas.isNotEmpty()) {
                    Section("Recentes")
                    diretas.forEach { n -> NotifRow(vm, n) }
                }
                if (novidades.isNotEmpty()) {
                    Section("Novidades")
                    novidades.forEach { n -> NotifRow(vm, n) }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title, fontSize = 19.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 22.dp, bottom = 6.dp),
    )
}

@Composable
private fun NotifRow(vm: AppViewModel, n: NotifItem) {
    Row(
        Modifier.fillMaxWidth().clickable {
            vm.notifOpen = false
            vm.openDetail(n.meta)
        }.padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.width(112.dp).aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(4.dp)).background(Color(0xFF1C1C1C)),
        ) {
            Cover(
                n.thumb, vm.title(n.meta.name).ifBlank { n.title }, Modifier.fillMaxSize(),
                fallbackUrl = n.meta.poster, id = n.id, kind = "background",
            )
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(
                n.title, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                n.text, color = Color(0xFFD4D4D8), fontSize = 14.sp, lineHeight = 19.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
            Text(
                whenText(n.whenMs), color = Muted, fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

private fun whenText(t: Long): String {
    if (t <= 0L) return ""
    val min = (System.currentTimeMillis() - t) / 60_000L
    return when {
        min < 1 -> "Agora mesmo"
        min < 60 -> "Há $min min"
        min < 60 * 24 -> "Há ${min / 60} h"
        min < 60 * 24 * 7 -> "Há ${min / (60 * 24)} d"
        else -> "Há ${min / (60 * 24 * 7)} sem"
    }
}
