@file:OptIn(UnstableApi::class)

package com.lumen.app.ui

import android.view.LayoutInflater
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.lumen.app.Http
import com.lumen.app.R
import com.lumen.app.TrailerClip
import com.lumen.app.TrailerSources
import kotlinx.coroutines.delay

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

    LaunchedEffect(clip.id) {
        if (stream == null && !failed) {
            val r = TrailerSources.resolve(clip)
            if (r != null) {
                stream = r
            } else {
                failed = true
                failedCb?.invoke()
            }
        }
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
    val screenActive = playing && lifeOn
    DisposableEffect(activity, screenToken, screenActive) {
        if (screenActive) ScreenOn.hold(activity, screenToken)
        onDispose { if (screenActive) ScreenOn.release(screenToken) }
    }

    val exo = remember(s, clip.id) {
        val headers = HashMap(s.headers)
        if (headers.keys.none { it.equals("User-Agent", true) }) headers["User-Agent"] = Http.PLAYER_UA
        val http = OkHttpDataSource.Factory(TrailerSources.mediaClient).setDefaultRequestProperties(headers)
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
                val dsf = DefaultDataSource.Factory(context, http)
                val item = MediaItem.fromUri(s.url)
                // Uma falha de rede não fica repetindo com espera longa: o clipe
                // passa para a próxima fonte em vez de travar a tela.
                val policy = DefaultLoadErrorHandlingPolicy(1)
                if (s.hls) setMediaSource(HlsMediaSource.Factory(dsf).setLoadErrorHandlingPolicy(policy).createMediaSource(item))
                else setMediaSource(ProgressiveMediaSource.Factory(dsf).setLoadErrorHandlingPolicy(policy).createMediaSource(item))
                repeatMode = Player.REPEAT_MODE_ONE
                volume = 0f
                // Já nasce tocando quando o clipe está no topo e o app em foco:
                // evita um quadro de atraso esperando o efeito de reprodução.
                playWhenReady = playing && lifeOn
                prepare()
            }
    }

    DisposableEffect(exo, clip.id) {
        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                shownCb()
            }

            override fun onPlayerError(error: PlaybackException) {
                TrailerSources.forget(clip.id)
                if (!failed) {
                    failed = true
                    failedCb?.invoke()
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

    val active = playing && lifeOn
    LaunchedEffect(exo, active) {
        if (exo.playWhenReady != active) exo.playWhenReady = active
    }
    // Se o clipe travar no buffer (rede instável), avisa para pular ao próximo
    // em vez de deixar a tela parada na mesma cena.
    LaunchedEffect(exo, active, clip.id) {
        var stalled = 0L
        while (true) {
            delay(1_000)
            if (active && exo.playWhenReady && exo.playbackState == Player.STATE_BUFFERING) {
                stalled += 1_000L
                if (stalled >= 7_000L) {
                    TrailerSources.forget(clip.id)
                    if (!failed) {
                        failed = true
                        failedCb?.invoke()
                    }
                    break
                }
            } else {
                stalled = 0L
            }
        }
    }
    LaunchedEffect(exo, sound) {
        exo.volume = if (sound) 1f else 0f
    }
    // Alimenta a barra de progresso e o relógio do trailer. O clipe sempre começa
    // do zero; não há posição guardada entre uma abertura e outra.
    LaunchedEffect(exo, clip.id, controller) {
        while (true) {
            controller?.sync(exo.currentPosition, exo.duration)
            delay(100)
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
