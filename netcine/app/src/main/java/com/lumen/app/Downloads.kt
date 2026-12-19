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
    /** "downloading", "done" ou "failed". */
    val status: String,
    /** 0 a 100; -1 quando o servidor não informa o tamanho. */
    val progress: Int,
    val file: String?,
    val message: String?,
    val updatedAt: Long,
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
                status = if (status == "done" && ok) "done" else "failed",
                progress = if (status == "done" && ok) 100 else 0,
                file = if (status == "done" && ok) file else null,
                message = message,
                updatedAt = o.optLong("updatedAt", 0L),
            )
            store[key] = item
            state[key] = item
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
                    .put("message", d.message ?: JSONObject.NULL).put("updatedAt", d.updatedAt),
            )
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }

    /** Atualiza a verdade interna e agenda o espelho da interface na thread principal. */
    private fun update(item: DlItem, save: Boolean = false) {
        store[item.key] = item
        if (save) persist()
        if (Looper.myLooper() == Looper.getMainLooper()) state[item.key] = item
        else main.post { state[item.key] = item }
    }

    private fun removeFromState(key: String) {
        store.remove(key)
        if (Looper.myLooper() == Looper.getMainLooper()) state.remove(key)
        else main.post { state.remove(key) }
    }

    /** Inicia o download e devolve true se foi aceito. */
    fun start(key: String, m: Meta, video: Video?, s: StreamItem): Boolean {
        val url = s.url.trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        if (url.substringBefore('?').endsWith(".m3u8", true)) return false // fluxo HLS não vira um arquivo só
        val prev = store[key]
        if (prev?.status == "downloading" || prev?.status == "done") return true
        val now = System.currentTimeMillis()
        val fileName = "netcine_" + key.hashCode().toString().replace('-', 'n') + ".mp4"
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
        )
        update(item, save = true)
        jobs[key]?.cancel()
        jobs[key] = scope.launch {
            runDownload(item, url, s.headers)
        }
        return true
    }

    private suspend fun runDownload(item: DlItem, url: String, headers: Map<String, String>) {
        val dest = File(dir, item.file ?: return)
        val part = File(dir, (item.file ?: return) + ".part")
        val started = System.currentTimeMillis()
        var lastPercent = Int.MIN_VALUE
        var lastState = 0L
        var lastSave = 0L
        try {
            if (settings.wifiOnlyDownload && !isOnWifi(context)) {
                throw IOException("Conecte-se ao Wi-Fi para baixar.")
            }
            val rb = Request.Builder().url(url)
            headers.forEach { (k, v) ->
                val lower = k.lowercase()
                if (lower !in setOf("host", "connection", "content-length", "range", "accept-encoding")) {
                    runCatching { rb.header(k, v) }
                }
            }
            if (headers.keys.none { it.equals("User-Agent", true) }) rb.header("User-Agent", Http.PLAYER_UA)
            if (headers.keys.none { it.equals("Accept-Language", true) }) rb.header("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8")
            val req = rb.build()
            val call = Http.mediaClient.newCall(req)
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IOException("Resposta vazia")
                    val total = body.contentLength()
                    dir.mkdirs()
                    part.delete()
                    var done = 0L
                    body.byteStream().use { input ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                if (n == 0) continue
                                out.write(buf, 0, n)
                                done += n
                                val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 99) else -1
                                val now = System.currentTimeMillis()
                                if (pct != lastPercent || now - lastState > 500L) {
                                    lastPercent = pct
                                    lastState = now
                                    val cur = store[item.key] ?: throw IOException("Download cancelado")
                                    val saveNow = now - lastSave >= 5_000L
                                    if (saveNow) lastSave = now
                                    update(cur.copy(progress = pct, updatedAt = started), save = saveNow)
                                }
                            }
                            out.flush()
                        }
                    }
                    if (part.length() <= 0L) throw IOException("Arquivo vazio")
                    if (dest.exists()) dest.delete()
                    if (!part.renameTo(dest)) {
                        part.copyTo(dest, overwrite = true)
                        part.delete()
                    }
                }
            } finally {
                runCatching { call.cancel() }
            }
            val cur = store[item.key] ?: return
            val done = cur.copy(
                status = "done", progress = 100, file = dest.name, message = null,
                updatedAt = System.currentTimeMillis(),
            )
            update(done, save = true)
            notifyDone(done)
        } catch (e: CancellationException) {
            runCatching { part.delete() }
            throw e
        } catch (e: Exception) {
            runCatching { part.delete() }
            val cur = store[item.key] ?: return
            val msg = when {
                e is IOException && (e.message ?: "").contains("Wi-Fi", true) -> "Conecte-se ao Wi-Fi para baixar."
                e is IOException && (e.message ?: "").startsWith("HTTP") -> "A fonte recusou o download (${e.message})."
                e is IOException && (e.message ?: "").contains("timeout", true) -> "A fonte demorou para responder."
                else -> "Não consegui baixar desta fonte."
            }
            update(cur.copy(status = "failed", progress = 0, message = msg, updatedAt = System.currentTimeMillis()), save = true)
        } finally {
            jobs.remove(item.key)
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

    private fun statusOrder(s: String): Int = when (s) {
        "downloading" -> 0
        "done" -> 1
        else -> 2
    }

    /** Apaga o arquivo interno e tira o item da lista. */
    fun delete(key: String) {
        jobs.remove(key)?.cancel()
        val d = store[key]
        d?.file?.let { f -> runCatching { File(dir, f).delete() } }
        runCatching { File(dir, "netcine_" + key.hashCode().toString().replace('-', 'n') + ".mp4.part").delete() }
        removeFromState(key)
        persist()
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
