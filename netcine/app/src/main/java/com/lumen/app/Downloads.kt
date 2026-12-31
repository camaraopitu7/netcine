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
import android.os.StatFs
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lumen.app.cast.CastHeaderPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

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
    /** Classificação indicativa, para o controle parental filtrar downloads e reprodução. */
    val ageRating: String? = null,
    /** UUID do perfil dono do download (vazio em itens legados, tratados como do aparelho). */
    val profileId: String = "",
    /** A fonte baixada foi identificada como dublada em português. */
    val dubbed: Boolean = false,
    /** Idiomas de áudio declarados pela fonte/faixa baixada (ex.: ["pt-br", "en"]). */
    val audioLanguages: List<String> = emptyList(),
) {
    val isEpisode: Boolean get() = season > 0 || episode > 0
    val label: String get() = if (isEpisode) "$name T$season:E$episode" else name
}

fun DlItem.toMeta() = Titles.localizeMeta(Meta(
    id = id, type = type, name = name, poster = poster,
    background = background, genres = genres, ageRating = ageRating,
))

/**
 * Baixa o vídeo para o armazenamento interno e privado do aplicativo
 * (`filesDir/downloads`): não aparece na galeria nem nos arquivos do aparelho,
 * e toca na hora, sem internet. Funciona com links diretos (mp4 e similares).
 */
