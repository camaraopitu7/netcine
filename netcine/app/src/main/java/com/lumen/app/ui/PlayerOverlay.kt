@file:OptIn(UnstableApi::class)

package com.lumen.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Rational
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import com.lumen.app.AudioDescription
import com.lumen.app.AudioLanguagePolicy
import com.lumen.app.AudioManualChoice
import com.lumen.app.AudioTrackInfo
import com.lumen.app.AudioTrackPolicy
import com.lumen.app.AudioRuntimeState
import com.lumen.app.decideAudioSelection
import com.lumen.app.languageTagDisplay
import com.lumen.app.normalizeLangTag
import com.lumen.app.normalizeProfileAudioLang
import com.lumen.app.Video
import com.lumen.app.runtimeShort
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import android.view.LayoutInflater
import androidx.media3.common.AudioAttributes
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.lumen.app.BuildConfig
import com.lumen.app.R
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.border
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.PlayerView
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Dimension
import coil.size.Size as ArtSize
import com.lumen.app.Artwork
import com.lumen.app.Http
import com.lumen.app.ImeBackHandler
import com.lumen.app.MediaCachePolicy
import com.lumen.app.MediaFormatPolicy
import com.lumen.app.MediaSnapshot
import com.lumen.app.PerfMetrics
import com.lumen.app.PlaybackDiagnostics
import com.lumen.app.PlayRequest
import com.lumen.app.PlaybackMedia
import com.lumen.app.ManifestNormalizer
import com.lumen.app.PlaybackTimeoutPolicy
import com.lumen.app.PlayerMediaCache
import com.lumen.app.ProfilePrefs
import com.lumen.app.SchemeRoutingDataSourceFactory
import com.lumen.app.TorrentDataSource
import com.lumen.app.cast.Cast
import com.lumen.app.primaryLangCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** Cabeçalhos da mídia: vários servidores recusam players que não se apresentam como navegador. */
internal fun mediaFactory(context: Context, req: PlayRequest, cache: Boolean = false): DataSource.Factory {
    val playHeaders = HashMap(req.headers)
    if (playHeaders.keys.none { it.equals("User-Agent", true) }) {
        playHeaders["User-Agent"] = Http.PLAYER_UA
    }
    val rawHttp = DefaultDataSource.Factory(
        context.applicationContext,
        OkHttpDataSource.Factory(Http.mediaClient).setDefaultRequestProperties(playHeaders),
    )
    // Cache em disco só para o player principal de VOD por HTTP(S): live,
    // torrent, arquivo baixado local (file:///content://), prévia e exportação
    // de clipe não devem encher o cache nem disputar escrita com o player.
    val http = if (MediaCachePolicy.eligible(req.url, req.live, req.torrent, mainPlayer = cache)) {
        runCatching { PlayerMediaCache.wrap(context.applicationContext, rawHttp) }.getOrDefault(rawHttp)
    } else rawHttp
    // HLS/DASH: normaliza LANGUAGE/NAME/`lang` antes do Media3 interpretar o
    // manifesto (pob/und + NAME, grupos HLS por NAME, AdaptationSet sem lang).
    // Só envolve quando a fonte é HLS/DASH: um MP4/MKV direto não pode ser
    // lido inteiro em memória pelo normalizador (só manifestos são pequenos).
    val normalized = if (!req.torrent && (req.hls || req.dash)) {
        ManifestNormalizer.wrap(http, req.url)
    } else http
    if (!req.torrent) return normalized
    // O mesmo DataSource.Factory atende vídeo e legendas. No torrent, só o
    // vídeo (magnet:) vai para o motor libtorrent; legendas e capas HTTP(S)
    // continuam no cliente HTTP em vez de virarem um magnet inválido.
    val torrent = TorrentDataSource.Factory(context.applicationContext, req.torrentFileIdx, req.torrentFileName)
    return SchemeRoutingDataSourceFactory(http, torrent)
}

/** Dolby Vision sem decodificador próprio cai para o HEVC comum, em vez de ficar com a tela preta. */
private val fallbackSelector = MediaCodecSelector { mime, secure, tunneling ->
    var list = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
    if (list.isEmpty() && mime == MimeTypes.VIDEO_DOLBY_VISION) {
        list = MediaCodecSelector.DEFAULT.getDecoderInfos(MimeTypes.VIDEO_H265, secure, tunneling)
    }
    list
}

/**
 * Decodificadores: os do aparelho primeiro; se o aparelho não tiver (AC3, E-AC3, DTS, TrueHD...)
 * entram os de software da biblioteca FFmpeg. Se um decodificador de vídeo falhar ao iniciar,
 * tenta o próximo da lista em vez de ficar com a tela preta.
 */
private fun renderersFor(context: Context) = DefaultRenderersFactory(context)
    .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
    .setEnableDecoderFallback(true)
    .setMediaCodecSelector(fallbackSelector)

/** Player pequeno, mudo e só de imagem, para mostrar a cena enquanto a pessoa arrasta a barra. */
private fun buildPreview(context: Context, req: PlayRequest): ExoPlayer {
    val load = DefaultLoadControl.Builder().setBufferDurationsMs(1_000, 4_000, 300, 500).build()
    return ExoPlayer.Builder(context)
        .setLoadControl(load)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(mediaFactory(context, req))
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(1)),
        )
        .build()
        .apply {
            setSeekParameters(SeekParameters.CLOSEST_SYNC)
            volume = 0f
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setMaxVideoSize(320, 180)
                .build()
            // O caminho de alguns add-ons não termina em ".m3u8" (ex.: ".../m"),
            // então o tipo HLS precisa vir explícito para o Media3 escolher o leitor certo.
            val previewItem = MediaItem.Builder()
                .setUri(req.url)
                .apply {
                    when {
                        req.dash -> setMimeType(MimeTypes.APPLICATION_MPD)
                        req.hls -> setMimeType(MimeTypes.APPLICATION_M3U8)
                    }
                }
                .build()
            setMediaItem(previewItem)
            playWhenReady = false
            prepare()
        }
}

@Composable
private fun ScrubPreview(req: PlayRequest, posMs: Long, modifier: Modifier) {
    val context = LocalContext.current
    val prev = remember(req.url) { runCatching { buildPreview(context, req) }.getOrNull() }
    DisposableEffect(prev) { onDispose { runCatching { prev?.release() } } }
    LaunchedEffect(prev, posMs / 700L) { runCatching { prev?.seekTo(posMs) } }
    Box(modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFF111114))) {
        if (prev != null) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    (LayoutInflater.from(ctx).inflate(R.layout.player_preview, null, false) as PlayerView).apply {
                        player = prev
                        isFocusable = false
                        isFocusableInTouchMode = false
                    }
                },
            )
        }
    }
}

/**
 * Barra de progresso no estilo da Netflix: trilho fino, parte vista em vermelho e bolinha
 * que cresce ao segurar. Funciona tocando num ponto ou deslizando o dedo; o vídeo só pula
 * quando o dedo é solto.
 */
@Composable
private fun NfSeekBar(
    fraction: () -> Float,
    active: Boolean,
    onStart: (Float) -> Unit,
    onMove: (Float) -> Unit,
    onEnd: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val start by rememberUpdatedState(onStart)
    val move by rememberUpdatedState(onMove)
    val end by rememberUpdatedState(onEnd)
    val thumb by animateDpAsState(if (active) 22.dp else 15.dp, tween(140), label = "thumb")
    val track by animateDpAsState(if (active) 5.dp else 3.dp, tween(140), label = "track")
    Canvas(
        modifier.height(44.dp).pointerInput(Unit) {
            val pad = 11.dp.toPx()
            fun frac(x: Float) = ((x - pad) / (size.width - 2 * pad).coerceAtLeast(1f)).coerceIn(0f, 1f)
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var last = frac(down.position.x)
                start(last)
                down.consume()
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) { c.consume(); break }
                    last = frac(c.position.x)
                    move(last)
                    c.consume()
                }
                end(last)
            }
        },
    ) {
        val pad = 11.dp.toPx()
        val w = size.width - 2 * pad
        val y = size.height / 2f
        val th = track.toPx()
        val f = fraction().coerceIn(0f, 1f)
        drawLine(Color(0xFF7C7C80), Offset(pad, y), Offset(pad + w, y), strokeWidth = th, cap = StrokeCap.Round)
        if (f > 0f) drawLine(Gold, Offset(pad, y), Offset(pad + w * f, y), strokeWidth = th, cap = StrokeCap.Round)
        drawCircle(Gold, thumb.toPx() / 2f, Offset(pad + w * f, y))
    }
}

internal class TrackOpt(
    val group: Tracks.Group,
    val index: Int,
    val label: String,
    val selected: Boolean,
    val ad: Boolean = false,
    val identity: String = "",
    val langTag: String? = null,
    val baseLabel: String = "",
    val ordinal: Int = 0,
    val groupIndices: List<Int> = listOf(index),
) {
    fun langCode(): String = group.getTrackFormat(index).language.orEmpty()
    fun stableKey(): String = identity
    fun manualChoice(): AudioManualChoice = AudioManualChoice(identity, langTag, baseLabel, ordinal, ad)
    fun selectionOverride(): TrackSelectionOverride =
        TrackSelectionOverride(group.mediaTrackGroup, groupIndices)
}

/**
 * A faixa é de audiodescrição? Só confia no papel declarado pelo container
 * (roleFlags) ou em rótulo humano da faixa; ids técnicos como "audio-dash" ou
 * o código de idioma nunca viram AD por engano.
 */
private fun isAdFormat(f: Format, @Suppress("UNUSED_PARAMETER") groupId: String? = null): Boolean {
    if (f.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO != 0) return true
    return AudioDescription.matchesTrack(f.label)
}

/** Nome legível do idioma da faixa, com pt-BR/pt-PT distintos; null quando não identificado. */
private fun langDisplay(code: String?): String? = languageTagDisplay(normalizeLangTag(code))

/** Rótulo da fonte apenas quando é texto humano — evita nomes técnicos/códigos estranhos. */
private fun cleanTrackLabel(label: String?): String? {
    val t = label?.trim().orEmpty()
    if (t.isEmpty() || t.length > 40) return null
    val low = t.lowercase(Locale.ROOT)
    if (low in setOf(
            "und", "unknown", "none", "null", "default", "auto", "original", "forced",
            "audio", "audio track", "subtitle", "subtitles", "text", "track", "cc", "sdh",
        ) || low.startsWith("http") || t.contains("://") || t.contains('/') || t.contains('\\')
    ) return null
    // Um código/nome de idioma no rótulo vira o nome legível, em vez de ser descartado.
    val asLang = normalizeLangTag(t)?.let { languageTagDisplay(it) }
    if (asLang != null && t.length <= 16) return asLang
    if (Regex("^(?:[a-z]{2,3}(?:[-_][a-z]{2,4})?|[a-z]{2,3}[ _-]?\\d+|track[ _-]?\\d+|audio[ _-]?\\d+|sub(?:title)?[ _-]?\\d+|ch\\d+|stream\\d+)$").matches(low)) return null
    if (Regex("^[\\p{Punct}\\p{S}\\s]+$").matches(t)) return null
    return t.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale("pt", "BR")) else it.toString() }
}

private fun trackBaseLabel(f: Format, kind: String, n: Int): String {
    val tag = AudioLanguagePolicy.trackTag(f.language, f.label)
    val fromTag = tag?.let { languageTagDisplay(it) }
    val human = cleanTrackLabel(f.label)
    if (fromTag != null) {
        if (human.isNullOrBlank() || human.equals(fromTag, ignoreCase = true)) return fromTag
        // Rótulo técnico já filtrado; se o rótulo humano acrescenta algo
        // (ex.: "Dublado", "Comentários"), mostra junto para não esconder.
        return if (human.length <= 28) "$fromTag · $human" else fromTag
    }
    return human ?: "$kind $n"
}

internal fun trackOpts(tracks: Tracks, type: Int, kind: String, originalLang: String? = null): List<TrackOpt> {
    val out = ArrayList<TrackOpt>()
    val seenLabels = HashMap<String, Int>()
    val identityCounts = HashMap<String, Int>()
    val orig = if (type == C.TRACK_TYPE_AUDIO) primaryLangCode(originalLang) else null
    var n = 0
    for (g in tracks.groups) {
        if (g.type != type) continue
        // Agrupa representações da mesma faixa lógica (DASH: várias
        // Representations no mesmo TrackGroup) numa única linha de menu.
        val buckets = LinkedHashMap<String, MutableList<Int>>()
        for (i in 0 until g.length) {
            if (!g.isTrackSupported(i)) continue
            val f = g.getTrackFormat(i)
            val ad = type == C.TRACK_TYPE_AUDIO && isAdFormat(f, g.mediaTrackGroup.id)
            val tag = if (type == C.TRACK_TYPE_AUDIO) AudioLanguagePolicy.trackTag(f.language, f.label) else normalizeLangTag(f.language)
            val base = trackBaseLabel(f, kind, n + 1)
            // Quando o idioma é desconhecido, não funde faixas tecnicamente
            // distintas num único item de menu "Áudio 1": usa o id do formato
            // (ou o índice) como discriminador para permitir escolha manual real.
            val disc = if (tag == null) "|id=${f.id ?: i}" else ""
            val key = "${tag.orEmpty()}|${base.lowercase(Locale.ROOT)}|${if (ad) 1 else 0}$disc"
            buckets.getOrPut(key) { ArrayList() } += i
        }
        for ((_, indices) in buckets) {
            val selIdx = indices.firstOrNull { g.isTrackSelected(it) }
            val repIdx = selIdx ?: indices.first()
            val f = g.getTrackFormat(repIdx)
            n++
            val ad = type == C.TRACK_TYPE_AUDIO && isAdFormat(f, g.mediaTrackGroup.id)
            val tag = if (type == C.TRACK_TYPE_AUDIO) AudioLanguagePolicy.trackTag(f.language, f.label) else normalizeLangTag(f.language)
            val baseLabel = trackBaseLabel(f, kind, n)
            var label = when {
                ad -> "$baseLabel - Audiodescrição"
                type == C.TRACK_TYPE_AUDIO && orig != null && !ad &&
                    primaryLangCode(tag) == orig -> "$baseLabel [original]"
                else -> baseLabel
            }
            // Várias faixas do mesmo idioma: numera para diferenciar sem nomes técnicos.
            val key = label.lowercase(Locale.ROOT)
            val count = (seenLabels[key] ?: 0) + 1
            seenLabels[key] = count
            val identityBase = "${tag.orEmpty()}|${label.lowercase(Locale.ROOT)}"
            val ordinal = identityCounts[identityBase] ?: 0
            identityCounts[identityBase] = ordinal + 1
            if (count > 1) label = "$label ($count)"
            val identity = "${tag.orEmpty()}|${baseLabel.lowercase(Locale.ROOT)}|${if (ad) 1 else 0}|$ordinal"
            out += TrackOpt(
                group = g,
                index = repIdx,
                label = label,
                selected = selIdx != null,
                ad = ad,
                identity = identity,
                langTag = tag,
                baseLabel = baseLabel,
                ordinal = ordinal,
                groupIndices = indices,
            )
        }
    }
    return out
}

/** Ordem de preferência de legenda: pt-BR > pt > pt-PT; nunca cai na primeira faixa aleatória. */
private fun subtitleLangRank(tag: String?, wanted: String): Int {
    val t = normalizeLangTag(tag) ?: return Int.MAX_VALUE
    val w = primaryLangCode(wanted) ?: return Int.MAX_VALUE
    if (primaryLangCode(t) != w) return Int.MAX_VALUE
    if (w != "pt") return if (normalizeLangTag(wanted) == t) 0 else 1
    return when (t) {
        "pt-br" -> 0
        "pt" -> 1
        "pt-pt" -> 2
        else -> 3
    }
}

private fun subtitleFlagsRank(f: Format): Int {
    var p = 0
    if (f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) p += 4
    if (f.roleFlags and (C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND or C.ROLE_FLAG_DESCRIBES_VIDEO) != 0) p += 2
    return p
}

private fun pickSubtitle(text: List<TrackOpt>, wanted: String): TrackOpt? =
    text.indices
        .map { i -> i to text[i] }
        .filter { (_, o) -> subtitleLangRank(o.langTag ?: o.langCode(), wanted) != Int.MAX_VALUE }
        .minWithOrNull(
            compareBy<Pair<Int, TrackOpt>> { (_, o) -> subtitleLangRank(o.langTag ?: o.langCode(), wanted) }
                .thenBy { (_, o) -> subtitleFlagsRank(o.group.getTrackFormat(o.index)) }
                .thenBy { (i, _) -> i },
        )?.second

private fun friendly(e: PlaybackException): String = when (e.errorCode) {
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
        "A fonte de vídeo não respondeu. O servidor dela pode estar fora do ar — escolha outra fonte."
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
        "O servidor da fonte recusou este vídeo. Não é a sua internet: escolha outra fonte."
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> "Este aparelho não conseguiu decodificar o vídeo."
    else -> "Não foi possível reproduzir este título agora. Tente outra fonte."
}

private sealed interface DirectGesture {
    data class Tap(val up: PointerInputChange) : DirectGesture
    data class Pinch(val first: PointerId, val second: PointerId, val span: Float) : DirectGesture
    object Cancelled : DirectGesture
}

