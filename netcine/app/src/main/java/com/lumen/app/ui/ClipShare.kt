package com.lumen.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.lumen.app.ClipLink
import com.lumen.app.PlayRequest

/** Momento já salvo pelo editor: faixa escolhida e URI do MP4 exportado (quando deu certo). */
data class ShareMoment(val startMs: Long, val endMs: Long, val clipUri: Uri?)

/**
 * Tela "Compartilhar momento": prévia vertical do momento, título, horário de
 * início e a fileira de ações. O compartilhamento é sempre por LINK; o arquivo
 * MP4 exportado só entra como alternativa quando o alvo de texto não resolve.
 */
@Composable
fun ClipShare(
    req: PlayRequest,
    startMs: Long,
    endMs: Long,
    clipUri: Uri?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val link = remember(req, startMs, endMs) { ClipLink.build(req, startMs, endMs) }
    val title = remember(req) { ClipLink.momentTitle(req) }
    val shareText = remember(title, startMs, link) {
        "$title — começa em ${ClipLink.time(startMs)}\n$link"
    }
    BackHandler(enabled = true) { onDismiss() }

    fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun textIntent(pkg: String?): Intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, shareText)
        putExtra(Intent.EXTRA_SUBJECT, title)
        if (pkg != null) setPackage(pkg)
    }

    fun clipIntent(pkg: String?): Intent? {
        val uri = clipUri ?: return null
        return Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, shareText)
            putExtra(Intent.EXTRA_SUBJECT, title)
            clipData = ClipData.newUri(context.contentResolver, "Momento Netcine", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (pkg != null) setPackage(pkg)
        }
    }

    fun launch(intent: Intent): Boolean =
        runCatching { context.startActivity(intent) }.isSuccess

    fun launchChooser(intent: Intent): Boolean {
        val chooser = Intent.createChooser(intent, "Compartilhar momento")
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData?.let { chooser.clipData = it }
        return launch(chooser)
    }

    /** Tenta os apps reais pelo pacote; depois o seletor do Android; por fim o vídeo exportado. */
    fun shareTo(label: String, packages: List<String>) {
        for (pkg in packages) {
            if (launch(textIntent(pkg))) return
        }
        if (launchChooser(textIntent(null))) return
        for (pkg in packages) {
            val ci = clipIntent(pkg)
            if (ci != null && launch(ci)) {
                toast("Link indisponível aqui; enviando o vídeo do recorte.")
                return
            }
        }
        val fallback = clipIntent(null)
        if (fallback != null && launchChooser(fallback)) {
            toast("Link indisponível aqui; enviando o vídeo do recorte.")
            return
        }
        toast("Não encontrei $label neste aparelho.")
    }

    fun copyLink() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (cm == null) {
            toast("Não consegui copiar o link.")
            return
        }
        runCatching {
            cm.setPrimaryClip(ClipData.newPlainText("Momento Netcine", link))
        }.onSuccess {
            toast("Link do momento copiado.")
        }.onFailure {
            toast("Não consegui copiar o link.")
        }
    }

    fun moreOptions() {
        if (launchChooser(textIntent(null))) return
        val fallback = clipIntent(null)
        if (fallback != null && launchChooser(fallback)) {
            toast("Link indisponível aqui; enviando o vídeo do recorte.")
            return
        }
        toast("Nenhum app para compartilhar encontrado.")
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val h = maxHeight
        val previewH = h * 0.483f
        val previewW = previewH * 9f / 16f
        val previewTop = h * 0.127f
        val actionsTop = h * 0.7621f - 24.dp

        // Título do topo, centralizado.
        Text(
            "Compartilhar momento",
            color = Color.White,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.align(Alignment.TopCenter).offset(y = h * (19f / 375f)),
        )

        // Pular: pílula escura no canto superior direito, volta ao player.
        Box(
            Modifier.align(Alignment.TopEnd)
                .offset(y = h * (12f / 375f))
                .padding(end = 16.dp)
                .width(62.dp)
                .height(35.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF303030))
                .clickable { onDismiss() },
            contentAlignment = Alignment.Center,
        ) {
            Text("Pular", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }

        // Prévia vertical 9:16 com o play escuro no centro.
        Box(
            Modifier.align(Alignment.TopCenter)
                .offset(y = previewTop)
                .size(previewW, previewH)
                .clip(RoundedCornerShape(2.dp))
                .background(Color(0xFF141416)),
            contentAlignment = Alignment.Center,
        ) {
            val art = req.poster ?: req.art
            if (!art.isNullOrBlank()) {
                AsyncImage(
                    model = art,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Canvas(Modifier.fillMaxSize()) {
                    drawRect(
                        Brush.verticalGradient(
                            listOf(Color(0xFF1D2433), Color(0xFF0D0F14), Color(0xFF1A1410)),
                        ),
                    )
                }
            }
            Box(
                Modifier.size(38.dp).clip(CircleShape).background(Color(0x99000000)),
                contentAlignment = Alignment.Center,
            ) {
                LIcon("play", Color.White, 17.dp)
            }
        }

        // Título do momento, ex.: "Dark | T2:E6".
        Text(
            title,
            color = Color.White,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.TopCenter).offset(y = h * 0.6184f - 12.dp),
        )

        // Horário real em que o trecho começa.
        Text(
            "Começa em ${ClipLink.time(startMs)}",
            color = Color(0xFFB0B0B0),
            fontSize = 18.sp,
            maxLines = 1,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.TopCenter).offset(y = h * 0.6923f - 11.dp),
        )

        // Fileira de ações: 5 colunas de 96dp com 2dp entre elas → centros a cada 98dp.
        Box(
            Modifier.align(Alignment.TopCenter).offset(y = actionsTop).fillMaxWidth(),
        ) {
            Row(
                Modifier.align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.Top,
            ) {
                ShareAction("WhatsApp", { WhatsAppBadge() }) {
                    shareTo("o WhatsApp", listOf("com.whatsapp", "com.whatsapp.w4b"))
                }
                ShareAction("Mensagens", { MessagesBadge() }) {
                    shareTo(
                        "um app de mensagens",
                        listOf(
                            "com.google.android.apps.messaging",
                            "com.samsung.android.messaging",
                            "com.android.mms",
                            "com.android.messaging",
                            "com.motorola.messaging",
                            "com.oneplus.messaging",
                            "com.textra",
                        ),
                    )
                }
                ShareAction("Instagram", { InstagramBadge() }) {
                    shareTo("o Instagram", listOf("com.instagram.android"))
                }
                ShareAction("Copiar link", { CopyLinkBadge() }) { copyLink() }
                ShareAction("Mais opções", { MoreBadge() }) { moreOptions() }
            }
        }
    }
}

