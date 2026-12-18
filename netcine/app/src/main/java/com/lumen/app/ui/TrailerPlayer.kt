@file:OptIn(UnstableApi::class)

package com.lumen.app.ui

import android.view.LayoutInflater
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.lumen.app.Http
import com.lumen.app.R
import com.lumen.app.TrailerClip
import com.lumen.app.TrailerSources
import kotlinx.coroutines.delay

/**
 * Ponto em que cada clipe parou (ao sair de foco, ao rolar para longe ou ao sair
 * do aplicativo), para voltar exatamente de lá quando o trailer aparecer de novo.
 */
private object TrailerPosition {
    private val positions = HashMap<String, Long>()

    @Synchronized
    fun get(id: String): Long = positions[id] ?: 0L

    @Synchronized
    fun save(id: String, ms: Long) {
        if (ms <= 0L) return
        if (positions.size > 120 && id !in positions) positions.clear()
        positions[id] = ms
    }
}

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
        if (exo === player) exo = null
    }

    internal fun sync(position: Long, duration: Long) {
        positionMs = position.coerceAtLeast(0L)
        if (duration > 0L) durationMs = duration
    }

    fun seekTo(ms: Long) {
        val p = exo ?: return
        val target = ms.coerceAtLeast(0L).let { if (durationMs > 0L) it.coerceAtMost(durationMs) else it }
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
    if (s == null || failed) return

    val exo = remember(s, clip.id) {
        val headers = HashMap(s.headers)
        if (headers.keys.none { it.equals("User-Agent", true) }) headers["User-Agent"] = Http.PLAYER_UA
        val http = OkHttpDataSource.Factory(TrailerSources.mediaClient).setDefaultRequestProperties(headers)
        // Começa a tocar com pouco buffer (primeiro quadro mais rápido) e mantém
        // uma reserva maior depois, para o clipe não engasgar no meio.
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1_000, 15_000, 350, 700)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        ExoPlayer.Builder(context)
            .setLoadControl(load)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .build()
            .apply {
                val dsf = DefaultDataSource.Factory(context, http)
                val item = MediaItem.fromUri(s.url)
                if (s.hls) setMediaSource(HlsMediaSource.Factory(dsf).createMediaSource(item))
                else setMediaSource(ProgressiveMediaSource.Factory(dsf).createMediaSource(item))
                repeatMode = Player.REPEAT_MODE_ONE
                volume = 0f
                playWhenReady = false
                prepare()
                val saved = TrailerPosition.get(clip.id)
                if (saved > 0L) seekTo(saved)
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
            // Guarda o ponto exato antes de soltar o player (rolagem, troca de tela
            // ou saída do app): ao voltar, o trailer continua de onde parou.
            TrailerPosition.save(clip.id, exo.currentPosition)
            controller?.detach(exo)
            exo.removeListener(l)
            exo.release()
        }
    }

    val active = playing && lifeOn
    LaunchedEffect(exo, active) {
        if (exo.playWhenReady != active) exo.playWhenReady = active
        if (!active) TrailerPosition.save(clip.id, exo.currentPosition)
    }
    LaunchedEffect(exo, sound) {
        exo.volume = if (sound) 1f else 0f
    }
    // Guarda o andamento enquanto toca, para não perder o ponto se o player for
    // recriado de repente (remoção da tela pelo LazyColumn, por exemplo), e
    // alimenta a barra de progresso do trailer.
    LaunchedEffect(exo, clip.id, controller) {
        var savedAt = 0
        while (true) {
            val pos = exo.currentPosition
            controller?.sync(pos, exo.duration)
            if (exo.playWhenReady && exo.playbackState != Player.STATE_IDLE && savedAt >= 400) {
                savedAt = 0
                TrailerPosition.save(clip.id, pos)
            }
            delay(100)
            savedAt += 100
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.player_texture, null, false) as PlayerView).apply {
                useController = false
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                // Enquanto o primeiro quadro não chega, deixa a capa do título aparecer:
                // nada de retângulo preto ou tela de erro no lugar do trailer.
                setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
            }
        },
        update = { v -> if (v.player !== exo) v.player = exo },
        onRelease = { v -> v.player = null },
    )
}