/** Tempo de dedo parado para ativar a aceleração temporária (1,5x). */
private const val HOLD_SPEED_DELAY_MS = 400L

/**
 * Acompanha um toque único: devolve Tap quando o dedo levanta sem arrastar,
 * Cancelled se virar arrasto/toque consumido e Pinch quando um segundo dedo
 * encosta na tela antes de o primeiro levantar (início de pinça).
 * Com [allowHold], manter o dedo parado aciona [onHoldStart] e só solta ao
 * levantar (ou quando vira arrasto/pinça), devolvendo Cancelled para não virar toque.
 */
private suspend fun AwaitPointerEventScope.waitTapOrPinch(
    down: PointerInputChange,
    allowPinch: Boolean,
    allowHold: Boolean = false,
    onHoldStart: (() -> Unit)? = null,
    onHoldEnd: (() -> Unit)? = null,
): DirectGesture {
    val slop = viewConfiguration.touchSlop
    val holdAt = down.uptimeMillis + HOLD_SPEED_DELAY_MS
    while (true) {
        val event = if (allowHold) {
            val left = holdAt - android.os.SystemClock.uptimeMillis()
            if (left <= 0L) null else withTimeoutOrNull(left) { awaitPointerEvent() }
        } else {
            awaitPointerEvent()
        }
        if (event == null) {
            onHoldStart?.invoke()
            try {
                while (true) {
                    val e = awaitPointerEvent()
                    val pressedNow = e.changes.filter { it.pressed }
                    val c = e.changes.firstOrNull { it.id == down.id }
                    // Soltou, entrou outro dedo ou arrastou para longe: encerra o modo acelerado.
                    if (pressedNow.isEmpty() || pressedNow.size >= 2 || c == null ||
                        (c.position - down.position).getDistance() > slop * 2f
                    ) break
                    e.changes.forEach { if (it.pressed) it.consume() }
                }
            } finally {
                onHoldEnd?.invoke()
            }
            return DirectGesture.Cancelled
        }
        val pressed = event.changes.filter { it.pressed }
        if (pressed.size >= 2) {
            if (!allowPinch) return DirectGesture.Cancelled
            val a = pressed[0]
            val b = pressed[1]
            event.changes.forEach { if (it.pressed) it.consume() }
            return DirectGesture.Pinch(
                a.id,
                b.id,
                (a.position - b.position).getDistance().coerceAtLeast(1f),
            )
        }
        if (event.changes.any { it.isConsumed || it.isOutOfBounds(size, extendedTouchPadding) }) {
            return DirectGesture.Cancelled
        }
        if (pressed.isEmpty()) {
            val up = event.changes.firstOrNull { it.id == down.id }
                ?: event.changes.firstOrNull()
                ?: return DirectGesture.Cancelled
            return if (up.changedToUp() && (up.position - down.position).getDistance() <= slop) {
                DirectGesture.Tap(up)
            } else {
                DirectGesture.Cancelled
            }
        }
        val c = event.changes.firstOrNull { it.id == down.id } ?: return DirectGesture.Cancelled
        if (!c.pressed) return DirectGesture.Cancelled
        if ((c.position - down.position).getDistance() > slop) return DirectGesture.Cancelled
        val finalPass = awaitPointerEvent(PointerEventPass.Final)
        if (finalPass.changes.any { it.isConsumed }) return DirectGesture.Cancelled
    }
}

/**
 * Pinça com dois dedos: o fator acompanha a distância entre eles (esticar > 1,
 * juntar < 1) e continua funcionando mesmo quando um terceiro dedo encosta ou
 * um dos dois é trocado. Termina quando sobra menos de dois dedos na tela.
 */
private suspend fun AwaitPointerEventScope.runPinch(
    start: DirectGesture.Pinch,
    onStart: () -> Unit,
    onMove: ((Float) -> Unit)?,
    onEnd: ((Float) -> Unit)?,
) {
    onStart()
    var idA = start.first
    var idB = start.second
    var lastSpan = start.span
    var factor = 1f
    while (true) {
        val event = awaitPointerEvent()
        val pressed = event.changes.filter { it.pressed }
        if (pressed.size < 2) {
            event.changes.forEach { it.consume() }
            onEnd?.invoke(factor)
            return
        }
        val a = event.changes.firstOrNull { it.id == idA && it.pressed }
        val b = event.changes.firstOrNull { it.id == idB && it.pressed }
        val p1: PointerInputChange
        val p2: PointerInputChange
        if (a != null && b != null) {
            p1 = a
            p2 = b
        } else {
            p1 = pressed[0]
            p2 = pressed[1]
            idA = p1.id
            idB = p2.id
            lastSpan = 0f
        }
        val span = (p1.position - p2.position).getDistance()
        if (lastSpan > 0f && span > 0f) {
            factor = (factor * (span / lastSpan)).coerceIn(0.1f, 10f)
            onMove?.invoke(factor)
        }
        if (span > 0f) lastSpan = span
        event.changes.forEach { if (it.pressed) it.consume() }
    }
}

private suspend fun AwaitPointerEventScope.awaitSecondDirectDown(firstUp: PointerInputChange): PointerInputChange? {
    val minUptime = firstUp.uptimeMillis + viewConfiguration.doubleTapMinTimeMillis
    return withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
        var change = awaitFirstDown()
        while (change.uptimeMillis < minUptime) {
            change = awaitFirstDown()
        }
        change
    }
}

/** Toque único direto (e, opcionalmente, toque duplo), segurar-para-acelerar e pinça para o zoom do vídeo. */
private suspend fun PointerInputScope.detectDirectTaps(
    onTap: (Offset) -> Unit,
    onDoubleTap: ((Offset) -> Unit)? = null,
    onPinchStart: (() -> Unit)? = null,
    onPinch: ((Float) -> Unit)? = null,
    onPinchEnd: ((Float) -> Unit)? = null,
    onHoldStart: (() -> Unit)? = null,
    onHoldEnd: (() -> Unit)? = null,
) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        val first = waitTapOrPinch(down, onPinchStart != null, onHoldStart != null, onHoldStart, onHoldEnd)
        if (first is DirectGesture.Pinch) {
            runPinch(first, onPinchStart!!, onPinch, onPinchEnd)
            return@awaitEachGesture
        }
        val up = (first as? DirectGesture.Tap)?.up ?: return@awaitEachGesture
        up.consume()
        if (onDoubleTap == null) {
            onTap(up.position)
        } else {
            val secondDown = awaitSecondDirectDown(up)
            if (secondDown == null) {
                onTap(up.position)
            } else {
                secondDown.consume()
                val second = waitTapOrPinch(secondDown, onPinchStart != null, onHoldStart != null, onHoldStart, onHoldEnd)
                if (second is DirectGesture.Pinch) {
                    runPinch(second, onPinchStart!!, onPinch, onPinchEnd)
                    return@awaitEachGesture
                }
                val secondUp = (second as? DirectGesture.Tap)?.up
                if (secondUp != null) {
                    secondUp.consume()
                    onDoubleTap(secondUp.position)
                }
            }
        }
    }
}

/** O idioma da faixa ("pt", "por", "pt-BR", "eng"...) é o idioma escolhido ("pt", "en" ou "es")? */
private fun langIs(l: String?, code: String): Boolean = AudioTrackPolicy.langIs(l, code)

/** Tamanho e estilo das legendas, conforme o perfil. */
private fun styleSubs(v: SubtitleView, size: String, style: String) {
    val k = when (size) { "small" -> 0.8f; "large" -> 1.35f; else -> 1f }
    v.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * k)
    val white = android.graphics.Color.WHITE
    val none = android.graphics.Color.TRANSPARENT
    val black = android.graphics.Color.BLACK
    v.setStyle(
        when (style) {
            "box" -> CaptionStyleCompat(white, black, none, CaptionStyleCompat.EDGE_TYPE_NONE, white, null)
            "yellow" -> CaptionStyleCompat(0xFFFFEB3B.toInt(), none, none, CaptionStyleCompat.EDGE_TYPE_OUTLINE, black, null)
            else -> CaptionStyleCompat(white, none, none, CaptionStyleCompat.EDGE_TYPE_OUTLINE, black, null)
        },
    )
}

private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val c = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, c) else "%02d:%02d".format(m, c)
}

/** Relógio restante isolado: ler a posição aqui não recompõe o player inteiro. */
@Composable
private fun RemainingClock(remaining: () -> Long) {
    Text(
        clock(remaining().coerceAtLeast(0L)),
        fontSize = 15.sp,
        modifier = Modifier.padding(start = 12.dp).width(64.dp),
        textAlign = TextAlign.End,
    )
}

