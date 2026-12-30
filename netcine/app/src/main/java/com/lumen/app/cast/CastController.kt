package com.lumen.app.cast

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.lumen.app.MediaFormatPolicy
import com.lumen.app.PlaybackDiagnostics
import com.lumen.app.PlayRequest

/**
 * Transmissão de verdade para a TV (Chromecast e TVs com Google Cast).
 *
 * Usa o receptor público do Google, então não depende de servidor do Netcine.
 * O vídeo é entregue direto à TV; quando a fonte exige cabeçalhos, o celular
 * serve de ponte na mesma rede Wi-Fi (ver [LanProxy]).
 */
object Cast {
    private var appContext: Context? = null
    private var castContext: CastContext? = null
    private var router: MediaRouter? = null
    private var selector: MediaRouteSelector? = null

    private var session: CastSession? = null
    private var client: RemoteMediaClient? = null
    private var pending: PlayRequest? = null
    private var triedRelay = false

    /** Tudo pronto para procurar TVs. */
    var supported by mutableStateOf(true); private set
    var ready by mutableStateOf(false); private set
    var discovering by mutableStateOf(false); private set

    /** Sessão aberta com alguma TV. */
    var connected by mutableStateOf(false); private set
    var deviceName by mutableStateOf<String?>(null); private set

    var routes by mutableStateOf<List<MediaRouter.RouteInfo>>(emptyList()); private set

    // Estado do vídeo que está na TV.
    var title by mutableStateOf(""); private set
    var playing by mutableStateOf(false); private set
    var buffering by mutableStateOf(false); private set
    var position by mutableLongStateOf(0L); private set
    var duration by mutableLongStateOf(0L); private set
    var error by mutableStateOf<String?>(null)
    /** Incrementa a cada nova falha, para o player reagir uma vez por falha. */
    var errorSerial by mutableIntStateOf(0); private set

    private fun reportError(msg: String) {
        if (error != msg) {
            error = msg
            errorSerial++
        }
    }

    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        try {
            castContext = CastContext.getSharedInstance(ctx)
            ready = true
        } catch (e: Exception) {
            supported = false
            return
        }
        castContext?.sessionManager?.addSessionManagerListener(listener, CastSession::class.java)
        castContext?.sessionManager?.currentCastSession?.let(::attach)
        val r = MediaRouter.getInstance(ctx)
        router = r
        val sel = castContext?.mergedSelector
        selector = sel
        if (sel != null) r.addCallback(sel, routeCallback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
        discovering = true
        refresh()
    }

    fun refresh() {
        val sel = selector ?: return
        routes = router?.routes
            ?.filter { !it.isDefault && it.matchesSelector(sel) }
            ?.distinctBy { it.id }
            .orEmpty()
    }

    fun connect(route: MediaRouter.RouteInfo) {
        runCatching { router?.selectRoute(route) }
    }

    fun disconnect() {
        runCatching { client?.stop() }
        runCatching { castContext?.sessionManager?.endCurrentSession(true) }
    }

    fun clearError() {
        error = null
    }

    // ------------------------------------------------------------------ sessão

