package com.lumen.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.util.Rational
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

/** Metadados e estado atual que a notificação e a sessão de mídia do sistema mostram. */
data class MediaSnapshot(
    val title: String,
    val subtitle: String,
    val artwork: Bitmap? = null,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val canNext: Boolean = false,
    val seekable: Boolean = true,
    val speed: Float = 1f,
    val live: Boolean = false,
)

/**
 * Ponte entre o player da tela ([com.lumen.app.ui.PlayerOverlay]) e o serviço que
 * mantém a reprodução em segundo plano. O player publica o estado e recebe os
 * comandos da notificação, dos controles do sistema, do PiP e de fones/controles
 * de mídia (play, pausa, próximo, parar e busca).
 */
object PlaybackMedia {
    const val ACTION_PLAY = "com.lumen.app.action.MEDIA_PLAY"
    const val ACTION_PAUSE = "com.lumen.app.action.MEDIA_PAUSE"
    const val ACTION_TOGGLE = "com.lumen.app.action.MEDIA_TOGGLE"
    const val ACTION_NEXT = "com.lumen.app.action.MEDIA_NEXT"
    const val ACTION_STOP = "com.lumen.app.action.MEDIA_STOP"

    internal const val CHANNEL_ID = "netcine_playback"
    internal const val NOTIF_ID = 8791

    interface Controls {
        fun play()
        fun pause()
        fun toggle()
        fun next()
        fun stop()
        fun seekTo(positionMs: Long)
    }

    @Volatile
    var snapshot: MediaSnapshot? = null
        private set

    /** O player está na janela flutuante (PiP): a interface da tela cheia sai da frente. */
    var inPip by mutableStateOf(false)
        private set

    /** O player atual aceita entrar em PiP ao sair do app (celular tocando, sem Cast/recorte). */
    @Volatile
    var canEnterPip: Boolean = false

    /** Proporção pedida para a janela do PiP, atualizada com a do vídeo em exibição. */
    @Volatile
    var pipAspectRatio: Rational = Rational(16, 9)

    @Volatile
    private var owner: Any? = null

    @Volatile
    private var controls: Controls? = null

    // Depois de "Parar" ou do fim natural, o player em segundo plano não pode
    // reabrir a notificação até uma nova fonte/episódio começar de verdade.
    @Volatile
    private var blocked = false

    @Volatile
    private var failedStartAt = 0L

    fun updatePip(active: Boolean) {
        if (inPip != active) inPip = active
    }

    /** O player de [owner] passa a receber os comandos de mídia. */
    fun attach(owner: Any, controls: Controls) {
        this.owner = owner
        this.controls = controls
        blocked = false
        failedStartAt = 0L
        snapshot = null
    }

    /** Libera as publicações para uma nova fonte/episódio no mesmo overlay. */
    fun activate(owner: Any) {
        if (owner !== this.owner) return
        blocked = false
    }

    /** Publica o estado atual do player dono; ignora chamadas de um player antigo. */
    fun update(context: Context, owner: Any, snapshot: MediaSnapshot) {
        if (owner !== this.owner || blocked) return
        val changed = this.snapshot != snapshot
        if (changed) this.snapshot = snapshot
        val service = PlaybackService.instance
        if (service != null) {
            if (changed) service.render()
        } else {
            // O serviço pode ter sido encerrado pelo sistema (ou a abertura em
            // segundo plano ter sido recusada): volta a tentar depois de um intervalo.
            val now = System.currentTimeMillis()
            if (now - failedStartAt < 5_000L) return
            runCatching {
                val app = context.applicationContext
                ContextCompat.startForegroundService(app, Intent(app, PlaybackService::class.java))
            }.onFailure { failedStartAt = now }
        }
    }

    /** Reflete na hora um play/pause vindo da notificação ou dos controles do sistema. */
    fun setPlaying(owner: Any, playing: Boolean) {
        if (owner !== this.owner || blocked) return
        val s = snapshot ?: return
        if (s.playing == playing) return
        snapshot = s.copy(playing = playing, buffering = if (playing) s.buffering else false)
        PlaybackService.instance?.render()
    }