/** Player em tela cheia, dentro do app, com controles no estilo dos grandes streamings. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerOverlay(
    req: PlayRequest,
    onClose: () -> Unit,
    onProgress: (String, Long, Long, Boolean) -> Unit,
    onNext: (() -> Unit)?,
    onPrefetchNext: () -> Unit = {},
    onWarmEpisode: (String) -> Unit = {},
    onAdChoice: (Boolean) -> Unit = {},
    onAudioManual: (AudioManualChoice?) -> Unit = {},
    /** (metaId, escolha) da última seleção manual na sessão; null = Automático. */
    manualAudioHint: Pair<String, AudioManualChoice?>? = null,
    onAudioState: (AudioRuntimeState, Long) -> Unit = { _, _ -> },
    onEpisode: (String) -> Unit,
    onFail: (Long) -> Boolean,
    profile: String? = null,
    onDownload: (String) -> Unit = {},
    episodeProgress: (String) -> Float = { 0f },
    episodeSeasonName: (Int, List<Video>) -> String = { s, eps ->
        if (s <= 0) ""
        else eps.firstOrNull { it.season == s && !it.seasonName.isNullOrBlank() }?.seasonName ?: "Temporada $s"
    },
    episodeOverview: (Video) -> String = { it.overview.orEmpty() },
    episodeTitle: (Video) -> String = { it.title },
    translate: (String?) -> String? = { it },
    closing: Boolean = false,
) {
    val context = LocalContext.current
    // Em algumas telas o contexto vem embrulhado; sem desembrulhar, o brilho
    // e a rotação não tinham onde ser aplicados.
    val activity = remember(context) { context.findActivity() }
    val inPip = PlaybackMedia.inPip
    val mediaOwner = remember { Any() }
    val mediaTarget = remember { MediaControlTarget() }
    val audioLang = req.audioLang?.let { normalizeProfileAudioLang(it) } ?: ProfilePrefs.audioLang(profile)
    // A escolha manual (quando existe) já entra na seleção inicial do player:
    // reduz a janela em que o novo ExoPlayer tocaria o idioma do perfil antes
    // de o onTracksChanged aplicar o override.
    val initialAudioPref = remember(req.audioManual, audioLang) {
        val m = req.audioManual
        val manualTag = m?.let { normalizeLangTag(it.langTag) ?: AudioLanguagePolicy.inferTagFromLabel(it.label) }
        manualTag ?: audioLang
    }
    val subLang = ProfilePrefs.subLang(profile)
    val autoNext = ProfilePrefs.autoNext(profile)

    var error by remember(req) { mutableStateOf<String?>(null) }
    var visible by remember(req) { mutableStateOf(true) }
    var locked by remember(req) { mutableStateOf(false) }
    var lockExpanded by remember(req) { mutableStateOf(false) }
    var lockUiVisible by remember(req) { mutableStateOf(false) }
    var panel by remember(req) { mutableStateOf<String?>(null) }
    // A velocidade escolhida continua valendo ao trocar de episódio ou de fonte.
    var speed by remember { mutableFloatStateOf(1f) }
    var boosting by remember { mutableStateOf(false) }
    var pos by remember(req) { mutableLongStateOf(req.startMs) }
    var dur by remember(req) { mutableLongStateOf(0L) }
    // Estado desejado de reprodução (playWhenReady): durante o buffer o ExoPlayer
    // ainda não está "playing", mas continua mandando tocar — o botão precisa
    // pausar em vez de mandar tocar de novo.
    var playingNow by remember(req) { mutableStateOf(true) }
    var buffering by remember(req) { mutableStateOf(true) }
    var seeking by remember(req) { mutableStateOf(false) }
    var resumeAfterScrub by remember(req) { mutableStateOf(false) }
    var seekPos by remember(req) { mutableFloatStateOf(0f) }
    var touch by remember(req) { mutableIntStateOf(0) }
    // Contadores das animações dos botões de ±10 s (cada toque ou duplo toque anima o botão).
    var fxBack by remember(req) { mutableIntStateOf(0) }
    var fxFwd by remember(req) { mutableIntStateOf(0) }
    // Animação de ±10 s com os controles escondidos: aparece só o indicador
    // (como o botão), sem abrir a barra nem os demais controles.
    var burstSeq by remember(req) { mutableIntStateOf(0) }
    var burstRight by remember(req) { mutableStateOf(false) }
    var burstOn by remember(req) { mutableStateOf(false) }
    var tracks by remember(req) { mutableStateOf(Tracks.EMPTY) }
    var brightness by remember(req) { mutableFloatStateOf(0.7f) }
    var started by remember(req) { mutableStateOf(false) }
    var lastSeekTarget by remember(req) { mutableLongStateOf(-1L) }
    var lastSeekAt by remember(req) { mutableLongStateOf(0L) }
    // Editor de recorte e tela de compartilhar momento (por cima do player).
    var clipOpen by remember(req) { mutableStateOf(false) }
    var shareMoment by remember(req) { mutableStateOf<ShareMoment?>(null) }
    var shownShare by remember(req) { mutableStateOf<ShareMoment?>(null) }
    LaunchedEffect(shareMoment) { if (shareMoment != null) shownShare = shareMoment }
    var clipDuration by remember(req) { mutableLongStateOf(0L) }
    var clipInitialPos by remember(req) { mutableLongStateOf(0L) }
    var resumeAfterClip by remember(req) { mutableStateOf(false) }

    // Zoom por pinça: quando o vídeo não preenche a tela (barras pretas), esticar
    // os dedos amplia a imagem até cobrir tudo; juntar os dedos volta ao normal.
    var boxW by remember(req) { mutableIntStateOf(0) }
    var boxH by remember(req) { mutableIntStateOf(0) }
    var videoAspect by remember(req) { mutableFloatStateOf(0f) }
    val fillScale = remember(videoAspect, boxW, boxH) {
        if (videoAspect > 0f && boxW > 0 && boxH > 0) {
            val boxAspect = boxW.toFloat() / boxH
            val cover = maxOf(boxAspect / videoAspect, videoAspect / boxAspect)
            if (cover > 1.01f) cover else 1f
        } else 1f
    }
    // zoom = escala efetiva sobre o modo normal (1 = ajustado, fillScale = preenchendo
    // a tela). useZoomMode liga o RESIZE_MODE_ZOOM nativo (imagem na resolução cheia).
    var zoom by remember(req) { mutableFloatStateOf(1f) }
    var zoomTarget by remember(req) { mutableFloatStateOf(1f) }
    var zoomAnimating by remember(req) { mutableStateOf(false) }
    var useZoomMode by remember(req) { mutableStateOf(false) }
    var pinchBaseZoom by remember(req) { mutableFloatStateOf(1f) }
    fun settleZoom(target: Float) {
        val z = if (target > 1.001f) target else 1f
        zoom = z
        zoomTarget = z
        useZoomMode = target > 1.001f
        zoomAnimating = false
    }

    // Falha ao montar o player (ex.: formato/leitor indisponível) vira aviso na tela
    // em vez de derrubar o app: o espectador ainda pode escolher outra fonte.
    class BootGate { var failed: String? = null }
    val boot = remember(req) { BootGate() }
    val exo = remember(req) {
        // O UA precisa ir também na mídia, não só no add-on.
        // Começa rápido, mas sem buffer tão curto que faça travar à toa: depois de
        // uma pausa para reabastecer, volta com 0,8 s em vez de esperar mais.
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                when {
                    req.live -> 600
                    req.torrent -> 4_000
                    else -> 8_000
                },
                when {
                    req.live -> 10_000
                    req.torrent -> 24_000
                    else -> 50_000
                },
                when {
                    req.live -> 150
                    req.torrent -> 400
                    else -> 200
                },
                when {
                    req.live -> 380
                    req.torrent -> 600
                    else -> 400
                },
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        ExoPlayer.Builder(context)
            .setRenderersFactory(renderersFor(context))
            .setLoadControl(load)
            // Pula para o quadro-chave mais próximo ao avançar/voltar: retoma bem
            // mais rápido que a busca quadro a quadro, inclusive em streams remotos.
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(mediaFactory(context, req, cache = true))
                    // Um único retry curto para tropeços de rede; se continuar ruim, troca de fonte.
                    // Torrent não repete: cada nova tentativa baixa metadata de novo e atrasa o failover.
                    .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(if (req.torrent) 0 else 1)),
            )
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                // Mantém CPU e Wi-Fi ativos com a tela apagada (usa o serviço mediaPlayback).
                setWakeMode(C.WAKE_MODE_NETWORK)
                val setup = runCatching {
                    val subs = req.subtitles.map { s ->
                        val mime = MediaFormatPolicy.subtitleMime(s.url)
                        val norm = normalizeLangTag(s.lang) ?: s.lang.trim().lowercase(Locale.ROOT)
                        val label = languageTagDisplay(norm) ?: s.lang.trim().takeIf { it.isNotEmpty() }
                        MediaItem.SubtitleConfiguration.Builder(Uri.parse(s.url))
                            .setMimeType(mime)
                            .setLanguage(norm)
                            .setId("${norm}:${s.url.hashCode()}")
                            .apply { if (label != null) setLabel(label) }
                            .setRoleFlags(0)
                            .setSelectionFlags(0)
                            .build()
                    }
                    val item = MediaItem.Builder()
                        .setUri(req.url)
                        .apply {
                            when {
                                req.dash -> setMimeType(MimeTypes.APPLICATION_MPD)
                                req.hls -> setMimeType(MimeTypes.APPLICATION_M3U8)
                            }
                        }
                        .setSubtitleConfigurations(subs)
                        .apply {
                            if (req.live) {
                                setLiveConfiguration(
                                    MediaItem.LiveConfiguration.Builder()
                                        .setTargetOffsetMs(2_000L)
                                        .setMinPlaybackSpeed(0.98f)
                                        .setMaxPlaybackSpeed(1.02f)
                                        .build(),
                                )
                            }
                        }
                        .build()
                    setMediaItem(item)
                    val manualAd = req.audioManual?.let { it.ad || it.key.split('|').getOrNull(2) == "1" } == true
                    val params = trackSelectionParameters.buildUpon()
                        .setPreferredAudioLanguages(*AudioLanguagePolicy.preferredLanguageChain(initialAudioPref).toTypedArray())
                        .setPreferredTextLanguage(if (subLang == "off") null else subLang)
                        .setPreferredAudioRoleFlags(if (req.adOn || manualAd) C.ROLE_FLAG_DESCRIBES_VIDEO else 0)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true) // legendas começam desligadas
                    trackSelectionParameters = params.build()
                    if (req.startMs > 0) seekTo(req.startMs)
                    if (!req.live && speed != 1f) runCatching { setPlaybackSpeed(speed) }
                    playWhenReady = true
                    prepare()
                    PlaybackDiagnostics.event(
                        "player_rebuild",
                        mapOf(
                            "media" to (if (req.live) "live" else if (req.dash) "dash" else if (req.hls) "hls" else "file"),
                            "preferred" to normalizeLangTag(initialAudioPref).orEmpty(),
                            "manual" to (if (req.audioManual != null) "1" else "0"),
                        ),
                    )
                }
                if (setup.isFailure) boot.failed = "Não foi possível abrir este vídeo. Tente outra fonte."
            }
    }
    LaunchedEffect(boot) {
        boot.failed?.let { msg -> if (error == null) error = msg }
    }

    var firstFrame by remember(req) { mutableStateOf(false) }
    val firstFrameStart = remember(req) { System.currentTimeMillis() }
    var firstFrameLogged by remember(req) { mutableStateOf(false) }
    var trackProblem by remember(req) { mutableStateOf(false) }
    var hasVideoTrack by remember(req) { mutableStateOf(false) }
    val shownDur = if (dur > 0) dur else req.durMs
    // Capa e textos que aparecem na notificação, nos controles do sistema e na tela de bloqueio.
    var mediaArt by remember(req) { mutableStateOf<Bitmap?>(null) }
    val artworkUrl = remember(req.poster, req.art, req.metaId) {
        Artwork.chain(req.poster ?: req.art, id = req.metaId, kind = "poster").firstOrNull()
    }
    LaunchedEffect(req, artworkUrl) {
        mediaArt = null
        val url = artworkUrl ?: return@LaunchedEffect
        val bitmap = try {
            val result = context.imageLoader.execute(
                ImageRequest.Builder(context.applicationContext)
                    .data(url)
                    .size(ArtSize(Dimension.Pixels(256), Dimension.Pixels(256)))
                    .allowHardware(false)
                    .build(),
            )
            drawableToBitmap((result as? SuccessResult)?.drawable)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        mediaArt = bitmap
    }
    val isEpisodeReq = req.season > 0 && req.episode > 0
    val mediaTitle = when {
        req.live -> req.title
        isEpisodeReq -> req.seriesName.ifBlank { req.title }
        else -> req.title.ifBlank { req.seriesName }
    }
    val mediaSubtitle = when {
        req.live -> "Ao vivo"
        isEpisodeReq -> req.title.ifBlank { "T${req.season}:E${req.episode}" }
        else -> "Filme"
    }
    // A posição muda duas vezes por segundo. Os valores calculados a partir dela
    // ficam em estado derivado para o player inteiro só recompor quando o que
    // está na tela realmente muda (barra visível, prévia ou créditos).
    val fractionState = remember(shownDur) {
        derivedStateOf {
            if (shownDur <= 0L) 0f else {
                val sp = if (seeking) seekPos.toLong() else pos
                (sp.toFloat() / shownDur).coerceIn(0f, 1f)
            }
        }
    }
    // Créditos: na reta final de um episódio com sucessor aparecem "Créditos" e
    // "Próximo episódio". O segundo se enche em ~5,5 s e então passa sozinho.
    val canNext = req.hasNext && onNext != null && !req.live
    val creditsWindow = if (shownDur > 0) (shownDur * 0.03f).toLong().coerceIn(25_000L, 60_000L) else 0L
    val inCredits by remember(canNext, shownDur, started, creditsWindow) {
        derivedStateOf {
            if (!canNext || shownDur < 240_000L || !started) false else {
                val sp = if (seeking) seekPos.toLong() else pos
                (shownDur - sp) in 1_000L..creditsWindow
            }
        }
    }
    var creditsDismissed by remember(req) { mutableStateOf(false) }
    // Já pediu o próximo episódio: evita pedir duas vezes (botão + fim do vídeo).
    var advancing by remember(req) { mutableStateOf(false) }
    val creditsVisible = inCredits && !creditsDismissed && !visible && panel == null && !locked && error == null &&
        !clipOpen && shareMoment == null && !inPip
    val nextFocus = remember { FocusRequester() }
    var remote by remember(req) { mutableStateOf(false) }
    var rootFocused by remember { mutableStateOf(false) }
    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val barFocus = remember { FocusRequester() }
    val errorFocus = remember { FocusRequester() }

    var autoSubDone by remember(req) { mutableStateOf(false) }
    // Escolha manual no menu de idiomas: sobrevive à recriação do player
    // (failover, troca de fonte, próximo episódio) porque é guardada por
    // título no ViewModel e chega de volta em req.audioManual.
    val titleKey = req.metaId.ifBlank { req.key }
    var manualAudioChoice by remember(titleKey) { mutableStateOf(req.audioManual) }
    LaunchedEffect(req.audioManual, titleKey) {
        // Fonte única de verdade quando chega um novo pedido/fonte/episódio:
        // inclui a limpeza (null) para voltar ao modo automático do perfil.
        manualAudioChoice = req.audioManual
    }
    var lastAudioSig by remember(req) { mutableStateOf("") }
    // Estado observável da faixa ativa/indisponibilidade (fora do LangPanel).
    var audioAvailability by remember(req) { mutableStateOf("") }
    var audioNotice by remember(req) { mutableStateOf<String?>(null) }
    LaunchedEffect(manualAudioHint, titleKey) {
        val hint = manualAudioHint
        if (hint != null && hint.first == titleKey) manualAudioChoice = hint.second
    }
    // Preferência de audiodescrição deste título/série; o menu de idiomas pode mudar.
    val adWanted = remember(req) { mutableStateOf(req.adOn) }
    val audioLangNow by rememberUpdatedState(audioLang)
    val onAudioStateNow by rememberUpdatedState(onAudioState)

    /**
     * Reconciliação única do áudio: roda em todo onTracksChanged relevante e
     * SEMPRE fixa a faixa alvo no TrackGroup atual (inclusive quando ela já é a
     * selecionada), porque o Media3 reconstrói TrackGroups em HLS chunkless /
     * DASH por período / troca de qualidade e o override antigo deixa de casar.
     */
    fun reconcileAudio(t: Tracks, initial: Boolean = false, force: Boolean = false) {
        val origLang = req.originalLanguage
        val all = trackOpts(t, C.TRACK_TYPE_AUDIO, "Áudio", origLang)
        if (all.isEmpty()) return
        val sig = all.joinToString("|") { o ->
            val f = o.group.getTrackFormat(o.index)
            "${o.group.mediaTrackGroup.id}#${f.id.orEmpty()}:${f.language.orEmpty()}:${f.label.orEmpty()}:" +
                "${f.sampleMimeType.orEmpty()}:${f.codecs.orEmpty()}:${f.bitrate}:${f.selectionFlags}:${f.roleFlags}:" +
                "${o.ad}:${o.ordinal}:${o.selected}"
        }
        // Sempre reconcilia: o Media3 pode reconstruir TrackGroups (DASH por
        // período, HLS chunkless, retry) e o override antigo deixa de casar mesmo
        // quando a assinatura textual das faixas é parecida. `params != atual`
        // evita reaplicar quando nada mudou.
        lastAudioSig = sig
        val infos = all.map { o ->
            AudioTrackInfo(
                lang = o.langTag ?: o.langCode(),
                label = o.baseLabel,
                ad = o.ad,
                selected = o.selected,
                key = o.stableKey(),
            )
        }
        val before = infos.firstOrNull { it.selected }?.let { AudioLanguagePolicy.trackTag(it.lang, it.label) }
        val sel = decideAudioSelection(
            tracks = infos,
            audioLang = audioLangNow,
            originalLang = origLang,
            adWanted = adWanted.value,
            manualChoice = manualAudioChoice,
        )
        val targetIdx = sel.targetIndex ?: sel.selectedIndex
        val target = all.getOrNull(targetIdx ?: -1)
        val effective = target
        // Sempre limpa overrides antigos e fixa o alvo atual; sem alvo, a
        // limpeza evita que um override de um TrackGroup antigo volte a casar.
        val b = exo.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages(*AudioLanguagePolicy.preferredLanguageChain(audioLangNow).toTypedArray())
            .setPreferredAudioRoleFlags(if (adWanted.value) C.ROLE_FLAG_DESCRIBES_VIDEO else 0)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        if (target != null) b.setOverrideForType(target.selectionOverride())
        val params = b.build()
        if (params != exo.trackSelectionParameters) exo.trackSelectionParameters = params
        val state = sel.state(infos)
        val manualTag = manualAudioChoice?.let {
            normalizeLangTag(it.langTag) ?: AudioLanguagePolicy.inferTagFromLabel(it.label)
        }
        val wantedTag = if (manualAudioChoice != null && !sel.pick.manualMissing) (manualTag ?: audioLangNow) else audioLangNow
        val activeLang = state.activeLang
        val mismatch = activeLang != null &&
            !AudioLanguagePolicy.matchesPreferred(activeLang, effective?.baseLabel, wantedTag)
        audioAvailability = sel.availability
        val preferredDisplay = languageTagDisplay(normalizeLangTag(audioLangNow) ?: audioLangNow) ?: audioLangNow
        audioNotice = when {
            sel.pick.manualMissing && sel.pick.preferredMissing ->
                "A faixa escolhida manualmente e o idioma preferido não existem nesta fonte. Usando ${effective?.baseLabel ?: "o idioma original"}."
            sel.pick.manualMissing ->
                "A faixa escolhida manualmente não está disponível nesta fonte. Usando ${effective?.baseLabel ?: "outra faixa"}."
            sel.pick.preferredMissing ->
                "Sem faixa em $preferredDisplay nesta fonte. Ouvindo em ${effective?.baseLabel ?: "outro idioma"}."
            sel.pick.unidentified ->
                "Não foi possível identificar o idioma das faixas desta fonte."
            else -> null
        }
        val trackId = effective?.let { o ->
            "${o.group.mediaTrackGroup.id}#${o.group.getTrackFormat(o.index).id.orEmpty()}"
        }
        val mediaKind = if (req.live) "live" else if (req.dash) "dash" else if (req.hls) "hls" else "file"
        val reason = sel.pick.reason.name.lowercase(Locale.ROOT)
        val manualLang = manualTag
        PlaybackDiagnostics.audioDecision(
            language = activeLang,
            reason = reason,
            detail = "manual=${manualAudioChoice != null} ad=${adWanted.value} tracks=${all.size} init=$initial",
            preferredLang = audioLangNow,
            manualLang = manualLang,
            trackId = trackId,
            availability = sel.availability,
            before = before,
            after = activeLang,
            media = mediaKind,
            event = "track_observed",
        )
        if (mismatch) {
            PlaybackDiagnostics.audioDecision(
                language = activeLang,
                reason = "mismatch",
                preferredLang = audioLangNow,
                manualLang = manualLang,
                trackId = trackId,
                availability = sel.availability,
                before = before,
                after = activeLang,
                media = mediaKind,
                event = "audio_mismatch",
            )
        } else if (target != null) {
            PlaybackDiagnostics.audioDecision(
                language = activeLang,
                reason = reason,
                preferredLang = audioLangNow,
                manualLang = manualLang,
                trackId = trackId,
                availability = sel.availability,
                before = before,
                after = activeLang,
                media = mediaKind,
                event = "audio_applied",
            )
        }
        onAudioStateNow(state, System.currentTimeMillis())
    }

    // Escolha manual alterada durante a reprodução (menu/recriação): reaplica
    // sobre as faixas atuais sem recriar o player.
    LaunchedEffect(manualAudioChoice, adWanted.value) {
        // Força mesmo com a mesma assinatura de faixas: só o alvo mudou.
        reconcileAudio(exo.currentTracks, force = true)
    }

    // Informa o ponto atual (inclusive um salto recém-feito na barra) antes de
    // fechar, trocar de vídeo ou sair do aplicativo. A chave do pedido vai junto
    // para o progresso nunca ser gravado no episódio errado nem perdido na saída.
    fun reportProgress(atMs: Long? = null, force: Boolean = false) {
        if (req.live || Cast.connected) return
        // Um player que nem chegou a tocar (fonte recusada ou saída durante o
        // carregamento) não pode apagar o progresso que já existia. Saltos
        // manuais na barra (atMs) sempre valem, mesmo antes do primeiro quadro.
        if (atMs == null && !started) return
        val d = exo.duration.takeIf { it > 0L } ?: dur.takeIf { it > 0L } ?: req.durMs
        if (d <= 0L) return
        val p = when {
            atMs != null -> atMs
            seeking -> seekPos.toLong()
            else -> exo.currentPosition
        }.coerceIn(0L, d)
        onProgress(req.key, p, d, force)
    }

    // Antes de trocar de fonte, grava o ponto exato em que o vídeo estava e o
    // entrega para a próxima fonte retomar daqui (e não do último salvamento de
    // ~5 s atrás, que fazia o vídeo voltar dez segundos depois do failover).
    fun failNow(): Boolean {
        val canResume = !req.live && !Cast.connected
        val at = if (!canResume) 0L else when {
            seeking -> seekPos.toLong()
            started -> exo.currentPosition.coerceAtLeast(0L)
            // Ainda não tocou (por exemplo, a fonte de failover nem abriu): mantém
            // o ponto que este pedido já tinha para retomar, em vez de voltar a zero.
            else -> req.startMs.coerceAtLeast(0L)
        }
        if (started && at > 0L && canResume) reportProgress(at, force = true)
        return onFail(at)
    }

    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                if (!failNow()) error = friendly(e)
            }

            override fun onRenderedFirstFrame() {
                if (!firstFrameLogged) {
                    firstFrameLogged = true
                    PerfMetrics.record("player.first_frame_ms", System.currentTimeMillis() - firstFrameStart)
                }
                firstFrame = true
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                videoAspect = if (videoSize.width > 0 && videoSize.height > 0) {
                    (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height
                } else 0f
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) started = true
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playingNow = playWhenReady
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                val d = exo.duration
                if (d > 0L) dur = d
                if (state == Player.STATE_ENDED) {
                    // Editor/compensações de recorte: quem manda no fim do trecho é o laço do
                    // editor ou o laço do link de momento, não o encerramento normal do vídeo.
                    if (clipOpen || shareMoment != null) return
                    if (req.clipEndMs > req.clipStartMs) {
                        runCatching { exo.seekTo(req.clipStartMs.coerceAtLeast(0L)) }
                        if (exo.playWhenReady) runCatching { exo.play() }
                        return
                    }
                    val endDur = exo.duration.takeIf { it > 0L } ?: dur.takeIf { it > 0L } ?: req.durMs
                    if (endDur > 0L) onProgress(req.key, endDur, endDur, true)
                    if (advancing) visible = true
                    else if (onNext != null && autoNext) {
                        // Em segundo plano o Compose pode estar parado: se o próximo
                        // episódio ainda não vai montar, não deixa a notificação presa.
                        if (!PlaybackMedia.inPip &&
                            (activity as? LifecycleOwner)?.lifecycle?.currentState
                                ?.isAtLeast(Lifecycle.State.STARTED) != true
                        ) {
                            PlaybackMedia.finish(mediaOwner)
                        }
                        advancing = true
                        onNext()
                    } else {
                        PlaybackMedia.finish(mediaOwner)
                        onClose()
                    }
                }
            }

            override fun onPositionDiscontinuity(
                oldPositionInfo: Player.PositionInfo,
                newPositionInfo: Player.PositionInfo,
                reason: Int,
            ) {
                if (!seeking) {
                    pos = newPositionInfo.positionMs.coerceAtLeast(0L)
                    val d = exo.duration
                    if (d > 0L) dur = d
                }
            }

            override fun onTracksChanged(t: Tracks) {
                tracks = t
                hasVideoTrack = t.containsType(C.TRACK_TYPE_VIDEO)
                // Faixa de imagem ou de som que o aparelho não sabe decodificar: troca de fonte
                // na hora, em vez de deixar a tela preta ou o vídeo mudo.
                if (!trackProblem && !req.live) {
                    val noVideo = t.containsType(C.TRACK_TYPE_VIDEO) && !t.isTypeSupported(C.TRACK_TYPE_VIDEO, true)
                    val noAudio = t.containsType(C.TRACK_TYPE_AUDIO) && !t.isTypeSupported(C.TRACK_TYPE_AUDIO, true)
                    if (noVideo || noAudio) {
                        trackProblem = true
                        if (!failNow()) error = if (noVideo) "Este aparelho não consegue mostrar a imagem deste vídeo. Tente outra fonte." else "Este aparelho não consegue tocar o som deste vídeo. Tente outra fonte."
                    }
                }
                // Áudio preferido é o do perfil (pt por padrão), mas todas as faixas
                // continuam listadas e escolhíveis no menu de idiomas.
                // Audiodescrição só toca quando foi escolhida para este título/série e
                // existe uma faixa AD real; nunca troca sozinha para uma faixa qualquer.
                reconcileAudio(t)
                // Legendas começam ligadas no idioma preferido do perfil quando a opção
                // de Acessibilidade está ativa; desligada (ou "off"), ficam desligadas.
                // A escolha de legenda nunca altera a faixa de áudio.
                if (!autoSubDone) {
                    val text = trackOpts(t, C.TRACK_TYPE_TEXT, "Legenda")
                    if (text.isNotEmpty()) {
                        autoSubDone = true
                        if (req.subtitlesOn && subLang != "off") {
                            val sub = pickSubtitle(text, subLang)
                            if (sub != null) {
                                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                    .setOverrideForType(sub.selectionOverride())
                                    .build()
                            }
                        }
                    }
                }
            }
        }
        exo.addListener(listener)
        // Pode haver faixas já disponíveis se o listener chegou depois do prepare.
        reconcileAudio(exo.currentTracks, initial = true)
        exo.videoSize.takeIf { it.width > 0 && it.height > 0 }?.let { vs ->
            videoAspect = (vs.width * vs.pixelWidthHeightRatio) / vs.height
        }
        onDispose {
            exo.removeListener(listener)
            // Último ponto antes de soltar o player (fechar, trocar de episódio
            // ou fonte, sair da tela): é o que deixa a linha de progresso e a
            // retomada com o ponto exato em que a reprodução parou.
            reportProgress(force = true)
            exo.release()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        // A reprodução continua no PiP/segundo plano (serviço de mídia em primeiro
        // plano + MediaSession); aqui só garantimos o ponto salvo. Ao voltar, o
        // mesmo ExoPlayer e o mesmo buffer continuam prontos, sem reabrir a fonte.
        reportProgress(force = true)
    }

    // Na janela flutuante (PiP) só o vídeo aparece: qualquer painel/controle/gesto
    // da tela cheia é fechado e bloqueado até voltar ao app.
    var pipWasActive by remember { mutableStateOf(false) }
    LaunchedEffect(inPip) {
        if (inPip) {
            pipWasActive = true
            visible = false
            panel = null
            creditsDismissed = true
            burstOn = false
            if (boosting) {
                boosting = false
                if (!req.live) runCatching { exo.setPlaybackSpeed(speed) }
            }
            lockExpanded = false
            lockUiVisible = false
            if (seeking) {
                seeking = false
                remote = false
                if (resumeAfterScrub) {
                    resumeAfterScrub = false
                    if (error == null) runCatching { exo.play() }
                }
            }
        } else if (pipWasActive) {
            pipWasActive = false
            touch++
            if (!locked && error == null && panel == null) visible = true
        }
    }

    // Ponte com a notificação/controles do sistema. O alvo é atualizado a cada
    // composição para os comandos remotos sempre usarem o player e o episódio atuais.
    DisposableEffect(mediaOwner) {
        PlaybackMedia.attach(mediaOwner, mediaTarget)
        onDispose {
            PlaybackMedia.canEnterPip = false
            PlaybackMedia.detach(mediaOwner, context)
        }
    }
    val mediaCanPip = !BuildConfig.TV && playingNow && error == null && !Cast.connected &&
        !clipOpen && shareMoment == null && !closing
    LaunchedEffect(mediaCanPip, videoAspect) {
        PlaybackMedia.canEnterPip = mediaCanPip
        PlaybackMedia.pipAspectRatio = pipRational(videoAspect)
    }
    LaunchedEffect(
        exo, req, mediaArt, mediaTitle, mediaSubtitle, playingNow, buffering,
        error, closing, Cast.connected, canNext, advancing, speed,
    ) {
        if (!closing) PlaybackMedia.activate(mediaOwner)
        while (true) {
            val active = error == null && !closing && !Cast.connected
            if (!active) {
                PlaybackMedia.hide(mediaOwner)
            } else {
                val d = exo.duration.takeIf { it > 0L } ?: dur.takeIf { it > 0L } ?: req.durMs
                val p = (if (seeking) seekPos.toLong() else exo.currentPosition.takeIf { it >= 0L } ?: pos)
                    .coerceAtLeast(0L)
                PlaybackMedia.update(
                    context,
                    mediaOwner,
                    MediaSnapshot(
                        title = mediaTitle,
                        subtitle = mediaSubtitle,
                        artwork = mediaArt,
                        durationMs = if (req.live) 0L else d,
                        positionMs = if (req.live) 0L else p,
                        playing = playingNow,
                        buffering = buffering,
                        canNext = canNext && !advancing,
                        seekable = !req.live,
                        speed = if (req.live) 1f else speed,
                        live = req.live,
                    ),
                )
            }
            delay(500)
        }
    }

    // Com uma TV conectada, o vídeo vai para ela e o player local fica parado.
    // Torrent com AD roda só no aparelho (a TV não lê o magnet). A URL entra na
    // chave para reenviar também quando um failover troca a fonte do episódio.
    LaunchedEffect(Cast.connected, req.key, req.url) {
        if (Cast.connected && !req.torrent) {
            exo.pause()
            Cast.play(req)
        }
    }
    // A TV recusou a fonte depois de tentar a ponte: entra no mesmo fluxo de
    // failover do player local. Sem outra fonte utilizável, mostra o erro em vez
    // de deixar a tela parada esperando uma TV que não vai tocar.
    var castErrorHandled by remember { mutableIntStateOf(Cast.errorSerial) }
    LaunchedEffect(Cast.errorSerial, req.key, Cast.connected) {
        val serial = Cast.errorSerial
        if (serial != 0 && serial != castErrorHandled && Cast.connected && !req.torrent) {
            castErrorHandled = serial
            val msg = Cast.error
            if (msg != null) {
                val handled = onFail(if (Cast.position > 0L) Cast.position else req.startMs)
                if (handled) Cast.clearError() else error = msg
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose { if (Cast.connected) Cast.stop() }
    }

    // Ao fechar o player (mesmo durante o fade de saída), corta o som na hora.
    LaunchedEffect(closing) {
        if (closing) {
            reportProgress(force = true)
            runCatching { exo.pause() }
        }
    }

    // Link de momento recebido (req.clipStartMs..req.clipEndMs): toca só esse trecho,
    // voltando ao início do recorte sempre que chega ao fim (como um clipe).
    val clipLinkActive = req.clipEndMs > req.clipStartMs && !req.live
    LaunchedEffect(exo, clipLinkActive, req.clipStartMs, req.clipEndMs) {
        if (!clipLinkActive) return@LaunchedEffect
        while (true) {
            if (!clipOpen && shareMoment == null) {
                val p = exo.currentPosition
                if (exo.playWhenReady && (p >= req.clipEndMs || p < req.clipStartMs - 300L || exo.playbackState == Player.STATE_ENDED)) {
                    val wasEnded = exo.playbackState == Player.STATE_ENDED
                    runCatching { exo.seekTo(req.clipStartMs.coerceAtLeast(0L)) }
                    if (wasEnded) runCatching { exo.play() }
                }
            }
            delay(80)
        }
    }

    fun openClipEditor() {
        if (req.live || clipOpen) return
        val d = exo.duration.takeIf { it > 0L } ?: dur.takeIf { it > 0L } ?: req.durMs
        if (d <= 0L) return
        clipDuration = d
        clipInitialPos = exo.currentPosition.coerceIn(0L, d)
        resumeAfterClip = exo.playWhenReady
        panel = null
        seeking = false
        visible = false
        clipOpen = true
        touch++
    }

    fun closeClipEditor() {
        clipOpen = false
        touch++
        if (resumeAfterClip && error == null) runCatching { exo.play() }
    }

    fun finishClipSave(startMs: Long, endMs: Long, uri: Uri?) {
        runCatching { exo.pause() }
        clipOpen = false
        shareMoment = ShareMoment(startMs, endMs, uri)
        touch++
    }

    fun dismissShare() {
        val sm = shareMoment ?: return
        shareMoment = null
        clipOpen = false
        runCatching { exo.seekTo(sm.startMs.coerceAtLeast(0L)) }
        if (resumeAfterClip && error == null) runCatching { exo.play() }
        touch++
    }

    // Ao abrir o painel de episódios, aquece os vizinhos do episódio atual; na TV,
    // cada card focado também aquece a fonte dele.
    LaunchedEffect(panel, req.episodes, req.currentVideoId) {
        if (panel != "eps") return@LaunchedEffect
        val eps = req.episodes
        val i = eps.indexOfFirst { it.id == req.currentVideoId }
        if (i < 0) return@LaunchedEffect
        onWarmEpisode(eps[i].id)
        eps.getOrNull(i + 1)?.let { onWarmEpisode(it.id) }
        eps.getOrNull(i - 1)?.let { onWarmEpisode(it.id) }
    }

    // Perto do fim (ou logo depois de começar), já busca fontes e legendas do
    // próximo episódio: ao passar, ele abre na hora.
    LaunchedEffect(req, canNext, started) {
        if (!canNext || !started) return@LaunchedEffect
        var asked = false
        while (!asked) {
            val d = if (dur > 0) dur else req.durMs
            // Só perto do fim: evita buscar fontes e ocupar a rede no meio do filme.
            if (d > 0L && d - pos <= 150_000L) {
                asked = true
                onPrefetchNext()
            }
            delay(1_500)
        }
    }

    // Classificação indicativa no começo do episódio (como na Netflix).
    var ratingOn by remember(req) { mutableStateOf(false) }
    LaunchedEffect(req, started) {
        if (started && !req.live && req.startMs < 30_000L && !req.ageRating.isNullOrBlank()) {
            ratingOn = true
            delay(5_500)
            ratingOn = false
        }
    }

    // Episódio da série: o painel de episódios pausa a reprodução e ela volta ao fechar.
    var pausedByEps by remember(req) { mutableStateOf(false) }
    LaunchedEffect(panel) {
        if (panel == "eps") {
            if (exo.playWhenReady) {
                pausedByEps = true
                exo.pause()
            }
        } else if (pausedByEps) {
            pausedByEps = false
            exo.play()
        }
    }
    // O painel de velocidade não é modal: some sozinho depois de alguns segundos.
    LaunchedEffect(panel, speed) {
        if (panel == "speed") {
            delay(8_000)
            if (panel == "speed") panel = null
        }
    }

    // Posição e progresso, duas vezes por segundo. Lê sempre que não está
    // arrastando a barra (inclusive pausado ou em buffering): assim o tempo
    // exibido nunca congela nem fica defasado depois de um salto no episódio.
    LaunchedEffect(exo) {
        var n = 0
        while (true) {
            if (!seeking) {
                val p = exo.currentPosition
                if (p >= 0L) pos = p
                val d = exo.duration
                if (d > 0L) dur = d
                if (exo.playWhenReady && exo.isPlaying) {
                    n++
                    // Enquanto a TV toca, quem manda no progresso é a transmissão.
                    if (n % 10 == 0 && dur > 0) reportProgress()
                }
            } else if (dur <= 0L) {
                val d = exo.duration
                if (d > 0) dur = d
            }
            delay(500)
        }
    }

    // Se o vídeo não começa a tocar, troca de fonte sozinho em vez de deixar
    // a bolinha girando para sempre.
    LaunchedEffect(buffering, started, error) {
        if (buffering && !started && error == null) {
            // Fonte comum: 8 segundos sem começar já é fonte ruim. No celular o
            // torrent ganha menos tempo (links diretos são priorizados no início
            // automático); na TV mantém a janela maior para achar peers e baixar
            // a primeira peça antes de o vídeo abrir.
            val delayMs = PlaybackTimeoutPolicy.startMs(req.torrent, BuildConfig.TV)
            delay(delayMs)
            if (buffering && !started && error == null && exo.playWhenReady) {
                if (!failNow()) error = "Não consegui iniciar este vídeo. Tente outra fonte."
            }
        }
    }

    // Já estava tocando e o buffer travou de vez: em vez de ficar parado, tenta outra fonte.
    LaunchedEffect(buffering, started, error) {
        if (buffering && started && error == null) {
            delay(PlaybackTimeoutPolicy.stallMs(req.torrent))
            if (buffering && started && error == null && exo.playWhenReady) {
                if (!failNow()) error = "A reprodução travou nesta fonte. Tente novamente ou escolha outra."
            }
        }
    }

    // Tocando, mas nenhuma imagem apareceu: a fonte é ruim, passa para a próxima.
    LaunchedEffect(started, hasVideoTrack, firstFrame, error) {
        if (started && hasVideoTrack && !firstFrame && error == null && !req.live) {
            delay(7_000)
            if (!firstFrame && error == null && !Cast.connected && !trackProblem) {
                trackProblem = true
                if (!failNow()) error = "O vídeo toca, mas a imagem não aparece neste aparelho. Tente outra fonte."
            }
        }
    }

    // Esconde os controles depois de alguns segundos tocando. Pausado, com um painel
    // aberto ou bloqueado, eles ficam na tela; qualquer toque ou foco reinicia a espera.
    LaunchedEffect(req, visible, playingNow, touch, panel, seeking, locked, error) {
        if (visible && !locked && playingNow && panel == null && !seeking && error == null) {
            delay(8_000)
            visible = false
        }
    }
    // O cadeado aparece ao bloquear e some sozinho depois de alguns segundos.
    // Qualquer toque no cadeado reinicia a espera.
    LaunchedEffect(locked, lockUiVisible, touch) {
        if (locked && lockUiVisible) {
            delay(4_000)
            lockUiVisible = false
            lockExpanded = false
        }
    }

    // Tela cheia, tela ligada e brilho do próprio app (a orientação fica no MainActivity).
    DisposableEffect(activity) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        val screenToken = Any()
        ScreenOn.hold(activity, screenToken)
        if (window != null) {
            val cur = window.attributes.screenBrightness
            brightness = if (cur >= 0f) cur else {
                // Mostra o brilho real do aparelho, em vez de um valor fixo.
                runCatching {
                    Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
                }.getOrDefault(178) / 255f
            }.coerceIn(0.05f, 1f)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val lp = window.attributes
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                window.attributes = lp
            }
        }
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            ScreenOn.release(screenToken)
            if (window != null) {
                val lp = window.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
            }
        }
    }

    fun applyBrightness(v: Float) {
        brightness = v
        val w = activity?.window ?: return
        val lp = w.attributes
        lp.screenBrightness = v
        w.attributes = lp
    }

    /** Alterna pausa e reprodução pelo estado desejado, não pelo "isPlaying" do buffer. */
    fun togglePlay() {
        if (exo.playWhenReady) {
            exo.pause()
            PlaybackMedia.setPlaying(mediaOwner, false)
        } else {
            exo.play()
            PlaybackMedia.setPlaying(mediaOwner, true)
        }
        visible = true
        touch++
    }

    fun seekBy(delta: Long) {
        if (req.live) return
        val now = android.os.SystemClock.elapsedRealtime()
        val d = when {
            dur > 0L -> dur
            exo.duration > 0L -> exo.duration
            req.durMs > 0L -> req.durMs
            else -> Long.MAX_VALUE / 4
        }
        val base = when {
            seeking -> seekPos.toLong()
            lastSeekTarget >= 0L && now - lastSeekAt < 900L -> lastSeekTarget
            else -> exo.currentPosition.coerceAtLeast(0L)
        }
        val t = (base + delta).coerceIn(0L, d)
        // Em fluxo remoto (ou episódio que acabou de abrir), o salto pode
        // esperar a fonte reposicionar: marca o ponto desejado na hora para a
        // barra e o relógio reagirem, e o player confirma ao retomar.
        exo.seekTo(t)
        pos = t
        lastSeekTarget = t
        lastSeekAt = now
        reportProgress(t, force = true)
    }

    fun commitScrub() {
        if (!seeking) return
        val max = exo.duration.takeIf { it > 0L } ?: dur.takeIf { it > 0L } ?: req.durMs
        val raw = seekPos.toLong().coerceAtLeast(0L)
        val t = if (max > 0L) raw.coerceAtMost((max - 500L).coerceAtLeast(0L)) else raw
        exo.seekTo(t)
        pos = t
        lastSeekTarget = -1L
        seeking = false
        remote = false
        // A reprodução ficou pausada enquanto a prévia era mostrada; volta se estava tocando.
        if (resumeAfterScrub) {
            resumeAfterScrub = false
            exo.play()
        } else if (!exo.playWhenReady) {
            // Continua pausado se já estava pausado, mas a posição nova já vale.
            pos = t
        }
        reportProgress(t, force = true)
    }

    // Liga os controles da notificação, do sistema, do fone/Bluetooth e do PiP ao
    // player atual (o alvo é fixo; as ações são renovadas a cada composição).
    SideEffect {
        mediaTarget.onPlay = {
            if (error == null && !closing) {
                runCatching { exo.play() }
                PlaybackMedia.setPlaying(mediaOwner, true)
                visible = true
                touch++
            }
        }
        mediaTarget.onPause = {
            runCatching { exo.pause() }
            PlaybackMedia.setPlaying(mediaOwner, false)
            visible = true
            touch++
        }
        mediaTarget.onToggle = {
            if (error == null && !closing) {
                if (exo.playWhenReady) {
                    runCatching { exo.pause() }
                    PlaybackMedia.setPlaying(mediaOwner, false)
                } else {
                    runCatching { exo.play() }
                    PlaybackMedia.setPlaying(mediaOwner, true)
                }
                visible = true
                touch++
            }
        }
        mediaTarget.onNext = {
            if (canNext && !advancing) {
                advancing = true
                PlaybackMedia.finish(mediaOwner)
                onNext?.invoke()
            }
        }
        mediaTarget.onStop = {
            runCatching { exo.pause() }
            reportProgress(force = true)
            onClose()
        }
        mediaTarget.onSeekTo = { target ->
            if (!req.live) {
                val max = exo.duration.takeIf { it > 0L } ?: dur.takeIf { it > 0L } ?: req.durMs
                val t = if (max > 0L) target.coerceIn(0L, max) else target.coerceAtLeast(0L)
                runCatching { exo.seekTo(t) }
                pos = t
                lastSeekTarget = -1L
                seeking = false
                PlaybackMedia.setPosition(mediaOwner, t)
                reportProgress(t, force = true)
            }
        }
    }

    // Controle remoto: cada toque nas setas anda 10 s; segurando, o passo cresce (até 60 s).
    // O vídeo só pula quando a pessoa para de apertar.
    var nudgeTick by remember(req) { mutableIntStateOf(0) }
    fun nudge(dir: Int, repeat: Int) {
        if (req.live || locked) return
        val d = if (dur > 0) dur else if (req.durMs > 0) req.durMs else Long.MAX_VALUE / 4
        val base = if (seeking) seekPos.toLong() else exo.currentPosition
        if (!seeking && exo.playWhenReady) {
            // Pausa o vídeo principal enquanto a prévia usa o decodificador.
            resumeAfterScrub = true
            exo.pause()
        }
        val step = 10_000L * (1 + (repeat / 4).coerceAtMost(5))
        seekPos = (base + dir * step).coerceIn(0L, (d - 1_000L).coerceAtLeast(0L)).toFloat()
        seeking = true
        remote = true
        visible = true
        touch++
        nudgeTick++
    }
    LaunchedEffect(nudgeTick) {
        if (remote && seeking) {
            delay(800)
            if (remote) commitScrub()
        }
    }

    // Na TV, com os controles na tela o foco fica no botão central (assim o contorno
    // branco aparece logo ao abrir o player); quando os controles somem ou um painel
    // fecha, o foco volta para a base do vídeo, onde as setas avançam e voltam.
    LaunchedEffect(visible, panel, locked, error, creditsVisible) {
        if (BuildConfig.TV && panel == null && error == null && !locked) {
            delay(80)
            runCatching {
                if (visible) playFocus.requestFocus()
                else if (creditsVisible) nextFocus.requestFocus()
                else rootFocus.requestFocus()
            }
        }
    }
    // Em caso de erro, o botão "Voltar" é o único caminho com o controle remoto.
    LaunchedEffect(error) {
        if (BuildConfig.TV && error != null) {
            delay(100)
            runCatching { errorFocus.requestFocus() }
        }
    }

    ImeBackHandler(enabled = panel != null) { panel = null }

    // Segurar a tela acelera até 1,5x enquanto o dedo estiver apoiado; ao soltar,
    // volta para a velocidade escolhida no painel (que continua sendo a permanente).
    val boostSpeed = 1.5f
    val boostStart = rememberUpdatedState<() -> Unit>({
        if (!req.live && !locked && panel == null && error == null && !seeking && exo.playWhenReady) {
            boosting = true
            runCatching { exo.setPlaybackSpeed(maxOf(speed, boostSpeed)) }
        }
    })
    val boostEnd = rememberUpdatedState<() -> Unit>({
        if (boosting) {
            boosting = false
            runCatching { exo.setPlaybackSpeed(speed) }
        }
    })
    LaunchedEffect(req) { boosting = false }
    LaunchedEffect(boosting, playingNow, locked, panel, error) {
        if (boosting && (locked || panel != null || error != null || !playingNow)) {
            boosting = false
            if (!req.live) runCatching { exo.setPlaybackSpeed(speed) }
        }
    }

    // Os gestos ficam em corrotinas de longa duração: leem sempre a ação mais
    // recente (sem prender estados antigos ao trocar de episódio ou de fonte).
    val tapOn = rememberUpdatedState<() -> Unit>({
        touch++
        when {
            panel != null -> panel = null
            locked -> Unit
            creditsVisible -> creditsDismissed = true
            else -> visible = !visible
        }
    })
    val tapDouble = rememberUpdatedState<(Offset, Int) -> Unit>({ off, width ->
        if (!locked && panel == null && !req.live) {
            val right = off.x > width / 2
            seekBy(if (right) 10_000L else -10_000L)
            if (visible) {
                // Controles abertos: anima o próprio botão de ±10 s.
                if (right) fxFwd++ else fxBack++
            } else {
                // Controles escondidos: aparece só a animação de ±10 s e o vídeo
                // continua tocando; não abre a barra nem os botões.
                burstRight = right
                burstSeq++
                burstOn = true
            }
            touch++
        }
    })
    // O indicador de ±10 s some sozinho depois da animação (ou a cada novo toque).
    LaunchedEffect(burstSeq) {
        if (burstSeq == 0) return@LaunchedEffect
        delay(1_250)
        burstOn = false
    }
    val dragBrightness = rememberUpdatedState<(Float) -> Unit>({ v ->
        applyBrightness(v)
        touch++
    })
    val bumpTouch = rememberUpdatedState<() -> Unit>({ touch++ })
    val fillScaleState = rememberUpdatedState(fillScale)
    val pinchStartState = rememberUpdatedState<() -> Unit>({
        zoomAnimating = false
        touch++ // mantém os controles visíveis até o fim do gesto, se estiverem abertos
        pinchBaseZoom = zoom
    })
    val pinchMoveState = rememberUpdatedState<(Float) -> Unit>({ factor ->
        val f = fillScaleState.value
        if (f > 1.01f) {
            val z = (pinchBaseZoom * factor).coerceIn(1f, f)
            zoom = z
            // Chegou a preencher: assume o modo nativo na hora (mesma geometria, mais nítido).
            if (z >= f - 0.001f) useZoomMode = true
        }
    })
    val pinchEndState = rememberUpdatedState<(Float) -> Unit>({ factor ->
        val f = fillScaleState.value
        if (f <= 1.01f) {
            zoomTarget = 1f
            settleZoom(1f)
        } else {
            val start = pinchBaseZoom
            val target = when {
                start >= 1f + (f - 1f) * 0.9f ->
                    if (factor <= 0.92f) 1f else f
                start <= 1f + (f - 1f) * 0.1f ->
                    if (factor >= 1.08f) f else 1f
                else -> {
                    val progress = ((zoom - 1f) / (f - 1f)).coerceIn(0f, 1f)
                    if (progress >= 0.5f) f else 1f
                }
            }
            zoomTarget = target
            if (abs(zoom - target) < 0.002f) {
                settleZoom(target)
            } else {
                // No caminho até preencher já usa o modo nativo; no caminho de volta,
                // se já estava preenchido, mantém até o fim (imagem sempre nítida).
                if (target > 1.001f) useZoomMode = true
                zoomAnimating = true
            }
        }
    })

    LaunchedEffect(zoomAnimating, zoomTarget, fillScale) {
        if (!zoomAnimating) return@LaunchedEffect
        val target = zoomTarget
        val start = zoom
        if (abs(target - start) < 0.002f) {
            settleZoom(target)
            return@LaunchedEffect
        }
        animate(
            initialValue = start,
            targetValue = target,
            animationSpec = tween(180),
        ) { value, _ -> zoom = value }
        settleZoom(target)
    }
    // Girou a tela ou mudou o vídeo: sem o que preencher volta ao normal; se já
    // estava preenchido, acompanha a nova proporção para continuar preenchendo.
    LaunchedEffect(fillScale) {
        if (fillScale <= 1.01f) {
            if (useZoomMode || zoomAnimating || zoom > 1.001f || zoomTarget > 1.001f) {
                settleZoom(1f)
            }
        } else if (useZoomMode && !zoomAnimating && abs(zoom - zoomTarget) < 0.002f && abs(zoom - fillScale) > 0.002f) {
            zoom = fillScale
            zoomTarget = fillScale
        }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .onSizeChanged { boxW = it.width; boxH = it.height }
            .focusRequester(rootFocus)
            .onFocusChanged { rootFocused = it.isFocused }
            .focusable()
            // Toque de fundo na raiz: os botões e a barra consomem o próprio toque,
            // então pausar/continuar não é mais engolido pelo "mostrar controles".
            .pointerInput(req, inPip) {
                if (inPip) return@pointerInput
                detectDirectTaps(
                    onTap = { if (!clipOpen && shareMoment == null) tapOn.value() },
                    onDoubleTap = { off -> if (!clipOpen && shareMoment == null) tapDouble.value(off, size.width) },
                    onPinchStart = { if (!clipOpen && shareMoment == null) pinchStartState.value() },
                    onPinch = { factor -> if (!clipOpen && shareMoment == null) pinchMoveState.value(factor) },
                    onPinchEnd = { factor -> if (!clipOpen && shareMoment == null) pinchEndState.value(factor) },
                    onHoldStart = { if (!clipOpen && shareMoment == null) boostStart.value() },
                    onHoldEnd = { if (!clipOpen && shareMoment == null) boostEnd.value() },
                )
            }
            .onKeyEvent { ev ->
                if (inPip || clipOpen || shareMoment != null) return@onKeyEvent false
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                val rep = ev.nativeKeyEvent.repeatCount
                when (ev.key) {
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
                        if (ev.key == Key.MediaPlay) { exo.play(); visible = true; touch++ }
                        else if (ev.key == Key.MediaPause) { exo.pause(); visible = true; touch++ }
                        else togglePlay()
                        true
                    }
                    Key.MediaFastForward -> { nudge(1, rep); true }
                    Key.MediaRewind -> { nudge(-1, rep); true }
                    Key.DirectionLeft -> if (rootFocused) { nudge(-1, rep); true } else false
                    Key.DirectionRight -> if (rootFocused) { nudge(1, rep); true } else false
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (rootFocused) {
                        if (seeking) { commitScrub(); visible = true; touch++ } else togglePlay()
                        true
                    } else false
                    Key.DirectionUp, Key.DirectionDown -> if (rootFocused) {
                        if (!visible) { visible = true; touch++ }
                        else runCatching { playFocus.requestFocus() }
                        true
                    } else false
                    else -> false
                }
            },
    ) {
        // Valores do zoom lidos no corpo da composição para o AndroidView ser
        // atualizado a cada quadro da pinça/animação.
        val zoomNow = zoom
        val zoomModeNow = useZoomMode
        val fillNow = fillScale
        // Editor de recorte aberto: o player inteiro encolhe para metade e sobe ~29dp,
        // virando a caixa de vídeo do editor; a mesma reprodução continua por baixo.
        val clipActive = clipOpen && shareMoment == null
        val clipScale by animateFloatAsState(if (clipActive) 0.5f else 1f, tween(300), label = "clipScale")
        val clipShift by animateDpAsState(if (clipActive) (-29).dp else 0.dp, tween(300), label = "clipShift")
        // Cada fonte tem o seu ExoPlayer: a tela de vídeo precisa trocar de player junto,
        // senão ela ficava ligada num player já encerrado e só mostrava preto.
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = clipScale
                scaleY = clipScale
                translationY = clipShift.toPx()
            },
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    // TextureView: acompanha as animações do Compose sem ficar preta (SurfaceView ficava).
                    (LayoutInflater.from(ctx).inflate(R.layout.player_texture, null, false) as PlayerView).apply {
                        useController = false
                        isClickable = false
                        isFocusable = false
                        isFocusableInTouchMode = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    }
                },
                update = { v ->
                    if (v.player !== exo) v.player = exo
                    if (clipActive) {
                        // Na caixa do editor o vídeo preenche o quadro (sem tarjas), como na referência.
                        v.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        (v.videoSurfaceView?.parent as? AspectRatioFrameLayout)?.let { frame ->
                            frame.scaleX = 1f
                            frame.scaleY = 1f
                        }
                        v.subtitleView?.let { sub ->
                            sub.scaleX = 1f
                            sub.scaleY = 1f
                        }
                    } else {
                        // No modo preenchido usamos o ZOOM nativo do PlayerView (imagem na
                        // resolução toda). O contentFrame é escalado para acompanhar a pinça:
                        // no FIT a base é o vídeo ajustado; no ZOOM a base já é a tela coberta
                        // (fillScale vezes maior), então a escala vira zoom/fillScale.
                        val zoomedMode = zoomModeNow && fillNow > 1.01f
                        v.resizeMode = if (zoomedMode) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                        val zEff = zoomNow.coerceIn(1f, fillNow)
                        val frameScale = if (zoomedMode) zEff / fillNow else zEff
                        (v.videoSurfaceView?.parent as? AspectRatioFrameLayout)?.let { frame ->
                            frame.scaleX = frameScale
                            frame.scaleY = frameScale
                        }
                        v.subtitleView?.let { sub ->
                            styleSubs(sub, ProfilePrefs.subSize(profile), ProfilePrefs.subStyle(profile))
                            // As legendas continuam no lugar e no tamanho do modo normal,
                            // sem ampliar junto com a imagem (a escala efetiva do vídeo é zEff).
                            val subScale = 1f / zEff
                            sub.scaleX = subScale
                            sub.scaleY = subScale
                        }
                    }
                },
            )
        }

        if (buffering && error == null && !clipActive && shareMoment == null && !inPip) {
            androidx.compose.material3.CircularProgressIndicator(color = Gold, modifier = Modifier.align(Alignment.Center).size(44.dp))
        }

        // Indicador de segurar-para-acelerar: topo central, como na referência ("1,5x ⏩").
        if (boosting && !clipOpen && shareMoment == null && !inPip) {
            Row(
                Modifier.align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .padding(top = if (BuildConfig.TV) 18.dp else 22.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${speedLabel(maxOf(speed, boostSpeed))}x",
                    color = Color.White, fontSize = if (BuildConfig.TV) 21.sp else 19.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(5.dp))
                LIcon("ff", Color.White, if (BuildConfig.TV) 21.dp else 19.dp)
            }
        }

        if (!req.ageRating.isNullOrBlank()) {
            AnimatedVisibility(
                visible = ratingOn && !locked && panel == null && !creditsVisible && !clipOpen && shareMoment == null && !inPip,
                modifier = Modifier.align(Alignment.TopStart),
            ) {
                RatingCard(req.ageRating!!, Modifier.windowInsetsPadding(WindowInsets.displayCutout).padding(start = 28.dp, top = 24.dp))
            }
        }

        if (creditsVisible) {
            CreditsButtons(
                autoFill = autoNext,
                nextFocus = nextFocus,
                onCredits = { creditsDismissed = true },
                onNext = { if (!advancing) { advancing = true; onNext?.invoke() } },
            )
        }

        val chrome by animateFloatAsState(if (seeking) 0f else 1f, tween(160), label = "chrome")
        val scrubDim by animateFloatAsState(if (seeking) 0.92f else 0f, tween(180), label = "scrubDim")

        AnimatedVisibility(visible = visible && !locked && panel == null && error == null && !clipOpen && shareMoment == null && !inPip, modifier = Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.65f), 0.3f to Color.Transparent, 0.65f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f)))
                    .drawScrubDim { scrubDim }
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .padding(horizontal = if (BuildConfig.TV) 48.dp else 20.dp, vertical = 10.dp),
            ) {
                // topo
                Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).graphicsLayer { alpha = chrome }, verticalAlignment = Alignment.CenterVertically) {
                    IconTap("back", 28.dp, onFocus = { touch++; visible = true }) { onClose() }
                    Text(
                        req.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    )
                    if (!req.torrent) CastButton(23.dp)
                    // Na televisão não há toque para desbloquear: o botão de bloqueio fica só no celular.
                    if (!BuildConfig.TV) IconTap("unlock", 26.dp, onFocus = { touch++ }) {
                        locked = true
                        lockExpanded = false
                        lockUiVisible = true
                        visible = false
                        touch++
                    }
                }

                // brilho (só faz sentido com toque; na televisão o controle é o brilho da própria TV)
                if (!com.lumen.app.BuildConfig.TV) Column(
                    Modifier.align(Alignment.CenterStart).offset(y = (-22).dp).graphicsLayer { alpha = chrome }.width(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LIcon("sun", Color.White, 20.dp, stroke = 1.7f)
                    Box(
                        Modifier.padding(top = 8.dp).width(22.dp).height(92.dp).pointerInput(Unit) {
                            detectVerticalDragGestures(onDragStart = { bumpTouch.value() }) { change, _ ->
                                dragBrightness.value((1f - change.position.y / size.height).coerceIn(0.05f, 1f))
                                change.consume()
                            }
                        },
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Box(Modifier.width(6.dp).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.35f)))
                        Box(Modifier.width(6.dp).fillMaxHeight(brightness.coerceIn(0.05f, 1f)).clip(RoundedCornerShape(3.dp)).background(Color.White))
                    }
                }

                // centro
                Row(
                    Modifier.align(Alignment.Center).graphicsLayer { alpha = chrome },
                    horizontalArrangement = Arrangement.spacedBy(56.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!req.live) SeekIcon("replay", fxBack, onFocus = { touch++; visible = true }) { seekBy(-10_000L); fxBack++; touch++ }
                    var playFocused by remember { mutableStateOf(false) }
                    Box(
                        Modifier.size(72.dp).clip(CircleShape)
                            .focusRequester(playFocus)
                            .onFocusChanged {
                                val now = it.isFocused
                                if (now && !playFocused) { touch++; visible = true }
                                playFocused = now
                            }
                            .then(if (playFocused) Modifier.border(3.dp, Color.White, CircleShape) else Modifier)
                            .clickable { togglePlay() },
                        contentAlignment = Alignment.Center,
                    ) { LIcon(if (playingNow) "pause" else "play", Color.White, 58.dp) }
                    if (!req.live) SeekIcon("forward", fxFwd, onFocus = { touch++; visible = true }) { seekBy(10_000L); fxFwd++; touch++ }
                }

                // prévia da cena enquanto arrasta a barra (torrent não tem prévia:
                // abrir outro leitor iria disputar as peças do mesmo arquivo)
                if (!req.live && !req.torrent && seeking) {
                    BoxWithConstraints(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(end = 76.dp, bottom = 112.dp)) {
                        val tw = 176.dp
                        val x = (maxWidth * fractionState.value - tw / 2).coerceIn(0.dp, (maxWidth - tw).coerceAtLeast(0.dp))
                        Column(Modifier.offset(x = x).width(tw), horizontalAlignment = Alignment.CenterHorizontally) {
                            ScrubPreview(req, seekPos.toLong(), Modifier.fillMaxWidth().height(99.dp))
                            Text(clock(seekPos.toLong()), fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }

                // base
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                    if (req.live) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFE50914)))
                            Text(
                                "AO VIVO", color = Color.White, fontWeight = FontWeight.ExtraBold,
                                fontSize = 14.sp, letterSpacing = 1.2.sp,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                            Box(Modifier.weight(1f))
                            Text(
                                req.title, color = Color.White.copy(alpha = 0.82f), fontSize = 13.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            var barFocused by remember { mutableStateOf(false) }
                            NfSeekBar(
                                fraction = { fractionState.value },
                                active = seeking || barFocused,
                                onStart = { f ->
                                    if (shownDur > 0) {
                                        if (!seeking && exo.playWhenReady) {
                                            // Evita dois decodificadores disputando o aparelho durante o arrasto.
                                            resumeAfterScrub = true
                                            exo.pause()
                                        }
                                        seeking = true; remote = false; seekPos = f * shownDur; touch++
                                    }
                                },
                                onMove = { f -> if (shownDur > 0) { seekPos = f * shownDur; touch++ } },
                                onEnd = { f -> if (shownDur > 0) { seekPos = f * shownDur; commitScrub() } else seeking = false },
                                modifier = Modifier.weight(1f)
                                    .focusRequester(barFocus)
                                    .onFocusChanged {
                                        val now = it.isFocused
                                        if (now && !barFocused) { touch++; visible = true }
                                        barFocused = now
                                    }
                                    .focusable()
                                    .onKeyEvent { ev ->
                                        if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                                        when (ev.key) {
                                            Key.DirectionLeft -> { nudge(-1, ev.nativeKeyEvent.repeatCount); true }
                                            Key.DirectionRight -> { nudge(1, ev.nativeKeyEvent.repeatCount); true }
                                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { if (seeking) { commitScrub(); visible = true; touch++ } else togglePlay(); true }
                                            else -> false
                                        }
                                    },
                            )
                            RemainingClock {
                                val sp = if (seeking) seekPos.toLong() else pos
                                shownDur - sp
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
                        if (seeking) {
                            Text(req.title, fontSize = 14.sp, color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else {
                            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                val isSeries = req.metaType == "series" || req.episodes.isNotEmpty()
                                if (!req.live && shownDur > 0L) BottomBtn("scissors", "Recortar", onFocus = { touch++; visible = true }) { openClipEditor() }
                                if (!req.live) BottomBtn("speed", "Velocidade (${speedLabel(speed)}x)", onFocus = { touch++; visible = true }) { panel = "speed"; touch++ }
                                if (isSeries) BottomBtn("eps", "Episódios", onFocus = { touch++; visible = true }) { panel = "eps"; touch++ }
                                BottomBtn("lang", "Idioma e legendas", onFocus = { touch++; visible = true }) { panel = "lang"; touch++ }
                                if (req.hasNext && onNext != null) BottomBtn("next", "Próx. ep.", onFocus = { touch++; visible = true }) { onNext() }
                            }
                        }
                    }
                }
            }
        }

        // Duplo toque com os controles escondidos: só o indicador de ±10 s.
        if (burstOn && !visible && !locked && panel == null && error == null && !clipOpen && shareMoment == null && !inPip) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                SeekBurst(
                    icon = if (burstRight) "forward" else "replay",
                    seq = burstSeq,
                    modifier = Modifier
                        .align(if (burstRight) Alignment.CenterEnd else Alignment.CenterStart)
                        .padding(horizontal = if (BuildConfig.TV) 64.dp else 24.dp),
                )
            }
        }

        // painéis
        if (!clipOpen && shareMoment == null && !inPip) panel?.let { p ->
            when (p) {
                "lang" -> LangPanel(
                    tracks = tracks,
                    exo = exo,
                    adOn = adWanted.value,
                    originalLang = req.originalLanguage,
                    preferredLang = audioLang,
                    manualChoice = manualAudioChoice,
                    onAdSelected = { onAd ->
                        adWanted.value = onAd
                        onAdChoice(onAd)
                    },
                    onAudioManual = { choice ->
                        manualAudioChoice = choice
                        onAudioManual(choice)
                    },
                    onClose = { panel = null; touch++ },
                )
                "speed" -> SpeedPanel(
                    speed = speed,
                    onSpeed = { v ->
                        speed = v
                        boosting = false
                        if (!req.live) runCatching { exo.setPlaybackSpeed(v) }
                        touch++
                    },
                    onClose = { panel = null; touch++ },
                )
                "eps" -> EpisodesPanel(
                    req = req,
                    currentFraction = fractionState.value,
                    episodeProgress = episodeProgress,
                    episodeOverview = episodeOverview,
                    seasonName = { s, eps -> episodeSeasonName(s, eps.ifEmpty { req.episodes }) },
                    episodeTitle = episodeTitle,
                    translate = translate,
                    onWarm = onWarmEpisode,
                    onPlay = { id ->
                        // Trocar de episódio solta este player: não retoma o som por um instante.
                        if (id != req.currentVideoId) pausedByEps = false
                        panel = null
                        touch++
                        if (id != req.currentVideoId) onEpisode(id)
                    },
                    onDownload = { id -> onDownload(id); touch++ },
                    onClose = { panel = null; touch++ },
                )
            }
        }

        if (!clipOpen && shareMoment == null && !inPip) error?.let { msg ->
            Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(msg, color = Color.White, textAlign = TextAlign.Center)
                Button(
                    onClick = onClose,
                    colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.White),
                    modifier = Modifier.padding(top = 16.dp).focusRequester(errorFocus).tvFocusRing(RoundedCornerShape(8.dp)),
                ) { Text("Voltar", fontWeight = FontWeight.Bold) }
            }
        }

        // Tela de bloqueio em dois estágios: o primeiro toque expande o círculo branco
        // em uma pílula e o segundo desbloqueia os controles.
        if (locked && !clipOpen && shareMoment == null && !inPip) {
            LockScreen(
                rating = req.ageRating,
                shown = lockUiVisible,
                expanded = lockExpanded,
                onOutsideTap = {
                    touch++
                    if (lockUiVisible) {
                        // Toque fora do cadeado só esconde o indicador.
                        lockUiVisible = false
                        lockExpanded = false
                    } else {
                        // Escondido, qualquer toque traz o cadeado de volta.
                        lockUiVisible = true
                        lockExpanded = false
                    }
                },
                onTap = {
                    touch++
                    if (!lockExpanded) {
                        lockExpanded = true
                    } else {
                        // Desbloqueia e deixa a tela limpa: o vídeo segue tocando e
                        // os controles só aparecem no próximo toque na tela.
                        locked = false
                        lockExpanded = false
                        lockUiVisible = false
                        visible = false
                    }
                },
            )
        }

        // Transmissão para a TV: cobre o player local e controla o vídeo na TV.
        if (Cast.connected && !inPip) {
            CastingPanel(
                fallbackTitle = req.title,
                onWatchHere = {
                    val at = Cast.position
                    Cast.disconnect()
                    runCatching {
                        exo.seekTo(at)
                        exo.play()
                    }
                },
                onProgress = { p, d -> onProgress(req.key, p, d, true) },
            )
        }

        // Editor de recorte por cima do player reduzido (e da tela de bloqueio, se houver).
        // Entra/sai deslizando de baixo com fade, acompanhando a abertura a partir do player.
        AnimatedVisibility(
            visible = clipOpen && shareMoment == null && !inPip,
            enter = slideInVertically(tween(Motion.EnterMs, easing = Motion.Push)) { it / 5 } +
                fadeIn(tween(Motion.FadeInMs, easing = Motion.Decel)),
            exit = slideOutVertically(tween(Motion.ExitMs, easing = Motion.Pop)) { it / 6 } +
                fadeOut(tween(180)),
        ) {
            ClipEditor(
                // O recorte deve sair no idioma que a pessoa está ouvindo, inclusive
                // quando ela escolheu uma faixa manualmente durante a reprodução.
                req = if (manualAudioChoice != null && req.audioManual != manualAudioChoice) {
                    req.copy(audioManual = manualAudioChoice)
                } else req,
                exo = exo,
                durationMs = clipDuration,
                initialPosMs = clipInitialPos,
                visible = clipOpen && shareMoment == null,
                onBack = { closeClipEditor() },
                onSaved = { s, e, uri -> finishClipSave(s, e, uri) },
            )
        }

        // Tela de compartilhar momento, por cima de tudo.
        AnimatedVisibility(
            visible = shareMoment != null && !inPip,
            enter = slideInVertically(tween(Motion.EnterMs, easing = Motion.Push)) { it / 7 } +
                fadeIn(tween(Motion.FadeInMs, easing = Motion.Decel)),
            exit = slideOutVertically(tween(Motion.ExitMs, easing = Motion.Pop)) { it / 9 } +
                fadeOut(tween(180)),
        ) {
            shownShare?.let { sm ->
                ClipShare(
                    req = req,
                    startMs = sm.startMs,
                    endMs = sm.endMs,
                    clipUri = sm.clipUri,
                    onDismiss = { dismissShare() },
                )
            }
        }
    }
}