    private val routeCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
    }

    private val listener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {
            discovering = false
        }

        override fun onSessionStarted(session: CastSession, sessionId: String) = attach(session)

        override fun onSessionStartFailed(session: CastSession, error: Int) {
            reportError("Não consegui conectar nesta TV. Tente de novo.")
            discovering = true
        }

        override fun onSessionEnding(session: CastSession) {}

        override fun onSessionEnded(session: CastSession, error: Int) = detach()

        override fun onSessionResuming(session: CastSession, sessionId: String) {}

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = attach(session)

        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            detach()
            reportError("A TV não respondeu. Tente conectar de novo.")
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) {}
    }

    private fun attach(s: CastSession) {
        session = s
        connected = true
        deviceName = s.castDevice?.friendlyName ?: "TV"
        val c = s.remoteMediaClient
        client = c
        c?.registerCallback(mediaCallback)
        refresh()
        pending?.let { play(it) }
    }

    private fun detach() {
        client?.unregisterCallback(mediaCallback)
        client = null
        session = null
        connected = false
        deviceName = null
        playing = false
        buffering = false
        pending = null
        LanProxy.stop()
        refresh()
    }

    private val mediaCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val status = client?.mediaStatus ?: return
            playing = status.playerState == MediaStatus.PLAYER_STATE_PLAYING
            buffering = status.playerState == MediaStatus.PLAYER_STATE_BUFFERING
            position = status.streamPosition
            val total = status.mediaInfo?.streamDuration ?: 0L
            if (total > 0) duration = total
            status.mediaInfo?.metadata?.getString(MediaMetadata.KEY_TITLE)?.let { title = it }
            if (status.playerState == MediaStatus.PLAYER_STATE_IDLE &&
                status.idleReason == MediaStatus.IDLE_REASON_ERROR
            ) {
                retryOrFail()
            }
        }
    }

    // ---------------------------------------------------------------- reprodução

    /** Manda o vídeo para a TV. */
    fun play(req: PlayRequest) {
        pending = req
        triedRelay = false
        title = req.title
        error = null
        position = req.startMs
        duration = 0L
        buffering = true
        // O receptor público do Cast escolhe a faixa de áudio do stream; o
        // sender não expõe seleção de faixa no MediaLoadRequestData. Registramos
        // a preferência para diagnóstico sem fingir que o idioma foi imposto.
        PlaybackDiagnostics.event(
            "cast_play",
            language = req.audioLang,
            reason = if (req.audioManual != null) "manual_receiver_decides" else "profile_receiver_decides",
        )
        send(req, relay = false)
    }

    private fun send(req: PlayRequest, relay: Boolean) {
        val c = client ?: return
        val target = if (relay) {
            LanProxy.urlFor(req.url, req.headers) ?: req.url
        } else {
            req.url
        }
        if (relay) triedRelay = true
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, req.title)
        }
        val info = MediaInfo.Builder(target)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            // A URL da ponte (/s?u=...) não tem a extensão original: o tipo vem
            // sempre do endereço real para o receptor reconhecer HLS/DASH.
            .setContentType(contentType(req))
            .setMetadata(metadata)
            .build()
        val data = MediaLoadRequestData.Builder()
            .setMediaInfo(info)
            .setAutoplay(true)
            .setCurrentTime(req.startMs)
            .build()
        c.load(data).setResultCallback { result ->
            if (!result.status.isSuccess) retryOrFail(relay)
        }
    }

    /** A TV recusou o link direto: tenta uma vez pela ponte do celular. */
    private fun retryOrFail(relay: Boolean = triedRelay) {
        val req = pending
        if (req != null && !relay && req.headers.isNotEmpty() && LanProxy.available()) {
            send(req, relay = true)
            return
        }
        buffering = false
        playing = false
        reportError("A TV não conseguiu abrir esta fonte. Tente outra fonte ou conecte outro aparelho.")
    }

    fun toggle() {
        val c = client ?: return
        if (c.isPlaying) c.pause() else c.play()
    }

    fun seekTo(ms: Long) {
        runCatching { client?.seek(ms) }
        position = ms
    }

    fun stop() {
        runCatching { client?.stop() }
        buffering = false
        playing = false
        pending = null
        LanProxy.stop()
    }

    private fun contentType(req: PlayRequest): String {
        val url = req.url
        return when {
            req.dash || MediaFormatPolicy.isDashUrl(url) -> "application/dash+xml"
            req.hls || MediaFormatPolicy.isHlsUrl(url) -> "application/x-mpegURL"
            url.contains(".webm", true) -> "video/webm"
            url.contains(".mkv", true) -> "video/x-matroska"
            else -> "video/mp4"
        }
    }
}
