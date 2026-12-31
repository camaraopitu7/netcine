@file:OptIn(UnstableApi::class)

package com.lumen.app.ui

import android.os.SystemClock
import android.view.LayoutInflater
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.lumen.app.AudioLanguagePolicy
import com.lumen.app.ManifestNormalizer
import com.lumen.app.PlaybackDiagnostics
import com.lumen.app.Http
import com.lumen.app.PerfMetrics
import com.lumen.app.R
import com.lumen.app.TrailerClip
import com.lumen.app.TrailerMediaCache
import com.lumen.app.TrailerSources
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Liga a barra de progresso e os controles do trailer ao player que está tocando.
 * A posição é atualizada pelo próprio [TrailerPlayer] e o arrasto da barra chama [seekTo].
 */
class TrailerController {
    private var exo: ExoPlayer? = null
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set

    internal fun attach(player: ExoPlayer) {
        exo = player
        sync(player.currentPosition, player.duration)
    }

    internal fun detach(player: ExoPlayer) {
        if (exo === player) {
            exo = null
            reset()
        }
    }

    internal fun sync(position: Long, duration: Long) {
        positionMs = position.coerceAtLeast(0L)
        if (duration > 0L) durationMs = duration
    }

    fun seekTo(ms: Long) {
        val p = exo ?: return
        // Um tico antes do fim para o clipe em repetição não voltar ao começo
        // bem quando a pessoa arrasta até o último segundo.
        val max = if (durationMs > 0L) (durationMs - 150L).coerceAtLeast(0L) else Long.MAX_VALUE
        val target = ms.coerceAtLeast(0L).coerceAtMost(max)
        p.seekTo(target)
        positionMs = target
    }

    fun reset() {
        positionMs = 0L
        durationMs = 0L
    }
}

/** Controle da única nova tentativa do player em primeiro plano (por clipe). */
private class TrailerRetryState {
    var used = false
    var refreshing = false
}

/**
 * Toca um clipe/trailer de fonte de terceiros no player nativo (ExoPlayer).
 *
 * O endereço tocável é resolvido em segundo plano (Dailymotion devolve um HLS
 * com cookie/cabeçalhos próprios; Internet Archive devolve MP4 direto). Se a
 * fonte recusar ou falhar, avisa [onFailed] para o app pular para o próximo
 * clipe em vez de mostrar um player quebrado.
 */
