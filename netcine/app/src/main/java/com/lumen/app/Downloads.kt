package com.lumen.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Um download guardado no armazenamento interno do aplicativo. */
data class DlItem(
    val key: String,
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val background: String?,
    val genres: List<String>,
    val season: Int,
    val episode: Int,
    val epTitle: String,
    /** "downloading", "done", "failed" ou "waiting" (aguardando Wi-Fi). */
    val status: String,
    /** 0 a 100; -1 quando o servidor não informa o tamanho. */
    val progress: Int,
    val file: String?,
    val message: String?,
    val updatedAt: Long,
    /** Baixado automaticamente pelo "Downloads para você". */
    val smart: Boolean = false,
) {
    val isEpisode: Boolean get() = season > 0 || episode > 0
    val label: String get() = if (isEpisode) "$name T$season:E$episode" else name
}

fun DlItem.toMeta() = Titles.localizeMeta(Meta(
    id = id, type = type, name = name, poster = poster,
    background = background, genres = genres,
))

/**
 * Baixa o vídeo para o armazenamento interno e privado do aplicativo
 * (`filesDir/downloads`): não aparece na galeria nem nos arquivos do aparelho,
 * e toca na hora, sem internet. Funciona com links diretos (mp4 e similares).
 */
class Downloads(private val context: Context) {
    private val prefs = AppPrefs.open(context.applicationContext, "netcine_dl_internal")
    private val settings = AppSettings(context)
    private val dir = File(context.applicationContext.filesDir, "downloads").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val calls = ConcurrentHashMap<String, okhttp3.Call>()
    /** Geração de cada tentativa de download: gravações antigas não mexem no item novo/apagado. */
    private val attempts = ConcurrentHashMap<String, Long>()
    private val attemptSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val lifecycleLock = Any()
    private val store = ConcurrentHashMap<String, DlItem>()
    private val main = Handler(Looper.getMainLooper())
    /** Espelho observável para a tela de Downloads. */
    private val state = mutableStateMapOf<String, DlItem>()

    init {
        load()
    }

