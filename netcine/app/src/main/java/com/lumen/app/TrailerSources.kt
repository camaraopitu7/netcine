package com.lumen.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Metadados da folha de miniaturas (uma grade fixa de quadros ao longo do vídeo) para a prévia da barra. */
class TrailerPreview(
    val url: String,
    val headers: Map<String, String>,
    val durationMs: Long,
) {
    val cols: Int = 10
    val rows: Int = 10
}

/**
 * Endereço direto de um trailer, com os cabeçalhos que o servidor exige.
 * Quando [audioUrl] existe, [url] é só o vídeo (DASH) e o player junta os dois;
 * [rangeRequired] pede ao cliente da mídia para enviar Range já na posição 0.
 */
class TrailerStream(
    val url: String,
    val hls: Boolean,
    val headers: Map<String, String>,
    val expiresAt: Long,
    val preview: TrailerPreview? = null,
    val audioUrl: String? = null,
    val audioHeaders: Map<String, String> = emptyMap(),
    val rangeRequired: Boolean = false,
)

/**
 * Trailers e clipes de vídeo de fontes públicas de terceiros, sem depender de vídeo
 * hospedado em plataforma de terceiros que bloqueia a reprodução:
 * Dailymotion (busca pública + canais oficiais + HLS) e canais oficiais brasileiros
 * no YouTube (InnerTube, vídeo+áudio DASH) como fontes principais, e Internet
 * Archive como reserva para trailers clássicos e de domínio público em MP4 direto.
 */
object TrailerSources {
    private class Reply(val body: String, val setCookies: List<String>, val code: Int = 200)

    private const val DEFAULT_DM_API = "https://api.dailymotion.com"
    private const val DEFAULT_DM_WEB = "https://www.dailymotion.com"
    private const val DEFAULT_YT_BASE = "https://www.youtube.com"
    // Chave pública do app WEB do YouTube usada pelo InnerTube (não é segredo).
    private const val YT_KEY = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
    // Cliente do player InnerTube para obter os formatos DASH (vídeo+áudio).
    // O cliente IOS_PRODUCER devolve os formatos em uma única chamada e as URLs
    // resultantes aceitam qualquer Range (inclusive o áudio inteiro além do
    // primeiro MiB). O cliente IOS antigo limitava o áudio ao primeiro bloco de
    // 1 MiB e recusava o resto com 403, deixando o trailer carregando/pulando.
    private const val YT_PRODUCER_VERSION = "0.147.945"
    private const val YT_PRODUCER_UA =
        "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    // Reserva: o VISIONOS devolve os formatos em duas chamadas (a primeira traz
    // o visitorData e a segunda, com X-Goog-Visitor-Id, devolve os formatos).
    private const val YT_VISIONOS_VERSION = "1.02"
    private const val YT_VISIONOS_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
    /**
     * Range inicial aberto pedido ao CDN do YouTube quando o player não manda
     * um Range: `bytes=0-` satisfaz os CDNs que exigem Range e devolve o arquivo
     * inteiro (206 com o tamanho total), sem o corte artificial de 1 MiB que
     * fazia o extrator de MP4 receber EOF no meio do vídeo.
     */
    internal const val YT_INITIAL_RANGE = "bytes=0-"
    // Donos verificados de portais de cinema no Dailymotion (IDs estáveis; o
    // screenname "ingresso.com" com ponto não funciona no endpoint /user).
    private val DM_OFFICIAL_OWNERS = listOf("xo8br", "Filmow", "x1h2ya9")
    @Volatile private var dmApiBase: String = DEFAULT_DM_API
    @Volatile private var dmWebBase: String = DEFAULT_DM_WEB
    @Volatile private var ytBase: String = DEFAULT_YT_BASE

    /**
     * Só para testes instrumentados: aponta as chamadas do Dailymotion e do
     * YouTube ao MockWebServer local. Em produção os valores ficam nos padrões acima.
     */
    fun setEndpointsForTest(apiBase: String?, webBase: String?) {
        dmApiBase = (apiBase ?: DEFAULT_DM_API).trimEnd('/')
        dmWebBase = (webBase ?: DEFAULT_DM_WEB).trimEnd('/')
        ytBase = (webBase ?: DEFAULT_YT_BASE).trimEnd('/')
    }

    /** Limpa caches de memória e preferências de trailers entre testes. */
    fun resetForTest(clearPrefs: Boolean = false) {
        setEndpointsForTest(null, null)
        queryCache.clear()
        ownerQueryCache.clear()
        ytQueryCache.clear()
        cache.clear()
        failedAt.clear()
        inflight.clear()
        titleCache.clear()
        filmstripCache.evictAll()
        filmstripFailed.clear()
        filmstripInflight.clear()
        ytFailStreak = 0
        ytBlockedUntil = 0L
        ytSearchFailStreak = 0
        ytSearchBlockedUntil = 0L
        lastPrefsPrune = 0L
        if (clearPrefs) prefs?.edit()?.clear()?.commit()
    }

