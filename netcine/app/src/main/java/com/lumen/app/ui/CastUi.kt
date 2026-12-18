package com.lumen.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lumen.app.cast.Cast
import kotlinx.coroutines.delay

/**
 * Botão de transmitir para a TV. Fica vermelho quando já existe uma TV conectada
 * e abre a lista de aparelhos encontrados na mesma rede Wi-Fi.
 */
@Composable
fun CastButton(size: Dp = 26.dp) {
    // Na edição de televisão não existe "transmitir": o vídeo já está na tela.
    if (com.lumen.app.BuildConfig.TV) return
    val context = LocalContext.current
    var sheet by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { Cast.init(context) }
    Box(
        Modifier.clip(CircleShape).clickable { sheet = true }.padding(9.dp),
        contentAlignment = Alignment.Center,
    ) {
        LIcon("cast", if (Cast.connected) Gold else Color.White, size, stroke = 1.8f)
        if (Cast.connected) {
            Box(
                Modifier.align(Alignment.BottomEnd).padding(end = 1.dp, bottom = 1.dp)
                    .size(7.dp).clip(CircleShape).background(Gold),
            )
        }
    }
    if (sheet) CastSheet { sheet = false }
}

@Composable
private fun CastSheet(onClose: () -> Unit) {
    LaunchedEffect(Unit) { Cast.refresh() }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickable { onClose() })
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .background(Color(0xFF17171B))
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Transmitir para a TV", fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Box(Modifier.clip(CircleShape).clickable { onClose() }.padding(6.dp)) {
                        LIcon("close", Color.White, 22.dp)
                    }
                }

                when {
                    !Cast.supported -> CastHint(
                        "Este aparelho não tem o Google Play Services, que é necessário para encontrar TVs.",
                    )

                    Cast.connected -> {
                        Text(
                            "Conectado a ${Cast.deviceName ?: "TV"}",
                            color = Gold, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 14.dp),
                        )
                        Text(
                            "Abra um título e toque em Assistir: o vídeo vai para a TV.",
                            color = Muted, fontSize = 13.5.sp, lineHeight = 19.sp,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Box(
                            Modifier.padding(top = 16.dp).fillMaxWidth().height(46.dp).clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF2A2A30)).clickable { Cast.disconnect(); onClose() },
                            contentAlignment = Alignment.Center,
                        ) { Text("Desconectar da TV", fontWeight = FontWeight.Bold) }
                    }

                    Cast.routes.isEmpty() -> {
                        Row(
                            Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            LIcon("cast", Color.White.copy(alpha = 0.75f), 30.dp, stroke = 1.6f)
                            Column {
                                Text("Procurando TVs na sua rede…", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                Text(
                                    "Deixe o celular e a TV na mesma rede Wi-Fi e com a TV ligada.",
                                    color = Muted, fontSize = 13.sp,
                                )
                            }
                        }
                    }

                    else -> {
                        Text(
                            "Toque na TV que vai receber o vídeo:",
                            color = Muted, fontSize = 13.5.sp, modifier = Modifier.padding(top = 14.dp),
                        )
                        Cast.routes.forEach { route ->
                            Row(
                                Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF212127)).clickable { Cast.connect(route); onClose() }
                                    .padding(horizontal = 14.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LIcon("cast", Color.White, 24.dp, stroke = 1.8f)
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(route.name.toString(), fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val sub = route.description?.toString().orEmpty()
                                    if (sub.isNotEmpty()) Text(sub, color = Muted, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }

                if (Cast.error != null) {
                    Text(
                        Cast.error.orEmpty(),
                        color = Gold, fontSize = 13.sp, lineHeight = 18.sp,
                        modifier = Modifier.padding(top = 14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CastHint(text: String) {
    Text(text, color = Muted, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 16.dp))
}

/**
 * Tela que aparece no player enquanto o vídeo está na TV. Controla a transmissão
 * de verdade: pausar, continuar, avançar e voltar para o celular.
 */
@Composable
fun CastingPanel(
    fallbackTitle: String,
    onWatchHere: () -> Unit,
    onProgress: (Long, Long) -> Unit,
) {
    var seeking by remember { mutableStateOf(false) }
    var seekValue by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        while (true) {
            if (Cast.duration > 0L) onProgress(Cast.position, Cast.duration)
            delay(5_000)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            LIcon("cast", if (Cast.error == null) Gold else Muted, 56.dp, stroke = 1.6f)
            Text(
                "Transmitindo para ${Cast.deviceName ?: "TV"}",
                fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 18.dp),
            )
            Text(
                Cast.title.ifBlank { fallbackTitle },
                color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp),
            )

            if (Cast.error != null) {
                Text(
                    Cast.error.orEmpty(), color = Gold, fontSize = 14.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 18.dp),
                )
            } else {
                if (Cast.buffering) {
                    Text("Carregando na TV…", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                }
                Row(
                    Modifier.padding(top = 22.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val total = if (Cast.duration > 0L) Cast.duration.toFloat() else 1f
                    androidx.compose.material3.Slider(
                        value = (if (seeking) seekValue else Cast.position.toFloat()).coerceIn(0f, total),
                        onValueChange = { seeking = true; seekValue = it },
                        onValueChangeFinished = {
                            Cast.seekTo(seekValue.toLong())
                            seeking = false
                        },
                        valueRange = 0f..total,
                        modifier = Modifier.width(280.dp),
                    )
                }
                Text(
                    "${clock(Cast.position)} / ${if (Cast.duration > 0L) clock(Cast.duration) else "--:--"}",
                    color = Muted, fontSize = 12.5.sp, modifier = Modifier.padding(top = 2.dp),
                )
                Row(
                    Modifier.padding(top = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(26.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(54.dp).clip(CircleShape).background(Color.White).clickable { Cast.toggle() }, contentAlignment = Alignment.Center) {
                        LIcon(if (Cast.playing) "pause" else "play", Color.Black, 26.dp)
                    }
                }
            }

            Box(
                Modifier.padding(top = 28.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.14f))
                    .clickable { onWatchHere() }.padding(horizontal = 22.dp, vertical = 12.dp),
            ) {
                Text("Assistir neste celular", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
        }
    }
}

private fun clock(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
