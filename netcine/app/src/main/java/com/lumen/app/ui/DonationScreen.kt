package com.lumen.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.app.AppViewModel
import com.lumen.app.BuildConfig
import com.lumen.app.R
import kotlinx.coroutines.delay

/** Pix copia e cola do QR code de doação. A chave fica embutida nesse código. */
private const val PIX_CODE =
    "00020126580014BR.GOV.BCB.PIX0136a67f039e-098e-4d27-9eef-bbcc5b2cf40b" +
        "5204000053039865802BR5925Victor Ryan de Souza Mour6009SAO PAULO" +
        "62140510GdBSim4h2S6304FD7E"

/** Tela "Apoie o Netcine": convite, QR code e código Pix para doação. */
@Composable
fun DonationScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    var copied by remember { mutableStateOf(false) }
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
    LaunchedEffect(copied) {
        if (copied) {
            delay(2400)
            copied = false
        }
    }

    fun copyPix() {
        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Pix Netcine", PIX_CODE))
        copied = true
        vm.toast("Código Pix copiado")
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

        if (BuildConfig.TV) {
            Row(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 70.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(42.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    HeroCard()
                    CopyPixButton(copied = copied, onClick = { copyPix() })
                }
                QrCard(size = 300.dp, subtitle = "Aponte a câmera do seu banco para o QR code.")
            }
        } else {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                HeroCard()
                QrCard(size = 230.dp, subtitle = "Escaneie o QR code no aplicativo do seu banco.")
                CopyPixButton(copied = copied, onClick = { copyPix() })
            }
        }
    }
}

@Composable
private fun HeroCard() {
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF3B0B10), Color(0xFF1B1B20)),
                ),
            )
            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(22.dp))
            .padding(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .background(Gold.copy(alpha = 0.18f))
                        .border(1.dp, Gold.copy(alpha = 0.55f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    LIcon("heart", Gold, 25.dp, stroke = 1.8f)
                }
                Text(
                    "Ajude no desenvolvimento do Netcine",
                    fontSize = if (BuildConfig.TV) 26.sp else 21.sp,
                    lineHeight = if (BuildConfig.TV) 31.sp else 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.padding(start = 14.dp),
                )
            }
            Text(
                "O Netcine é gratuito, sem anúncios e sem conta. Se ele faz parte da sua rotina, " +
                    "você pode apoiar o projeto com uma doação via Pix.",
                color = Color(0xFFD0D0D6),
                fontSize = if (BuildConfig.TV) 15.sp else 14.sp,
                lineHeight = if (BuildConfig.TV) 22.sp else 20.sp,
            )
        }
    }
}

@Composable
private fun QrCard(size: Dp, subtitle: String) {
    Column(
        Modifier.width(size + 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.clip(RoundedCornerShape(14.dp))
                .background(Color.White)
                .padding(8.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.pix_qr),
                contentDescription = "QR code para doação via Pix",
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(size).clip(RoundedCornerShape(8.dp)),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            subtitle,
            color = Color(0xFFD0D0D6),
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun CopyPixButton(copied: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(54.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (copied) Color(0xFF2E7D4F) else Gold)
            .tvFocusRing(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LIcon(if (copied) "check" else "copy", Color.White, 21.dp, stroke = 2.2f)
        Spacer(Modifier.width(9.dp))
        Text(
            if (copied) "Código Pix copiado" else "Copiar código Pix",
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