@Composable
private fun ShareAction(label: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    Column(
        Modifier.width(96.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.height(10.dp))
        Text(
            label,
            color = Color.White,
            fontSize = 15.sp,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
        )
    }
}

private const val PHONE_PATH =
    "M6.62 10.79c1.44 2.83 3.76 5.14 6.59 6.59l2.2-2.2c.27-.27.67-.36 1.02-.24 " +
        "1.12.37 2.33.57 3.57.57.55 0 1 .45 1 1V20c0 .55-.45 1-1 1-9.39 0-17-7.61-17-17 " +
        "0-.55.45-1 1-1h3.5c.55 0 1 .45 1 1 0 1.25.2 2.45.57 3.57.11.35.03.74-.25 1.02l-2.2 2.2z"

@Composable
private fun WhatsAppBadge() {
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(11.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF2BE16B), Color(0xFF22CD64)))),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(32.dp)) {
            val s = size.minDimension
            // Bolha de fala branca com a pontinha embaixo à esquerda.
            drawArc(
                color = Color.White,
                startAngle = -52f,
                sweepAngle = 318f,
                useCenter = false,
                topLeft = Offset(s * 0.05f, s * 0.04f),
                size = Size(s * 0.88f, s * 0.88f),
                style = Stroke(width = s * 0.085f, cap = StrokeCap.Round),
            )
            val tail = Path().apply {
                moveTo(s * 0.16f, s * 0.64f)
                lineTo(s * 0.08f, s * 0.96f)
                lineTo(s * 0.40f, s * 0.84f)
                close()
            }
            drawPath(tail, Color.White)
            // Fone dentro da bolha.
            val phone = PathParser().parsePathString(PHONE_PATH).toPath()
            val f = s * 0.50f / 24f
            withTransform({
                translate(s * 0.50f - 12f * f, s * 0.47f - 12f * f)
                scale(f, f, pivot = Offset.Zero)
            }) {
                drawPath(phone, Color.White)
            }
        }
    }
}

@Composable
private fun MessagesBadge() {
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(11.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF2BE05C), Color(0xFF13B42B)))),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val s = size.minDimension
            val mint = Color(0xFFC8F6CE)
            drawRoundRect(
                color = mint,
                topLeft = Offset(s * 0.16f, s * 0.16f),
                size = Size(s * 0.68f, s * 0.54f),
                cornerRadius = CornerRadius(s * 0.27f, s * 0.27f),
            )
            val tail = Path().apply {
                moveTo(s * 0.27f, s * 0.62f)
                quadraticBezierTo(s * 0.24f, s * 0.74f, s * 0.21f, s * 0.85f)
                quadraticBezierTo(s * 0.35f, s * 0.78f, s * 0.46f, s * 0.69f)
                close()
            }
            drawPath(tail, mint)
        }
    }
}

@Composable
private fun InstagramBadge() {
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF8E1EFF),
                        Color(0xFFDB00D9),
                        Color(0xFFFF2E7A),
                        Color(0xFFFF4F7D),
                    ),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, size.height),
                ),
                cornerRadius = CornerRadius(size.minDimension * 0.23f, size.minDimension * 0.23f),
            )
            drawRoundRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFFFC400), Color(0xCCFFB000), Color(0x00FFB000)),
                    center = Offset(size.width * 0.06f, size.height * 0.94f),
                    radius = size.minDimension * 1.0f,
                ),
                cornerRadius = CornerRadius(size.minDimension * 0.23f, size.minDimension * 0.23f),
            )
        }
        LIcon("insta", Color.White, 34.dp, stroke = 2.0f)
    }
}

@Composable
private fun CopyLinkBadge() {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(Color(0xFF414141)),
        contentAlignment = Alignment.Center,
    ) {
        LIcon("copyCheck", Color.White, 27.dp, stroke = 1.9f)
    }
}

@Composable
private fun MoreBadge() {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(Color(0xFF414141)),
        contentAlignment = Alignment.Center,
    ) {
        LIcon("moreH", Color.White, 28.dp)
    }
}