/** Escurece o fundo dos controles enquanto a barra é arrastada (valor lido só na hora de desenhar). */
private fun Modifier.drawScrubDim(alpha: () -> Float): Modifier = this.drawBehind {
    val a = alpha()
    if (a > 0.001f) drawRect(Color.Black.copy(alpha = a))
}

private fun speedLabel(v: Float): String =
    if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString().replace('.', ',')

@Composable
private fun IconTap(icon: String, size: androidx.compose.ui.unit.Dp, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    // Na televisão o botão em foco ganha moldura branca (controle remoto).
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .onFocusChanged {
                val now = it.isFocused
                if (now && !focused) onFocus()
                focused = now
            }
            .then(if (focused) Modifier.border(2.dp, Color.White, CircleShape) else Modifier)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        LIcon(icon, Color.White, size)
    }
}

/**
 * Botão de ±10 s. A cada toque: um círculo cinza aparece atrás e some devagar, o "10"
 * some, a seta gira uma volta (para o lado do salto), "+10"/"-10" aparece ao lado e,
 * no fim, o "10" volta.
 */
@Composable
private fun SeekIcon(icon: String, fx: Int, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val forward = icon == "forward"
    val circle = remember { Animatable(0f) }
    val spin = remember { Animatable(0f) }
    val digits = remember { Animatable(1f) }
    val label = remember { Animatable(0f) }
    LaunchedEffect(fx) {
        if (fx == 0) return@LaunchedEffect
        kotlinx.coroutines.coroutineScope {
            launch { circle.snapTo(0.6f); circle.animateTo(0f, tween(700)) }
            launch {
                spin.snapTo(0f)
                spin.animateTo(if (forward) 360f else -360f, tween(760, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            }
            launch {
                digits.animateTo(0f, tween(70))
                delay(950)
                digits.animateTo(1f, tween(220))
            }
            launch {
                label.animateTo(1f, tween(130))
                delay(650)
                label.animateTo(0f, tween(260))
            }
        }
    }
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(56.dp).clip(CircleShape)
                .drawBehind { if (circle.value > 0.001f) drawCircle(Color(0xFFB8B8B8).copy(alpha = circle.value)) }
                .onFocusChanged {
                    val now = it.isFocused
                    if (now && !focused) onFocus()
                    focused = now
                }
                .then(if (focused) Modifier.border(2.dp, Color.White, CircleShape) else Modifier)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            LIcon(icon, Color.White, 46.dp, stroke = 1.8f, rotate = spin.value)
            Text(
                "10", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White,
                modifier = Modifier.graphicsLayer { alpha = digits.value },
            )
        }
        Text(
            if (forward) "+10" else "-10",
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
            modifier = Modifier.offset(x = if (forward) 46.dp else (-46).dp).graphicsLayer { alpha = label.value },
        )
    }
}

