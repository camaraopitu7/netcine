@file:OptIn(UnstableApi::class)

package com.lumen.app.ui

import android.view.LayoutInflater
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import java.util.concurrent.atomic.AtomicBoolean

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
    // Páginas vizinhas pré-carregadas (playing = false) não repetem a resolução:
    // economiza rede e só repete quando o clipe está de fato em primeiro plano.
    val playingNow by rememberUpdatedState(playing)
    var stream by remember(clip.id) { mutableStateOf(TrailerSources.cached(clip.id)) }
    var failed by remember(clip.id) { mutableStateOf(false) }
    var attempt by remember(clip.id) { mutableStateOf(0) }
    var retries by remember(clip.id) { mutableStateOf(0) }
    var rendered by remember(clip.id, attempt) { mutableStateOf(false) }
    val faultLock = remember(stream, attempt) { AtomicBoolean(false) }

    // Falha passageira (cookie/token vencido, oscilação de rede, quadro travado):
    // resolve de novo com endereço novo uma vez antes de pular o clipe. Só depois
    // de duas falhas seguidas o clipe sai da vez.
    fun failClip() {
        if (failed) return
        failed = true
        TrailerSources.forget(clip.id)
        failedCb?.invoke()
    }

    fun handleFault() {
        if (!faultLock.compareAndSet(false, true)) return
        if (retries < 1 && playingNow) {
            retries += 1
            TrailerSources.reset(clip.id)
            stream = null
            attempt += 1
        } else {
            failClip()
        }
    }

    LaunchedEffect(clip.id, attempt) {
        if (stream == null && !failed) {
            // Em primeiro plano ignora o bloqueio curto deixado por um aquecimento
            // em segundo plano que falhou.
            val began = System.currentTimeMillis()
            val r = TrailerSources.resolve(clip, force = true)
            if (r != null) {
                stream = r
            } else if (System.currentTimeMillis() - began < 4_500L) {
                // Recusa rápida (cookie/token vencido): vale repetir uma vez com
                // endereço novo. Um tempo esgotado não se repete para não dobrar a espera.
                handleFault()
            } else {
                failClip()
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
        // Nas páginas vizinhas pré-carregadas (sem reprodução) a capa fica limpa.
        if (!failed && playing) {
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

    val active = playing && lifeOn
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
                volume = if (sound) 1f else 0f
                // Já nasce tocando quando o clipe está no topo e o app em foco:
                // evita um quadro de atraso esperando o efeito de reprodução.
                // O prepare só acontece depois de o listener ser ligado, para o
                // primeiro quadro nunca escapar do onRenderedFirstFrame (o que
                // deixava a capa congelada por cima do vídeo).
                playWhenReady = active
            }
    }

    DisposableEffect(exo, clip.id) {
        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                rendered = true
                shownCb()
            }

            override fun onPlayerError(error: PlaybackException) {
                handleFault()
            }
        }
        exo.addListener(l)
        controller?.attach(exo)
        exo.prepare()
        onDispose {
            controller?.detach(exo)
            exo.removeListener(l)
            exo.release()
        }
    }

    LaunchedEffect(exo, active) {
        if (exo.playWhenReady != active) exo.playWhenReady = active
    }
    // Se o clipe travar no buffer ou ficar parado no mesmo quadro (rede instável
    // ou decoder preso), avisa para pular ao próximo em vez de deixar a tela
    // congelada na mesma cena. Sem reiniciar o mesmo clipe para não dobrar a espera.
    LaunchedEffect(exo, active, clip.id) {
        var stalled = 0L
        var lastPos = exo.currentPosition
        while (true) {
            delay(1_000)
            if (active && exo.playWhenReady) {
                val pos = exo.currentPosition
                val buffering = exo.playbackState == Player.STATE_BUFFERING
                val frozen = exo.playbackState == Player.STATE_READY && exo.isPlaying && pos == lastPos
                if (buffering || frozen) {
                    stalled += 1_000L
                    val limit = if (frozen) 5_000L else 7_000L
                    if (stalled >= limit) {
                        // Travar quadro/buffer já custou segundos: vai para o próximo
                        // clipe em vez de recomeçar o mesmo e dobrar a espera.
                        failClip()
                        break
                    }
                } else {
                    stalled = 0L
                }
                lastPos = pos
            } else {
                stalled = 0L
                lastPos = exo.currentPosition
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

    Box(modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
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
        // O endereço já foi resolvido, mas o primeiro quadro ainda está chegando:
        // um indicador discreto evita a capa parecer parada por falha.
        if (!rendered && playing) {
            CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.85f),
                strokeWidth = 2.dp,
                modifier = Modifier.align(Alignment.Center).size(28.dp),
            )
        }
    }
}
