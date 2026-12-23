@file:OptIn(UnstableApi::class)

package com.lumen.app.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import com.lumen.app.ClipExport
import com.lumen.app.ClipLink
import com.lumen.app.Http
import com.lumen.app.PlayRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val DEFAULT_CLIP_MS = 45_000L
private const val FILMSTRIP_WINDOW_MS = 110_000L
private const val STRIP_TILES = 16
private const val CLIP_BOX_RISE_DP = 29f

private val ClipGreen = Color(0xFF28B870)
private val ClipRed = Color(0xFFE83840)
private val ClipBorder = Color(0xFF6A6A6A)
private val ClipOutline = Color(0xFF808080)
private val ClipHandleShape = RoundedCornerShape(8.dp)

/**
 * Editor "Recortar um momento" (ref. 1): o vídeo continua tocando dentro de uma
 * caixa com borda de metade da tela (o player por trás é reduzido pelo overlay);
 * a tira de cenas mostra uma janela fixa de ~110 s e os puxadores verde/vermelho
 * ajustam Iniciar/Encerrar e a duração ao vivo. "Salvar" exporta o trecho e abre
 * o compartilhamento (mesmo que a exportação falhe, o link do momento é mantido).
 */
@Composable
fun ClipEditor(
    req: PlayRequest,
    exo: ExoPlayer,
    durationMs: Long,
    initialPosMs: Long,
    visible: Boolean = true,
    onBack: () -> Unit,
    onSaved: (startMs: Long, endMs: Long, clipUri: Uri?) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val totalMs = durationMs.coerceAtLeast(1L)
    val minLen = minOf(1_000L, totalMs)
    val defaultStart = remember(totalMs, initialPosMs) {
        if (totalMs > DEFAULT_CLIP_MS) initialPosMs.coerceIn(0L, totalMs - DEFAULT_CLIP_MS) else 0L
    }
    val defaultEnd = remember(totalMs, defaultStart) {
        (defaultStart + DEFAULT_CLIP_MS).coerceAtMost(totalMs)
    }
    var selStart by remember { mutableLongStateOf(defaultStart) }
    var selEnd by remember { mutableLongStateOf(defaultEnd) }
    val windowSpan = remember(totalMs) { minOf(totalMs, FILMSTRIP_WINDOW_MS) }
    val windowStart = remember(totalMs, windowSpan, defaultStart, defaultEnd) {
        val center = defaultStart + (defaultEnd - defaultStart) / 2L
        (center - windowSpan / 2L).coerceIn(0L, (totalMs - windowSpan).coerceAtLeast(0L))
    }
    val windowEnd = windowStart + windowSpan

    var pos by remember { mutableLongStateOf(initialPosMs.coerceIn(selStart, selEnd)) }
    var playing by remember { mutableStateOf(exo.playWhenReady) }
    var saving by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var resumeAfterSave by remember { mutableStateOf(false) }
    var frames by remember(req.url) { mutableStateOf<List<ImageBitmap?>>(emptyList()) }

    fun save() {
        if (saving) return
        val s = selStart
        val e = selEnd
        saving = true
        progress = 0
        resumeAfterSave = exo.playWhenReady
        // Não disputa os decodificadores com a exportação.
        runCatching { exo.pause() }
        exportJob = scope.launch {
            val file = ClipExport.export(context, req, s, e) { p -> progress = p }
            saving = false
            if (file != null) {
                val uri = runCatching { ClipExport.uriFor(context, file) }.getOrNull()
                onSaved(s, e, uri)
            } else {
                Toast.makeText(
                    context,
                    "Não consegui gerar o vídeo; o link do momento será compartilhado.",
                    Toast.LENGTH_LONG,
                ).show()
                onSaved(s, e, null)
            }
        }
    }

    BackHandler(enabled = true) {
        if (saving) {
            // Primeiro voltar durante a exportação cancela o salvamento e segue no editor.
            exportJob?.cancel()
            exportJob = null
            saving = false
            if (resumeAfterSave) {
                resumeAfterSave = false
                runCatching { exo.play() }
            }
        } else {
            onBack()
        }
    }

    // Enquanto o editor está aberto o vídeo toca em loop dentro do trecho escolhido.
    // Na animação de saída (visible=false) o loop para e devolve o player ao vídeo.
    LaunchedEffect(exo, visible) {
        if (!visible) return@LaunchedEffect
        while (isActive) {
            val p = exo.currentPosition
            val ended = exo.playbackState == Player.STATE_ENDED
            val s = selStart
            val e = selEnd
            if (ended || (exo.playWhenReady && (p >= e || p < s))) {
                runCatching { exo.seekTo(s) }
                if (ended) runCatching { exo.play() }
                pos = s
            } else if (p >= 0L) {
                pos = p
            }
            playing = exo.playWhenReady
            delay(40)
        }
    }

    // Miniaturas reais da janela; se a fonte não entregar quadros (HLS/erro),
    // cada casa cai para a arte do título ou um marcador escuro.
    LaunchedEffect(req.url, windowStart, windowSpan) {
        frames = withContext(Dispatchers.IO) {
            loadStripFrames(context, req, windowStart, windowSpan, STRIP_TILES)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wPx = with(density) { maxWidth.toPx() }
        val boxTop = maxHeight / 4f - CLIP_BOX_RISE_DP.dp
        val stripTop = maxHeight * 0.8085f
        val stripH = maxHeight * 0.056f
        val stripCy = stripTop + stripH / 2f
        val handleH = maxHeight * 0.1093f
        val handleTop = stripCy - handleH / 2f - maxHeight * 0.0104f
        val outlineTop = handleTop - 5.dp
        val outlineH = handleH + 10.dp

        fun xFor(ms: Long): Float =
            ((ms - windowStart).toFloat() / windowSpan.toFloat()).coerceIn(0f, 1f) * wPx

        // Topo: voltar, título centralizado e Salvar.
        Box(
            Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 8.dp)
                .size(40.dp).clip(CircleShape)
                .clickable(enabled = !saving) { onBack() },
            contentAlignment = Alignment.Center,
        ) {
            LIcon("back", Color.White, 26.dp, stroke = 2.3f)
        }
        Text(
            "Recortar um momento",
            color = Color.White,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 16.dp),
        )
        Box(
            Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 16.dp)
                .width(69.dp).height(35.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(Color.White)
                .clickable(enabled = !saving) { save() },
            contentAlignment = Alignment.Center,
        ) {
            Text("Salvar", color = Color.Black, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }

        // Borda da caixa do vídeo (o próprio vídeo é o PlayerView reduzido por trás).
        Box(
            Modifier.offset(x = maxWidth / 4f, y = boxTop)
                .size(maxWidth / 2f, maxHeight / 2f)
                .border(1.2.dp, ClipBorder, RoundedCornerShape(2.dp)),
        )
        // Pausar/continuar e repetir o trecho, dentro da caixa.
        Box(
            Modifier.offset(x = maxWidth / 4f, y = boxTop)
                .size(maxWidth / 2f, maxHeight / 2f)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Box(
                Modifier.align(Alignment.BottomStart).size(38.dp).clip(CircleShape)
                    .clickable(enabled = !saving) {
                        if (exo.playWhenReady) exo.pause() else exo.play()
                        playing = exo.playWhenReady
                        val p = exo.currentPosition
                        if (p >= 0L) pos = p
                    },
                contentAlignment = Alignment.Center,
            ) {
                LIcon(if (playing) "pause" else "play", Color.White, 23.dp)
            }
            Box(
                Modifier.align(Alignment.BottomEnd).size(38.dp).clip(CircleShape)
                    .clickable(enabled = !saving) {
                        runCatching { exo.seekTo(selStart) }
                        runCatching { exo.play() }
                        pos = selStart
                        playing = true
                    },
                contentAlignment = Alignment.Center,
            ) {
                LIcon("replayPlay", Color.White, 24.dp, stroke = 2f)
            }
        }

        // Cartões de tempo: rótulo colorido (Iniciar/Encerrar) e HH:MM branco embaixo.
        ClipTimeCard(
            label = "Iniciar",
            value = ClipLink.time(selStart),
            accent = ClipGreen,
            modifier = Modifier.offset(x = maxWidth * 0.1257f - 80.dp, y = maxHeight * 0.3803f - 9.dp),
        )
        ClipTimeCard(
            label = "Encerrar",
            value = ClipLink.time(selEnd),
            accent = ClipRed,
            modifier = Modifier.offset(x = maxWidth * 0.8753f - 80.dp, y = maxHeight * 0.3803f - 9.dp),
        )

        // Duração do trecho selecionado.
        Text(
            ClipLink.duration(selEnd - selStart),
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 20.sp,
            modifier = Modifier.align(Alignment.TopCenter).offset(y = maxHeight * 0.6917f),
        )

        // Tira de cenas (largura total; a janela de ~110 s ocupa a tira inteira).
        Row(
            Modifier.offset(y = stripTop).fillMaxWidth().height(stripH)
                .background(Color(0xFF151517)),
        ) {
            for (i in 0 until STRIP_TILES) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    val bmp = frames.getOrNull(i)
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (!req.art.isNullOrBlank()) {
                        AsyncImage(
                            model = req.art,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.22f)))
                    } else {
                        LIcon(
                            "film", Color.White.copy(alpha = 0.16f), 14.dp,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
            }
        }

        // Retângulo cinza ao redor do trecho selecionado + puxadores.
        val leftPx = xFor(selStart)
        val rightPx = xFor(selEnd)
        val minOutlinePx = with(density) { 24.dp.toPx() }
        val outLeft = leftPx
        val outRight = rightPx.coerceAtLeast(leftPx + minOutlinePx)
        val curStart by rememberUpdatedState(selStart)
        val curEnd by rememberUpdatedState(selEnd)
        Box(
            Modifier.offset { IntOffset(outLeft.roundToInt(), with(density) { outlineTop.toPx() }.roundToInt()) }
                .size(with(density) { (outRight - outLeft).toDp() }, outlineH)
                .pointerInput(wPx, windowSpan, windowStart, windowEnd, minLen) {
                    var anchorStart = 0L
                    var anchorEnd = 0L
                    var accPx = 0f
                    fun release() {
                        val s = curStart
                        runCatching { exo.seekTo(s) }
                        pos = s
                    }
                    detectDragGestures(
                        onDragStart = {
                            anchorStart = curStart
                            anchorEnd = curEnd
                            accPx = 0f
                        },
                        onDragEnd = { release() },
                        onDragCancel = { release() },
                    ) { change, dragAmount ->
                        change.consume()
                        accPx += dragAmount.x
                        val len = (anchorEnd - anchorStart).coerceAtLeast(minLen)
                        val deltaMs = (accPx / wPx.coerceAtLeast(1f) * windowSpan).toLong()
                        val lo = windowStart
                        val hi = (windowEnd - len).coerceAtLeast(lo)
                        val ns = (anchorStart + deltaMs).coerceIn(lo, hi)
                        selStart = ns
                        selEnd = ns + len
                    }
                }
                .border(2.dp, ClipOutline, RoundedCornerShape(12.dp)),
        )

        val handleGapPx = with(density) { 5.dp.toPx() }
        val handleHalfPx = with(density) { 16.dp.toPx() }
        ClipHandle(
            isLeft = true,
            color = ClipGreen,
            centerXPx = leftPx + handleGapPx + handleHalfPx,
            topYPx = with(density) { handleTop.toPx() },
            heightDp = handleH,
            stripWidthPx = wPx,
            windowSpan = windowSpan,
            boundsStart = windowStart,
            boundsEnd = windowEnd,
            minLen = minLen,
            selStart = selStart,
            selEnd = selEnd,
            onSelStart = { selStart = it },
            onSelEnd = { selEnd = it },
            onReleased = {
                runCatching { exo.seekTo(selStart) }
                pos = selStart
            },
        )
        ClipHandle(
            isLeft = false,
            color = ClipRed,
            centerXPx = rightPx - handleGapPx - handleHalfPx,
            topYPx = with(density) { handleTop.toPx() },
            heightDp = handleH,
            stripWidthPx = wPx,
            windowSpan = windowSpan,
            boundsStart = windowStart,
            boundsEnd = windowEnd,
            minLen = minLen,
            selStart = selStart,
            selEnd = selEnd,
            onSelStart = { selStart = it },
            onSelEnd = { selEnd = it },
            onReleased = {
                runCatching { exo.seekTo(selStart) }
                pos = selStart
            },
        )

        // Cabeça de reprodução branca dentro da seleção.
        val playX = xFor(pos)
        val playheadH = stripH * 1.35f
        Box(
            Modifier.offset {
                IntOffset(
                    (playX - with(density) { 2.dp.toPx() }).roundToInt(),
                    with(density) { (stripCy - playheadH / 2f).toPx() }.roundToInt(),
                )
            }
                .width(4.dp).height(playheadH)
                .clip(RoundedCornerShape(2.dp))
                .background(Color.White),
        )

        // Enquanto exporta: aviso central com progresso; toques não passam para o editor.
        if (saving) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.72f))
                    .clickable(enabled = true, onClick = {}),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "Salvando recorte… $progress%",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier.width(240.dp).height(6.dp).clip(RoundedCornerShape(3.dp))
                            .background(Color(0xFF3A3A3C)),
                    ) {
                        Box(
                            Modifier.fillMaxHeight()
                                .fillMaxWidth((progress.coerceIn(0, 100) / 100f))
                                .clip(RoundedCornerShape(3.dp))
                                .background(Color.White),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ClipTimeCard(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier.width(160.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            label,
            color = accent,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            value,
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.Normal,
            lineHeight = 28.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ClipHandle(
    isLeft: Boolean,
    color: Color,
    centerXPx: Float,
    topYPx: Float,
    heightDp: Dp,
    stripWidthPx: Float,
    windowSpan: Long,
    boundsStart: Long,
    boundsEnd: Long,
    minLen: Long,
    selStart: Long,
    selEnd: Long,
    onSelStart: (Long) -> Unit,
    onSelEnd: (Long) -> Unit,
    onReleased: () -> Unit,
) {
    val density = LocalDensity.current
    val touchW = 44.dp
    val visualW = 32.dp
    val curStart by rememberUpdatedState(selStart)
    val curEnd by rememberUpdatedState(selEnd)
    val setStart by rememberUpdatedState(onSelStart)
    val setEnd by rememberUpdatedState(onSelEnd)
    val released by rememberUpdatedState(onReleased)
    val touchWpx = with(density) { touchW.toPx() }
    Box(
        Modifier.offset {
            IntOffset(
                (centerXPx - touchWpx / 2f).roundToInt(),
                topYPx.roundToInt(),
            )
        }
            .size(touchW, heightDp)
            .pointerInput(isLeft, stripWidthPx, windowSpan, boundsStart, boundsEnd, minLen) {
                var anchor = 0L
                var accPx = 0f
                detectDragGestures(
                    onDragStart = {
                        anchor = if (isLeft) curStart else curEnd
                        accPx = 0f
                    },
                    onDragEnd = { released() },
                    onDragCancel = { released() },
                ) { change, dragAmount ->
                    change.consume()
                    accPx += dragAmount.x
                    val deltaMs = (accPx / stripWidthPx.coerceAtLeast(1f) * windowSpan).toLong()
                    if (isLeft) {
                        val hi = (curEnd - minLen).coerceAtLeast(boundsStart)
                        val ns = (anchor + deltaMs).coerceIn(boundsStart, hi)
                        setStart(ns)
                    } else {
                        val lo = (curStart + minLen).coerceAtMost(boundsEnd)
                        val ne = (anchor + deltaMs).coerceIn(lo, boundsEnd)
                        setEnd(ne)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(visualW, heightDp).clip(ClipHandleShape).background(color),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val cy = h / 2f
                val tw = w * 0.20f
                val th = h * 0.26f
                val cxL = w * 0.38f
                val cxR = w * 0.62f
                val tri = Color(0xCC0A1A12)
                val left = Path().apply {
                    moveTo(cxL + tw / 2f, cy - th / 2f)
                    lineTo(cxL - tw / 2f, cy)
                    lineTo(cxL + tw / 2f, cy + th / 2f)
                    close()
                }
                val right = Path().apply {
                    moveTo(cxR - tw / 2f, cy - th / 2f)
                    lineTo(cxR + tw / 2f, cy)
                    lineTo(cxR - tw / 2f, cy + th / 2f)
                    close()
                }
                drawPath(left, tri)
                drawPath(right, tri)
            }
        }
    }
}

/** Extrai até [count] quadros da janela para a tira de cenas; falhas viram null. */
private fun loadStripFrames(
    context: android.content.Context,
    req: PlayRequest,
    windowStart: Long,
    windowSpan: Long,
    count: Int,
): List<ImageBitmap?> {
    val out = ArrayList<ImageBitmap?>(count)
    var mmr: MediaMetadataRetriever? = null
    try {
        val r = MediaMetadataRetriever()
        mmr = r
        val headers = HashMap(req.headers)
        if (headers.keys.none { it.equals("User-Agent", true) }) headers["User-Agent"] = Http.PLAYER_UA
        if (req.url.startsWith("http://", true) || req.url.startsWith("https://", true)) {
            r.setDataSource(req.url, headers)
        } else if (req.url.startsWith("content://", true)) {
            r.setDataSource(context, Uri.parse(req.url))
        } else {
            r.setDataSource(req.url)
        }
        for (i in 0 until count) {
            val tMs = (windowStart + (windowSpan * (i + 0.5) / count).toLong()).coerceAtLeast(0L)
            val raw = runCatching {
                r.getFrameAtTime(tMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }.getOrNull()
            out += raw?.let { bmp -> smallFrame(bmp) }
        }
    } catch (_: Throwable) {
        // A tira cai para a arte do título/casas escuras.
    } finally {
        runCatching { mmr?.release() }
    }
    while (out.size < count) out += null
    return out
}

private fun smallFrame(bmp: Bitmap): ImageBitmap? = runCatching {
    val w = bmp.width.coerceAtLeast(1)
    val h = bmp.height.coerceAtLeast(1)
    val targetW = 320
    if (w > targetW) {
        val th = (targetW.toFloat() * h / w).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bmp, targetW, th, true)
        val img = scaled.asImageBitmap()
        if (scaled !== bmp) bmp.recycle()
        img
    } else {
        bmp.asImageBitmap()
    }
}.getOrNull()