@Composable
private fun SeekBurst(icon: String, seq: Int, modifier: Modifier = Modifier) {
    val forward = icon == "forward"
    val circle = remember { Animatable(0f) }
    val spin = remember { Animatable(0f) }
    val digits = remember { Animatable(1f) }
    val label = remember { Animatable(0f) }
    LaunchedEffect(seq) {
        if (seq == 0) return@LaunchedEffect
        kotlinx.coroutines.coroutineScope {
            launch { circle.snapTo(0.55f); circle.animateTo(0f, tween(900)) }
            launch {
                spin.snapTo(0f)
                spin.animateTo(if (forward) 360f else -360f, tween(760, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            }
            launch {
                digits.snapTo(1f)
                digits.animateTo(0f, tween(70))
                delay(850)
                digits.animateTo(1f, tween(220))
            }
            launch {
                label.snapTo(0f)
                label.animateTo(1f, tween(130))
                delay(650)
                label.animateTo(0f, tween(260))
            }
        }
    }
    Box(modifier.size(56.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(56.dp).clip(CircleShape)
                .drawBehind { if (circle.value > 0.001f) drawCircle(Color(0xFFB8B8B8).copy(alpha = circle.value)) },
            contentAlignment = Alignment.Center,
        ) {
            LIcon(icon, Color.White, 46.dp, stroke = 1.8f, rotate = spin.value)
            Text(
                "10", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White,
                modifier = Modifier.graphicsLayer { alpha = digits.value },
            )
        }
        Text(
            if (forward) "+10" else "-10",
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
            modifier = Modifier.offset(x = if (forward) 46.dp else (-46).dp).graphicsLayer { alpha = label.value },
        )
    }
}

@Composable
private fun BottomBtn(icon: String, text: String, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.clip(shape)
            .onFocusChanged {
                val now = it.isFocused
                if (now && !focused) onFocus()
                focused = now
            }
            .then(if (focused) Modifier.border(2.dp, Color.White, shape) else Modifier)
            .clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LIcon(icon, Color.White, 22.dp)
        Text(text, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.padding(start = 8.dp))
    }
}

/** Cor da faixa etária brasileira para o selo de classificação. */
private fun ratingColor(label: String): Color = when (label) {
    "L" -> Color(0xFF1FA64A)
    "10" -> Color(0xFF1B7CC4)
    "12" -> Color(0xFFE9B800)
    "14" -> Color(0xFFEA7B1A)
    "16" -> Color(0xFFD8241F)
    "18" -> Color(0xFF111111)
    else -> Color(0xFF55555C)
}

private fun ratingLabel(raw: String): String {
    val t = raw.trim()
    val digits = Regex("\\d{1,2}").find(t)?.value
    return when {
        digits != null && digits in listOf("10", "12", "14", "16", "18") -> digits
        t.equals("L", true) || t.equals("Livre", true) || t.equals("G", true) || t.equals("TV-G", true) -> "L"
        t.equals("PG-13", true) || t.equals("TV-14", true) -> "14"
        t.equals("R", true) || t.equals("TV-MA", true) || t.equals("NC-17", true) -> "18"
        t.equals("PG", true) || t.equals("TV-PG", true) -> "10"
        else -> t.take(5)
    }
}

/** Selo "Classificação" do canto superior esquerdo (começo do episódio e tela bloqueada). */
@Composable
private fun RatingCard(rating: String, modifier: Modifier = Modifier) {
    val label = ratingLabel(rating)
    Row(modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.9f)))
        Text(
            "Classificação",
            color = Color.White.copy(alpha = 0.92f),
            fontSize = if (BuildConfig.TV) 17.sp else 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 10.dp),
        )
        Box(
            Modifier.padding(start = 10.dp).defaultMinSize(minWidth = 28.dp).height(28.dp)
                .clip(RoundedCornerShape(5.dp)).background(ratingColor(label)).padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
        }
    }
}

