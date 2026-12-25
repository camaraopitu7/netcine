package com.lumen.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.BuildConfig
import kotlinx.coroutines.delay

/** Página pública de apoio, com QR Code e botão para copiar a chave Pix. */
private const val SUPPORT_URL = "https://camaraopitu7.github.io/netcine/apoie.html"

/** Tela "Apoie o Netcine": convite discreto com botão para a página de apoio. */
@Composable
fun DonationScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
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

    fun openSupportPage() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(SUPPORT_URL))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { ctx.startActivity(intent) }.isSuccess
        if (!opened) vm.toast("Não foi possível abrir a página de apoio")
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
                "Apoie o Netcine",
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.padding(start = 6.dp),
            )
        }

        Box(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = 28.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier.widthIn(max = 520.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        Brush.linearGradient(listOf(Color(0xFF26161A), Color(0xFF161618))),
                    )
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier.size(52.dp).clip(CircleShape)
                        .background(Gold.copy(alpha = 0.16f))
                        .border(1.dp, Gold.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    LIcon("heart", Gold, 26.dp, stroke = 1.8f)
                }
                Text(
                    "Apoie o Netcine",
                    fontSize = if (BuildConfig.TV) 26.sp else 21.sp,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    "O Netcine é gratuito, sem anúncios e sem conta. Se quiser apoiar o projeto, " +
                        "abra a página de apoio para usar o QR Code Pix ou copiar a chave.",
                    color = Color(0xFFD0D0D6),
                    fontSize = if (BuildConfig.TV) 15.sp else 14.sp,
                    lineHeight = if (BuildConfig.TV) 22.sp else 20.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    Modifier.fillMaxWidth().height(54.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Gold)
                        .tvFocusRing(RoundedCornerShape(14.dp))
                        .clickable { openSupportPage() },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LIcon("heart", Color.White, 20.dp, stroke = 2f)
                    Spacer(Modifier.size(9.dp))
                    Text(
                        "Abrir página de apoio",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}