@Composable
fun TrailerPlayer(
    clip: TrailerClip,
    sound: Boolean,
    modifier: Modifier,
    playing: Boolean = true,
    controller: TrailerController? = null,
    /** Idioma preferido do perfil para escolher a faixa de áudio quando o clipe tem várias. */
    audioLang: String? = null,
    /** Preenche o espaço todo cortando as sobras (vertical cheio dos Clipes). */
    zoom: Boolean = false,
    onShown: () -> Unit = {},
    onFailed: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val shownCb by rememberUpdatedState(onShown)
    val failedCb by rememberUpdatedState(onFailed)
    var stream by remember(clip.id) { mutableStateOf(TrailerSources.cached(clip.id)) }
    var failed by remember(clip.id) { mutableStateOf(false) }
    var retryNonce by remember(clip.id) { mutableIntStateOf(0) }
    val retry = remember(clip.id) { TrailerRetryState() }
    // Mede o tempo até o primeiro quadro (aparece no Logcat em builds de diagnóstico).
    val startedAt = remember(clip.id) { SystemClock.elapsedRealtime() }
    var firstFrameReported by remember(clip.id) { mutableStateOf(false) }

    // Falha de rede/link: passa para o próximo clipe na hora (o seguinte já está
    // pré-resolvido), sem reiniciar o mesmo clipe e dobrar a espera.
    fun failClip() {
        if (failed) return
        failed = true
        retry.refreshing = false
        TrailerSources.forget(clip.id)
        failedCb?.invoke()
    }

    // Erro de reprodução/engasgo: antes de pular o clipe, esquece o endereço
    // (cookie/redirect velho) e resolve de novo uma única vez. Se falhar de novo,
    // aí sim passa para o próximo. A trava evita duas tentativas simultâneas.
    fun retryOrFail() {
        if (failed || retry.refreshing) return
        if (retry.used) {
            failClip()
            return
        }
        retry.used = true
        retry.refreshing = true
        TrailerSources.forget(clip.id)
        stream = null
        retryNonce++
    }

    // Fora do aplicativo (tela bloqueada, outra aba do aparelho, app em segundo
    // plano) o trailer precisa parar o som; ao voltar, retoma se ainda estiver em foco.
    val owner = LocalLifecycleOwner.current
    var lifeOn by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> lifeOn = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> lifeOn = false
                else -> {}
            }
        }
        owner.lifecycle.addObserver(obs)
        lifeOn = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    val active = playing && lifeOn
    // Resolve e prepara o player assim que o clipe é composto (inclusive a
    // página vizinha, que entra em pausa): o próximo clipe já está pronto no
    // swipe, como na 1.1.8, sem criar mais de um player por vizinho. Pausar
    // depois de montado mantém o player para retomar na hora.
    LaunchedEffect(clip.id, retryNonce) {
        if (failed) return@LaunchedEffect
        if (stream == null) {
            // force = true: um timeout curto de aquecimento em segundo plano não
            // pode esconder do player em primeiro plano um trailer que funciona.
            val r = try {
                // O resolve já tem timeout interno; o limite externo garante que
                // nenhuma etapa presa deixe o indicador de carregamento para sempre.
                withTimeoutOrNull(12_000L) { TrailerSources.resolve(clip, force = true) }
            } finally {
                retry.refreshing = false
            }
            if (failed) return@LaunchedEffect
            if (r != null) {
                stream = r
            } else {
                // A resolução já tentou de novo sozinha (metadata + master): não
                // repete de novo aqui, só avança para o próximo clipe.
                failClip()
            }
        }
    }

    val s = stream
    if (s == null) {
        // Enquanto o endereço do vídeo é resolvido, mostra um indicador discreto
        // sobre a capa. Antes a tela ficava parada sem nenhum sinal de progresso.
        if (!failed) {
            Box(modifier, contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    color = Color.White.copy(alpha = 0.85f),
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        return
    }

    // Enquanto o trailer/clipe está tocando, a tela não pode apagar (só nas
    // telas paradas o sistema pode desligar). O player principal usa o mesmo
    // contador, então sair de um para o outro não solta a tela no meio.
    val activity = remember(context) { context.findActivity() }
    val screenToken = remember { Any() }
    val screenActive = active
    DisposableEffect(activity, screenToken, screenActive) {
        if (screenActive) ScreenOn.hold(activity, screenToken)
        onDispose { if (screenActive) ScreenOn.release(screenToken) }
    }

    val exo = remember(s, clip.id, audioLang) {
        fun mediaFactory(headers: Map<String, String>): OkHttpDataSource.Factory {
            val h = HashMap(headers)
            if (h.keys.none { it.equals("User-Agent", true) }) h["User-Agent"] = Http.PLAYER_UA
            return OkHttpDataSource.Factory(TrailerSources.mediaClientFor(s)).setDefaultRequestProperties(h)
        }
        // Começa a tocar com pouco buffer (primeiro quadro mais rápido) e mantém
        // uma reserva maior depois, para o clipe não engasgar no meio.
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(4_000, 20_000, 250, 500)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        ExoPlayer.Builder(context)
            .setLoadControl(load)
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .build()
            .apply {
                val baseDsf = TrailerMediaCache.playbackDataSourceFactory(context, mediaFactory(s.headers))
                // HLS/DASH: mesma normalização de LANGUAGE/NAME/lang do player principal.
                val dsf = if (s.hls) ManifestNormalizer.wrap(baseDsf, s.url) else baseDsf
                val item = MediaItem.fromUri(s.url)
                // Uma falha de rede não fica repetindo com espera longa: o clipe
                // passa para a próxima fonte em vez de travar a tela.
                val policy = DefaultLoadErrorHandlingPolicy(1)
                val audioUrl = s.audioUrl
                if (s.hls) {
                    setMediaSource(HlsMediaSource.Factory(dsf).setLoadErrorHandlingPolicy(policy).createMediaSource(item))
                } else if (!audioUrl.isNullOrBlank()) {
                    // YouTube/DASH: vídeo e áudio vêm em faixas separadas; o player
                    // sincroniza as duas e toca como um trailer único.
                    val audioDsf = TrailerMediaCache.playbackDataSourceFactory(
                        context,
                        mediaFactory(if (s.audioHeaders.isNotEmpty()) s.audioHeaders else s.headers),
                    )
                    val videoSource = ProgressiveMediaSource.Factory(dsf)
                        .setLoadErrorHandlingPolicy(policy).createMediaSource(item)
                    val audioSource = ProgressiveMediaSource.Factory(audioDsf)
                        .setLoadErrorHandlingPolicy(policy)
                        .createMediaSource(MediaItem.fromUri(audioUrl))
                    setMediaSource(MergingMediaSource(videoSource, audioSource))
                } else {
                    setMediaSource(ProgressiveMediaSource.Factory(dsf).setLoadErrorHandlingPolicy(policy).createMediaSource(item))
                }
                repeatMode = Player.REPEAT_MODE_ONE
                volume = if (sound) 1f else 0f
                if (!audioLang.isNullOrBlank()) {
                    // Preferência do perfil aplicada como constraint do player: em
                    // clipes com várias faixas (HLS/DASH) evita cair na primeira
                    // faixa estrangeira quando existe a preferida.
                    trackSelectionParameters = trackSelectionParameters.buildUpon()
                        .setPreferredAudioLanguages(*AudioLanguagePolicy.preferredLanguageChain(audioLang).toTypedArray())
                        .build()
                }
                // Já nasce tocando quando o clipe está no topo e o app em foco:
                // evita um quadro de atraso esperando o efeito de reprodução.
                // O prepare só acontece depois de o listener ser ligado, para o
                // primeiro quadro nunca escapar do onRenderedFirstFrame (o que
                // deixava a capa congelada por cima do vídeo).
                playWhenReady = active
            }
    }

    var prepared by remember(exo) { mutableStateOf(false) }
    DisposableEffect(exo, clip.id) {
        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (!firstFrameReported) {
                    firstFrameReported = true
                    PerfMetrics.record("trailer.first_frame_ms", SystemClock.elapsedRealtime() - startedAt)
                }
                shownCb()
            }

            override fun onPlayerError(error: PlaybackException) {
                retryOrFail()
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                val selected = tracks.groups
                    .filter { it.type == C.TRACK_TYPE_AUDIO }
                    .flatMap { g -> (0 until g.length).filter { g.isTrackSelected(it) }.map { g.getTrackFormat(it) } }
                    .firstOrNull()
                if (selected != null) {
                    PlaybackDiagnostics.audioDecision(
                        language = selected.language,
                        reason = "trailer",
                        detail = "source=track_selection",
                    )
                }
            }
        }
        exo.addListener(l)
        controller?.attach(exo)
        onDispose {
            controller?.detach(exo)
            exo.removeListener(l)
            exo.release()
        }
    }

    // O clipe ativo prepara na hora, para o primeiro quadro chegar o quanto antes.
    // A página vizinha (já composta e pausada para o swipe) espera um instante curto:
    // não disputa rede e decodificador com o primeiro quadro do clipe atual, mas
    // continua preparada bem antes de a pessoa arrastar.
    LaunchedEffect(exo, active) {
        if (!prepared) {
            if (!active) delay(220)
            if (!prepared) {
                exo.prepare()
                prepared = true
            }
        }
        if (exo.playWhenReady != active) exo.playWhenReady = active
    }
    // Se o clipe travar no buffer/preparação ou ficar parado no mesmo quadro
    // (rede instável, 403 ou decoder preso), avisa para pular ao próximo em vez
    // de deixar a tela carregando para sempre. Só vigia enquanto o player está
    // ativo; qualquer estado que não esteja tocando conta como espera.
    LaunchedEffect(exo, active, clip.id) {
        if (!active) return@LaunchedEffect
        var stalled = 0L
        var lastPos = exo.currentPosition
        while (true) {
            delay(1_000)
            val pos = exo.currentPosition
            val state = exo.playbackState
            val waiting = state == Player.STATE_IDLE ||
                state == Player.STATE_BUFFERING ||
                state == Player.STATE_ENDED ||
                (state == Player.STATE_READY && !exo.playWhenReady)
            val frozen = state == Player.STATE_READY && exo.isPlaying && pos == lastPos
            if (waiting || frozen) {
                stalled += 1_000L
                val limit = if (frozen) 5_000L else 7_000L
                if (stalled >= limit) {
                    retryOrFail()
                    break
                }
            } else {
                stalled = 0L
            }
            lastPos = pos
        }
    }
    LaunchedEffect(exo, sound) {
        exo.volume = if (sound) 1f else 0f
    }
    // Alimenta a barra de progresso e o relógio do trailer. O clipe sempre começa
    // do zero; não há posição guardada entre uma abertura e outra. Pausado, faz
    // só uma sincronização e para de acordar a thread principal a cada 100 ms.
    LaunchedEffect(exo, clip.id, controller, active) {
        if (controller == null) return@LaunchedEffect
        controller.sync(exo.currentPosition, exo.duration)
        if (!active) return@LaunchedEffect
        while (true) {
            delay(100)
            controller.sync(exo.currentPosition, exo.duration)
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.player_texture, null, false) as PlayerView).apply {
                useController = false
                // O vídeo é só imagem: se a view aceitar foco, as setas do controle da TV
                // ficam presas nela em vez de seguir para os botões da tela.
                isFocusable = false
                isFocusableInTouchMode = false
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                // Enquanto o primeiro quadro não chega, deixa a capa do título aparecer:
                // nada de retângulo preto ou tela de erro no lugar do trailer.
                setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                if (zoom) resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            }
        },
        update = { v ->
            if (v.player !== exo) v.player = exo
            val mode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            if (v.resizeMode != mode) v.resizeMode = mode
        },
        onRelease = { v -> v.player = null },
    )
}