/**
 * "Créditos" e "Próximo episódio" no canto inferior direito, como na referência.
 * O segundo botão se enche da esquerda para a direita (texto branco sobre o cinza,
 * preto sobre o branco) e, ao completar, passa para o próximo episódio.
 */
@Composable
private fun BoxScope.CreditsButtons(
    autoFill: Boolean,
    nextFocus: FocusRequester,
    onCredits: () -> Unit,
    onNext: () -> Unit,
) {
    val nextState = rememberUpdatedState(onNext)
    val fill = remember { Animatable(0f) }
    LaunchedEffect(autoFill) {
        fill.snapTo(0f)
        if (autoFill) {
            fill.animateTo(1f, tween(5_500, easing = LinearEasing))
            nextState.value()
        }
    }
    val tv = BuildConfig.TV
    val h = if (tv) 58.dp else 46.dp
    val fs = if (tv) 20.sp else 15.sp
    val shape = RoundedCornerShape(if (tv) 8.dp else 6.dp)
    Row(
        Modifier.align(Alignment.BottomEnd)
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(end = if (tv) 56.dp else 28.dp, bottom = if (tv) 44.dp else 26.dp),
        horizontalArrangement = Arrangement.spacedBy(if (tv) 18.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.height(h).clip(shape).background(Color(0xFF2E2E2E))
                .tvFocusRing(shape)
                .clickable { onCredits() }
                .padding(horizontal = if (tv) 26.dp else 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("Créditos", color = Color.White, fontSize = fs, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Box(
            Modifier.height(h).clip(shape).background(Color(0xFF5A5A5A))
                .focusRequester(nextFocus)
                .tvFocusRing(shape)
                .clickable { nextState.value() },
            contentAlignment = Alignment.Center,
        ) {
            val pad = Modifier.padding(horizontal = if (tv) 26.dp else 20.dp)
            Text("Próximo episódio", color = Color.White, fontSize = fs, fontWeight = FontWeight.Bold, maxLines = 1, modifier = pad)
            Box(
                Modifier.matchParentSize()
                    .drawWithContent { clipRect(right = size.width * fill.value) { this@drawWithContent.drawContent() } }
                    .background(Color.White),
                contentAlignment = Alignment.Center,
            ) {
                Text("Próximo episódio", color = Color.Black, fontSize = fs, fontWeight = FontWeight.Bold, maxLines = 1, modifier = pad)
            }
        }
    }
}

/**
 * Tela bloqueada: o vídeo continua visível e tocando por trás, com apenas um
 * leve degradê na parte de baixo para leitura dos textos. O selo de classificação
 * fica no canto e a bolinha branca do cadeado embaixo: só ela responde ao toque.
 * O primeiro toque na bolinha a expande em "Desbloquear controles?"; o segundo
 * desbloqueia. Toques no resto da tela escondem o indicador quando visível e o
 * trazem de volta quando oculto, sempre absorvidos sem acionar os controles.
 */
@Composable
private fun LockScreen(
    rating: String?,
    shown: Boolean,
    expanded: Boolean,
    onOutsideTap: () -> Unit,
    onTap: () -> Unit,
) {
    val tapState = rememberUpdatedState(onTap)
    val outsideTapState = rememberUpdatedState(onOutsideTap)
    val scrim by animateFloatAsState(
        if (shown) 1f else 0f,
        tween(180),
        label = "lockScrim",
    )
    val pillWidth by animateDpAsState(
        if (expanded) 246.dp else 60.dp,
        spring(dampingRatio = 0.82f, stiffness = 320f),
        label = "pillWidth",
    )
    val textAlpha by animateFloatAsState(
        if (expanded) 1f else 0f,
        tween(if (expanded) 220 else 90, delayMillis = if (expanded) 110 else 0),
        label = "pillText",
    )
    Box(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout),
    ) {
        // Fora da bolinha: só absorve o toque (esconde o indicador quando visível,
        // traz de volta quando escondido) e nunca chega aos controles escondidos.
        Box(
            Modifier.matchParentSize()
                .background(Color.Black.copy(alpha = 0.18f * scrim))
                .background(
                    Brush.verticalGradient(
                        0.55f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.35f * scrim),
                    ),
                )
                .pointerInput(Unit) { detectDirectTaps({ outsideTapState.value() }) },
        )
        AnimatedVisibility(
            visible = shown,
            enter = androidx.compose.animation.fadeIn(tween(140)),
            exit = androidx.compose.animation.fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize()) {
                if (!rating.isNullOrBlank()) {
                    RatingCard(rating, Modifier.align(Alignment.TopStart).padding(start = 28.dp, top = 24.dp))
                }
                Column(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = if (BuildConfig.TV) 72.dp else 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.height(60.dp).width(pillWidth).clip(RoundedCornerShape(50)).background(Color.White)
                            .pointerInput(Unit) { detectDirectTaps({ tapState.value() }) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                            LIcon(if (expanded) "unlock" else "lock", Color.Black, 28.dp, stroke = 2.2f)
                            if (pillWidth > 130.dp) {
                                Text(
                                    "Desbloquear controles?",
                                    color = Color.Black.copy(alpha = textAlpha),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(start = 10.dp),
                                )
                            }
                        }
                    }
                    Text(
                        "Tela bloqueada",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    Text(
                        "Toque no cadeado para desbloquear",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

private val SPEED_OPTIONS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f)

/**
 * Painel de velocidade compacto, embaixo na tela como na referência: o vídeo segue
 * tocando por trás, sem fundo escuro cobrindo tudo. Escala com 0,5x a 1,5x, barra
 * branca até a escolha, marcador vertical e a descrição em negrito embaixo.
 * Toque ou arraste escolhe; a velocidade muda na hora.
 */
@Composable
private fun BoxScope.SpeedPanel(
    speed: Float,
    onSpeed: (Float) -> Unit,
    onClose: () -> Unit,
) {
    val options = SPEED_OPTIONS
    val labels = remember { options.map { speedLabel(it) + "x" } }
    val descriptions = remember { listOf("Muito lenta", "Lenta", "Normal", "Rápida", "Muito rápida") }
    fun nearest(v: Float): Int = options.indices.minByOrNull { abs(options[it] - v) } ?: 2
    val selected = nearest(speed)
    val speedState = rememberUpdatedState(speed)
    val changeState = rememberUpdatedState(onSpeed)
    val closeState = rememberUpdatedState(onClose)
    val targetFrac = if (options.size > 1) selected / (options.size - 1).toFloat() else 0.5f
    val frac by animateFloatAsState(targetFrac, tween(110), label = "speedFrac")
    val focus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(Unit) {
            delay(80)
            runCatching { focus.requestFocus() }
        }
    }
    // Só uma sombra suave na base para a escala ficar legível sobre o vídeo.
    Box(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(190.dp)
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)))),
    )
    Column(
        Modifier.align(Alignment.BottomCenter)
            .windowInsetsPadding(WindowInsets.displayCutout)
            .fillMaxWidth(if (BuildConfig.TV) 0.62f else 0.68f)
            .padding(bottom = if (BuildConfig.TV) 40.dp else 26.dp)
            .then(
                if (BuildConfig.TV) {
                    Modifier.focusRequester(focus).focusable().onKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                        val cur = nearest(speedState.value)
                        when (ev.key) {
                            Key.DirectionLeft -> { if (cur > 0) changeState.value(options[cur - 1]); true }
                            Key.DirectionRight -> { if (cur < options.lastIndex) changeState.value(options[cur + 1]); true }
                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { closeState.value(); true }
                            else -> false
                        }
                    }
                } else Modifier,
            )
            .pointerInput(Unit) {
                val inset = (if (BuildConfig.TV) 26.dp else 20.dp).toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    fun pick(x: Float): Int {
                        val usable = (size.width - 2f * inset).coerceAtLeast(1f)
                        val f = ((x - inset) / usable).coerceIn(0f, 1f)
                        return (f * options.lastIndex).roundToInt().coerceIn(0, options.lastIndex)
                    }
                    var last = pick(down.position.x)
                    changeState.value(options[last])
                    down.consume()
                    while (true) {
                        val ev = awaitPointerEvent()
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) { c.consume(); break }
                        val ni = pick(c.position.x)
                        if (ni != last) {
                            last = ni
                            changeState.value(options[ni])
                        }
                        c.consume()
                    }
                }
            },
    ) {
        SpeedLabels(
            labels = labels,
            selected = selected,
            description = descriptions.getOrElse(selected) { "Normal" },
            modifier = Modifier.fillMaxWidth(),
            barFraction = frac,
        )
    }
}