private data class HlsByteRange(val header: String, val end: Long)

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
    /** Sinaliza fim da leitura inicial em segundo plano (evita mutações sobre store vazio). */
    private val loadLatch = java.util.concurrent.CountDownLatch(1)

    init {
        // Ler o JSON de downloads e varrer a pasta de parciais é E/S: sai da thread
        // principal e o espelho observável é preenchido nela ao terminar.
        scope.launch {
            try { load() } finally { loadLatch.countDown() }
        }
    }

    /** Garante que a leitura inicial terminou antes de mutar/consultar o disco. */
    private fun ensureLoaded() {
        if (loadLatch.count > 0) runCatching { loadLatch.await(3, TimeUnit.SECONDS) }
    }

    private fun load() {
        val raw = prefs.getString("items", null) ?: return
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return
        val loaded = ArrayList<DlItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val key = o.optString("key").takeIf { it.isNotBlank() } ?: continue
            val file = o.optString("file").takeIf { it.isNotBlank() }
            var status = o.optString("status", "failed")
            var message = o.optString("message").takeIf { it.isNotBlank() && it != "null" }
            // O app foi fechado no meio do download: volta para a fila e retoma
            // sozinho na próxima verificação (Wi-Fi/abertura do app), em vez de
            // obrigar a pessoa a baixar tudo de novo manualmente.
            if (status == "downloading") {
                status = "waiting"
                message = null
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
                ageRating = o.optString("ageRating").takeIf { it.isNotBlank() && it != "null" },
                profileId = o.optString("profileId").takeIf { it.isNotBlank() && it != "null" } ?: "",
                dubbed = o.optBoolean("dubbed", false),
                audioLanguages = o.optJSONArray("audioLanguages")?.let { a ->
                    (0 until a.length()).mapNotNull { i -> normalizeLangTag(a.optString(i)) }.distinct()
                }.orEmpty(),
            )
            store[key] = item
            loaded.add(item)
        }
        // Parciais (`.part`) de downloads ainda pendentes são mantidos para retomar
        // por Range na próxima tentativa. Só sobras de itens já concluídos/apagados
        // (ou pastas HLS inacabadas) são removidas.
        runCatching {
            val keepBases = store.values
                .filter { it.status == "waiting" || it.status == "failed" || it.status == "downloading" }
                .map { fileNameFor(it.key) }
                .toSet()
            dir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".part") || f.name.endsWith(".part.src")) {
                    val base = f.name.removeSuffix(".part.src").removeSuffix(".part")
                    if (f.isDirectory || base !in keepBases) f.deleteRecursively()
                }
            }
        }
        // Publica no mapa observável (thread principal) só o que não foi alterado/removido nesse meio-tempo.
        main.post {
            for (item in loaded) {
                if (store[item.key] === item && state[item.key] == null) state[item.key] = item
            }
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
                    .put("smart", d.smart).put("ageRating", d.ageRating ?: JSONObject.NULL)
                    .put("profileId", d.profileId)
                    .put("dubbed", d.dubbed)
                    .put("audioLanguages", JSONArray(d.audioLanguages)),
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

    /**
     * Fonte que pode ser baixada: progressivo (mp4 etc.) ou HLS (VOD, que vira uma
     * playlist + segmentos locais). DASH continua de fora; a classificação é a
     * mesma do player (MediaFormatPolicy).
     */
    private fun usableSource(s: StreamItem): Boolean {
        val url = s.url.trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        if (s.dash || MediaFormatPolicy.isDashUrl(url)) return false
        return true
    }

    private fun fileNameFor(key: String): String {
        // SHA-256 curto em vez de hashCode(): evita colisões entre títulos diferentes.
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
        return "netcine_$hash.mp4"
    }

    /** Espaço livre no armazenamento interno, com margem de segurança. */
    private fun availableBytes(): Long = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    private fun requireSpace(needed: Long) {
        val margin = 32L * 1024 * 1024
        if (needed > 0 && availableBytes() < needed + margin) {
            throw IOException("Sem espaço suficiente no aparelho.")
        }
    }

    /** Estado atual de um download, observável pela interface. */
    fun stateItem(key: String): DlItem? = state[key]

    /** Bytes que este download já ocupa no aparelho (pronto ou da tentativa atual). */
    fun sizeBytes(key: String): Long {
        ensureLoaded()
        val d = store[key] ?: return 0L
        if (d.status == "waiting") return 0L
        val name = d.file ?: fileNameFor(key)
        if (d.status == "done") return runCatching {
            val f = File(dir, name)
            // Fluxo HLS: o arquivo guardado é a playlist dentro de uma pasta; soma os segmentos.
            if (name.contains('/')) f.parentFile?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
            else f.length()
        }.getOrDefault(0L)
        val token = attempts[key] ?: return 0L
        return runCatching {
            val part = File(dir, "$name.part")
            if (part.isDirectory) part.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            else part.length()
        }.getOrDefault(0L)
    }

    /** Espaço ocupado por todos os downloads automáticos ("Downloads para você"). */
    fun smartBytes(): Long {
        ensureLoaded()
        return store.values.filter { it.smart }.sumOf { sizeBytes(it.key) }
    }

    /** Espaço ocupado pelos downloads automáticos de um perfil específico. */
    fun smartBytesFor(profileId: String): Long {
        if (profileId.isBlank()) return 0L
        ensureLoaded()
        return store.values.filter { it.smart && it.profileId == profileId }.sumOf { sizeBytes(it.key) }
    }

    /** Apaga os downloads (arquivos e registros) pertencentes a um perfil excluído. */
    fun deleteOwnedBy(profileId: String) {
        if (profileId.isBlank()) return
        items().filter { it.profileId == profileId }.forEach { delete(it.key) }
    }

    /** Itens que estão esperando o Wi-Fi para começar. */
    fun waiting(): List<DlItem> =
        state.values.filter { it.status == "waiting" }.sortedBy { it.updatedAt }

    /** Marca um pedido como "Aguardando Wi-Fi": começa sozinho quando o Wi-Fi conectar. */
    fun markWaiting(key: String, m: Meta, video: Video?, profileId: String = "") {
        ensureLoaded()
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
                ageRating = m.ageRating,
                profileId = profileId.ifBlank { cur?.profileId ?: "" },
                dubbed = cur?.dubbed == true,
                audioLanguages = cur?.audioLanguages.orEmpty(),
            )
            store[key] = item
            persist()
            publishState(item, token)
        }
    }

    /** Marca como falho sem apagar da lista (ex.: pedido aguardando Wi-Fi sem fonte utilizável). */
    fun fail(key: String, message: String) {
        ensureLoaded()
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
        force: Boolean = false, smart: Boolean = false, profileId: String = "",
        audioLang: String? = null,
    ): Boolean {
        val list = sources.filter { usableSource(it) }
        if (list.isEmpty()) return false
        ensureLoaded()
        val job: Job
        synchronized(lifecycleLock) {
            val prev = store[key]
            // Download concluído só é refeito com force=true (ex.: trocar a
            // faixa de áudio escolhida e baixar de novo no idioma certo).
            if (prev?.status == "downloading" || (prev?.status == "done" && !force)) return true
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
                ageRating = m.ageRating ?: prev?.ageRating,
                profileId = profileId.ifBlank { prev?.profileId ?: "" },
                dubbed = list.first().let { QualityPolicy.hasPtAudio(it) },
                audioLanguages = list.first().audioLanguages.mapNotNull { normalizeLangTag(it) }.distinct(),
            )
            attempts[key] = token
            jobs.remove(key)?.cancel()
            calls.remove(key)?.cancel()
            store[key] = item
            persist()
            publishState(item, token)
            job = scope.launch { runDownload(item, list, force, token, audioLang) }
            jobs[key] = job
        }
        // Só remove a própria entrada: um trabalho antigo cancelado não pode
        // apagar das jobs o download novo que acabou de começar.
        job.invokeOnCompletion { if (jobs[key] === job) jobs.remove(key) }
        return true
    }

    private suspend fun runDownload(
        item: DlItem, sources: List<StreamItem>, force: Boolean = false, token: Long, audioLang: String? = null,
    ) {
        val name = item.file ?: return
        // Parcial com nome estável por item: sobrevive a reinícios, quedas de Wi-Fi
        // e permite retomar por Range. Tentativas antigas nunca apagam o parcial
        // de uma tentativa nova porque só mexem nele se ainda forem atuais.
        val part = File(dir, "$name.part")
        val started = System.currentTimeMillis()
        try {
            if (!force && settings.wifiOnlyDownload && !isOnWifi(context)) {
                throw IOException("Conecte-se ao Wi-Fi para baixar.")
            }
            requireSpace(1L)
            var lastError: Exception? = null
            var usedSource: StreamItem? = null
            var usedAudioTag: String? = null
            for (src in sources) {
                currentCoroutineContext().ensureActive()
                if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
                if (!force && settings.wifiOnlyDownload && !isOnWifi(context)) {
                    throw IOException("Conecte-se ao Wi-Fi para baixar.")
                }
                try {
                    val srcUrl = src.url.trim()
                    val hlsSrc = src.hls || MediaFormatPolicy.isHlsUrl(srcUrl)
                    if (hlsSrc) {
                        usedAudioTag = downloadHls(item, src, part, started, token, force, audioLang)
                    } else {
                        try {
                            downloadFrom(item, src, part, started, token, force)
                        } catch (e: IOException) {
                            // O link dizia ser progressivo, mas o servidor devolveu HLS.
                            if ((e.message ?: "").equals("HLS", ignoreCase = true)) {
                                usedAudioTag = downloadHls(item, src, part, started, token, force, audioLang)
                            } else {
                                throw e
                            }
                        }
                    }
                    lastError = null
                    usedSource = src
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
                    lastError = e
                }
            }
            currentCoroutineContext().ensureActive()
            if (lastError != null) throw lastError
            val isHls = part.isDirectory
            if (!part.exists()) throw IOException("Arquivo vazio")
            if (!isHls && part.length() <= 0L) throw IOException("Arquivo vazio")
            val baseName = name.removeSuffix(".mp4")
            val destDir = File(dir, baseName)
            val dest = if (isHls) File(destDir, "index.m3u8") else File(dir, name)
            val stored = if (isHls) "${destDir.name}/${dest.name}" else dest.name
            var done: DlItem? = null
            synchronized(lifecycleLock) {
                if (attempts[item.key] != token) return
                if (isHls) {
                    if (destDir.exists()) destDir.deleteRecursively()
                    if (!part.renameTo(destDir)) {
                        part.copyRecursively(destDir, overwrite = true)
                        runCatching { part.deleteRecursively() }
                    }
                    runCatching { File(part.path + ".src").delete() }
                } else {
                    runCatching { File(part.path + ".src").delete() }
                    if (dest.exists()) dest.delete()
                    if (!part.renameTo(dest)) {
                        try {
                            part.copyTo(dest, overwrite = true)
                        } finally {
                            runCatching { part.delete() }
                        }
                    }
                }
                val cur = store[item.key] ?: run {
                    runCatching { if (isHls) destDir.deleteRecursively() else dest.delete() }
                    return
                }
                val usedLangs = usedSource?.let { src ->
                    val base = src.audioLanguages.mapNotNull { normalizeLangTag(it) }.distinct()
                    if (base.isNotEmpty()) base else cur.audioLanguages
                } ?: cur.audioLanguages
                val finalLangs = (usedLangs + listOfNotNull(usedAudioTag?.let { normalizeLangTag(it) })).distinct()
                val next = cur.copy(
                    status = "done", progress = 100, file = stored, message = null,
                    updatedAt = System.currentTimeMillis(),
                    dubbed = (usedSource?.let { QualityPolicy.hasPtAudio(it) } ?: cur.dubbed) ||
                        finalLangs.any { isPortugueseTag(it) },
                    audioLanguages = finalLangs,
                )
                store[item.key] = next
                persist()
                publishState(next, token)
                done = next
            }
            done?.let { notifyDone(it) }
        } catch (e: CancellationException) {
            // O cancelamento pelo usuário já remove os arquivos em delete(); uma
            // substituição por nova tentativa mantém o parcial para retomar.
            throw e
        } catch (e: Exception) {
            if (isCurrent(item.key, token) && part.isDirectory) {
                // HLS inacabado não é retomado; começa do zero na próxima tentativa.
                runCatching { part.deleteRecursively() }
                runCatching { File(part.path + ".src").delete() }
            }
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
                    e is IOException && (e.message ?: "").contains("ao vivo", true) -> "Transmissão ao vivo não pode ser baixada."
                    e is IOException && (e.message ?: "").contains("HLS", true) -> "Não consegui baixar esta transmissão HLS."
                    e is IOException && (e.message ?: "").contains("Sem espaço", true) -> "Sem espaço suficiente no aparelho para este download."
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

    /** Cabeçalhos da fonte para o destino: credenciais só seguem para o mesmo host. */
    private fun sourceRequest(url: String, s: StreamItem, range: String? = null): Request {
        val originHost = runCatching { java.net.URI(s.url.trim()).host }.getOrNull().orEmpty()
        val targetHost = runCatching { java.net.URI(url).host }.getOrNull().orEmpty()
        val filtered = CastHeaderPolicy.filter(s.headers, targetHost, originHost)
        val rb = Request.Builder().url(url)
        filtered.forEach { (k, v) ->
            val lower = k.lowercase(Locale.ROOT)
            if (lower != "accept-encoding" && lower != "content-length" && lower != "host") {
                runCatching { rb.header(k, v) }
            }
        }
        if (s.headers.keys.none { it.equals("User-Agent", true) }) rb.header("User-Agent", Http.PLAYER_UA)
        if (filtered.keys.none { it.equals("Accept-Language", true) }) rb.header("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8")
        range?.let { rb.header("Range", it) }
        return rb.build()
    }

    /**
     * Executa uma chamada OkHttp registrada no item: cancelar o job (ou apagar o
     * download) cancela a chamada bloqueada em execute()/read() imediatamente.
     */
    private suspend fun <T> withCall(
        item: DlItem, token: Long, request: Request,
        block: suspend (okhttp3.Response) -> T,
    ): T {
        val call = Http.mediaClient.newCall(request)
        synchronized(lifecycleLock) {
            if (attempts[item.key] != token) {
                runCatching { call.cancel() }
                throw CancellationException("Download cancelado")
            }
            calls[item.key] = call
        }
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) runCatching { call.cancel() }
        }
        try {
            call.execute().use { resp ->
                if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
                return block(resp)
            }
        } finally {
            cancelHandle.dispose()
            synchronized(lifecycleLock) {
                if (calls[item.key] === call) calls.remove(item.key)
            }
            runCatching { call.cancel() }
        }
    }

    /** Baixa de uma fonte específica; só retorna normalmente se o arquivo for vídeo de verdade. */
    private suspend fun downloadFrom(item: DlItem, s: StreamItem, part: File, started: Long, token: Long, force: Boolean) {
        val url = s.url.trim()
        if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
        val marker = File(part.path + ".src")
        if (part.isDirectory) runCatching { part.deleteRecursively() }
        val previousUrl = runCatching { if (marker.exists() && marker.isFile) marker.readText() else null }.getOrNull()
        if (previousUrl != null && previousUrl != url) {
            runCatching { part.delete() }
            runCatching { marker.delete() }
        }
        if (part.exists() && !marker.exists()) runCatching { part.delete() }
        // Só retoma se o parcial for da mesma URL; servidores sem Range (200)
        // recomeçam do zero naturalmente abaixo.
        val existing = if (part.isFile && part.length() > 0L && previousUrl == url) part.length() else 0L
        if (!marker.exists() && isCurrent(item.key, token)) runCatching { marker.writeText(url) }
        val rb = sourceRequest(url, s, if (existing > 0L) "bytes=$existing-" else null)
        withCall(item, token, rb) { resp ->
            if (resp.code == 416 && existing > 0L) {
                runCatching { part.delete() }
                throw IOException("HTTP 416")
            }
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Resposta vazia")
            // Vários links de episódio expiram e passam a devolver uma página
            // HTML/JSON no lugar do vídeo; isso não pode virar um .mp4 quebrado.
            val ctype = (resp.header("Content-Type") ?: "").substringBefore(';').trim().lowercase(Locale.ROOT)
            if (ctype.startsWith("text/") || ctype.contains("html") || ctype.contains("json") ||
                ctype.contains("xml") || ctype.contains("zip") || ctype.startsWith("image/") ||
                ctype.startsWith("audio/") || ctype.contains("pdf")
            ) {
                throw IOException(if (ctype.contains("zip")) "ZIP" else "HTML")
            }
            val finalPath = resp.request.url.toString().substringBefore('?').trimEnd('/')
            if (finalPath.endsWith(".m3u8", true)) throw IOException("HLS")
            val contentRange = resp.header("Content-Range") ?: ""
            val resuming = existing > 0L && resp.code == 206 && contentRange.startsWith("bytes $existing-", ignoreCase = true)
            if (!resuming && existing > 0L) {
                // 206 com intervalo diferente do pedido não pode ser emendado no parcial.
                if (resp.code == 206) throw IOException("Download recusado (HTTP 206 fora do intervalo).")
                runCatching { part.delete() }
            }
            val length = body.contentLength()
            val total = if (resuming) existing + (if (length > 0L) length else 0L) else length
            val needed = if (resuming && total > 0L) total - existing else total
            if (needed > 0L) requireSpace(needed)
            dir.mkdirs()
            var done = if (resuming) existing else 0L
            var lastPercent = Int.MIN_VALUE
            var lastState = 0L
            var lastSave = 0L
            var first = !resuming
            FileOutputStream(part, resuming).use { rawOut ->
                val out = BufferedOutputStream(rawOut)
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
                        // Wi-Fi caiu no meio do download: interrompe agora e deixa
                        // "Aguardando Wi-Fi" em vez de continuar gastando dados móveis.
                        if (!force && settings.wifiOnlyDownload && !isOnWifi(context)) throw IOException("Wi-Fi caiu")
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        if (first) {
                            first = false
                            val head = String(buf, 0, minOf(n, 32), Charsets.ISO_8859_1)
                                .trimStart('\uFEFF', ' ', '\n', '\r', '\t').lowercase(Locale.ROOT)
                            if (head.startsWith("#extm3u")) throw IOException("HLS")
                            if (head.startsWith("<!doctype") || head.startsWith("<html") ||
                                head.startsWith("<?xml") || head.startsWith("<head") || head.startsWith("<body")
                            ) throw IOException("HTML")
                            if (head.startsWith("pk\u0003\u0004")) throw IOException("ZIP")
                        }
                        out.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0L) ((done * 100) / total).toInt().coerceIn(0, 99) else -1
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
            if (total > 0L && done < total) throw IOException("Download incompleto")
        }
    }

    private fun resolveUri(base: String, ref: String): String {
        val r = ref.trim()
        return runCatching { java.net.URI(base.trim()).resolve(r).toString() }.getOrElse { r }
    }

    /** Lê os atributos `CHAVE=valor` (com aspas e vírgulas) de uma tag HLS. */
    private fun hlsAttrs(tag: String): Map<String, String> {
        val body = tag.substringAfter(':', "")
        val out = HashMap<String, String>()
        var i = 0
        while (i < body.length) {
            val eq = body.indexOf('=', i)
            if (eq < 0) break
            val key = body.substring(i, eq).trim().uppercase(Locale.ROOT)
            var j = eq + 1
            while (j < body.length && body[j] == ' ') j++
            val value: String
            if (j < body.length && body[j] == '"') {
                val end = body.indexOf('"', j + 1)
                if (end < 0) {
                    value = body.substring(j + 1)
                    j = body.length
                } else {
                    value = body.substring(j + 1, end)
                    j = end + 1
                }
            } else {
                val comma = body.indexOf(',', j)
                if (comma < 0) {
                    value = body.substring(j)
                    j = body.length
                } else {
                    value = body.substring(j, comma)
                    j = comma
                }
            }
            out[key] = value.trim()
            val next = body.indexOf(',', j)
            if (next < 0) break
            i = next + 1
        }
        return out
    }

    private fun hlsExt(url: String, fallback: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        val name = path.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        val ext = if (dot >= 0) name.substring(dot + 1).lowercase(Locale.ROOT) else ""
        return when (ext) {
            "ts", "mp4", "m4s", "aac", "mp3", "vtt", "webm", "m4a", "m4v" -> ".$ext"
            else -> fallback
        }
    }

    private fun hlsByteRange(spec: String?, url: String, lastUrl: String?, lastEnd: Long): HlsByteRange? {
        if (spec.isNullOrBlank()) return null
        val length = spec.substringBefore('@').trim().toLongOrNull() ?: throw IOException("HLS com intervalo inválido")
        if (length <= 0L) throw IOException("HLS com intervalo inválido")
        val offset = if (spec.contains('@')) {
            spec.substringAfter('@').trim().toLongOrNull() ?: throw IOException("HLS com intervalo inválido")
        } else if (url == lastUrl) {
            lastEnd + 1L
        } else {
            0L
        }
        if (offset < 0L) throw IOException("HLS com intervalo inválido")
        return HlsByteRange("bytes=$offset-${offset + length - 1L}", offset + length - 1L)
    }

    /** IV padrão do HLS: número de sequência do segmento em 128 bits big-endian. */
    private fun hlsSequenceIv(seq: Long): ByteArray {
        val iv = ByteArray(16)
        var v = seq
        for (i in 15 downTo 8) {
            iv[i] = (v and 0xFF).toByte()
            v = v ushr 8
        }
        return iv
    }

    private fun hlsHexIv(hex: String): ByteArray {
        val clean = hex.trim().removePrefix("0x").removePrefix("0X")
        val padded = clean.padStart(32, '0')
        if (padded.length != 32 || !padded.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            throw IOException("IV HLS inválido")
        }
        val out = ByteArray(16)
        for (i in 0 until 16) out[i] = padded.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        return out
    }

    private suspend fun fetchHlsKey(item: DlItem, token: Long, url: String, s: StreamItem): ByteArray =
        withCall(item, token, sourceRequest(url, s)) { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            // Chave AES-128 tem 16 bytes; teto curto evita carregar resposta abusiva.
            val bytes = resp.body?.boundedBytes(4L * 1024L) ?: throw IOException("Resposta vazia")
            if (bytes.size != 16) throw IOException("Chave HLS inválida")
            bytes
        }

    private suspend fun fetchHlsText(item: DlItem, token: Long, url: String, s: StreamItem): String {
        val text = withCall(item, token, sourceRequest(url, s)) { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Resposta vazia")
            val ctype = (resp.header("Content-Type") ?: "").substringBefore(';').trim().lowercase(Locale.ROOT)
            if (ctype.startsWith("image/") || ctype.contains("zip") || ctype.contains("pdf")) throw IOException("HTML")
            val out = java.io.ByteArrayOutputStream()
            val input = body.byteStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) {
                    out.write(buf, 0, n)
                    if (out.size() > 4 * 1024 * 1024) throw IOException("HLS")
                }
            }
            String(out.toByteArray(), Charsets.UTF_8)
        }
        if (!text.trimStart('\uFEFF', ' ', '\n', '\r', '\t').startsWith("#EXTM3U", ignoreCase = true)) {
            throw IOException("HTML")
        }
        return text
    }

    /** Baixa um arquivo do HLS (chave/init/segmento), descriptografando AES-128 quando aplicável. */
    private suspend fun downloadHlsFile(
        item: DlItem, token: Long, url: String, s: StreamItem, range: String?,
        dest: File, key: ByteArray?, iv: ByteArray?, force: Boolean,
    ) {
        withCall(item, token, sourceRequest(url, s, range)) { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            // BYTERANGE exige 206; um 200 traria o arquivo inteiro e corromperia o segmento.
            if (range != null && resp.code != 206) throw IOException("HLS sem suporte a intervalo")
            val body = resp.body ?: throw IOException("Resposta vazia")
            val ctype = (resp.header("Content-Type") ?: "").substringBefore(';').trim().lowercase(Locale.ROOT)
            if (ctype.startsWith("text/") || ctype.contains("html") || ctype.contains("json") ||
                ctype.contains("xml") || ctype.contains("zip") || ctype.startsWith("image/") ||
                ctype.contains("pdf")
            ) {
                throw IOException("HTML")
            }
            val total = body.contentLength()
            if (total > 0L) requireSpace(total)
            dest.parentFile?.mkdirs()
            val cipher = if (key != null && iv != null) {
                Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                    init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                }
            } else {
                null
            }
            val raw = FileOutputStream(dest, false)
            val out = if (cipher != null) CipherOutputStream(BufferedOutputStream(raw), cipher) else BufferedOutputStream(raw)
            out.use { o ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var any = false
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
                        if (!force && settings.wifiOnlyDownload && !isOnWifi(context)) throw IOException("Wi-Fi caiu")
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) {
                            o.write(buf, 0, n)
                            any = true
                        }
                    }
                    o.flush()
                    if (!any) throw IOException("Resposta vazia")
                }
            }
        }
    }

    /**
     * Baixa um fluxo HLS VOD inteiro para uma pasta local: escolhe a melhor
     * variante do master, trata áudio separado (EXT-X-MEDIA/AUDIO=) com a mesma
     * hierarquia de idioma do player, resolve URLs relativas, baixa
     * init/segmentos (com AES-128 + IV explícito ou por sequência) e grava uma
     * playlist local sem chaves nem URLs remotas, tocável offline.
     */
    private suspend fun downloadHls(
        item: DlItem, s: StreamItem, part: File, started: Long, token: Long, force: Boolean,
        audioLang: String? = null,
    ): String? {
        val entryUrl = s.url.trim()
        if (!isCurrent(item.key, token)) throw CancellationException("Download cancelado")
        // HLS sempre recomeça do zero: o parcial é uma pasta com playlist/segmentos.
        runCatching { part.deleteRecursively() }
        runCatching { File(part.path + ".src").delete() }
        val text0 = fetchHlsText(item, token, entryUrl, s)
        val master = HlsAudioPolicy.parse(text0, entryUrl)
        if (master == null) {
            val lines = text0.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            downloadHlsMediaPlaylist(item, s, entryUrl, lines, part, started, token, force)
            return null
        }
        val chosen = HlsAudioPolicy.chooseVariant(master, audioLang)
            ?: throw IOException("HLS sem variante de vídeo")
        val videoUrl = chosen.url
        val videoLines = fetchHlsText(item, token, videoUrl, s)
            .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (videoLines.any { it.startsWith("#EXT-X-STREAM-INF", true) }) {
            throw IOException("HLS com variantes aninhadas não suportado")
        }
        val group = chosen.audioGroup?.let { g -> master.audio.filter { it.groupId == g } }.orEmpty()
        val audio = chosen.audioGroup?.let { HlsAudioPolicy.chooseAudio(group, audioLang) }
            ?.takeIf { !it.uri.isNullOrBlank() }
        if (audio == null) {
            downloadHlsMediaPlaylist(item, s, videoUrl, videoLines, part, started, token, force)
            return null
        }
        val audioUrl = audio.uri ?: throw IOException("HLS sem URI de áudio")
        val audioLines = fetchHlsText(item, token, audioUrl, s)
            .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (audioLines.any { it.startsWith("#EXT-X-STREAM-INF", true) }) {
            throw IOException("HLS com variantes aninhadas não suportado")
        }
        val videoDir = File(part, "video")
        val audioDir = File(part, "audio")
        downloadHlsMediaPlaylist(item, s, videoUrl, videoLines, videoDir, started, token, force)
        downloadHlsMediaPlaylist(item, s, audioUrl, audioLines, audioDir, started, token, force)
        part.mkdirs()
        val safeName = audio.name.replace("\"", "'").replace("\n", " ").replace("\r", " ").ifBlank { "Áudio" }
        val tag = normalizeLangTag(audio.tag)
        val masterOut = StringBuilder()
        masterOut.append("#EXTM3U\n")
        masterOut.append("#EXT-X-VERSION:7\n")
        masterOut.append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"")
            .append(safeName).append("\",DEFAULT=YES,AUTOSELECT=YES")
        if (!tag.isNullOrBlank()) masterOut.append(",LANGUAGE=\"").append(tag).append("\"")
        masterOut.append(",URI=\"audio/index.m3u8\"\n")
        masterOut.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(chosen.bandwidth.coerceAtLeast(1L))
            .append(",AUDIO=\"audio\"\n")
        masterOut.append("video/index.m3u8\n")
        File(part, "index.m3u8").writeText(masterOut.toString(), Charsets.UTF_8)
        if (!tag.isNullOrBlank()) {
            mutate(item.key, token, save = false) { cur ->
                cur.copy(
                    audioLanguages = (cur.audioLanguages + tag).distinct(),
                    dubbed = cur.dubbed || isPortugueseLang(tag),
                )
            }
        }
        return tag
    }

    /** Baixa uma playlist de mídia HLS (vídeo ou áudio) para [outDir]/index.m3u8. */
    private suspend fun downloadHlsMediaPlaylist(
        item: DlItem, s: StreamItem, mediaUrl: String, lines: List<String>,
        outDir: File, started: Long, token: Long, force: Boolean,
    ) {
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF", true) }) {
            throw IOException("HLS com variantes aninhadas não suportado")
        }
        if (lines.none { it.equals("#EXT-X-ENDLIST", ignoreCase = true) }) {
            throw IOException("HLS ao vivo não pode ser baixado")
        }
        val totalSegments = lines.count { !it.startsWith("#") }
        if (totalSegments <= 0) throw IOException("HLS sem segmentos")
        outDir.mkdirs()
        if (!outDir.isDirectory) throw IOException("HLS sem espaço para os segmentos")

        val versionLine = lines.firstOrNull { it.startsWith("#EXT-X-VERSION:", true) }?.substringAfter(":")?.trim()
            ?.takeIf { it.toIntOrNull() != null }
        val declaredTarget = lines.firstOrNull { it.startsWith("#EXT-X-TARGETDURATION:", true) }
            ?.substringAfter(":")?.trim()?.toIntOrNull()
        val mediaSeq = lines.firstOrNull { it.startsWith("#EXT-X-MEDIA-SEQUENCE:", true) }
            ?.substringAfter(":")?.trim()?.toLongOrNull() ?: 0L
        val independent = lines.any { it.equals("#EXT-X-INDEPENDENT-SEGMENTS", ignoreCase = true) }

        val body = StringBuilder()
        var seq = mediaSeq
        var keyMethod: String? = null
        var keyUri: String? = null
        var keyIvHex: String? = null
        val keyCache = HashMap<String, ByteArray>()
        var currentMapLine: String? = null
        var lastEmittedMap: String? = null
        var mapCount = 0
        var pendingExtinf: String? = null
        var pendingRange: String? = null
        var pendingDiscontinuity = false
        var lastRangeUrl: String? = null
        var lastRangeEnd = 0L
        var doneSeg = 0
        var maxDur = 0.0
        var lastPercent = Int.MIN_VALUE
        var lastState = 0L
        var lastSave = 0L

        for (line in lines) {
            when {
                line.startsWith("#EXTINF:", true) -> {
                    pendingExtinf = line
                    val d = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()
                    if (d != null && d > maxDur) maxDur = d
                }
                line.startsWith("#EXT-X-BYTERANGE:", true) -> {
                    pendingRange = line.substringAfter(':').trim()
                }
                line.equals("#EXT-X-DISCONTINUITY", ignoreCase = true) -> {
                    pendingDiscontinuity = true
                }
                line.startsWith("#EXT-X-KEY:", true) -> {
                    val attrs = hlsAttrs(line)
                    val method = (attrs["METHOD"] ?: "NONE").uppercase(Locale.ROOT)
                    when (method) {
                        "NONE" -> {
                            keyMethod = null
                            keyUri = null
                            keyIvHex = null
                        }
                        "AES-128" -> {
                            val uri = attrs["URI"] ?: throw IOException("HLS sem URI de chave")
                            keyMethod = "AES-128"
                            keyUri = resolveUri(mediaUrl, uri)
                            keyIvHex = attrs["IV"]?.trim()?.takeIf { it.isNotEmpty() }
                        }
                        else -> throw IOException("HLS com criptografia não suportada")
                    }
                }
                line.startsWith("#EXT-X-MAP:", true) -> {
                    val attrs = hlsAttrs(line)
                    val uri = attrs["URI"] ?: throw IOException("HLS sem mapa de mídia")
                    val mapUrl = resolveUri(mediaUrl, uri)
                    val mapRangeSpec = attrs["BYTERANGE"]
                    val rng = if (!mapRangeSpec.isNullOrBlank()) hlsByteRange(mapRangeSpec, mapUrl, null, 0L) else null
                    var mapKey: ByteArray? = null
                    var mapIv: ByteArray? = null
                    if (keyMethod == "AES-128") {
                        val ku = keyUri ?: throw IOException("HLS sem chave")
                        var cached = keyCache[ku]
                        if (cached == null) {
                            cached = fetchHlsKey(item, token, ku, s)
                            keyCache[ku] = cached
                        }
                        mapKey = cached
                        val ivHex = keyIvHex
                        mapIv = if (ivHex != null) hlsHexIv(ivHex) else hlsSequenceIv(seq)
                    }
                    val localName = "init_${mapCount.toString().padStart(2, '0')}${hlsExt(mapUrl, ".mp4")}"
                    mapCount++
                    downloadHlsFile(item, token, mapUrl, s, rng?.header, File(outDir, localName), mapKey, mapIv, force)
                    currentMapLine = "#EXT-X-MAP:URI=\"$localName\""
                }
                line.startsWith("#") -> {
                    // Demais tags (versão, alvo, sequência, data etc.) são reescritas no cabeçalho.
                }
                else -> {
                    val segUrl = resolveUri(mediaUrl, line)
                    val rng = hlsByteRange(pendingRange, segUrl, lastRangeUrl, lastRangeEnd)
                    if (rng != null) {
                        lastRangeUrl = segUrl
                        lastRangeEnd = rng.end
                    } else {
                        lastRangeUrl = null
                        lastRangeEnd = 0L
                    }
                    var segKey: ByteArray? = null
                    var segIv: ByteArray? = null
                    if (keyMethod == "AES-128") {
                        val ku = keyUri ?: throw IOException("HLS sem chave")
                        var cached = keyCache[ku]
                        if (cached == null) {
                            cached = fetchHlsKey(item, token, ku, s)
                            keyCache[ku] = cached
                        }
                        segKey = cached
                        val ivHex = keyIvHex
                        segIv = if (ivHex != null) hlsHexIv(ivHex) else hlsSequenceIv(seq)
                    }
                    if (pendingDiscontinuity) {
                        body.append("#EXT-X-DISCONTINUITY\n")
                        pendingDiscontinuity = false
                    }
                    if (currentMapLine != null && currentMapLine != lastEmittedMap) {
                        body.append(currentMapLine).append('\n')
                        lastEmittedMap = currentMapLine
                    }
                    body.append(pendingExtinf ?: "#EXTINF:0,").append('\n')
                    pendingExtinf = null
                    pendingRange = null
                    val segName = "seg_${doneSeg.toString().padStart(5, '0')}${hlsExt(segUrl, ".ts")}"
                    downloadHlsFile(item, token, segUrl, s, rng?.header, File(outDir, segName), segKey, segIv, force)
                    body.append(segName).append('\n')
                    doneSeg++
                    seq++
                    val pct = ((doneSeg * 100) / totalSegments).coerceIn(0, 99)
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
            }
        }
        if (doneSeg <= 0) throw IOException("HLS sem segmentos")
        val header = StringBuilder()
        header.append("#EXTM3U\n")
        header.append("#EXT-X-VERSION:").append(versionLine ?: if (mapCount > 0) "7" else "3").append('\n')
        val target = declaredTarget ?: maxDur.let { kotlin.math.ceil(it).toInt().coerceAtLeast(1) }
        header.append("#EXT-X-TARGETDURATION:").append(target).append('\n')
        header.append("#EXT-X-MEDIA-SEQUENCE:0\n")
        if (independent) header.append("#EXT-X-INDEPENDENT-SEGMENTS\n")
        header.append("#EXT-X-PLAYLIST-TYPE:VOD\n")
        body.append("#EXT-X-ENDLIST\n")
        File(outDir, "index.m3u8").writeText(header.toString() + body.toString(), Charsets.UTF_8)
    }

    /** Endereço local (file://) do arquivo baixado, se o download terminou. */
    fun localUri(key: String): String? {
        ensureLoaded()
        val d = store[key] ?: return null
        if (d.status != "done") return null
        val f = File(dir, d.file ?: return null)
        // Impede que um nome adulterado nas preferências aponte para fora da pasta de downloads.
        val base = runCatching { dir.canonicalFile }.getOrNull() ?: return null
        val real = runCatching { f.canonicalFile }.getOrNull() ?: return null
        if (!real.path.startsWith(base.path + File.separator)) return null
        if (!real.exists() || real.length() <= 0L) return null
        return Uri.fromFile(real).toString()
    }

    fun isStarted(key: String): Boolean {
        ensureLoaded()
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
        ensureLoaded()
        val jobToCancel: Job?
        val callToCancel: okhttp3.Call?
        synchronized(lifecycleLock) {
            attempts.remove(key)
            jobToCancel = jobs.remove(key)
            callToCancel = calls.remove(key)
            val d = store.remove(key)
            val name = d?.file ?: fileNameFor(key)
            deleteDownloadFiles(name)
            persist()
            publishRemove(key)
        }
        jobToCancel?.cancel()
        callToCancel?.cancel()
    }

    /** Apaga o arquivo final (ou a pasta HLS), o parcial e todos os `.part` daquele download. */
    private fun deleteDownloadFiles(name: String) {
        runCatching {
            val f = File(dir, name)
            if (f.isDirectory) f.deleteRecursively() else f.delete()
            // Pasta HLS (index.m3u8 dentro de uma pasta própria).
            if (name.endsWith(".m3u8", true)) File(dir, name).parentFile?.let { parent ->
                if (parent.parentFile?.canonicalPath == dir.canonicalPath) parent.deleteRecursively()
            }
        }
        runCatching {
            val top = name.substringBefore('/')
            val base = top.removeSuffix(".mp4")
            // Parcial atual (`<arquivo>.part`), marcador de URL e parciais antigos por tentativa.
            File(dir, "$top.part").deleteRecursively()
            File(dir, "$top.part.src").delete()
            File(dir, base).takeIf { !name.contains('/') && it.isDirectory }?.deleteRecursively()
            dir.listFiles { f ->
                (f.name.startsWith("$top.") || f.name.startsWith("$base.")) &&
                    (f.name.endsWith(".part") || f.name.endsWith(".part.src"))
            }?.forEach { it.deleteRecursively() }
        }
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
        InternalLaunch.putExtra(launch, ctx)
        val pi = PendingIntent.getActivity(
            ctx, d.key.hashCode(), launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Download concluído")
            .setContentText(d.label)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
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