    private fun load() {
        val raw = prefs.getString("items", null) ?: return
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val key = o.optString("key").takeIf { it.isNotBlank() } ?: continue
            val file = o.optString("file").takeIf { it.isNotBlank() }
            var status = o.optString("status", "failed")
            var message = o.optString("message").takeIf { it.isNotBlank() && it != "null" }
            // O app foi fechado no meio do download: deixa claro que precisa tentar de novo.
            if (status == "downloading") {
                status = "failed"
                message = "Download interrompido. Baixe de novo pelo título."
            }
            val ok = status == "done" && file != null && File(dir, file).let { it.exists() && it.length() > 0 }
            if (status == "done" && !ok) {
                status = "failed"
                message = "O arquivo não está mais disponível."
            }
            val item = DlItem(
                key = key,
                id = o.optString("id", key),
                type = o.optString("type", "movie"),
                name = o.optString("name", ""),
                poster = o.optString("poster").takeIf { it.isNotBlank() && it != "null" },
                background = o.optString("background").takeIf { it.isNotBlank() && it != "null" },
                genres = o.optJSONArray("genres")?.let { g ->
                    (0 until g.length()).mapNotNull { g.optString(it).takeIf { s -> s.isNotBlank() } }
                }.orEmpty(),
                season = o.optInt("season", 0),
                episode = o.optInt("episode", 0),
                epTitle = o.optString("epTitle", ""),
                status = when {
                    status == "done" && ok -> "done"
                    status == "waiting" -> "waiting"
                    else -> "failed"
                },
                progress = if (status == "done" && ok) 100 else 0,
                file = if (status == "done" && ok) file else null,
                message = message,
                updatedAt = o.optLong("updatedAt", 0L),
                smart = o.optBoolean("smart", false),
            )
            store[key] = item
            state[key] = item
        }
        // Sobras .part de tentativas antigas (o app pode ter sido encerrado no meio).
        runCatching {
            dir.listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() }
        }
    }

    private fun persist() {
        val arr = JSONArray()
        store.values.sortedByDescending { it.updatedAt }.forEach { d ->
            arr.put(
                JSONObject().put("key", d.key).put("id", d.id).put("type", d.type).put("name", d.name)
                    .put("poster", d.poster ?: JSONObject.NULL).put("background", d.background ?: JSONObject.NULL)
                    .put("genres", JSONArray(d.genres)).put("season", d.season).put("episode", d.episode)
                    .put("epTitle", d.epTitle).put("status", d.status).put("file", d.file ?: JSONObject.NULL)
                    .put("message", d.message ?: JSONObject.NULL).put("updatedAt", d.updatedAt)
                    .put("smart", d.smart),
            )
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }

    private fun publishState(item: DlItem, token: Long?) {
        val run = Runnable {
            if (token == null || attempts[item.key] == token) state[item.key] = item
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else main.post(run)
    }

    private fun publishRemove(key: String) {
        val run = Runnable { state.remove(key) }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else main.post(run)
    }

    /**
     * Muda o item só se a tentativa [token] ainda for a atual (ou se token for null).
     * Devolve null quando o download foi cancelado/substituído/apagado no meio.
     */
    private fun mutate(key: String, token: Long?, save: Boolean = false, block: (DlItem) -> DlItem): DlItem? {
        val out = synchronized(lifecycleLock) {
            if (token != null && attempts[key] != token) return null
            val cur = store[key] ?: return null
            val next = block(cur)
            store[key] = next
            if (save) persist()
            next
        }
        publishState(out, token)
        return out
    }

    private fun isCurrent(key: String, token: Long): Boolean =
        attempts[key] == token

    /** Fonte que pode virar um arquivo de vídeo único (fora fluxos HLS e links inválidos). */
    private fun usableSource(s: StreamItem): Boolean {
        val url = s.url.trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        if (s.hls || s.dash) return false
        val path = url.substringBefore('?').substringBefore('#').trimEnd('/')
        return !(path.endsWith(".m3u8", true) || path.endsWith(".mpd", true) || path.endsWith("/m", true))
    }

    private fun fileNameFor(key: String): String =
        "netcine_" + key.hashCode().toString().replace('-', 'n') + ".mp4"

    /** Estado atual de um download, observável pela interface. */
    fun stateItem(key: String): DlItem? = state[key]

    /** Bytes que este download já ocupa no aparelho (pronto ou da tentativa atual). */
    fun sizeBytes(key: String): Long {
        val d = store[key] ?: return 0L
        if (d.status == "waiting") return 0L
        val name = d.file ?: fileNameFor(key)
        if (d.status == "done") return runCatching { File(dir, name).length() }.getOrDefault(0L)
        val token = attempts[key] ?: return 0L
        return runCatching { File(dir, "$name.$token.part").length() }.getOrDefault(0L)
    }

    /** Espaço ocupado por todos os downloads automáticos ("Downloads para você"). */
    fun smartBytes(): Long = store.values.filter { it.smart }.sumOf { sizeBytes(it.key) }

    /** Itens que estão esperando o Wi-Fi para começar. */
    fun waiting(): List<DlItem> =
        state.values.filter { it.status == "waiting" }.sortedBy { it.updatedAt }

    /** Marca um pedido como "Aguardando Wi-Fi": começa sozinho quando o Wi-Fi conectar. */
    fun markWaiting(key: String, m: Meta, video: Video?) {
        synchronized(lifecycleLock) {
            val cur = store[key]
            if (cur?.status == "downloading" || cur?.status == "done") return
            val token = attemptSeq.incrementAndGet()
            attempts[key] = token
            jobs.remove(key)?.cancel()
            calls.remove(key)?.cancel()
            val item = DlItem(
                key = key,
                id = m.id,
                type = m.type,
                name = m.name,
                poster = m.poster,
                background = m.background,
                genres = m.genres,
                season = video?.season ?: 0,
                episode = video?.episode ?: 0,
                epTitle = video?.title ?: "",
                status = "waiting",
                progress = 0,
                file = null,
                message = null,
                updatedAt = System.currentTimeMillis(),
                smart = cur?.smart == true,
            )
            store[key] = item
            persist()
            publishState(item, token)
        }
    }

    /** Marca como falho sem apagar da lista (ex.: pedido aguardando Wi-Fi sem fonte utilizável). */
    fun fail(key: String, message: String) {
        val token = attempts[key]
        mutate(key, token, save = true) { cur ->
            cur.copy(status = "failed", progress = 0, file = null, message = message, updatedAt = System.currentTimeMillis())
        }
    }

    /** Inicia o download e devolve true se foi aceito. */
    fun start(key: String, m: Meta, video: Video?, s: StreamItem): Boolean =
        start(key, m, video, listOf(s))

    /**
     * Inicia o download tentando as fontes em ordem: se a primeira expirar, vier
     * como página HTML ou não entregar vídeo de verdade, passa para a próxima.
     *
     * @param force ignora a regra de "somente Wi-Fi" (a pessoa escolheu "Baixar agora").
     * @param smart marca o item como parte do "Downloads para você".
     */
    fun start(
        key: String, m: Meta, video: Video?, sources: List<StreamItem>,
        force: Boolean = false, smart: Boolean = false,
    ): Boolean {
        val list = sources.filter { usableSource(it) }
        if (list.isEmpty()) return false
        val job: Job
        synchronized(lifecycleLock) {
            val prev = store[key]
            if (prev?.status == "downloading" || prev?.status == "done") return true
            val now = System.currentTimeMillis()
            val fileName = fileNameFor(key)
            val token = attemptSeq.incrementAndGet()
            val item = DlItem(
                key = key,
                id = m.id,
                type = m.type,
                name = m.name,
                poster = m.poster,
                background = m.background,
                genres = m.genres,
                season = video?.season ?: 0,
                episode = video?.episode ?: 0,
                epTitle = video?.title ?: "",
                status = "downloading",
                progress = 0,
                file = fileName,
                message = null,
                updatedAt = now,
                smart = smart || prev?.smart == true,
            )
            attempts[key] = token
            jobs.remove(key)?.cancel()
            calls.remove(key)?.cancel()
            store[key] = item
            persist()
            publishState(item, token)
            job = scope.launch { runDownload(item, list, force, token) }
            jobs[key] = job
        }
        // Só remove a própria entrada: um trabalho antigo cancelado não pode
        // apagar das jobs o download novo que acabou de começar.
        job.invokeOnCompletion { if (jobs[key] === job) jobs.remove(key) }
        return true
    }

    private suspend fun runDownload(item: DlItem, sources: List<StreamItem>, force: Boolean = false, token: Long) {
        val name = item.file ?: return
        // Arquivo temporário identificado pela tentativa: um download antigo
        // cancelado não apaga o .part do novo que começou logo depois.
        val part = File(dir, "$name.$token.part")
        val started = System.currentTimeMillis()
        try {
            if (!force && settings.wifiOnlyDownload && !isOnWifi(context)) {
                throw IOException("Conecte-se ao Wi-Fi para baixar.")
            }
            var lastError: Exception? = null
            for (src in sources) {
                currentCoroutineContext().ensureActive()
                if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
                try {
                    downloadFrom(item, src, part, started, token)
                    lastError = null
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    runCatching { part.delete() }
                    if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
                    lastError = e
                }
            }
            currentCoroutineContext().ensureActive()
            if (lastError != null) throw lastError
            if (!part.exists() || part.length() <= 0L) throw IOException("Arquivo vazio")
            val dest = File(dir, name)
            var done: DlItem? = null
            synchronized(lifecycleLock) {
                if (attempts[item.key] != token) {
                    runCatching { part.delete() }
                    return
                }
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) {
                    try {
                        part.copyTo(dest, overwrite = true)
                    } finally {
                        runCatching { part.delete() }
                    }
                }
                val cur = store[item.key] ?: run {
                    runCatching { dest.delete() }
                    return
                }
                val next = cur.copy(
                    status = "done", progress = 100, file = dest.name, message = null,
                    updatedAt = System.currentTimeMillis(),
                )
                store[item.key] = next
                persist()
                publishState(next, token)
                done = next
            }
            done?.let { notifyDone(it) }
        } catch (e: CancellationException) {
            runCatching { part.delete() }
            throw e
        } catch (e: Exception) {
            runCatching { part.delete() }
            synchronized(lifecycleLock) {
                if (attempts[item.key] != token) return
                val cur = store[item.key] ?: return
                // A rede caiu ou virou dados móveis no meio do caminho: em vez de dar
                // o download como falho, deixa "Aguardando Wi-Fi" para retomar sozinho.
                if (!force && settings.wifiOnlyDownload && !isOnWifi(context)) {
                    val waiting = cur.copy(
                        status = "waiting", progress = 0, file = null, message = null,
                        updatedAt = System.currentTimeMillis(),
                    )
                    store[item.key] = waiting
                    persist()
                    publishState(waiting, token)
                    return
                }
                val msg = when {
                    e is IOException && (e.message ?: "").contains("Wi-Fi", true) -> "Conecte-se ao Wi-Fi para baixar."
                    e is IOException && (e.message ?: "").contains("HTML", true) -> "A fonte não entrega um arquivo de vídeo (link expirado ou página de aviso)."
                    e is IOException && (e.message ?: "").contains("ZIP", true) -> "Esta fonte entrega um pacote ZIP, não um vídeo único."
                    e is IOException && (e.message ?: "").contains("HLS", true) -> "Esta fonte usa transmissão HLS, que não vira um arquivo único."
                    e is IOException && (e.message ?: "").startsWith("HTTP") -> "A fonte recusou o download (${e.message})."
                    e is IOException && (e.message ?: "").contains("timeout", true) -> "A fonte demorou para responder."
                    else -> "Não consegui baixar desta fonte."
                }
                val failed = cur.copy(status = "failed", progress = 0, message = msg, updatedAt = System.currentTimeMillis())
                store[item.key] = failed
                persist()
                publishState(failed, token)
            }
        }
    }

    /** Baixa de uma fonte específica; só retorna normalmente se o arquivo for vídeo de verdade. */
    private suspend fun downloadFrom(item: DlItem, s: StreamItem, part: File, started: Long, token: Long) {
        val url = s.url.trim()
        val rb = Request.Builder().url(url)
        s.headers.forEach { (k, v) ->
            val lower = k.lowercase()
            if (lower !in setOf("host", "connection", "content-length", "range", "accept-encoding")) {
                runCatching { rb.header(k, v) }
            }
        }
        if (s.headers.keys.none { it.equals("User-Agent", true) }) rb.header("User-Agent", Http.PLAYER_UA)
        if (s.headers.keys.none { it.equals("Accept-Language", true) }) rb.header("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8")
        val call = Http.mediaClient.newCall(rb.build())
        synchronized(lifecycleLock) {
            if (attempts[item.key] != token) {
                runCatching { call.cancel() }
                throw CancellationException("Download cancelado")
            }
            calls[item.key] = call
        }
        try {
            call.execute().use { resp ->
                if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("Resposta vazia")
                // Vários links de episódio expiram e passam a devolver uma página
                // HTML/JSON no lugar do vídeo; isso não pode virar um .mp4 quebrado.
                val ctype = (resp.header("Content-Type") ?: "").substringBefore(';').trim().lowercase()
                if (ctype.startsWith("text/") || ctype.contains("html") || ctype.contains("json") ||
                    ctype.contains("xml") || ctype.contains("zip") || ctype.startsWith("image/") ||
                    ctype.startsWith("audio/") || ctype.contains("pdf")
                ) {
                    throw IOException(if (ctype.contains("zip")) "ZIP" else "HTML")
                }
                val finalPath = resp.request.url.toString().substringBefore('?').trimEnd('/')
                if (finalPath.endsWith(".m3u8", true)) throw IOException("HLS")
                val total = body.contentLength()
                dir.mkdirs()
                part.delete()
                var done = 0L
                var lastPercent = Int.MIN_VALUE
                var lastState = 0L
                var lastSave = 0L
                body.byteStream().use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var first = true
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n == 0) continue
                            if (first) {
                                first = false
                                val head = String(buf, 0, minOf(n, 32), Charsets.ISO_8859_1)
                                    .trimStart('\uFEFF', ' ', '\n', '\r', '\t').lowercase()
                                if (head.startsWith("#extm3u")) throw IOException("HLS")
                                if (head.startsWith("<!doctype") || head.startsWith("<html") ||
                                    head.startsWith("<?xml") || head.startsWith("<head") || head.startsWith("<body")
                                ) throw IOException("HTML")
                                if (head.startsWith("pk\u0003\u0004")) throw IOException("ZIP")
                            }
                            out.write(buf, 0, n)
                            done += n
                            val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 99) else -1
                            val now = System.currentTimeMillis()
                            if (pct != lastPercent || now - lastState > 500L) {
                                lastPercent = pct
                                lastState = now
                                val saveNow = now - lastSave >= 5_000L
                                if (saveNow) lastSave = now
                                val updated = mutate(item.key, token, save = saveNow) { cur ->
                                    cur.copy(progress = pct, updatedAt = started)
                                } ?: throw CancellationException("Download cancelado")
                                if (updated.status != "downloading") throw CancellationException("Download cancelado")
                            }
                        }
                        out.flush()
                    }
                }
                if (done <= 0L) throw IOException("Arquivo vazio")
            }
        } finally {
            synchronized(lifecycleLock) {
                if (calls[item.key] === call) calls.remove(item.key)
            }
            runCatching { call.cancel() }
        }
    }

    /** Endereço local (file://) do arquivo baixado, se o download terminou. */
    fun localUri(key: String): String? {
        val d = store[key] ?: return null
        if (d.status != "done") return null
        val f = File(dir, d.file ?: return null)
        if (!f.exists() || f.length() <= 0L) return null
        return Uri.fromFile(f).toString()
    }

    fun isStarted(key: String): Boolean {
        val st = store[key]?.status
        return st == "downloading" || st == "done"
    }

    /** Todos os itens, observáveis pela interface (baixando, baixados e falhos). */
    fun items(): List<DlItem> =
        state.values.sortedWith(compareBy<DlItem>({ statusOrder(it.status) }, { -it.updatedAt }))

    /** Só os que já estão prontos no aparelho. */
    fun completed(): List<DlItem> =
        state.values.filter { it.status == "done" }.sortedByDescending { it.updatedAt }

    /** Existe algum download pronto? Evita filtrar e ordenar tudo só para o pontinho do sino. */
    fun hasCompleted(): Boolean = state.values.any { it.status == "done" }

    private fun statusOrder(s: String): Int = when (s) {
        "downloading" -> 0
        "waiting" -> 1
        "done" -> 2
        else -> 3
    }

    /** Apaga o arquivo interno e tira o item da lista. */
    fun delete(key: String) {
        val jobToCancel: Job?
        val callToCancel: okhttp3.Call?
        synchronized(lifecycleLock) {
            attempts.remove(key)
            jobToCancel = jobs.remove(key)
            callToCancel = calls.remove(key)
            val d = store.remove(key)
            val name = d?.file ?: fileNameFor(key)
            runCatching { File(dir, name).delete() }
            runCatching {
                dir.listFiles { f -> f.name.startsWith("$name.") && f.name.endsWith(".part") }
                    ?.forEach { it.delete() }
            }
            persist()
            publishRemove(key)
        }
        jobToCancel?.cancel()
        callToCancel?.cancel()
    }

    private fun notifyDone(d: DlItem) {
        if (!settings.notifications) return
        val ctx = context.applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = "netcine_downloads"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(channel, "Downloads", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Avisa quando um download termina."
                },
            )
        }
        val launch = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("open_downloads", true)
        val pi = PendingIntent.getActivity(
            ctx, d.key.hashCode(), launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Download concluído")
            .setContentText(d.label)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(8800 + (d.key.hashCode() and 0xFF), n) }
    }

    /** Baixar só quando estiver no Wi-Fi, para não gastar os dados do celular. */
    var wifiOnly: Boolean
        get() = settings.wifiOnlyDownload
        set(value) { settings.wifiOnlyDownload = value }

    /** Prefere a versão mais leve da fonte, para ocupar menos espaço. */
    var saver: Boolean
        get() = settings.saver
        set(value) { settings.saver = value }
}