/**
 * Escala completa: barra com marcador vertical, números de velocidade logo abaixo
 * (centralizados em cada marca) e a descrição em negrito embaixo da escolhida.
 */
@Composable
private fun SpeedLabels(
    labels: List<String>,
    selected: Int,
    description: String,
    modifier: Modifier = Modifier,
    barFraction: Float,
) {
    val barInset = if (BuildConfig.TV) 26.dp else 20.dp
    Layout(
        modifier = modifier,
        content = {
            labels.forEachIndexed { i, label ->
                Text(
                    label,
                    color = if (i == selected) Color.White else Color.White.copy(alpha = 0.6f),
                    fontSize = if (BuildConfig.TV) 17.sp else 13.sp,
                    fontWeight = if (i == selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
            Text(
                description,
                color = Color.White,
                fontSize = if (BuildConfig.TV) 19.sp else 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            Canvas(Modifier.fillMaxWidth()) {
                val inset = barInset.toPx()
                val w = (size.width - 2f * inset).coerceAtLeast(1f)
                val y = size.height / 2f
                val trackH = (if (BuildConfig.TV) 14.dp else 12.dp).toPx()
                val r = trackH / 2f
                val left = inset
                val right = inset + w
                // Trilho arredondado: cinza à direita, branco preenchido até a escolha.
                drawRoundRect(Color(0xFF6A6A70), Offset(left, y - r), Size(w, trackH), CornerRadius(r, r))
                val f = barFraction.coerceIn(0f, 1f)
                if (f > 0f) {
                    val fw = (w * f).coerceAtLeast(trackH)
                    drawRoundRect(Color.White, Offset(left, y - r), Size(fw.coerceAtMost(w), trackH), CornerRadius(r, r))
                }
                // Pequeno ponto branco perto da ponta direita do trilho cinza.
                val dotR = (if (BuildConfig.TV) 2.5.dp else 2.dp).toPx()
                val dotX = right - trackH * 1.1f
                if (f < 0.9f) drawCircle(Color.White, dotR, Offset(dotX, y))
                // Marcador vertical branco, alto e fino como na referência.
                val thumbW = (if (BuildConfig.TV) 5.dp else 4.5.dp).toPx()
                val thumbH = (if (BuildConfig.TV) 40.dp else 36.dp).toPx()
                val tx = left + w * f
                drawRoundRect(
                    Color.White,
                    Offset(tx - thumbW / 2f, y - thumbH / 2f),
                    Size(thumbW, thumbH),
                    CornerRadius(thumbW / 2f, thumbW / 2f),
                )
            }
        },
    ) { measurables, constraints ->
        val w = constraints.maxWidth
        val n = labels.size
        val ticks = measurables.take(n).map { it.measure(Constraints()) }
        val desc = measurables[n].measure(Constraints())
        val barH = if (BuildConfig.TV) 48.dp.roundToPx() else 44.dp.roundToPx()
        val bar = measurables[n + 1].measure(Constraints.fixed(w, barH))
        val labelH = ticks.maxOfOrNull { it.height } ?: 0
        val gapBar = 4.dp.roundToPx()
        val gapDesc = if (BuildConfig.TV) 10.dp.roundToPx() else 8.dp.roundToPx()
        val totalH = barH + gapBar + labelH + gapDesc + desc.height
        val inset = barInset.roundToPx()
        val trackW = (w - 2 * inset).coerceAtLeast(1)
        layout(w, totalH) {
            bar.placeRelative(0, 0)
            ticks.forEachIndexed { i, p ->
                val center = if (n <= 1) w / 2f else inset + trackW * i / (n - 1f)
                val x = (center - p.width / 2f).roundToInt().coerceIn(0, (w - p.width).coerceAtLeast(0))
                p.placeRelative(x, barH + gapBar)
            }
            val selCenter = if (n <= 1) w / 2f else inset + trackW * selected.coerceIn(0, n - 1) / (n - 1f)
            val dx = (selCenter - desc.width / 2f).roundToInt().coerceIn(0, (w - desc.width).coerceAtLeast(0))
            desc.placeRelative(dx, barH + gapBar + labelH + gapDesc)
        }
    }
}

/**
 * Painel de episódios no estilo da referência: seta de voltar, seletor de temporada e
 * cartões largos em uma fileira horizontal, com o episódio atual em primeiro plano.
 */
@Composable
private fun BoxScope.EpisodesPanel(
    req: PlayRequest,
    currentFraction: Float,
    episodeProgress: (String) -> Float,
    episodeOverview: (Video) -> String,
    seasonName: (Int, List<Video>) -> String,
    episodeTitle: (Video) -> String,
    translate: (String?) -> String?,
    onWarm: (String) -> Unit = {},
    onPlay: (String) -> Unit,
    onDownload: (String) -> Unit,
    onClose: () -> Unit,
) {
    val closeState = rememberUpdatedState(onClose)
    val currentEp = remember(req.currentVideoId, req.episodes) { req.episodes.firstOrNull { it.id == req.currentVideoId } }
    val seasons = remember(req.episodes) {
        req.episodes
            .filter { it.season > 0 && it.episode > 0 }
            .sortedWith(compareBy<Video>({ it.season }, { it.episode }, { it.id }))
            .groupBy { it.season }
            .map { (s, eps) -> s to eps }
    }
    val currentSeason = currentEp?.season ?: seasons.firstOrNull()?.first ?: 0
    var season by remember(req.currentVideoId, req.episodes) { mutableIntStateOf(currentSeason) }
    var menuOpen by remember { mutableStateOf(false) }
    val eps = seasons.firstOrNull { it.first == season }?.second ?: emptyList()
    val menuFocus = remember { FocusRequester() }
    LaunchedEffect(menuOpen) {
        if (BuildConfig.TV && menuOpen) {
            delay(90)
            runCatching { menuFocus.requestFocus() }
        }
    }
    val side = if (BuildConfig.TV) 54.dp else 22.dp
    Box(
        Modifier.fillMaxSize()
            .background(Color(0xFF050505))
            .pointerInput(Unit) { detectTapGestures(onTap = {}) }
            .windowInsetsPadding(WindowInsets.displayCutout),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = side, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconTap("back", 28.dp) { closeState.value() }
                Spacer(Modifier.weight(1f))
                val label = seasonName(season, eps.ifEmpty { req.episodes })
                Row(
                    Modifier.clip(RoundedCornerShape(10.dp))
                        .clickable { menuOpen = !menuOpen }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, color = Color.White, fontSize = if (BuildConfig.TV) 20.sp else 16.sp, fontWeight = FontWeight.SemiBold)
                    LIcon("chev", Color.White, 18.dp, rotate = if (menuOpen) 180f else 0f, modifier = Modifier.padding(start = 6.dp))
                }
            }
            if (eps.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Nenhum episódio disponível", color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp)
                }
            } else {
                key(season, eps.size) {
                    EpisodePager(
                        eps = eps,
                        initialPage = if (season == currentSeason) eps.indexOfFirst { it.id == req.currentVideoId }.coerceAtLeast(0) else 0,
                        currentVideoId = req.currentVideoId,
                        currentFraction = currentFraction,
                        fallbackArt = req.art,
                        episodeProgress = episodeProgress,
                        episodeOverview = episodeOverview,
                        episodeTitle = episodeTitle,
                        translate = translate,
                        onPlay = onPlay,
                        onDownload = onDownload,
                        onWarm = onWarm,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }
            }
        }
        if (menuOpen) {
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { menuOpen = false }) },
            )
            Column(
                Modifier.align(Alignment.TopEnd).padding(top = 58.dp, end = side)
                    .width(if (BuildConfig.TV) 320.dp else 250.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF1D1D24))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 6.dp),
            ) {
                seasons.forEach { (s, list) ->
                    Row(
                        Modifier.fillMaxWidth()
                            .then(if (BuildConfig.TV && s == season) Modifier.focusRequester(menuFocus) else Modifier)
                            .clickable { season = s; menuOpen = false }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            seasonName(s, list),
                            color = if (s == season) Color.White else Color(0xFFC4C4CC),
                            fontSize = if (BuildConfig.TV) 18.sp else 15.sp,
                            fontWeight = if (s == season) FontWeight.Bold else FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        if (s == season) LIcon("check", Color.White, 20.dp, stroke = 2.2f)
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodePager(
    eps: List<Video>,
    initialPage: Int,
    currentVideoId: String?,
    currentFraction: Float,
    fallbackArt: String?,
    episodeProgress: (String) -> Float,
    episodeOverview: (Video) -> String,
    episodeTitle: (Video) -> String,
    translate: (String?) -> String?,
    onPlay: (String) -> Unit,
    onDownload: (String) -> Unit,
    onWarm: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val start = initialPage.coerceIn(0, (eps.size - 1).coerceAtLeast(0))
    val density = androidx.compose.ui.platform.LocalDensity.current
    // Abre já no episódio que está tocando, com um pedacinho do anterior cortado à esquerda
    // (como na referência); os de antes e os de depois ficam a um deslize de distância.
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = start,
        initialFirstVisibleItemScrollOffset = if (start > 0) with(density) { 36.dp.roundToPx() } else 0,
    )
    val scope = rememberCoroutineScope()
    val focusers = remember(eps) { List(eps.size) { FocusRequester() } }
    if (BuildConfig.TV) {
        LaunchedEffect(eps) {
            delay(140)
            runCatching { focusers.getOrNull(start)?.requestFocus() }
        }
    }
    BoxWithConstraints(modifier) {
        val compact = maxHeight < 460.dp
        val side = if (BuildConfig.TV) 54.dp else 22.dp
        val textEstimate = when {
            compact -> 150.dp
            BuildConfig.TV -> 190.dp
            else -> 176.dp
        }
        val byHeight = ((maxHeight - textEstimate - 16.dp).coerceAtLeast(120.dp)) * (16f / 9f)
        val preferred = if (BuildConfig.TV) maxWidth * 0.30f else maxWidth * 0.34f
        val cardW = minOf(preferred, byHeight).coerceIn(190.dp, 420.dp)
        LazyRow(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(if (BuildConfig.TV) 22.dp else 14.dp),
            flingBehavior = rememberSnapFlingBehavior(listState),
        ) {
            items(eps.size, key = { "${eps[it].id}#$it" }) { page ->
                val ep = eps[page]
                val isCurrent = ep.id == currentVideoId
                val frac = if (isCurrent) currentFraction else episodeProgress(ep.id)
                EpisodeCard(
                    ep = ep,
                    current = isCurrent,
                    fraction = frac,
                    fallbackArt = fallbackArt,
                    compact = compact,
                    title = episodeTitle(ep).ifBlank { translate(ep.title) ?: ep.title },
                    overview = episodeOverview(ep),
                    cardFocus = if (BuildConfig.TV) focusers.getOrNull(page) else null,
                    onNavigate = { step ->
                        val target = (page + step).coerceIn(0, eps.lastIndex)
                        if (target != page) {
                            scope.launch {
                                listState.animateScrollToItem(target)
                                delay(50)
                                runCatching { focusers.getOrNull(target)?.requestFocus() }
                            }
                        }
                    },
                    onPlay = { onPlay(ep.id) },
                    onDownload = { onDownload(ep.id) },
                    onWarm = { onWarm(ep.id) },
                    modifier = Modifier.width(cardW)
                        .then(if (BuildConfig.TV) Modifier.focusRequester(focusers[page]) else Modifier),
                )
            }
        }
    }
}

@Composable
private fun EpisodeCard(
    ep: Video,
    current: Boolean,
    fraction: Float,
    fallbackArt: String?,
    compact: Boolean,
    title: String,
    overview: String,
    cardFocus: FocusRequester?,
    onNavigate: (Int) -> Unit,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onWarm: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val playState = rememberUpdatedState(onPlay)
    val downloadState = rememberUpdatedState(onDownload)
    val navState = rememberUpdatedState(onNavigate)
    val warmState = rememberUpdatedState(onWarm)
    val dlFocus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var dlFocused by remember { mutableStateOf(false) }
    val radius = RoundedCornerShape(14.dp)
    Column(
        modifier
            .onFocusChanged {
                val now = it.isFocused
                if (now && !focused) warmState.value()
                focused = now
            }
            .then(if (BuildConfig.TV && focused) Modifier.border(2.dp, Color.White, RoundedCornerShape(10.dp)) else Modifier)
            .then(
                if (BuildConfig.TV) Modifier.onKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (ev.key) {
                        Key.DirectionLeft -> { navState.value(-1); true }
                        Key.DirectionRight -> { navState.value(1); true }
                        Key.DirectionDown -> { runCatching { dlFocus.requestFocus() }; true }
                        else -> false
                    }
                } else Modifier,
            )
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { playState.value() },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF222229))) {
            Cover(
                ep.thumbnail ?: fallbackArt,
                title,
                Modifier.fillMaxSize(),
                id = ep.id,
                kind = "thumb",
            )
            if (fraction > 0f) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.28f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(Gold))
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = if (compact) 8.dp else 12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    val line = if (ep.episode > 0) "${ep.episode}. $title" else title
                    Text(
                        line,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = if (compact) 15.sp else if (BuildConfig.TV) 21.sp else 18.sp,
                        lineHeight = if (compact) 19.sp else if (BuildConfig.TV) 26.sp else 23.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val dur = runtimeShort(ep.runtime)
                    if (!dur.isNullOrBlank()) {
                        Text(
                            dur,
                            color = Color(0xFFB7B7C0),
                            fontSize = if (compact) 12.sp else 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
                Box(
                    Modifier.padding(start = 8.dp)
                        .size(if (compact) 34.dp else 40.dp).clip(CircleShape)
                        .focusRequester(dlFocus)
                        .onFocusChanged { dlFocused = it.isFocused }
                        .then(if (BuildConfig.TV && dlFocused) Modifier.border(2.dp, Color.White, CircleShape) else Modifier)
                        .then(
                            if (BuildConfig.TV) Modifier.onKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                                when (ev.key) {
                                    Key.DirectionUp -> { runCatching { cardFocus?.requestFocus() }; true }
                                    Key.DirectionLeft -> { navState.value(-1); true }
                                    Key.DirectionRight -> { navState.value(1); true }
                                    else -> false
                                }
                            } else Modifier,
                        )
                        .clickable { downloadState.value() },
                    contentAlignment = Alignment.Center,
                ) {
                    LIcon("download", Color.White, if (compact) 20.dp else 23.dp, stroke = 1.9f)
                }
            }
            if (overview.isNotBlank()) {
                Text(
                    overview,
                    color = Color(0xFFC4C4CC),
                    fontSize = if (compact) 12.5.sp else if (BuildConfig.TV) 16.sp else 14.sp,
                    lineHeight = if (compact) 17.sp else 20.sp,
                    maxLines = if (compact) 2 else 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = if (compact) 6.dp else 10.dp),
                )
            }
        }
    }
}