    /** Reflete na hora uma busca feita pelos controles do sistema. */
    fun setPosition(owner: Any, positionMs: Long) {
        if (owner !== this.owner || blocked) return
        val s = snapshot ?: return
        val p = positionMs.coerceAtLeast(0L)
        if (s.positionMs == p) return
        snapshot = s.copy(positionMs = p)
        PlaybackService.instance?.render()
    }

    /** Esconde a notificação sem soltar os controles (usado enquanto transmite para a TV). */
    fun hide(owner: Any) {
        if (owner !== this.owner) return
        if (snapshot == null && PlaybackService.instance == null) return
        snapshot = null
        PlaybackService.instance?.shutdown()
    }

    /** Encerra a mídia sem passar pelo controle remoto (ex.: fim natural do vídeo). */
    fun finish(owner: Any) {
        if (owner !== this.owner) return
        blocked = true
        snapshot = null
        PlaybackService.instance?.shutdown()
    }

    /** Solta o player dono e encerra a notificação/serviço de mídia. */
    fun detach(owner: Any, context: Context) {
        if (owner !== this.owner) return
        snapshot = null
        blocked = false
        this.owner = null
        controls = null
        canEnterPip = false
        PlaybackService.instance?.shutdown()
        runCatching {
            val app = context.applicationContext
            app.stopService(Intent(app, PlaybackService::class.java))
        }
    }

    internal fun noteStartFailure() {
        failedStartAt = System.currentTimeMillis()
    }

    internal fun play() { runCatching { controls?.play() } }
    internal fun pause() { runCatching { controls?.pause() } }
    internal fun toggle() { runCatching { controls?.toggle() } }
    internal fun next() { runCatching { controls?.next() } }
    internal fun seekTo(positionMs: Long) { runCatching { controls?.seekTo(positionMs) } }

    internal fun stop() {
        val c = controls ?: return
        // Bloqueia primeiro: o fechamento do player não pode reabrir a notificação
        // enquanto o serviço ainda está sendo encerrado.
        blocked = true
        snapshot = null
        PlaybackService.instance?.shutdown()
        runCatching { c.stop() }
    }

    /** Teclas de mídia (fone com fio, Bluetooth, controles remotos). */
    internal fun handleKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        val code = event.keyCode
        val known = code == KeyEvent.KEYCODE_MEDIA_PLAY ||
            code == KeyEvent.KEYCODE_MEDIA_PAUSE ||
            code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
            code == KeyEvent.KEYCODE_MEDIA_STOP ||
            code == KeyEvent.KEYCODE_MEDIA_NEXT ||
            code == KeyEvent.KEYCODE_HEADSETHOOK
        if (!known) return false
        if (controls == null) return false
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> pause()
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> toggle()
            KeyEvent.KEYCODE_MEDIA_STOP -> stop()
            KeyEvent.KEYCODE_MEDIA_NEXT -> next()
        }
        return true
    }
}

/**
 * Serviço em primeiro plano (tipo mediaPlayback) que mantém o Android ciente da
 * reprodução: cria a MediaSession, publica metadados/capa e estado, e exibe a
 * notificação de mídia com controles. O player em si continua no Compose; aqui
 * ficam só a sessão do sistema e o controle remoto dela.
 */
class PlaybackService : Service() {
    private var session: MediaSession? = null
    private var notificationManager: NotificationManager? = null
    private var foregroundStarted = false
    private var lastMetaKey: String? = null
    private var lastNotifKey: String? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        if (PlaybackMedia.snapshot == null) {
            // Pode ter sido iniciado como serviço de primeiro plano e a reprodução
            // encerrado antes deste callback: cumpre o startForeground e sai na hora.
            runCatching {
                val idle = Notification.Builder(this, PlaybackMedia.CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_netcine)
                    .setContentTitle("Netcine")
                    .setContentText("Reprodução encerrada")
                    .setOnlyAlertOnce(true)
                    .build()
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(
                        PlaybackMedia.NOTIF_ID,
                        idle,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                    )
                } else {
                    startForeground(PlaybackMedia.NOTIF_ID, idle)
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
            cleanup()
            runCatching { stopSelf() }
            return START_NOT_STICKY
        }
        render()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (instance === this) instance = null
        cleanup()
        super.onDestroy()
    }