    // Cliente curto para busca e metadados. Os cookies são tratados na mão (viram
    // cabeçalho "Cookie" no player), porque o CDN do Dailymotion exige o cookie
    // emitido pelo próprio metadata junto com Referer e Origin.
    // O Dispatcher próprio acompanha o searchGate (6 buscas ao mesmo tempo): o
    // limite padrão de 5 por host fazia uma sexta busca esperar na fila do OkHttp,
    // consumindo o tempo limite antes mesmo de a requisição sair.
    private val http: OkHttpClient = Http.openClient.newBuilder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 48
            maxRequestsPerHost = 12
        })
        .cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    /** Cliente do player para os streams de trailer (sem callTimeout, cookie manual). */
    val mediaClient: OkHttpClient = Http.mediaClient.newBuilder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 8
        })
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    /**
     * Cliente de mídia do YouTube/DASH: quando o player não manda Range, manda
     * um Range aberto a partir da posição 0 (`bytes=0-`). O CDN devolve 206 com
     * o tamanho total do arquivo, então o player e o cache leem o MP4 inteiro;
     * um Range fechado (ex.: `bytes=0-1048575`) fazia o OkHttpDataSource tratar
     * o fim do bloco como fim do arquivo e quebrava o MP4 com EOFException.
     * Em seeks/leituras seguintes o próprio OkHttpDataSource manda o Range
     * exato da posição pedida.
     */
    val ytMediaClient: OkHttpClient = mediaClient.newBuilder()
        .addNetworkInterceptor { chain ->
            val req = chain.request()
            if (req.header("Range") == null) {
                chain.proceed(req.newBuilder().header("Range", YT_INITIAL_RANGE).build())
            } else {
                chain.proceed(req)
            }
        }
        .build()

    fun mediaClientFor(stream: TrailerStream): OkHttpClient =
        if (stream.rangeRequired) ytMediaClient else mediaClient

    private val cache = ConcurrentHashMap<String, TrailerStream>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val inflight = ConcurrentHashMap<String, CompletableDeferred<TrailerStream?>>()
    // Falha recente evita repetir à toa em segundo plano, mas dura pouco: um
    // timeout de rede não pode condenar um trailer válido por vários minutos.
    // O player em primeiro plano ignora esse bloqueio (force = true).
    private const val FAILED_TTL_MS = 20_000L
    private const val RESOLVE_TIMEOUT_MS = 8_000L
    private val filmstripCache = LruCache<String, Bitmap>(8)
    private val filmstripFailed = ConcurrentHashMap<String, Long>()
    private val filmstripInflight = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()
    private const val FILMSTRIP_DISK_MAX = 24
    @Volatile private var appContext: android.content.Context? = null

    private class CachedQuery(val at: Long, val list: List<TrailerClip>)

    /** Poda caches de memória para o uso prolongado do app não crescer sem limite. */
    private fun pruneCaches() {
        val now = System.currentTimeMillis()
        if (cache.size > 120) cache.forEach { (k, v) -> if (v.expiresAt <= now) cache.remove(k, v) }
        if (failedAt.size > 120) failedAt.forEach { (k, t) -> if (now - t > 10 * 60_000L) failedAt.remove(k, t) }
        if (filmstripFailed.size > 80) filmstripFailed.forEach { (k, t) -> if (now - t > 10 * 60_000L) filmstripFailed.remove(k, t) }
        if (titleCache.size > 300) titleCache.clear()
        pruneQueryCache(queryCache)
        pruneQueryCache(ownerQueryCache)
        pruneQueryCache(ytQueryCache)
        prunePrefs(now)
    }

    @Volatile private var lastPrefsPrune = 0L

    /**
     * Remove das preferências listas de trailers vencidas e títulos localizados
     * antigos: sem isso as chaves `l6:`, `listAt:` e `tt_` ficavam para sempre.
     * Roda no máximo a cada 6 h e sempre fora da thread principal (chamado por pruneCaches).
     */
    private fun prunePrefs(now: Long) {
        val p = prefs ?: return
        if (now - lastPrefsPrune < 6 * 3600_000L) return
        lastPrefsPrune = now
        runCatching {
            val all = p.all
            val ed = p.edit()
            var changed = false
            val listCut = now - SpeedTuning.trailerListCache.maxStaleMs
            val titleCut = now - 30L * 24 * 3600_000L
            for (k in all.keys) {
                when {
                    k.startsWith("list:l6:") -> {
                        val key = k.removePrefix("list:l6:")
                        val at = p.getLong("listAt:l6:$key", 0L)
                        if (at > 0L && at < listCut) {
                            ed.remove(k).remove("listAt:l6:$key")
                            changed = true
                        }
                    }
                    k.startsWith("listAt:l6:") -> {
                        val key = k.removePrefix("listAt:l6:")
                        val v = runCatching { all[k] as? Long }.getOrNull() ?: 0L
                        if (v > 0L && v < listCut) {
                            ed.remove(k).remove("list:l6:$key")
                            changed = true
                        }
                    }
                    k.startsWith("tt_") -> {
                        val key = k.removePrefix("tt_")
                        val at = p.getLong("ta_$key", 0L)
                        if (at > 0L && at < titleCut) {
                            ed.remove(k).remove("ta_$key")
                            changed = true
                        }
                    }
                }
            }
            if (changed) ed.apply()
        }
    }

    private fun pruneQueryCache(map: ConcurrentHashMap<String, CachedQuery>) {
        if (map.size <= 800) return
        val cutoff = System.currentTimeMillis() - 30 * 60_000L
        map.keys.toList().forEach { k ->
            map[k]?.let { if (it.at < cutoff) map.remove(k, it) }
        }
        if (map.size > 800) map.clear()
    }

    private val queryCache = ConcurrentHashMap<String, CachedQuery>()
    private val ownerQueryCache = ConcurrentHashMap<String, CachedQuery>()
    private val ytQueryCache = ConcurrentHashMap<String, CachedQuery>()
    private val searchGate = Semaphore(8)
    private val ownerGate = Semaphore(6)
    private val ytGate = Semaphore(4)
    private val archiveGate = Semaphore(2)
    private val titleGate = Semaphore(3)
    private val jwGate = Semaphore(2)
    private val titleCache = ConcurrentHashMap<String, List<String>>()
    @Volatile private var ytFailStreak = 0
    @Volatile private var ytBlockedUntil = 0L
    @Volatile private var ytSearchFailStreak = 0
    @Volatile private var ytSearchBlockedUntil = 0L
    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            appContext = context.applicationContext
            prefs = AppPrefs.open(context.applicationContext, "netcine_trailers")
        }
    }

    // v2: títulos localizados do JustWatch entram junto com o Wikidata; o prefixo
    // novo ignora os nomes antigos guardados no aparelho, que não tinham esses títulos.
    private fun titleKey(name: String, imdbId: String?): String =
        "v2:" + (imdbId?.lowercase() ?: "n:" + name.trim().lowercase())

    /** Títulos já localizados (original + português), guardados no aparelho. */
    fun cachedTitles(name: String, imdbId: String?): List<String>? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        val key = titleKey(clean, imdbId)
        titleCache[key]?.let { return it }
        val raw = prefs?.getString("tt_$key", null) ?: return null
        val list = raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (list.isEmpty()) return null
        titleCache[key] = list
        return list
    }

    /**
     * Nome original + títulos em português do Brasil (e variações usadas nas buscas).
     * O título localizado vem do JustWatch (título no Brasil) e do Wikidata (rótulo
     * pt-BR/pt e artigo da Wikipédia em português); o tradutor só entra como reserva
     * quando nenhum deles deu um nome localizado e o título tem mais de uma palavra,
     * para nomes próprios (ex.: "Wicked") não virarem tradução literal errada.
     * A primeira chamada pode levar alguns segundos; depois fica guardada no aparelho.
     */
    suspend fun titles(name: String, imdbId: String?, year: String? = null): List<String> {
        val clean = name.trim()
        if (clean.isEmpty()) return emptyList()
        // Nomes curados (pt ↔ en) entram antes de qualquer serviço: "Duna" ↔ "Dune",
        // "Round 6" ↔ "Squid Game", "Avatar: A Lenda de Aang" ↔ "Avatar: The Last Airbender".
        val known = Titles.titleSearchNames(clean)
        fun withKnown(list: List<String>): List<String> {
            val merged = LinkedHashSet<String>()
            known.forEach { merged += it }
            list.forEach { v -> v.trim().takeIf { it.isNotEmpty() }?.let { merged += it } }
            return merged.toList()
        }
        cachedTitles(clean, imdbId)?.let { return withKnown(it) }
        val key = titleKey(clean, imdbId)
        val now = System.currentTimeMillis()
        val tried = prefs?.getLong("ta_$key", 0L) ?: 0L
        if (tried > 0 && now - tried < 12 * 60 * 60_000L) return withKnown(emptyList())

        val multiWord = SearchRank.tokens(clean).size >= 2
        val triple = coroutineScope {
            val wd = async {
                runCatching { withTimeoutOrNull(2_800) { wikidataTitles(imdbId) } }
                    .getOrNull().orEmpty()
            }
            val jw = async {
                runCatching { withTimeoutOrNull(2_600) { justwatchTitles(clean, imdbId, year) } }
                    .getOrNull().orEmpty()
            }
            val tr = async {
                if (multiWord && Translator.looksEnglish(clean)) {
                    runCatching { withTimeoutOrNull(2_200) { Translator.translate(clean) } }.getOrNull()
                } else null
            }
            Triple(wd.await(), jw.await(), tr.await())
        }
        val normClean = SearchRank.norm(clean)
        val jwVariants = triple.second
            .filter { it.isNotBlank() && it.length in 2..80 && SearchRank.norm(it) != normClean }
            .distinctBy { SearchRank.norm(it) }
        val wikiAliases = triple.first
            .filter { it.isNotBlank() && it.length in 2..80 && SearchRank.norm(it) != normClean }
            .distinctBy { SearchRank.norm(it) }
        val translatorAlias = triple.third
            ?.takeIf { it.isNotBlank() && it.length <= 80 && SearchRank.norm(it) != normClean }
        val out = LinkedHashSet<String>()
        known.forEach { out += it }
        out += clean
        jwVariants.take(4).forEach { out += it }
        wikiAliases.take(3).forEach { out += it }
        if (jwVariants.isEmpty() && wikiAliases.isEmpty()) translatorAlias?.let { out += it }

        val list = withKnown(out.toList())
        val found = list.size > 1
        if (found) {
            titleCache[key] = list
            if (titleCache.size > 300) titleCache.clear()
        }
        val ed = prefs?.edit() ?: return list
        if (found) ed.putString("tt_$key", list.joinToString("\n"))
        ed.putLong("ta_$key", now).apply()
        return list
    }

    /**
     * Título em português do Brasil pelo catálogo do JustWatch (país BR, idioma pt) e
     * as variações úteis para a busca ("Duna: Parte Dois", "A Casa do Dragão"...).
     */
    private suspend fun justwatchTitles(name: String, imdbId: String?, year: String?): List<String> = jwGate.withPermit {
        val query = "query S(\$country:Country!, \$language:Language!, \$first:Int!, \$searchQuery:String!) { " +
            "popularTitles(country:\$country, first:\$first, filter:{searchQuery:\$searchQuery}) { edges { node { " +
            "... on Movie { content(country:\$country, language:\$language){ title originalTitle originalReleaseYear externalIds { imdbId } } } " +
            "... on Show { content(country:\$country, language:\$language){ title originalTitle originalReleaseYear externalIds { imdbId } } } " +
            "} } } }"
        val body = JSONObject().put("query", query).put(
            "variables",
            JSONObject().put("country", "BR").put("language", "pt").put("first", 6).put("searchQuery", name),
        ).toString()
        val req = Request.Builder()
            .url("https://apis.justwatch.com/graphql")
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", Http.PLAYER_UA)
            .header("Accept", "application/json")
            .header("Accept-Language", "pt-BR,pt;q=0.9")
            .build()
        val reply = get(req) ?: return@withPermit emptyList()
        val edges = runCatching {
            JSONObject(reply.body).optJSONObject("data")?.optJSONObject("popularTitles")?.optJSONArray("edges")
        }.getOrNull() ?: return@withPermit emptyList()
        class Node(val title: String, val original: String, val year: String, val imdb: String)
        val nodes = ArrayList<Node>()
        for (i in 0 until edges.length()) {
            val c = edges.optJSONObject(i)?.optJSONObject("node")?.optJSONObject("content") ?: continue
            val title = c.optString("title").trim()
            if (title.isEmpty()) continue
            nodes += Node(
                title = title,
                original = c.optString("originalTitle").trim(),
                year = c.opt("originalReleaseYear")?.takeIf { it != JSONObject.NULL }?.toString()?.take(4).orEmpty(),
                imdb = c.optJSONObject("externalIds")?.optString("imdbId").orEmpty().trim(),
            )
        }
        if (nodes.isEmpty()) return@withPermit emptyList()
        val wantImdb = imdbId?.trim()?.lowercase().orEmpty()
        val wantName = SearchRank.norm(name)
        val wantYear = year?.take(4)?.takeIf { it.length == 4 }
        var hit = if (wantImdb.isNotEmpty()) nodes.firstOrNull { it.imdb.equals(wantImdb, true) } else null
        if (hit == null) {
            hit = nodes.firstOrNull {
                (SearchRank.norm(it.original) == wantName || SearchRank.norm(it.title) == wantName) &&
                    (wantYear == null || it.year.isEmpty() || it.year == wantYear)
            }
        }
        if (hit == null) {
            hit = nodes.firstOrNull { SearchRank.norm(it.original) == wantName || SearchRank.norm(it.title) == wantName }
        }
        val chosen = hit ?: return@withPermit emptyList()
        localizedVariants(chosen.title, name)
    }

    private val VARIANT_GENERIC = setOf(
        "parte", "part", "temporada", "season", "capitulo", "episodio", "volume", "vol",
        "de", "do", "da", "the", "of", "a", "o", "e", "1", "2", "3", "4", "5",
    )
    private val DASH_SPLIT = Regex("^(.+?)\\s+[-–—]\\s+(.+)$")
    private val PART_START = Regex("^(parte|part|chapter|capitulo)\\b", RegexOption.IGNORE_CASE)

    /**
     * Variações de um título localizado que aparecem de verdade nos títulos dos
     * trailers: sem o parêntese do título original, depois dos dois-pontos, depois
     * do travessão quando o prefixo repete o nome original e com espaços no lugar do hífen.
     */
    private fun localizedVariants(pt: String?, orig: String): List<String> {
        val base = pt?.trim().orEmpty()
        if (base.isEmpty()) return emptyList()
        val origNorm = SearchRank.clipTokens(orig).joinToString(" ")
        val origToks = SearchRank.clipTokens(orig)
        val seen = HashSet<String>()
        val out = ArrayList<Pair<String, Int>>()
        fun add(raw: String?, pri: Int) {
            val s = raw?.trim()?.trim('-', '–', '—', ':', '|')?.replace(Regex("\\s+"), " ") ?: return
            if (s.length < 2) return
            val n = SearchRank.clipTokens(s).joinToString(" ")
            if (n.isEmpty() || n == origNorm || !seen.add(n)) return
            out += s to pri
        }
        val noParen = base.replace(Regex("\\s*\\([^)]*\\)\\s*$"), "").trim()
        add(noParen, 0)
        for (b in listOf(base, noParen).distinct()) {
            val colon = b.indexOf(": ")
            if (colon > 0) {
                val suf = b.substring(colon + 2).trim()
                val toks = SearchRank.clipTokens(suf)
                if (toks.any { it.length >= 3 && it !in VARIANT_GENERIC }) add(suf, 1)
            }
            DASH_SPLIT.find(b)?.let { m ->
                val pre = m.groupValues[1].trim()
                val suf = m.groupValues[2].trim()
                // "Malvadas - Parte 1" também é buscado só como "Malvadas".
                if (PART_START.containsMatchIn(suf)) add(pre, 1)
                val prefToks = SearchRank.clipTokens(pre).filter { it.length >= 3 }
                if (prefToks.any { p -> origToks.any { o -> o == p || (p.length >= 4 && o.startsWith(p)) } }) add(suf, 1)
            }
            add(Regex("(\\p{L})-(?=\\p{L})").replace(b) { it.groupValues[1] + " " }, 2)
            add(b, 3)
        }
        out.sortWith(compareBy<Pair<String, Int>> { it.second }.thenByDescending { it.first.length })
        return out.map { it.first }.take(5)
    }

    private suspend fun wikidataTitles(imdbId: String?): List<String> = titleGate.withPermit {
        if (imdbId.isNullOrBlank()) return@withPermit emptyList()
        val searchUrl = "https://www.wikidata.org/w/api.php?" + buildString {
            append("action=query&list=search&format=json&origin=*&srlimit=1&srsearch=")
            append(Uri.encode("haswbstatement:P345=$imdbId"))
        }
        val qid = runCatching {
            JSONObject(httpGet(searchUrl) ?: return@withPermit emptyList())
                .optJSONObject("query")?.optJSONArray("search")
                ?.optJSONObject(0)?.optString("title")
        }.getOrNull()?.takeIf { it.startsWith("Q") } ?: return@withPermit emptyList()
        val entityUrl = "https://www.wikidata.org/w/api.php?" + buildString {
            append("action=wbgetentities&format=json&origin=*&sitefilter=ptwiki&languages=pt-br|pt&props=sitelinks|labels&ids=")
            append(Uri.encode(qid))
        }
        val entity = runCatching {
            JSONObject(httpGet(entityUrl) ?: return@withPermit emptyList())
                .optJSONObject("entities")?.optJSONObject(qid)
        }.getOrNull() ?: return@withPermit emptyList()
        val labels = entity.optJSONObject("labels")
        val labelBr = labels?.optJSONObject("pt-br")?.optString("value")?.trim().orEmpty()
        val labelPt = labels?.optJSONObject("pt")?.optString("value")?.trim().orEmpty()
        val sitelink = entity.optJSONObject("sitelinks")?.optJSONObject("ptwiki")?.optString("title")
            ?.replace(Regex("\\s*\\([^)]*\\)\\s*$"), "")?.trim().orEmpty()
        listOf(labelBr, labelPt, sitelink).filter { it.isNotBlank() }.distinct()
    }

    private suspend fun httpGet(url: String): String? =
        runCatching { withTimeoutOrNull(2_800) { Http.get(url, retries = 1) } }.getOrNull()

    // Lista de trailers já escolhida para um título, guardada por dias para abrir
    // os detalhes sem esperar a busca (política em SpeedTuning.trailerListCache).

    // v6: só trailers oficiais/confiáveis (estúdios, distribuidoras, streaming e
    // portais parceiros), sem canais de TV/YouTube de terceiros. Listas antigas
    // (v5) são descartadas sozinhas depois da atualização.
    private const val LIST_PREFIX = "l6:"
    private fun listKey(key: String) = "list:$LIST_PREFIX$key"
    private fun listAtKey(key: String) = "listAt:$LIST_PREFIX$key"

    private fun listVerdict(p: android.content.SharedPreferences, key: String): CacheVerdict {
        if (p.getString(listKey(key), null) == null) return CacheVerdict.MISS
        return SpeedTuning.trailerListCache.verdict(System.currentTimeMillis() - p.getLong(listAtKey(key), 0L))
    }

    /** Vale a pena revalidar a lista guardada em segundo plano? */
    fun cachedListNeedsRefresh(key: String): Boolean {
        val p = prefs ?: return false
        return SpeedTuning.trailerListCache.needsRefresh(listVerdict(p, key))
    }

    fun cachedList(key: String): List<TrailerClip>? {
        val p = prefs ?: return null
        // Stale-while-revalidate: a lista guardada vale por até 14 dias; depois
        // de 2 dias o app ainda abre na hora e revalida em segundo plano.
        if (!SpeedTuning.trailerListCache.usable(listVerdict(p, key))) return null
        val raw = p.getString(listKey(key), null) ?: return null
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return null
        val out = ArrayList<TrailerClip>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            out += TrailerClip(
                id = id,
                title = o.optString("title"),
                sourceTitle = o.optString("sourceTitle").takeIf { it.isNotBlank() && it != "null" },
                description = o.optString("description").takeIf { it.isNotBlank() && it != "null" },
                duration = o.optString("duration").takeIf { it.isNotBlank() && it != "null" },
                durationSeconds = o.optInt("durationSeconds", 0),
                season = if (o.has("season") && !o.isNull("season")) o.optInt("season") else null,
                poster = o.optString("poster").takeIf { it.isNotBlank() && it != "null" },
                source = o.optString("source"),
                directUrl = o.optString("directUrl").takeIf { it.isNotBlank() && it != "null" },
                language = o.optString("language").takeIf { it.isNotBlank() && it != "null" },
                owner = o.optString("owner").takeIf { it.isNotBlank() && it != "null" },
                verified = o.optBoolean("verified", false),
                views = o.optLong("views", 0L),
                spam = o.optBoolean("spam", false),
                audioPtBr = o.optBoolean("audioPtBr", false),
            )
        }
        return out.takeIf { it.isNotEmpty() }
    }

    fun saveList(key: String, list: List<TrailerClip>) {
        val p = prefs ?: return
        if (list.isEmpty()) return
        val arr = JSONArray()
        list.take(12).forEach { c ->
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("title", c.title)
                put("sourceTitle", c.sourceTitle ?: JSONObject.NULL)
                put("description", c.description ?: JSONObject.NULL)
                put("duration", c.duration ?: JSONObject.NULL)
                put("durationSeconds", c.durationSeconds)
                put("season", c.season ?: JSONObject.NULL)
                put("poster", c.poster ?: JSONObject.NULL)
                put("source", c.source)
                put("directUrl", c.directUrl ?: JSONObject.NULL)
                put("language", c.language ?: JSONObject.NULL)
                put("owner", c.owner ?: JSONObject.NULL)
                put("verified", c.verified)
                put("views", c.views)
                put("spam", c.spam)
                put("audioPtBr", c.audioPtBr)
            })
        }
        p.edit().putString(listKey(key), arr.toString()).putLong(listAtKey(key), System.currentTimeMillis()).apply()
    }

    fun removeList(key: String) {
        prefs?.edit()?.remove(listKey(key))?.remove(listAtKey(key))?.apply()
    }

    private fun streamKey(id: String) = "ts::$id"

    // Versão do cache de endereços: a 2 invalida URLs DASH antigas (cliente IOS),
    // cujo áudio era recusado com 403 depois do primeiro MiB. É só cache efêmero:
    // o próximo pedido resolve um endereço novo sem tocar em dados do usuário.
    private const val STREAM_CACHE_VERSION = 2

    private fun streamToJson(s: TrailerStream): String = JSONObject().apply {
        put("v", STREAM_CACHE_VERSION)
        put("url", s.url)
        put("hls", s.hls)
        put("expiresAt", s.expiresAt)
        put("headers", JSONObject(s.headers))
        put("audioUrl", s.audioUrl ?: JSONObject.NULL)
        if (s.audioHeaders.isNotEmpty()) put("audioHeaders", JSONObject(s.audioHeaders))
        put("rangeRequired", s.rangeRequired)
        s.preview?.let { p ->
            put("preview", JSONObject().apply {
                put("url", p.url)
                put("headers", JSONObject(p.headers))
                put("durationMs", p.durationMs)
            })
        }
    }.toString()

    private fun streamFromJson(raw: String): TrailerStream? = runCatching {
        val o = JSONObject(raw)
        if (o.optInt("v", 0) != STREAM_CACHE_VERSION) return null
        val url = o.optString("url")
        if (url.isBlank()) return null
        fun headersOf(obj: JSONObject?): Map<String, String> {
            val out = HashMap<String, String>()
            obj?.keys()?.forEach { k -> out[k] = obj.optString(k) }
            return out
        }
        val preview = o.optJSONObject("preview")?.let { p ->
            val pu = p.optString("url")
            if (pu.isBlank()) null else TrailerPreview(
                url = pu,
                headers = headersOf(p.optJSONObject("headers")),
                durationMs = p.optLong("durationMs", 0L),
            )
        }
        TrailerStream(
            url = url,
            hls = o.optBoolean("hls", false),
            headers = headersOf(o.optJSONObject("headers")),
            expiresAt = o.optLong("expiresAt", 0L),
            preview = preview,
            audioUrl = o.optString("audioUrl").takeIf { it.isNotBlank() && it != "null" },
            audioHeaders = headersOf(o.optJSONObject("audioHeaders")),
            rangeRequired = o.optBoolean("rangeRequired", false),
        )
    }.getOrNull()

    private fun saveStream(id: String, s: TrailerStream) {
        val p = prefs ?: return
        runCatching {
            val e = p.edit()
            e.putString(streamKey(id), streamToJson(s))
            // Poda simples: quando há muitos endereços guardados, remove os vencidos.
            if (p.all.size > 220) {
                val now = System.currentTimeMillis()
                p.all.keys.filter { it.startsWith("ts::") }.forEach { k ->
                    val v = streamFromJson(p.getString(k, null) ?: "")
                    if (v == null || v.expiresAt <= now) e.remove(k)
                }
            }
            e.apply()
        }
    }

    private fun removeStream(id: String) {
        cache.remove(id)
        prefs?.edit()?.remove(streamKey(id))?.apply()
    }

    /** Já resolvido e ainda válido, para o player abrir sem esperar rede (memória ou disco). */
    fun cached(id: String): TrailerStream? {
        val now = System.currentTimeMillis()
        cache[id]?.let { s ->
            if (s.expiresAt > now) return s
            cache.remove(id)
        }
        val p = prefs ?: return null
        val raw = p.getString(streamKey(id), null) ?: return null
        val saved = streamFromJson(raw) ?: run {
            p.edit().remove(streamKey(id)).apply()
            return null
        }
        if (saved.expiresAt <= now) {
            p.edit().remove(streamKey(id)).apply()
            return null
        }
        cache[id] = saved
        return saved
    }

    /** Endereço perto de expirar: vale a pena renovar antes de o player precisar. */
    fun needsRefresh(id: String, now: Long = System.currentTimeMillis()): Boolean {
        val s = cached(id) ?: return false
        if (s.expiresAt == Long.MAX_VALUE) return false
        return s.expiresAt - now <= SpeedTuning.TRAILER_STREAM_REFRESH_WINDOW_MS
    }

    private fun filmstripFile(ctx: android.content.Context, url: String): java.io.File =
        java.io.File(java.io.File(ctx.cacheDir, "filmstrip"), Integer.toHexString(url.hashCode()) + ".img")

    private fun trimFilmstripDisk(dir: java.io.File) {
        runCatching {
            val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
            if (files.size <= FILMSTRIP_DISK_MAX) return
            files.take(files.size - FILMSTRIP_DISK_MAX).forEach { it.delete() }
        }
    }

    /**
     * Baixa (uma vez por trailer, em cache de memória e em disco) a folha de
     * miniaturas usada para mostrar o quadro exato enquanto a barra de progresso
     * é arrastada. No disco ela sobrevive a fechar e reabrir o app.
     */
    suspend fun loadFilmstrip(preview: TrailerPreview?): Bitmap? {
        val p = preview ?: return null
        if (p.url.isBlank()) return null
        filmstripCache.get(p.url)?.let { return it }
        val ctx = appContext
        val disk = ctx?.let { filmstripFile(it, p.url) }
        if (disk != null && disk.exists() && disk.length() > 0L) {
            val saved = withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(disk.absolutePath) }.getOrNull()
            }
            if (saved != null) {
                filmstripCache.put(p.url, saved)
                disk.setLastModified(System.currentTimeMillis())
                return saved
            }
        }
        val bad = filmstripFailed[p.url]
        if (bad != null && System.currentTimeMillis() - bad < 10 * 60_000L) return null
        // Single-flight: duas telas/pedidos do mesmo filme não baixam a folha duas vezes.
        val mine = CompletableDeferred<Bitmap?>()
        val existing = filmstripInflight.putIfAbsent(p.url, mine)
        if (existing != null) return existing.await()
        var got: Bitmap? = null
        try {
            got = withContext(Dispatchers.IO) {
                runCatching {
                    val b = Request.Builder().url(p.url)
                    p.headers.forEach { (k, v) -> b.header(k, v) }
                    mediaClient.newCall(b.build()).execute().use { r ->
                        if (!r.isSuccessful) return@use null
                        val bytes = r.body?.boundedBytes(4L * 1024L * 1024L) ?: return@use null
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@use null
                        if (disk != null) runCatching {
                            disk.parentFile?.mkdirs()
                            disk.writeBytes(bytes)
                            trimFilmstripDisk(disk.parentFile!!)
                        }
                        bmp
                    }
                }.getOrNull()
            }
            if (got != null) filmstripCache.put(p.url, got) else {
                filmstripFailed[p.url] = System.currentTimeMillis()
                pruneCaches()
            }
            return got
        } finally {
            mine.complete(got)
            filmstripInflight.remove(p.url, mine)
        }
    }

    /** Quadro [index] (0..99) recortado da folha 10x10, ou null se a imagem não servir. */
    fun frameOf(sheet: Bitmap?, index: Int): Bitmap? {
        val src = sheet ?: return null
        val cols = 10
        val rows = 10
        val fw = src.width / cols
        val fh = src.height / rows
        if (fw <= 0 || fh <= 0) return null
        val idx = index.coerceIn(0, cols * rows - 1)
        return runCatching {
            Bitmap.createBitmap(src, (idx % cols) * fw, (idx / cols) * fh, fw, fh)
        }.getOrNull()
    }

    /** Esquece o endereço quando o servidor recusou, evitando insistir por alguns minutos. */
    fun forget(id: String) {
        removeStream(id)
        failedAt[id] = System.currentTimeMillis()
    }

    /** Libera uma nova tentativa imediata (botão "Tentar de novo"). */
    fun reset(id: String) {
        removeStream(id)
        failedAt.remove(id)
    }

    /** GET de JSON/texto: só considera resposta 2xx (erro HTTP vira null). */
    private suspend fun get(req: Request): Reply? =
        fetchReply(http, req)?.takeIf { it.code in 200..299 }

    /**
     * GET cancelável em qualquer cliente (o timeout da coroutine cancela a chamada de verdade).
     * Devolve também respostas de erro, com código e corpo, para quem precisa distinguir
     * "recusado" (403/404) de "sem rede/timeout" (null).
     */
    private suspend fun fetchReply(client: OkHttpClient, req: Request): Reply? = suspendCancellableCoroutine { cont ->
        val call = client.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    val body = try {
                        r.body?.boundedText().orEmpty()
                    } catch (_: Throwable) {
                        null
                    }
                    if (cont.isActive) {
                        if (body == null) cont.resume(null)
                        else cont.resume(Reply(body, r.headers("Set-Cookie"), r.code))
                    }
                }
            }
        })
    }

    private fun jstr(o: JSONObject, key: String): String? = when {
        o.isNull(key) -> null
        else -> when (val v = o.opt(key)) {
            is String -> v.takeIf { it.isNotBlank() && it != "null" }
            is JSONArray -> if (v.length() > 0) v.optString(0).takeIf { it.isNotBlank() } else null
            else -> null
        }
    }

    private fun fmtDuration(seconds: Int): String? {
        if (seconds <= 0) return null
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(java.util.Locale.US, "%d:%02d", m, s)
    }

    private fun fmtDurationSeconds(raw: String?): String? =
        fmtDuration(raw?.toDoubleOrNull()?.toInt() ?: 0)

    /**
     * Busca vídeos no Dailymotion pela API pública (sem chave). Devolve o título
     * original em [TrailerClip.title]/[TrailerClip.sourceTitle]; o ViewModel
     * aplica os rótulos ("Trailer oficial", "Temporada 2"...).
     */
    suspend fun searchDailymotion(
        query: String,
        limit: Int = 8,
        timeoutMs: Long = 4_000L,
    ): List<TrailerClip>? {
        val count = limit.coerceIn(1, 20)
        val key = query.trim().lowercase() + "|" + count
        val now = System.currentTimeMillis()
        queryCache[key]?.let { c ->
            val ttl = if (c.list.isEmpty()) 3 * 60_000L else 20 * 60_000L
            if (now - c.at < ttl) return c.list
        }
        // Falha de rede/timeout devolve null (não é cacheada como busca vazia):
        // antes uma oscilação virava "sem trailer" por minutos.
        // O tempo limite começa só depois de obter a vaga no searchGate: esperar na
        // fila não pode virar timeout de rede e condenar um título válido.
        val out: List<TrailerClip> = searchGate.withPermit {
            val fetched = if (timeoutMs > 0L) {
                withTimeoutOrNull(timeoutMs) { fetchDailymotion(query, count) }
            } else {
                fetchDailymotion(query, count)
            }
            fetched ?: return@withPermit null
        } ?: return null
        queryCache[key] = CachedQuery(System.currentTimeMillis(), out)
        if (queryCache.size > 400) {
            val cutoff = now - 30 * 60_000L
            queryCache.keys.toList().forEach { k ->
                queryCache[k]?.let { if (it.at < cutoff) queryCache.remove(k) }
            }
        }
        return out
    }

    private suspend fun fetchDailymotion(query: String, count: Int): List<TrailerClip>? {
        val url = "$dmApiBase/videos?search=${Uri.encode(query)}" +
            "&fields=id,title,description,duration,thumbnail_720_url,language,owner.screenname,owner.verified,views_total&limit=$count&sort=relevance"
        return fetchDailymotionList(url, markVerified = false)
    }

    private suspend fun fetchDailymotionList(url: String, markVerified: Boolean): List<TrailerClip>? =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", Http.PLAYER_UA)
                .header("Accept", "application/json")
                .build()
            val reply = get(req) ?: return@withContext null
            val arr = runCatching { JSONObject(reply.body).optJSONArray("list") }.getOrNull()
                ?: return@withContext null
            val list = ArrayList<TrailerClip>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val vid = jstr(o, "id") ?: continue
                val title = jstr(o, "title") ?: continue
                val duration = if (o.isNull("duration")) 0 else o.optInt("duration", 0)
                val poster = jstr(o, "thumbnail_720_url")
                val lang = jstr(o, "language")
                val owner = jstr(o, "owner.screenname")
                // Selo de verificado só vale para canais oficiais/confiáveis: um
                // canal de TV ou criador verificado não vira "fonte oficial".
                val trustedOwner = TrailerPolicy.isTrustedTrailerOwner(owner)
                val verified = trustedOwner &&
                    (markVerified || o.optBoolean("owner.verified", false))
                val views = o.optLong("views_total", 0L)
                val descRaw = jstr(o, "description")
                val creator = TrailerPolicy.isCreatorSpam(descRaw, verified)
                list += TrailerClip(
                    id = "dm:$vid",
                    title = title,
                    sourceTitle = title,
                    description = descRaw,
                    duration = fmtDuration(duration),
                    durationSeconds = duration,
                    poster = poster,
                    source = "Dailymotion",
                    language = lang,
                    owner = owner,
                    verified = verified,
                    views = views,
                    spam = creator,
                )
            }
            list
        }

    /**
     * Busca dentro dos canais oficiais brasileiros do Dailymotion (AdoroCinema,
     * Filmow e Ingresso.com), em paralelo e com cache por dono+consulta. Devolve
     * null quando todas as fontes falharam; lista (mesmo vazia) quando ao menos
     * uma respondeu.
     */
    suspend fun searchDailymotionOfficial(
        query: String,
        limit: Int = 5,
        timeoutMs: Long = 3_000L,
    ): List<TrailerClip>? = coroutineScope {
        val count = limit.coerceIn(1, 10)
        val parts = DM_OFFICIAL_OWNERS.map { owner ->
            async { searchDailymotionOwner(owner, query, count, timeoutMs) }
        }.awaitAll()
        if (parts.all { it == null }) return@coroutineScope null
        parts.filterNotNull().flatten().distinctBy { it.id }
    }

    private suspend fun searchDailymotionOwner(
        owner: String,
        query: String,
        count: Int,
        timeoutMs: Long,
    ): List<TrailerClip>? {
        val key = "$owner|${query.trim().lowercase()}|$count"
        val now = System.currentTimeMillis()
        ownerQueryCache[key]?.let { c ->
            val ttl = if (c.list.isEmpty()) 3 * 60_000L else 20 * 60_000L
            if (now - c.at < ttl) return c.list
        }
        val fetched: List<TrailerClip>? = ownerGate.withPermit {
            val url = "$dmApiBase/user/${Uri.encode(owner)}/videos?search=${Uri.encode(query)}" +
                "&fields=id,title,description,duration,thumbnail_720_url,language,owner.screenname,owner.verified,views_total&limit=$count&sort=relevance"
            val run = suspend { fetchDailymotionList(url, markVerified = true) }
            if (timeoutMs > 0L) withTimeoutOrNull(timeoutMs) { run() } else run()
        }
        if (fetched == null) return null
        ownerQueryCache[key] = CachedQuery(System.currentTimeMillis(), fetched)
        pruneQueryCache(ownerQueryCache)
        return fetched
    }

    /**
     * Busca trailers no YouTube pela página HTML de resultados (pt-BR/BR, só
     * vídeos). O InnerTube WEB responde 403 neste tipo de rede; a página HTML
     * pública funciona e traz o ytInitialData com videoRenderer (legado) e
     * videoWithContextRenderer. Mantém somente canais oficiais brasileiros
     * (estúdios, distribuidoras, streaming e portais parceiros); canais comuns
     * do YouTube, canais de TV, Shorts, fan edits, vinhetas e narrações ficam
     * de fora.
     */
    suspend fun searchYouTube(
        query: String,
        limit: Int = 8,
        timeoutMs: Long = 3_000L,
    ): List<TrailerClip>? {
        val count = limit.coerceIn(1, 20)
        val key = query.trim().lowercase() + "|" + count
        val now = System.currentTimeMillis()
        ytQueryCache[key]?.let { c ->
            val ttl = if (c.list.isEmpty()) 3 * 60_000L else 20 * 60_000L
            if (now - c.at < ttl) return c.list
        }
        // Circuito próprio da busca: falha aqui não pode bloquear o player e
        // vice-versa. Duas páginas sem ytInitialData (bloqueio/consentimento)
        // abrem o circuito curto para não gastar rede repetindo a mesma falha.
        if (ytSearchBlockedUntil > now) return null
        val out: List<TrailerClip> = ytGate.withPermit {
            val fetched = withTimeoutOrNull(timeoutMs) { fetchYouTubeSearch(query, count) }
            fetched ?: return@withPermit null
        } ?: return null
        ytQueryCache[key] = CachedQuery(System.currentTimeMillis(), out)
        pruneQueryCache(ytQueryCache)
        return out
    }

    private fun recordYouTubeSearchFailure() {
        ytSearchFailStreak += 1
        if (ytSearchFailStreak >= YT_FAIL_STREAK_LIMIT) {
            ytSearchBlockedUntil = System.currentTimeMillis() + YT_BLOCK_MS
        }
    }

    private suspend fun fetchYouTubeSearch(query: String, count: Int): List<TrailerClip>? =
        withContext(Dispatchers.IO) {
            val url = "$ytBase/results?search_query=${Uri.encode(query)}&hl=pt-BR&gl=BR&sp=EgIQAQ%3D%3D"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", YT_SEARCH_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "pt-BR,pt;q=0.9")
                .header("Cookie", "CONSENT=YES+cb.20240101-00-p0.pt+FX+410; SOCS=CAI")
                .build()
            val reply = get(req)
            val root = reply?.let { extractYouTubeInitialData(it.body) }
            if (root == null) {
                recordYouTubeSearchFailure()
                return@withContext null
            }
            ytSearchFailStreak = 0
            ytSearchBlockedUntil = 0L
            val renderers = ArrayList<JSONObject>()
            collectYouTubeRenderers(root, renderers)
            val out = ArrayList<TrailerClip>()
            for (r in renderers) {
                if (out.size >= count) break
                val videoId = jstr(r, "videoId") ?: continue
                val title = ytText(r.opt("title")) ?: ytText(r.opt("headline")) ?: continue
                val byline = r.optJSONObject("ownerText")
                    ?: r.optJSONObject("longBylineText")
                    ?: r.optJSONObject("shortBylineText")
                val ownerRun = byline?.optJSONArray("runs")?.optJSONObject(0)
                val owner = ytText(ownerRun) ?: continue
                val channelId = runCatching {
                    ownerRun?.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("browseEndpoint")?.optString("browseId")
                }.getOrNull().orEmpty()
                val duration = ytDurationSeconds(ytText(r.opt("lengthText")) ?: continue) ?: continue
                if (duration <= 0) continue
                val snippet = r.optJSONArray("detailedMetadataSnippets")?.optJSONObject(0)
                    ?.optJSONObject("snippetText")?.let { ytText(it) }
                val official = TrailerPolicy.isBrazilianOfficialChannel(owner, channelId)
                // Só canais oficiais: canal comum (mesmo dizendo "Dublado") e canal de
                // TV com trailer/chamada própria não entram. O fallback original vem
                // dos próprios canais oficiais e dos portais confiáveis do Dailymotion.
                if (!official) continue
                val dubbed = TrailerPolicy.looksDubbedByOfficialChannel(title)
                val viewsText = ytText(r.opt("viewCountText")) ?: ytText(r.opt("shortViewCountText"))
                val candidate = TrailerClip(
                    id = "yt:$videoId",
                    title = title,
                    sourceTitle = title,
                    description = snippet,
                    duration = fmtDuration(duration),
                    durationSeconds = duration,
                    poster = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                    source = "YouTube",
                    language = "pt",
                    owner = owner,
                    verified = official,
                    views = ytViewCount(viewsText),
                    spam = false,
                    audioPtBr = dubbed,
                )
                if (TrailerPolicy.isPromoOrAnnouncement(candidate)) continue
                out += candidate
            }
            out
        }

    /**
     * Extrai o JSON de ytInitialData da página HTML de resultados. O YouTube
     * entrega uma string JavaScript entre aspas simples com \xNN para a
     * estrutura ASCII e UTF-8 literal nos acentos; também aceita JSON direto.
     */
    private fun extractYouTubeInitialData(html: String): JSONObject? {
        var from = 0
        while (true) {
            val at = html.indexOf("ytInitialData", from)
            if (at < 0) return null
            from = at + "ytInitialData".length
            val eq = html.indexOf('=', from)
            if (eq < 0) return null
            val between = html.substring(from, minOf(eq, from + 80))
            if (between.length >= 80 || between.any { it == '\n' || it == ';' || it == '<' }) continue
            var i = eq + 1
            while (i < html.length && html[i].isWhitespace()) i++
            if (i >= html.length) continue
            val quote = html[i]
            val raw = when (quote) {
                '\'', '"' -> decodeJsString(html, i, quote) ?: continue
                '{' -> sliceBalancedJson(html, i) ?: continue
                else -> continue
            }
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            if (obj != null) return obj
        }
    }

    /** Descodifica uma string literal JS começando na aspa [open], com escapes \xNN e \uNNNN. */
    private fun decodeJsString(s: String, open: Int, quote: Char): String? {
        val sb = StringBuilder()
        var i = open + 1
        while (i < s.length) {
            val c = s[i]
            if (c == quote) return sb.toString()
            if (c != '\\') {
                sb.append(c)
                i++
                continue
            }
            if (i + 1 >= s.length) return null
            when (val e = s[i + 1]) {
                'x' -> {
                    if (i + 3 >= s.length) return null
                    val code = s.substring(i + 2, i + 4).toIntOrNull(16) ?: return null
                    sb.append(code.toChar())
                    i += 4
                }
                'u' -> {
                    if (i + 5 >= s.length) return null
                    val code = s.substring(i + 2, i + 6).toIntOrNull(16) ?: return null
                    sb.append(code.toChar())
                    i += 6
                }
                'n' -> { sb.append('\n'); i += 2 }
                'r' -> { sb.append('\r'); i += 2 }
                't' -> { sb.append('\t'); i += 2 }
                'b' -> { sb.append('\b'); i += 2 }
                'f' -> { sb.append('\u000C'); i += 2 }
                'v' -> { sb.append('\u000B'); i += 2 }
                '0' -> { sb.append('\u0000'); i += 2 }
                '\\' -> { sb.append('\\'); i += 2 }
                '\'' -> { sb.append('\''); i += 2 }
                '"' -> { sb.append('"'); i += 2 }
                '/' -> { sb.append('/'); i += 2 }
                '\n' -> i += 2
                '\r' -> i += if (i + 2 < s.length && s[i + 2] == '\n') 3 else 2
                else -> { sb.append(e); i += 2 }
            }
        }
        return null
    }

    /** Recorta um objeto JSON balanceado a partir de [start], respeitando strings/escapes. */
    private fun sliceBalancedJson(html: String, start: Int): String? {
        var depth = 0
        var inStr = false
        var esc = false
        var i = start
        while (i < html.length) {
            val c = html[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
            } else {
                when (c) {
                    '"' -> inStr = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return html.substring(start, i + 1)
                    }
                }
            }
            i++
        }
        return null
    }

    /** Percorre a árvore JSON da busca do YouTube e coleta os renderizadores de vídeo. */
    private fun collectYouTubeRenderers(o: Any?, out: MutableList<JSONObject>, depth: Int = 0) {
        if (o == null || depth > 24) return
        when (o) {
            is JSONObject -> {
                o.optJSONObject("videoRenderer")?.let { out += it }
                o.optJSONObject("videoWithContextRenderer")?.let { out += it }
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == "videoRenderer" || k == "videoWithContextRenderer") continue
                    collectYouTubeRenderers(o.opt(k), out, depth + 1)
                }
            }
            is JSONArray -> {
                for (i in 0 until o.length()) collectYouTubeRenderers(o.opt(i), out, depth + 1)
            }
        }
    }

    /** Texto de {runs:[{text}]}, {simpleText}, {content} ou {text}. */
    private fun ytText(o: Any?): String? {
        if (o !is JSONObject) return null
        o.optString("text").takeIf { it.isNotBlank() }?.let { return it.trim() }
        o.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it.trim() }
        o.optString("content").takeIf { it.isNotBlank() }?.let { return it.trim() }
        val runs = o.optJSONArray("runs") ?: return null
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text").orEmpty())
        }
        return sb.toString().trim().takeIf { it.isNotBlank() }
    }

    /** "1:23", "1:02:03" ou "83" -> segundos; null se não parecer duração. */
    private fun ytDurationSeconds(text: String): Int? {
        val parts = text.trim().split(':')
        if (parts.isEmpty() || parts.size > 3) return null
        var total = 0
        for (p in parts) {
            val n = p.trim().toIntOrNull() ?: return null
            if (n < 0) return null
            total = total * 60 + n
        }
        return total
    }

    private fun ytViewCount(text: String?): Long {
        val raw = text.orEmpty()
        val digits = raw.filter { it.isDigit() }
        return digits.toLongOrNull() ?: 0L
    }

    /**
     * Busca trailers no Internet Archive e resolve um arquivo MP4 tocável direto.
     * Funciona bem para clássicos e trailers públicos; fica como reserva.
     */
    suspend fun searchArchive(name: String, limit: Int = 3): List<TrailerClip> =
        archiveGate.withPermit {
            withContext(Dispatchers.IO) {
            val clean = name.replace("\"", " ").trim()
            if (clean.isEmpty()) return@withContext emptyList()
            val q = "title:(\"$clean\") AND mediatype:movies AND " +
                "(title:trailer OR description:trailer OR title:teaser OR description:teaser)"
            val url = "https://archive.org/advancedsearch.php?q=${Uri.encode(q)}" +
                "&fl%5B%5D=identifier&fl%5B%5D=title&rows=${limit.coerceIn(1, 6)}&page=1&output=json"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", Http.PLAYER_UA)
                .header("Accept", "application/json")
                .build()
            val reply = get(req) ?: return@withContext emptyList()
            val docs = runCatching {
                JSONObject(reply.body).optJSONObject("response")?.optJSONArray("docs")
            }.getOrNull() ?: return@withContext emptyList()
            val out = ArrayList<TrailerClip>()
            for (i in 0 until docs.length()) {
                if (out.size >= limit) break
                val doc = docs.optJSONObject(i) ?: continue
                val identifier = jstr(doc, "identifier") ?: continue
                val itemTitle = jstr(doc, "title") ?: identifier
                val clip = playableArchiveClip(identifier, itemTitle) ?: continue
                out += clip
            }
            out
            }
        }

    private suspend fun playableArchiveClip(identifier: String, itemTitle: String): TrailerClip? {
        val metaUrl = "https://archive.org/metadata/${Uri.encode(identifier)}"
        val req = Request.Builder()
            .url(metaUrl)
            .header("User-Agent", Http.PLAYER_UA)
            .header("Accept", "application/json")
            .build()
        val reply = get(req) ?: return null
        val files = runCatching { JSONObject(reply.body).optJSONArray("files") }.getOrNull() ?: return null
        var best: JSONObject? = null
        var bestScore = -1
        for (i in 0 until files.length()) {
            val f = files.optJSONObject(i) ?: continue
            val fname = jstr(f, "name") ?: continue
            val lower = fname.lowercase()
            if (!(lower.endsWith(".mp4") || lower.endsWith(".m4v") || lower.endsWith(".webm"))) continue
            if (lower.contains("sample") || lower.contains("thumb")) continue
            val size = f.optString("size").toLongOrNull()
            if (size != null && size > 450L * 1024L * 1024L) continue
            val format = f.optString("format").lowercase()
            var score = 0
            if (format.contains("mpeg4") || format.contains("h.264")) score += 2
            if (lower.contains("trailer") || lower.contains("teaser")) score += 3
            if (lower.contains("dublado") || lower.contains("legendado")) score += 1
            if (score > bestScore) {
                bestScore = score
                best = f
            }
        }
        val file = best ?: return null
        val fname = jstr(file, "name") ?: return null
        val encodedName = fname.split('/').joinToString("/") { Uri.encode(it) }
        val direct = "https://archive.org/download/${Uri.encode(identifier)}/$encodedName"
        val duration = fmtDurationSeconds(jstr(file, "length"))
        return TrailerClip(
            id = "ia:$identifier:$fname",
            title = itemTitle,
            sourceTitle = itemTitle,
            duration = duration,
            durationSeconds = jstr(file, "length")?.toDoubleOrNull()?.toInt() ?: 0,
            poster = "https://archive.org/services/img/${Uri.encode(identifier)}",
            source = "Internet Archive",
            directUrl = direct,
            language = null,
        )
    }

    /**
     * Resolve o endereço tocável de um clipe (HLS do Dailymotion ou MP4 do Archive).
     * [force] é usado pelo player em primeiro plano para ignorar uma falha curta
     * deixada por um aquecimento em segundo plano.
     */
    suspend fun resolve(clip: TrailerClip, force: Boolean = false, refresh: Boolean = false): TrailerStream? {
        val started = System.currentTimeMillis()
        try {
            return resolveInternal(clip, force, refresh)
        } finally {
            PerfMetrics.record("trailer.resolve_ms", System.currentTimeMillis() - started)
        }
    }

    private suspend fun resolveInternal(clip: TrailerClip, force: Boolean, refresh: Boolean): TrailerStream? {
        var canRetry = force
        while (true) {
            if (!refresh) cached(clip.id)?.let { return it }
            val bad = failedAt[clip.id]
            if (!canRetry && !refresh && bad != null && System.currentTimeMillis() - bad < FAILED_TTL_MS) return null
            val mine = CompletableDeferred<TrailerStream?>()
            val prev = inflight.putIfAbsent(clip.id, mine)
            if (prev != null) {
                val r = prev.await()
                if (r != null) return r
                // Quem estava buscando desistiu (tela fechada/rolagem) ou falhou; se
                // falhou, failedAt já foi marcado e a próxima volta sai; se desistiu, tentamos nós.
                continue
            }
            canRetry = false
            var result: TrailerStream? = null
            try {
                val found = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) {
                        when {
                            clip.id.startsWith("dm:") -> resolveDailymotion(clip.id.removePrefix("dm:"))
                            clip.id.startsWith("yt:") -> resolveYouTube(clip.id.removePrefix("yt:"))
                            clip.id.startsWith("ia:") -> clip.directUrl?.takeIf { it.isNotBlank() }?.let { url ->
                                TrailerStream(
                                    url = url,
                                    hls = false,
                                    headers = mapOf("User-Agent" to Http.PLAYER_UA),
                                    expiresAt = Long.MAX_VALUE,
                                )
                            }
                            else -> null
                        }
                    }
                }
                result = found
                if (found != null) {
                    cache[clip.id] = found
                    saveStream(clip.id, found)
                    failedAt.remove(clip.id)
                    pruneCaches()
                } else {
                    failedAt[clip.id] = System.currentTimeMillis()
                    pruneCaches()
                }
                return found
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                failedAt[clip.id] = System.currentTimeMillis()
                return null
            } finally {
                inflight.remove(clip.id, mine)
                mine.complete(result)
            }
        }
    }

    // UA de celular Android para a página HTML de busca do YouTube (mesma
    // estrutura de resultados que o navegador mobile recebe, com pt-BR/BR).
    private const val YT_SEARCH_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Mobile Safari/537.36"
    // UA de navegador Android: o CDN do YouTube recusa o User-Agent do ExoPlayer
    // e responde bem quando o cliente de mídia se apresenta como Chrome.
    private const val YT_MEDIA_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Mobile Safari/537.36"
    private const val YT_FAIL_STREAK_LIMIT = 2
    private const val YT_BLOCK_MS = 10 * 60_000L

    private fun recordYouTubeFailure() {
        ytFailStreak += 1
        if (ytFailStreak >= YT_FAIL_STREAK_LIMIT) {
            ytBlockedUntil = System.currentTimeMillis() + YT_BLOCK_MS
        }
    }

    private data class YtClient(
        val clientName: String,
        val clientVersion: String,
        val deviceMake: String,
        val deviceModel: String,
        val osName: String,
        val osVersion: String,
        val userAgent: String,
        /** Cliente que precisa de visitorData (primeira chamada devolve, a segunda traz os formatos). */
        val needsVisitor: Boolean = false,
    )

    private val YT_CLIENTS = listOf(
        YtClient(
            clientName = "IOS_PRODUCER",
            clientVersion = YT_PRODUCER_VERSION,
            deviceMake = "Apple",
            deviceModel = "iPhone16,2",
            osName = "iPhone",
            osVersion = "18.3.2.22D82",
            userAgent = YT_PRODUCER_UA,
        ),
        YtClient(
            clientName = "VISIONOS",
            clientVersion = YT_VISIONOS_VERSION,
            deviceMake = "Apple",
            deviceModel = "RealityDevice17,1",
            osName = "visionOS",
            osVersion = "26.5.23O471",
            userAgent = YT_VISIONOS_UA,
            needsVisitor = true,
        ),
    )

    private class YtFormats(
        val videoUrl: String,
        val audioUrl: String,
        val expiresInSeconds: Long,
    )

    /** Uma chamada ao player InnerTube do YouTube com o cliente informado. */
    private suspend fun youTubePlayer(
        client: YtClient,
        videoId: String,
        visitorId: String? = null,
    ): JSONObject? {
        val context = JSONObject().put(
            "client",
            JSONObject()
                .put("clientName", client.clientName)
                .put("clientVersion", client.clientVersion)
                .put("deviceMake", client.deviceMake)
                .put("deviceModel", client.deviceModel)
                .put("userAgent", client.userAgent)
                .put("osName", client.osName)
                .put("osVersion", client.osVersion)
                .put("hl", "pt-BR")
                .put("gl", "BR"),
        )
        val body = JSONObject().put("context", context).put("videoId", videoId).toString()
        val builder = Request.Builder()
            .url("$ytBase/youtubei/v1/player?key=$YT_KEY&prettyPrint=false")
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", client.userAgent)
            .header("Accept", "application/json")
            .header("Accept-Language", "pt-BR,pt;q=0.9")
        if (!visitorId.isNullOrBlank()) builder.header("X-Goog-Visitor-Id", visitorId)
        val reply = get(builder.build()) ?: return null
        return runCatching { JSONObject(reply.body) }.getOrNull()
    }

    private fun chooseYouTubeFormats(json: JSONObject): YtFormats? {
        val streaming = json.optJSONObject("streamingData") ?: return null
        val formats = streaming.optJSONArray("adaptiveFormats") ?: return null
        var bestVideo: JSONObject? = null
        var bestVideoRank = -1
        var bestAudio: JSONObject? = null
        var bestAudioRank = -1
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            val url = f.optString("url").trim()
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
            val mime = f.optString("mimeType").lowercase()
            if (mime.startsWith("video/")) {
                val height = f.optInt("height", 0)
                // 720p é o alvo: 1280x720 não tem linhas de padding vertical
                // (1080p codifica 1088 linhas e precisa de crop, que em alguns
                // decodificadores/TextureView aparece como faixa colorida no
                // topo) e abre bem mais rápido. Acima de 720p só usa 1080p
                // quando não há 720p; o resto fica de reserva.
                val rank = when {
                    height <= 0 || height > 1080 -> -1
                    mime.startsWith("video/mp4") && mime.contains("avc") ->
                        2000 + height + if (height == 720) 1000 else 0
                    mime.startsWith("video/mp4") ->
                        1000 + height + if (height == 720) 1000 else 0
                    else -> height + if (height == 720) 1000 else 0
                }
                if (rank < 0) continue
                if (rank > bestVideoRank ||
                    (rank == bestVideoRank && f.optLong("bitrate", 0L) > bestVideo?.optLong("bitrate", 0L).orZero())
                ) {
                    bestVideoRank = rank
                    bestVideo = f
                }
            } else if (mime.startsWith("audio/")) {
                val rank = if (mime.startsWith("audio/mp4") && mime.contains("mp4a")) 1000 else 0
                if (rank > bestAudioRank ||
                    (rank == bestAudioRank && f.optLong("bitrate", 0L) > bestAudio?.optLong("bitrate", 0L).orZero())
                ) {
                    bestAudioRank = rank
                    bestAudio = f
                }
            }
        }
        val videoUrl = bestVideo?.optString("url")?.trim().orEmpty()
        val audioUrl = bestAudio?.optString("url")?.trim().orEmpty()
        if (videoUrl.isEmpty() || audioUrl.isEmpty()) return null
        return YtFormats(videoUrl, audioUrl, streaming.optLong("expiresInSeconds", 0L))
    }

    /**
     * Resolve o clipe do YouTube pelo player InnerTube. Tenta primeiro o cliente
     * IOS_PRODUCER (uma chamada, URLs que aceitam qualquer Range) e depois o
     * VISIONOS (com visitorData). Escolhe o melhor H.264 até 720p/1080p e o
     * melhor áudio AAC; o player toca as duas faixas juntas.
     */
    private suspend fun resolveYouTube(videoId: String): TrailerStream? {
        if (videoId.isBlank()) return null
        val now = System.currentTimeMillis()
        if (ytBlockedUntil > now) return null
        var picked: YtFormats? = null
        for (client in YT_CLIENTS) {
            val first = youTubePlayer(client, videoId) ?: continue
            val firstStatus = first.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
            var json = first
            if (firstStatus != "OK") {
                if (!client.needsVisitor) continue
                val visitor = first.optJSONObject("responseContext")
                    ?.optString("visitorData")
                    ?.takeIf { it.isNotBlank() }
                    ?: continue
                json = youTubePlayer(client, videoId, visitor) ?: continue
                if (json.optJSONObject("playabilityStatus")?.optString("status").orEmpty() != "OK") continue
            }
            val formats = chooseYouTubeFormats(json) ?: continue
            picked = formats
            break
        }
        val formats = picked
        if (formats == null) {
            recordYouTubeFailure()
            return null
        }
        ytFailStreak = 0
        ytBlockedUntil = 0L
        val expiresIn = formats.expiresInSeconds
        // A URL DASH expira (~6 h) e fica presa ao IP; renova alguns minutos antes.
        val expiresAt = if (expiresIn > 0L) {
            now + (expiresIn - 300L).coerceAtLeast(60L) * 1000L
        } else {
            now + 60 * 60_000L
        }
        val headers = linkedMapOf(
            "User-Agent" to YT_MEDIA_UA,
            "Referer" to "https://www.youtube.com/",
            "Origin" to "https://www.youtube.com",
        )
        return TrailerStream(
            url = formats.videoUrl,
            hls = false,
            headers = headers,
            expiresAt = expiresAt,
            audioUrl = formats.audioUrl,
            audioHeaders = headers,
            rangeRequired = true,
        )
    }

    private fun Long?.orZero(): Long = this ?: 0L

    private suspend fun resolveDailymotion(videoId: String): TrailerStream? {
        if (videoId.isBlank()) return null
        // Duas voltas: se o metadata falhar de forma passageira, tenta de novo
        // antes de desistir. O 403 do CDN fica com o retry do próprio player.
        for (attempt in 0 until 2) {
            val req = Request.Builder()
                .url("$dmWebBase/player/metadata/video/${Uri.encode(videoId)}")
                .header("User-Agent", Http.PLAYER_UA)
                .header("Accept", "application/json")
                .header("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8")
                .header("Referer", "https://www.dailymotion.com/")
                .build()
            val reply = get(req) ?: continue
            val json = runCatching { JSONObject(reply.body) }.getOrNull() ?: continue
            val auto = json.optJSONObject("qualities")?.optJSONArray("auto") ?: continue
            val hlsUrls = ArrayList<String>()
            val otherUrls = ArrayList<String>()
            for (i in 0 until auto.length()) {
                val o = auto.optJSONObject(i) ?: continue
                val u = o.optString("url").trim()
                if (u.isEmpty()) continue
                val type = o.optString("type")
                if (u.contains(".m3u8", true) || type.contains("mpegurl", true)) hlsUrls += u else otherUrls += u
            }
            val cookie = reply.setCookies
                .mapNotNull { raw -> raw.substringBefore(';').trim().takeIf { it.contains('=') } }
                .distinct()
                .joinToString("; ")
            val headers = LinkedHashMap<String, String>()
            headers["User-Agent"] = Http.PLAYER_UA
            headers["Referer"] = "https://www.dailymotion.com/"
            headers["Origin"] = "https://www.dailymotion.com"
            if (cookie.isNotBlank()) headers["Cookie"] = cookie
            // Grade de prévia (100 quadros ao longo do vídeo) para a barra de progresso.
            val filmUrl = json.optString("filmstrip_url").trim()
            val durMs = json.optLong("duration", 0L) * 1000L
            val preview = filmUrl.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }?.let {
                TrailerPreview(
                    url = it,
                    headers = mapOf(
                        "User-Agent" to Http.PLAYER_UA,
                        "Referer" to "https://www.dailymotion.com/",
                        "Origin" to "https://www.dailymotion.com",
                    ),
                    durationMs = if (durMs > 0L) durMs else 0L,
                )
            }
            val master = hlsUrls.firstOrNull { it.startsWith("https://", true) || it.startsWith("http://", true) }
            if (master != null) {
                // Entrega o master direto ao ExoPlayer: sondar o HLS aqui dobrava
                // a latência (até 4 s por tentativa) e ainda renovava o metadata
                // quando o CDN recusava a sonda. O player já tem nova tentativa
                // própria com cookie/endereço renovados se o CDN recusar de fato.
                return TrailerStream(
                    url = master,
                    hls = true,
                    headers = headers,
                    expiresAt = System.currentTimeMillis() + 45 * 60_000L,
                    preview = preview,
                )
            }
            otherUrls.firstOrNull { it.startsWith("https://", true) || it.startsWith("http://", true) }?.let { u ->
                return TrailerStream(
                    url = u,
                    hls = false,
                    headers = headers,
                    expiresAt = System.currentTimeMillis() + 45 * 60_000L,
                    preview = preview,
                )
            }
        }
        return null
    }
}