/** Menu de áudio e legendas em duas colunas, com Cancelar e Aplicar. */
@Composable
private fun BoxScope.LangPanel(
    tracks: Tracks,
    exo: ExoPlayer,
    adOn: Boolean,
    originalLang: String?,
    preferredLang: String,
    manualChoice: AudioManualChoice?,
    onAdSelected: (Boolean) -> Unit,
    onAudioManual: (AudioManualChoice?) -> Unit,
    onClose: () -> Unit,
) {
    val audio = remember(tracks) { trackOpts(tracks, C.TRACK_TYPE_AUDIO, "Áudio", originalLang) }
    val text = remember(tracks) { trackOpts(tracks, C.TRACK_TYPE_TEXT, "Legenda") }
    val hasAd = audio.any { it.ad }
    // A escolha é guardada por identidade da faixa, não por índice: se a lista de
    // faixas chegar em etapas (HLS/DASH), a seleção do espectador não é perdida.
    var chosenAudioKey by remember { mutableStateOf<String?>(null) }
    var autoPicked by remember { mutableStateOf(false) }
    var textPicked by remember { mutableStateOf(false) }
    var chosenTextKey by remember { mutableStateOf<String?>(null) }

    val infos = audio.map { o ->
        AudioTrackInfo(o.langTag ?: o.langCode(), o.baseLabel, o.ad, o.selected, o.stableKey())
    }
    // Pré-visualização: marcar "Automático" simula a ausência de escolha manual.
    val previewManual = if (autoPicked) null else manualChoice
    val preview = decideAudioSelection(infos, preferredLang, originalLang, adOn, previewManual)
    val audioIdx = chosenAudioKey
        ?.let { k -> audio.indexOfFirst { it.stableKey() == k } }
        ?.takeIf { it >= 0 }
        ?: preview.targetIndex
        ?: preview.selectedIndex
        ?: audio.indexOfFirst { !it.ad }.takeIf { it >= 0 }
        ?: 0
    val textIdx = if (!textPicked) text.indexOfFirst { it.selected } else {
        chosenTextKey?.let { k -> text.indexOfFirst { it.stableKey() == k } } ?: -1
    }
    val firstFocus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(Unit) {
            delay(100)
            runCatching { firstFocus.requestFocus() }
        }
    }

    fun apply() {
        var b = exo.trackSelectionParameters.buildUpon()
        if (autoPicked) {
            // "Automático": limpa a escolha manual e volta a seguir o perfil.
            onAudioManual(null)
            b = b.setPreferredAudioLanguages(*AudioLanguagePolicy.preferredLanguageChain(preferredLang).toTypedArray())
                .setPreferredAudioRoleFlags(if (adOn) C.ROLE_FLAG_DESCRIBES_VIDEO else 0)
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            audio.getOrNull(preview.targetIndex ?: -1)?.let { b = b.setOverrideForType(it.selectionOverride()) }
            PlaybackDiagnostics.audioDecision(
                language = audio.getOrNull(preview.targetIndex ?: -1)?.langTag,
                reason = "auto",
                preferredLang = preferredLang,
                availability = preview.availability,
                detail = "manual=cleared",
            )
        } else if (chosenAudioKey != null) {
            val picked = audio.getOrNull(audioIdx)
            // Mexer só na legenda não pode tocar no áudio: só grava override/escolha
            // manual quando o espectador realmente escolheu uma faixa de áudio.
            if (picked != null) {
                val chosenAd = picked.ad
                if (hasAd && chosenAd != adOn) onAdSelected(chosenAd)
                b = b.setPreferredAudioLanguages(*AudioLanguagePolicy.preferredLanguageChain(preferredLang).toTypedArray())
                    .setPreferredAudioRoleFlags(if (chosenAd) C.ROLE_FLAG_DESCRIBES_VIDEO else 0)
                    .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                    .setOverrideForType(picked.selectionOverride())
                PlaybackDiagnostics.audioDecision(
                    language = picked.langTag,
                    reason = "manual",
                    preferredLang = preferredLang,
                    trackId = "${picked.group.mediaTrackGroup.id}#${picked.group.getTrackFormat(picked.index).id.orEmpty()}",
                    detail = "applied ad=${picked.ad}",
                )
                onAudioManual(picked.manualChoice())
            }
        }
        val s = text.getOrNull(textIdx)
        b = if (s == null) {
            b.clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            b.clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(s.selectionOverride())
        }
        exo.trackSelectionParameters = b.build()
        onClose()
    }

    // "Tocando" só aparece com uma faixa realmente selecionada pelo player.
    val currentAudio = audio.firstOrNull { it.selected }
    val preferredDisplay = languageTagDisplay(normalizeLangTag(preferredLang) ?: preferredLang) ?: preferredLang
    val manualResolved = previewManual != null && !preview.pick.manualMissing
    val manualMode = if (chosenAudioKey != null) true else (manualChoice != null && !autoPicked && !preview.pick.manualMissing)
    val notice = when {
        preview.pick.manualMissing && preview.pick.preferredMissing ->
            "A faixa escolhida manualmente e o idioma preferido não existem nesta fonte."
        preview.pick.manualMissing ->
            "A faixa escolhida manualmente não está disponível nesta fonte."
        preview.pick.preferredMissing ->
            "Sem faixa em $preferredDisplay nesta fonte. Ouvindo em ${currentAudio?.baseLabel ?: "outro idioma"}."
        preview.pick.unidentified -> "Não foi possível identificar o idioma das faixas desta fonte."
        else -> null
    }

    Box(
        Modifier.fillMaxSize().background(Color(0xF5000000))
            .pointerInput(Unit) { detectTapGestures(onTap = {}) }
            .windowInsetsPadding(WindowInsets.displayCutout),
    ) {
        Row(Modifier.fillMaxSize().padding(start = 40.dp, end = 40.dp, top = 28.dp, bottom = 88.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("Áudio", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(bottom = 4.dp))
                if (currentAudio != null) {
                    Text(
                        "Tocando: ${currentAudio.label}",
                        color = Color(0xFFB0B0B6), fontSize = 14.sp,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                if (notice != null) {
                    Text(
                        notice,
                        color = Color(0xFFFFC857), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                }
                if (manualResolved && !autoPicked) {
                    Text(
                        "Escolha manual ativa neste título.",
                        color = Color(0xFFB0B0B6), fontSize = 13.sp,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                LangRow(
                    "Automático ($preferredDisplay)",
                    !manualMode,
                    modifier = if (BuildConfig.TV) Modifier.focusRequester(firstFocus) else Modifier,
                ) { autoPicked = true; chosenAudioKey = null }
                if (audio.isEmpty()) Text("Nenhuma faixa de áudio alternativa nesta fonte.", color = Muted, fontSize = 18.sp)
                // Cada faixa real vira uma linha; a de audiodescrição aparece como
                // "<Idioma> - Audiodescrição" e a original como "<Idioma> [original]".
                audio.forEachIndexed { i, o ->
                    LangRow(o.label, manualMode && i == audioIdx) {
                        autoPicked = false
                        chosenAudioKey = o.stableKey()
                    }
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("Legendas", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(bottom = 12.dp))
                LangRow(
                    "Desligadas", textIdx == -1,
                    modifier = if (BuildConfig.TV && audio.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier,
                ) { textPicked = true; chosenTextKey = null }
                text.forEachIndexed { i, o ->
                    LangRow(o.label, i == textIdx) { textPicked = true; chosenTextKey = o.stableKey() }
                }
            }
        }
        Row(
            Modifier.align(Alignment.BottomEnd).padding(end = 40.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Cancelar", fontWeight = FontWeight.Bold, fontSize = 16.sp,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF333336)).clickable(onClick = onClose).padding(horizontal = 24.dp, vertical = 12.dp),
            )
            Text(
                "Aplicar", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White).clickable { apply() }.padding(horizontal = 24.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun LangRow(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(40.dp)) { if (selected) LIcon("check", Color.White, 26.dp, stroke = 2.4f) }
        Text(label, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = if (selected) Color.White else Color(0xFFB0B0B6))
    }
}

/** Alvo fixo que repassa os comandos da sessão de mídia ao player atual. */
private class MediaControlTarget : PlaybackMedia.Controls {
    var onPlay: () -> Unit = {}
    var onPause: () -> Unit = {}
    var onToggle: () -> Unit = {}
    var onNext: () -> Unit = {}
    var onStop: () -> Unit = {}
    var onSeekTo: (Long) -> Unit = {}
    override fun play() = onPlay()
    override fun pause() = onPause()
    override fun toggle() = onToggle()
    override fun next() = onNext()
    override fun stop() = onStop()
    override fun seekTo(positionMs: Long) = onSeekTo(positionMs)
}

/** Converte a arte carregada pelo Coil em Bitmap pequeno para a notificação/sessão. */
private fun drawableToBitmap(drawable: Drawable?): Bitmap? {
    if (drawable == null) return null
    if (drawable is BitmapDrawable) return drawable.bitmap
    val w = drawable.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(512) ?: 256
    val h = drawable.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(512) ?: 256
    return try {
        val bmp = Bitmap.createBitmap(w.coerceAtLeast(1), h.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        bmp
    } catch (_: Throwable) {
        null
    }
}

/** Proporção segura para a janela flutuante (PiP aceita entre ~1:2,39 e ~2,39:1). */
private fun pipRational(aspect: Float): Rational {
    if (!aspect.isFinite() || aspect <= 0f) return Rational(16, 9)
    val clamped = aspect.coerceIn(0.5f, 2.35f)
    return Rational((clamped * 1000f).roundToInt().coerceAtLeast(1), 1000)
}

/** Sobe pelos contextos embrulhados até encontrar a Activity. */
internal fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