    /** Atualiza sessão, notificação e estado de primeiro plano com o snapshot atual. */
    fun render() {
        if (instance !== this) return
        val snap = PlaybackMedia.snapshot
        if (snap == null) {
            shutdown()
            return
        }
        val s = session ?: createSession().also { session = it }
        updateSession(s, snap)
        val notifKey = listOf(
            snap.title,
            snap.subtitle,
            if (snap.playing) 1 else 0,
            if (snap.buffering) 1 else 0,
            if (snap.canNext) 1 else 0,
            if (snap.live) 1 else 0,
            snap.artwork?.let { System.identityHashCode(it) } ?: 0,
        ).joinToString("|")
        val notification = if (!foregroundStarted || notifKey != lastNotifKey) {
            lastNotifKey = notifKey
            buildNotification(snap, s.sessionToken)
        } else {
            null
        }
        try {
            if (!foregroundStarted) {
                val first = notification ?: buildNotification(snap, s.sessionToken)
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(
                        PlaybackMedia.NOTIF_ID,
                        first,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                    )
                } else {
                    startForeground(PlaybackMedia.NOTIF_ID, first)
                }
                foregroundStarted = true
            } else if (notification != null) {
                notificationManager?.notify(PlaybackMedia.NOTIF_ID, notification)
            }
        } catch (_: Throwable) {
            // Sem permissão/serviço em primeiro plano permitido: não derruba o app.
            PlaybackMedia.noteStartFailure()
            shutdown()
        }
    }

    /** Encerra o serviço e remove a notificação/sessão. */
    fun shutdown() {
        if (instance === this) instance = null
        cleanup()
        runCatching { stopSelf() }
    }

    private fun cleanup() {
        session?.let { s ->
            runCatching { s.isActive = false }
            runCatching { s.release() }
        }
        session = null
        lastMetaKey = null
        lastNotifKey = null
        if (foregroundStarted) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        }
        foregroundStarted = false
        runCatching { notificationManager?.cancel(PlaybackMedia.NOTIF_ID) }
    }

    private fun ensureChannel() {
        val nm = notificationManager ?: return
        if (nm.getNotificationChannel(PlaybackMedia.CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            PlaybackMedia.CHANNEL_ID,
            "Reprodução",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Controles de mídia da reprodução em andamento."
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    private fun createSession(): MediaSession {
        val s = MediaSession(this, "Netcine")
        s.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { PlaybackMedia.play() }
            override fun onPause() { PlaybackMedia.pause() }
            override fun onSkipToNext() { PlaybackMedia.next() }
            override fun onStop() { PlaybackMedia.stop() }
            override fun onSeekTo(pos: Long) { PlaybackMedia.seekTo(pos) }

            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                val event = mediaButtonEvent(mediaButtonIntent)
                if (event != null && PlaybackMedia.handleKeyEvent(event)) return true
                return super.onMediaButtonEvent(mediaButtonIntent)
            }
        })
        s.setSessionActivity(contentPendingIntent(this))
        s.setMediaButtonReceiver(actionPendingIntent(this, Intent.ACTION_MEDIA_BUTTON, 9))
        @Suppress("DEPRECATION")
        s.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
        s.isActive = true
        return s
    }

    private fun updateSession(s: MediaSession, snap: MediaSnapshot) {
        val art = snap.artwork
        val metaKey = listOf(
            snap.title,
            snap.subtitle,
            snap.durationMs,
            if (snap.live) 1 else 0,
            art?.let { System.identityHashCode(it) } ?: 0,
        ).joinToString("|")
        if (metaKey != lastMetaKey) {
            lastMetaKey = metaKey
            val b = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, snap.title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, snap.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, snap.subtitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, snap.subtitle)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "Netcine")
                .putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, "Netcine")
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, snap.subtitle)
            if (!snap.live && snap.durationMs > 0L) {
                b.putLong(MediaMetadata.METADATA_KEY_DURATION, snap.durationMs)
            }
            if (art != null) {
                // Uma única cópia da arte no binder (o Bitmap é limitado a 256 px
                // no player): repetir em três chaves podia estourar o limite de 1 MB.
                b.putBitmap(MediaMetadata.METADATA_KEY_ART, art)
            }
            s.setMetadata(b.build())
        }
        var actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP
        if (!snap.live && snap.seekable) actions = actions or PlaybackState.ACTION_SEEK_TO
        if (snap.canNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        val state = when {
            !snap.playing -> PlaybackState.STATE_PAUSED
            snap.buffering -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PLAYING
        }
        val position = if (snap.live) PlaybackState.PLAYBACK_POSITION_UNKNOWN else snap.positionMs.coerceAtLeast(0L)
        val speed = if (state == PlaybackState.STATE_PLAYING) snap.speed.coerceAtLeast(0.1f) else 0f
        val playbackState = PlaybackState.Builder()
            .setActions(actions)
            .setState(state, position, speed)
            .build()
        s.setPlaybackState(playbackState)
    }

    private fun buildNotification(snap: MediaSnapshot, token: MediaSession.Token): Notification {
        val actions = ArrayList<Notification.Action>()
        val compact = ArrayList<Int>()
        val toggleAction = if (snap.playing) PlaybackMedia.ACTION_PAUSE else PlaybackMedia.ACTION_PLAY
        actions += Notification.Action.Builder(
            Icon.createWithResource(this, if (snap.playing) R.drawable.ic_media_pause else R.drawable.ic_media_play),
            if (snap.playing) "Pausar" else "Reproduzir",
            actionPendingIntent(this, toggleAction, 1),
        ).build()
        compact += 0
        if (snap.canNext) {
            actions += Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_media_next),
                "Próximo episódio",
                actionPendingIntent(this, PlaybackMedia.ACTION_NEXT, 2),
            ).build()
            compact += actions.size - 1
        }
        actions += Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_media_stop),
            "Parar",
            actionPendingIntent(this, PlaybackMedia.ACTION_STOP, 3),
        ).build()
        compact += actions.size - 1
        val style = Notification.MediaStyle()
            .setMediaSession(token)
            .setShowActionsInCompactView(*compact.take(3).toIntArray())
        val builder = Notification.Builder(this, PlaybackMedia.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_netcine)
            .setContentTitle(snap.title)
            .setContentText(snap.subtitle)
            .setContentIntent(contentPendingIntent(this))
            .setDeleteIntent(actionPendingIntent(this, PlaybackMedia.ACTION_STOP, 4))
            .setStyle(style)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setOngoing(snap.playing || snap.buffering)
            .setActions(*actions.toTypedArray())
        if (snap.artwork != null) builder.setLargeIcon(snap.artwork)
        return builder.build()
    }

    companion object {
        @Volatile
        internal var instance: PlaybackService? = null
    }
}

/** Ações da notificação e teclas de mídia (o receptor não é exportado). */
class PlaybackActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        when (intent?.action) {
            PlaybackMedia.ACTION_PLAY -> PlaybackMedia.play()
            PlaybackMedia.ACTION_PAUSE -> PlaybackMedia.pause()
            PlaybackMedia.ACTION_TOGGLE -> PlaybackMedia.toggle()
            PlaybackMedia.ACTION_NEXT -> PlaybackMedia.next()
            PlaybackMedia.ACTION_STOP -> PlaybackMedia.stop()
            Intent.ACTION_MEDIA_BUTTON -> {
                val event = mediaButtonEvent(intent)
                if (event != null) PlaybackMedia.handleKeyEvent(event)
            }
        }
    }
}

private fun mediaButtonEvent(intent: Intent): KeyEvent? =
    if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
    } else {
        @Suppress("DEPRECATION")
        intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
    }

private fun contentPendingIntent(context: Context): PendingIntent {
    val launch = Intent(context, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
    return PendingIntent.getActivity(
        context,
        0,
        launch,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

private fun actionPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
    val intent = Intent(context, PlaybackActionReceiver::class.java).setAction(action)
    return PendingIntent.getBroadcast(
        context,
        requestCode,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
