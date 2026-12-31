package com.lumen.app

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.random.Random

/** Id de episódio do protocolo: "tt123:1:2", "tmdb:10:1:2" etc. */
internal data class EpisodeRef(val baseId: String, val season: Int, val episode: Int) {
    companion object {
        private val EPISODE = Regex("^(.*):(\\d+):(\\d+)$")

        fun parse(id: String): EpisodeRef {
            val raw = id.trim()
            val m = EPISODE.matchEntire(raw)
            if (m != null) {
                val se = m.groupValues[2].toIntOrNull() ?: 1
                val ep = m.groupValues[3].toIntOrNull() ?: 1
                return EpisodeRef(m.groupValues[1], se, ep)
            }
            return EpisodeRef(raw, 1, 1)
        }

        fun baseId(id: String): String = parse(id).baseId
    }
}

/** Nome/ano do título vistos na tela, usados pelo provedor nativo para achar o subject no MovieBox. */
object TitleHints {
    data class Hint(val name: String, val year: Int?)

    private val map = ConcurrentHashMap<String, Hint>()
    private val yearRe = Regex("\\b(19|20)\\d{2}\\b")

    fun remember(type: String, id: String, name: String, releaseInfo: String?) {
        val clean = name.trim()
        if (clean.isEmpty() || id.isBlank()) return
        val key = "$type|${EpisodeRef.baseId(id)}"
        val year = releaseInfo?.let { yearRe.find(it)?.value?.toIntOrNull() }
        map[key] = Hint(clean, year)
    }

    fun get(type: String, baseId: String): Hint? = map["$type|$baseId"]
}

/**
 * Provedor nativo MovieBox (fase 6).
 *
 * - Busca/detalhes/idiomas: API mobile assinada (visitor-login + HMAC-MD5).
 * - Streams 720p/1080p: endpoint H5 `/wefeed-h5api-bff/subject/play` via socket
 *   TLS bruto com `x-fetc-url: h5sec` + byte 0xA0 e Referer base62 do subject.
 * - Dublado em pt-BR: escolhe o subject do dub "ptbr dub" (ou "Portuguese dub")
 *   quando existe; senão usa o áudio original.
 *
 * O código foi escrito a partir do comportamento observado dos endpoints;
 * nenhum código de terceiros foi copiado.
 */
object MovieBoxSource {
    const val ID = "netcine.moviebox"

    private const val MATCH_PREFIX = "mbm2::"
    private const val TOKEN_KEY = "mb_token"
    private const val MATCH_TTL_MS = 3L * 24 * 3600_000L
    private const val STREAM_TTL_MS = 8L * 60_000L

    // Credenciais de terceiros NÃO ficam no código-fonte: vêm do BuildConfig
    // (variáveis de ambiente NETCINE_MOVIEBOX_* no build). Sem elas, o provedor
    // embutido fica desabilitado e o app funciona só com os demais add-ons.
    private val KEY_HEX: String get() = BuildConfig.MOVIEBOX_KEY_HEX
    private val CERT: String get() = BuildConfig.MOVIEBOX_CERT
    private val SALT: String get() = BuildConfig.MOVIEBOX_SALT

    /** Só habilita o provedor quando as três credenciais foram configuradas no build. */
    val isConfigured: Boolean
        get() = KEY_HEX.length >= 32 && KEY_HEX.length % 2 == 0 &&
            KEY_HEX.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' } &&
            CERT.isNotBlank() && SALT.isNotBlank()
    private const val APP_VERSION = 50020132
    private const val APP_UA =
        "com.community.oneroom/$APP_VERSION (Linux; U; Android 13; en_US; 22101316G; " +
            "Build/TQ2A.230405.003; Cronet/135.0.7012.3)"
    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    private const val WEB_REFERER = "https://moviebox01.com/"
    private const val DUMMY_URL_MARK = "b164fbfb4347792950bdfbfb563d39d9"

    private val API_HOSTS = listOf(
        "https://api6.aoneroom.com",
        "https://api5.aoneroom.com",
        "https://api4.aoneroom.com",
        "https://api4sg.aoneroom.com",
        "https://api3.aoneroom.com",
        "https://api6sg.aoneroom.com",
        "https://api.inmoviebox.com",
    )
    private val H5_HOSTS = listOf("moviebox01.com", "h5-api.aoneroom.com", "movie-box.co")
    private val RETRY_CODES = setOf(403, 406, 407, 429, 500, 502, 503, 504)
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    val addon = Addon(
        transportUrl = "builtin://moviebox",
        baseUrl = "https://moviebox01.com",
        id = ID,
        name = "MovieBox",
        description = "Fonte embutida MovieBox: MP4 até 4K/1080p/720p, com dublagem pt-BR quando disponível.",
        version = "1.0",
        logo = null,
        types = listOf("movie", "series"),
        catalogs = emptyList(),
        resources = listOf(ResourceDef("stream", listOf("movie", "series"), emptyList())),
        idPrefixes = emptyList(),
        builtin = true,
    )

    private var prefs: SharedPreferences? = null

    @Volatile
    private var token: String? = null

    @Volatile
    private var preferredHost: String? = null

    @Volatile
    private var preferredH5Host: String? = null

    private val loginLock = Any()
    private val deviceId: String = randomHex(32)
    private val memMatches = ConcurrentHashMap<String, Match>()
    private val streamCache = ConcurrentHashMap<String, CachedStreams>()

    private data class Match(
        val subjectId: String,
        val dubbed: Boolean,
        val track: String,
        val title: String,
        val at: Long,
        /** A faixa escolhida tem áudio em português (dublado ou original pt). */
        val ptAudio: Boolean = dubbed,
    )

    private data class CachedStreams(val items: List<JSONObject>, val at: Long)

    private data class Track(
        val subjectId: String,
        val dubbed: Boolean,
        val ptAudio: Boolean,
        val name: String,
        val rank: Int,
    )

    private data class MbStream(
        val res: Int,
        val url: String,
        val format: String,
        val size: Long,
        val codec: String,
    )

    fun init(context: Context) {
        if (prefs == null) {
            prefs = runCatching { AppPrefs.open(context, "netcine") }.getOrNull()
        }
    }

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    // ------------------------------------------------------------ API pública

    suspend fun streams(type: String, id: String): List<JSONObject> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext emptyList()
        val ref = EpisodeRef.parse(id)
        val cacheKey = "$type|$id"
        streamCache[cacheKey]?.let { c ->
            if (System.currentTimeMillis() - c.at < STREAM_TTL_MS) return@withContext c.items
        }
        try {
            val baseKey = "$type|${ref.baseId}"
            val match = loadMatch(baseKey) ?: resolveMatch(type, ref.baseId)?.also { saveMatch(baseKey, it) }
                ?: return@withContext emptyList()
            val se: Int
            val ep: Int
            if (type == "series") {
                se = ref.season.coerceAtLeast(1)
                ep = ref.episode.coerceAtLeast(1)
            } else {
                se = 0
                ep = 0
            }
            val data = h5Play(match.subjectId, se, ep)
                ?: mobilePlay(match.subjectId, se, ep)
                ?: return@withContext emptyList()
            val items = parseStreams(data, match)
            if (items.isNotEmpty()) {
                if (streamCache.size > 120) streamCache.clear()
                streamCache[cacheKey] = CachedStreams(items, System.currentTimeMillis())
            }
            items
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
    }

    // ------------------------------------------------------------ busca e idioma

    private suspend fun resolveMatch(type: String, baseId: String): Match? = coroutineScope {
        val hint = TitleHints.get(type, baseId)
        val wantCine = baseId.startsWith("tt", ignoreCase = true)
        if (hint == null && !wantCine) return@coroutineScope null
        // O Cinemeta também dá o título original: o add-on pode estar em pt-BR
        // ("Ainda Estou Aqui") enquanto o MovieBox indexa "I'm Still Here".
        // A busca pelo título local e o pedido ao Cinemeta largam juntos para
        // não somar as duas latências no caminho mais comum.
        val cineDeferred = if (wantCine) async(Dispatchers.IO) { cinemetaHint(type, baseId) } else null
        val hintSearch = if (hint != null && normTitle(hint.name).isNotEmpty()) {
            async(Dispatchers.IO) { hint to searchSubjects(hint.name) }
        } else null
        val cine = cineDeferred?.await()
        val aliases = ArrayList<TitleHints.Hint>()
        if (hint != null) aliases += hint
        if (cine != null && aliases.none { normTitle(it.name) == normTitle(cine.name) }) aliases += cine
        if (aliases.isEmpty()) return@coroutineScope null
        val wantType = if (type == "series") 2 else 1
        val byId = LinkedHashMap<String, Pair<JSONObject, Int>>()
        fun ingest(alias: TitleHints.Hint, subjects: List<JSONObject>) {
            val q = normTitle(alias.name)
            if (q.isEmpty()) return
            for (s in subjects) {
                if (s.optInt("subjectType", 0) != wantType) continue
                val sid = idOf(s) ?: continue
                val sc = aliases.mapNotNull { h ->
                    scoreCandidate(s, q, h.year).takeIf { it >= 30 }
                }.maxOrNull() ?: continue
                val prev = byId[sid]
                if (prev == null || sc > prev.second) byId[sid] = s to sc
            }
        }
        // Os apelidos restantes (título original do Cinemeta) também correm
        // juntos, em vez de somar uma busca atrás da outra.
        val others = aliases.filter { a -> hint == null || normTitle(a.name) != normTitle(hint.name) }
        val extraDeferred = others.map { alias ->
            async(Dispatchers.IO) { alias to searchSubjects(alias.name) }
        }
        hintSearch?.let { val (a, list) = it.await(); ingest(a, list) }
        for (d in extraDeferred) {
            val (a, list) = d.await()
            ingest(a, list)
        }
        val scored = byId.values.sortedByDescending { it.second }
        val deadline = System.currentTimeMillis() + 6_500
        var tried = 0
        var fallback: Match? = null
        for ((cand, _) in scored) {
            if (tried >= 4 || System.currentTimeMillis() > deadline) break
            val sid = idOf(cand) ?: continue
            tried++
            val detail = getSubject(sid) ?: continue
            val track = chooseTrack(detail) ?: continue
            val m = Match(
                subjectId = track.subjectId,
                dubbed = track.dubbed,
                track = track.name,
                title = detail.str("title") ?: aliases.first().name,
                at = System.currentTimeMillis(),
                ptAudio = track.ptAudio,
            )
            // Prefere um subject que realmente tenha faixa em português; sem
            // nenhum, devolve o melhor candidato encontrado (sem inventar pt).
            if (m.ptAudio) return@coroutineScope m
            if (fallback == null) fallback = m
        }
        fallback
    }

    private fun cinemetaHint(type: String, baseId: String): TitleHints.Hint? {
        if (!baseId.startsWith("tt", ignoreCase = true)) return null
        val clean = baseId.substringBefore(':')
        val url = "https://v3-cinemeta.strem.io/meta/$type/$clean.json"
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", BROWSER_UA)
                .header("Accept", "application/json")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val meta = JSONObject(resp.body?.boundedText().orEmpty()).optJSONObject("meta") ?: return null
                val name = meta.str("name") ?: return null
                val year = Regex("\\d{4}")
                    .find(meta.optString("releaseInfo") + " " + meta.optString("year"))
                    ?.value?.toIntOrNull()
                TitleHints.Hint(name, year)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun searchSubjects(keyword: String): List<JSONObject> {
        if (!isConfigured) return emptyList()
        val body = JSONObject()
            .put("keyword", keyword)
            .put("page", 1)
            .put("perPage", 15)
            .toString()
        val data = apiJson("POST", "/wefeed-mobile-bff/subject-api/search", body)
            ?.optJSONObject("data") ?: return emptyList()
        val arr = data.optJSONArray("items") ?: data.optJSONArray("list") ?: return emptyList()
        val out = ArrayList<JSONObject>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            out += item.optJSONObject("subject") ?: item
        }
        return out
    }

    private fun getSubject(subjectId: String): JSONObject? =
        if (!isConfigured) null
        else apiJson("GET", "/wefeed-mobile-bff/subject-api/get?subjectId=$subjectId")?.optJSONObject("data")

    private fun idOf(o: JSONObject): String? =
        o.opt("subjectId")?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

    internal fun normTitle(raw: String): String {
        val cleaned = raw
            .replace(Regex("\\[[^\\]]*\\]"), " ")
            .replace(Regex("\\([^\\)]*\\)"), " ")
        val folded = Normalizer.normalize(cleaned.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        return folded.replace(Regex("[^a-z0-9]+"), " ").trim()
    }

    internal fun scoreCandidate(subject: JSONObject, queryNorm: String, hintYear: Int?): Int {
        val title = subject.optString("title")
        val t = normTitle(title)
        if (queryNorm.isEmpty()) return -1
        // O título precisa bater de verdade: só o ano igual não pode eleger
        // um filme errado (ex.: "Ainda Estou Aqui" x "Beetlejuice" de 2024).
        val titleScore = when {
            t == queryNorm -> 100
            t.startsWith(queryNorm) || queryNorm.startsWith(t) -> 55
            else -> {
                val qt = queryNorm.split(" ").filter { it.length > 1 }
                val tt = t.split(" ").toSet()
                if (qt.isNotEmpty() && qt.all { it in tt }) 45 else 0
            }
        }
        if (titleScore == 0) return -1
        val release = subject.optString("releaseDate")
        val candYear = Regex("\\d{4}").find(release)?.value?.toIntOrNull()
        var s = titleScore
        if (hintYear != null && candYear != null) {
            val diff = kotlin.math.abs(hintYear - candYear)
            if (diff > 2) return -1
            // Título parcial (ex.: "Wicked" x "Wicked: For Good") só vale no mesmo ano.
            if (titleScore < 100 && diff > 0) return -1
            s += when (diff) {
                0 -> 60
                1 -> 25
                else -> 0
            }
        } else if (titleScore < 100) {
            // Sem ano para conferir, só aceita título idêntico.
            return -1
        }
        val lang = (subject.optString("language") + " " + title).lowercase()
        if ("portug" in lang || "ptbr" in lang || "pt-br" in lang) s += 5
        return if (s >= 45) s else -1
    }

    /**
     * Escolhe a faixa de áudio: ptbr dub > Portuguese dub > original em português
     * > original. Faixas de legenda ("Portuguese sub", type 1) são ignoradas.
     */
    private data class TrackRank(val dubbed: Boolean, val ptAudio: Boolean, val name: String, val rank: Int)

    private fun rankOfTrack(
        lang: String,
        code: String,
        original: Boolean,
        subjectLang: String,
        titlePtSuffix: Boolean,
        self: Boolean,
    ): TrackRank? {
        val name = lang.trim().lowercase()
        val c = code.trim().lowercase().replace('_', '-')
        val words = name.split(' ', '-', '_', '.', '/').filter { it.isNotEmpty() }
        // Faixas de legenda nunca são áudio ("Portuguese subtitle", "Portuguese sub").
        if (words.any { it == "sub" || it == "subs" || it == "subtitle" || it == "subtitles" || it == "legenda" || it == "legendas" } ||
            "subtitle" in name
        ) return null
        val tag = normalizeLangTag(c) ?: normalizeLangTag(lang)
        val ptRank = AudioLanguagePolicy.portugueseRank(tag)
        val heuristicPt = ptRank == null && (
            "portug" in name || "portug" in c || "ptbr" in name || "pt-br" in name ||
                "pt_br" in name || "pob" == c || "por" == c
            )
        val totalPtRank = ptRank ?: if (heuristicPt) 1 else null
        val isOriginal = original || "original" in name
        val subjectPt = "portug" in subjectLang || "português" in subjectLang || "portugues" in subjectLang
        val ptOriginal = isOriginal && ((normalizeLangTag(subjectLang)?.let { primaryLangCode(it) } == "pt") || subjectPt)
        val rank = when {
            totalPtRank != null && !isOriginal -> totalPtRank.coerceAtMost(2)
            self && titlePtSuffix -> 1
            ptOriginal -> 3
            isOriginal -> 5
            else -> 10
        }
        val isPt = totalPtRank != null || ptOriginal
        return TrackRank(
            dubbed = isPt && !isOriginal && rank <= 2,
            ptAudio = rank <= 3 && isPt,
            name = lang.ifBlank { "faixa $rank" },
            rank = rank,
        )
    }

    private fun chooseTrack(detail: JSONObject): Track? {
        val selfId = idOf(detail) ?: return null
        val dubs = detail.optJSONArray("dubs")
        val title = detail.optString("title")
        val subjectLang = (detail.optString("language") + " " + detail.optString("countryName")).lowercase()
        val titlePtSuffix = "[portuguese]" in title.lowercase()
        val candidates = ArrayList<Track>()
        if (dubs != null) {
            for (i in 0 until dubs.length()) {
                val d = dubs.optJSONObject(i) ?: continue
                if (d.optInt("type", 0) == 1) continue
                val sid = idOf(d) ?: continue
                val tr = rankOfTrack(
                    d.optString("lanName"),
                    d.optString("lanCode"),
                    d.optBoolean("original", false),
                    subjectLang,
                    titlePtSuffix,
                    self = false,
                ) ?: continue
                candidates += Track(sid, tr.dubbed, tr.ptAudio, tr.name, tr.rank)
            }
        }
        // Sem dubs declarados: o próprio subject pode ser um dub "[Portuguese]"
        // ou um título original em português.
        if (candidates.isEmpty()) {
            val selfRank = rankOfTrack(
                "Original Audio",
                "",
                original = true,
                subjectLang = subjectLang,
                titlePtSuffix = titlePtSuffix,
                self = true,
            ) ?: TrackRank(false, false, "Original Audio", 5)
            val rank = when {
                titlePtSuffix -> 1
                selfRank.dubbed -> selfRank.rank
                else -> 5
            }
            val pt = rank <= 2 || titlePtSuffix
            candidates += Track(
                subjectId = selfId,
                dubbed = pt,
                ptAudio = pt,
                name = if (pt) "Português" else "Original Audio",
                rank = rank,
            )
        }
        return candidates.minByOrNull { it.rank }
    }

    // ------------------------------------------------------------ placa H5 (socket TLS bruto)

    private val h5Pool = java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
        Thread(r, "moviebox-h5").apply { isDaemon = true }
    }

    private data class H5Attempt(val host: String, val data: JSONObject?)

    private fun h5Play(subjectId: String, se: Int, ep: Int): JSONObject? {
        val hosts = LinkedHashSet<String>().apply {
            preferredH5Host?.let { add(it) }
            addAll(H5_HOSTS)
        }.toList()
        if (hosts.isEmpty()) return null
        // Dois hosts largam juntos (o preferido e o primeiro da lista); o que
        // responder primeiro vence e o socket do perdedor é fechado na hora.
        // Antes, um host lento segurava a reprodução por até ~8 s.
        val live = ConcurrentHashMap<String, SSLSocket>()
        val ecs = java.util.concurrent.ExecutorCompletionService<H5Attempt>(h5Pool)
        var next = 0
        fun launchNext(): Boolean {
            val host = hosts.getOrNull(next++) ?: return false
            ecs.submit {
                val data = try {
                    h5Once(host, subjectId, se, ep) { s -> live[host] = s }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                H5Attempt(host, data)
            }
            return true
        }
        repeat(minOf(2, hosts.size)) { launchNext() }
        val deadline = System.currentTimeMillis() + 5_500
        var finished = 0
        while (finished < hosts.size) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) break
            val future = try {
                ecs.poll(left, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                null
            } ?: break
            val att = try {
                future.get()
            } catch (_: java.util.concurrent.ExecutionException) {
                finished++
                if (next < hosts.size) launchNext()
                continue
            } catch (_: InterruptedException) {
                break
            }
            finished++
            if (att.data != null) {
                preferredH5Host = att.host
                for ((h, sock) in live) if (h != att.host) runCatching { sock.close() }
                live.clear()
                return att.data
            }
            if (next < hosts.size) launchNext()
        }
        for ((_, sock) in live) runCatching { sock.close() }
        return null
    }

    private fun h5Once(
        host: String,
        subjectId: String,
        se: Int,
        ep: Int,
        onSocket: (SSLSocket) -> Unit = {},
    ): JSONObject? {
        val path = "/wefeed-h5api-bff/subject/play?subjectId=$subjectId&se=$se&ep=$ep"
        val referer = base62Detail(subjectId)
        if (referer.isEmpty()) return null
        // x-fetc-url leva um NBSP (0xA0) no fim: o servidor compara o byte cru.
        val request = "GET $path HTTP/1.1\r\n" +
            "Host: $host\r\n" +
            "Accept: application/json\r\n" +
            "Referer: $referer\r\n" +
            "x-fetc-url: h5sec\u00A0\r\n" +
            "Connection: close\r\n\r\n"
        var socket: SSLSocket? = null
        return try {
            val s = SSLContext.getDefault().socketFactory.createSocket() as SSLSocket
            socket = s
            onSocket(s)
            s.connect(InetSocketAddress(host, 443), 2_800)
            s.soTimeout = 3_200
            s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            s.startHandshake()
            s.outputStream.apply {
                write(request.toByteArray(Charsets.ISO_8859_1))
                flush()
            }
            val raw = readSocket(s)
            val sep = headerEnd(raw) ?: return null
            val head = String(raw, 0, sep, Charsets.ISO_8859_1)
            val status = head.lineSequence().firstOrNull().orEmpty()
            if (!status.contains(" 200")) return null
            val bodyBytes = raw.copyOfRange(sep + 4, raw.size)
            val text = if (head.lowercase().contains("transfer-encoding: chunked")) {
                decodeChunked(bodyBytes)
            } else {
                String(bodyBytes, Charsets.UTF_8)
            }
            JSONObject(text).optJSONObject("data")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }

    internal fun base62Detail(subjectId: String): String {
        val digits = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        var rest = runCatching { BigInteger(subjectId.trim()) }.getOrNull() ?: return ""
        if (rest.signum() <= 0) return "https://moviebox01.com/detail/0"
        val base = BigInteger.valueOf(62)
        val sb = StringBuilder()
        while (rest.signum() > 0) {
            val qr = rest.divideAndRemainder(base)
            sb.append(digits[qr[1].toInt()])
            rest = qr[0]
        }
        return "https://moviebox01.com/detail/$sb"
    }

    private fun readSocket(s: SSLSocket): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        val input = s.inputStream
        while (out.size() < 1_200_000) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun headerEnd(b: ByteArray): Int? {
        for (i in 0 until b.size - 3) {
            if (b[i] == 13.toByte() && b[i + 1] == 10.toByte() &&
                b[i + 2] == 13.toByte() && b[i + 3] == 10.toByte()
            ) return i
        }
        return null
    }

    private fun decodeChunked(b: ByteArray): String {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < b.size) {
            var j = i
            while (j + 1 < b.size && !(b[j] == 13.toByte() && b[j + 1] == 10.toByte())) j++
            if (j + 1 >= b.size) break
            val line = String(b, i, j - i, Charsets.ISO_8859_1).substringBefore(';').trim()
            val n = line.toIntOrNull(16) ?: break
            if (n <= 0) break
            val start = j + 2
            if (start + n > b.size) {
                out.write(b, start, b.size - start)
                break
            }
            out.write(b, start, n)
            i = start + n + 2
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    // ------------------------------------------------------------ fallback API mobile

    private fun mobilePlay(subjectId: String, se: Int, ep: Int): JSONObject? {
        if (!isConfigured) return null
        val path = "/wefeed-mobile-bff/subject-api/play-info?subjectId=$subjectId&se=$se&ep=$ep"
        return apiJson("GET", path)?.optJSONObject("data")
    }

    // ------------------------------------------------------------ conversão para fontes

    private fun parseStreams(data: JSONObject, match: Match): List<JSONObject> {
        val arr = data.optJSONArray("streams") ?: return emptyList()
        val seen = HashSet<String>()
        val picked = ArrayList<MbStream>()
        for (i in 0 until arr.length()) {
            val st = arr.optJSONObject(i) ?: continue
            if (st.optBoolean("vipLocked", false)) continue
            val url = st.optString("url").trim()
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
            if (url.contains(DUMMY_URL_MARK)) continue
            if (!seen.add(url)) continue
            val resText = st.optString("resolutions") + " " + st.optString("resolution")
            val res = QualityPolicy.resolutionOf("", resText)
            // 720p/1080p são o alvo; 480p/360p ficam como reserva se o título
            // não tiver nenhuma resolução melhor.
            if (res <= 0 || res < 360) continue
            val size = st.optString("size").toLongOrNull() ?: st.optLong("size", 0L)
            picked += MbStream(
                res = res,
                url = url,
                format = st.optString("format", "MP4").uppercase(),
                size = size,
                codec = st.optString("codecName"),
            )
        }
        picked.sortByDescending { it.res }
        return picked.take(12).map { toJson(it, match) }
    }

    private fun toJson(s: MbStream, match: Match): JSONObject {
        val quality = QualityPolicy.label(s.res).ifEmpty { "${s.res}p" }
        val parts = ArrayList<String>()
        parts += quality
        if (s.format.isNotBlank()) parts += s.format
        if (s.size > 0) parts += humanSize(s.size)
        if (s.codec.isNotBlank()) parts += s.codec
        val lang = when {
            match.dubbed -> "Dublado pt-BR"
            match.ptAudio -> "Áudio em português"
            else -> "Áudio original"
        }
        val headers = JSONObject()
            .put("User-Agent", BROWSER_UA)
            .put("Referer", WEB_REFERER)
            .put("Origin", WEB_REFERER.trimEnd('/'))
        val o = JSONObject()
            .put("addon", "MovieBox")
            .put("name", "MovieBox")
            .put("title", "MovieBox · ${parts.joinToString(" · ")} · $lang")
            .put("url", s.url)
            .put("quality", quality)
            .put("dubbed", match.dubbed)
            .put("audioDescription", false)
            .put("headers", headers)
            .put("provider", "moviebox")
            .put("notWebReady", false)
        // Só declara o que a faixa realmente é; nunca inventa pt-BR para um
        // subject cujo áudio escolhido é original em inglês.
        if (match.dubbed) {
            o.put("audioLanguages", JSONArray().put("pt-BR").put("pt"))
        } else if (match.ptAudio) {
            o.put("audioLanguages", JSONArray().put("pt"))
        }
        val fmt = s.format
        val path = s.url.substringBefore('?').lowercase()
        if (fmt.contains("M3U8") || fmt.contains("HLS") || path.endsWith(".m3u8")) o.put("hls", true)
        if (fmt.contains("DASH") || fmt.contains("MPD") || path.endsWith(".mpd")) o.put("dash", true)
        return o
    }

    private fun humanSize(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> "${bytes / 1_000_000} MB"
        bytes >= 1_000L -> "${bytes / 1_000} KB"
        else -> "$bytes B"
    }

    // ------------------------------------------------------------ assinatura mobile

    private fun orderedHosts(): List<String> {
        val pref = preferredHost
        if (pref == null) return API_HOSTS
        return listOf(pref) + API_HOSTS.filter { it != pref }
    }

    private data class ApiResult(val code: Int, val json: JSONObject?)

    private fun apiCall(method: String, path: String, body: String?, authToken: String?): ApiResult {
        val started = System.currentTimeMillis()
        for ((index, host) in orderedHosts().withIndex()) {
            if (index > 0 && System.currentTimeMillis() - started > 3_800) break
            val url = host + path
            val ts = System.currentTimeMillis()
            val headers = signedHeaders(method, url, body, authToken, ts)
            val rb = Request.Builder().url(url)
            headers.forEach { (k, v) -> rb.header(k, v) }
            val req = if (method == "POST") {
                rb.post((body ?: "").toRequestBody(JSON_MEDIA)).build()
            } else {
                rb.get().build()
            }
            val resp = try {
                http.newCall(req).execute()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            resp.use {
                val xUser = resp.header("x-user")
                if (!xUser.isNullOrBlank()) {
                    runCatching {
                        val tk = JSONObject(xUser).optString("token")
                        if (tk.isNotBlank() && authToken?.isNotBlank() == true) saveToken(tk)
                    }
                }
                val code = resp.code
                if (code == 200) {
                    val text = resp.body?.boundedText().orEmpty()
                    val json = runCatching { JSONObject(text) }.getOrNull()
                    if (json != null) {
                        preferredHost = host
                        return ApiResult(code, json)
                    }
                } else if (code !in RETRY_CODES) {
                    return ApiResult(code, null)
                }
            }
        }
        return ApiResult(-1, null)
    }

    private fun savedToken(): String? {
        token?.takeIf { it.isNotBlank() }?.let { return it }
        val saved = prefs?.getString(TOKEN_KEY, null)
        if (!saved.isNullOrBlank()) token = saved
        return token
    }

    private fun saveToken(tk: String) {
        token = tk
        prefs?.edit()?.putString(TOKEN_KEY, tk)?.apply()
    }

    private fun ensureToken(force: Boolean): String? {
        if (!force) savedToken()?.let { return it }
        synchronized(loginLock) {
            if (!force) savedToken()?.let { return it }
            val res = apiCall("POST", "/wefeed-mobile-bff/user-api/visitor-login", "{}", null)
            val tk = res.json?.optJSONObject("data")?.optString("token")?.takeIf { it.isNotBlank() }
            if (tk != null) saveToken(tk) else if (force) {
                token = null
                prefs?.edit()?.remove(TOKEN_KEY)?.apply()
            }
            return tk
        }
    }

    private fun apiJson(method: String, path: String, body: String? = null): JSONObject? {
        for (attempt in 0..1) {
            val tk = ensureToken(force = attempt > 0) ?: return null
            val res = apiCall(method, path, body, tk)
            if (res.code == 200) return res.json
            if (res.code != 401 && res.code != 441) return null
        }
        return null
    }

    private fun signKey(): ByteArray {
        val hex = KEY_HEX
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun signedHeaders(
        method: String,
        url: String,
        body: String?,
        authToken: String?,
        ts: Long,
    ): Map<String, String> {
        val accept = "application/json"
        val contentType = "application/json"
        val bodyBytes = body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val bodyLen = if (bodyBytes.isNotEmpty()) bodyBytes.size.toString() else ""
        val bodyHash = if (bodyBytes.isNotEmpty()) {
            md5Hex(bodyBytes.copyOfRange(0, minOf(bodyBytes.size, 102_400)))
        } else {
            ""
        }
        val canonical = listOf(
            method.uppercase(),
            accept,
            contentType,
            bodyLen,
            ts.toString(),
            bodyHash,
            canonicalPath(url),
        ).joinToString("\n")
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(signKey(), "HmacMD5"))
        val signature = Base64.getEncoder().encodeToString(mac.doFinal(canonical.toByteArray(Charsets.UTF_8)))
        val build = buildToken(ts)
        val clientToken = "$ts,${md5Hex(ts.toString().reversed().toByteArray(Charsets.UTF_8))}"
        val clientInfo = JSONObject()
            .put("package_name", "com.community.oneroom")
            .put("version_name", "4.0.01.0813.03")
            .put("version_code", APP_VERSION)
            .put("os", "android")
            .put("os_version", "13")
            .put("install_ch", "ps")
            .put("device_id", deviceId)
            .put("install_store", "ps")
            .put("gaid", randomGaid())
            .put("brand", "Redmi")
            .put("model", "22101316G")
            .put("system_language", "en")
            .put("net", "NETWORK_WIFI")
            .put("region", "BR")
            .put("timezone", "America/New_York")
            .put("sp_code", "40401")
            .put("X-Play-Mode", "2")
            .put("X-Client-Build", build)
        val h = LinkedHashMap<String, String>()
        h["User-Agent"] = APP_UA
        h["Accept"] = accept
        h["Content-Type"] = contentType
        h["Connection"] = "keep-alive"
        h["x-client-token"] = clientToken
        h["x-tr-signature"] = "$ts|2|$signature"
        h["x-client-build"] = build
        h["x-client-info"] = clientInfo.toString()
        h["x-client-status"] = "0"
        h["x-forwarded-for"] = "103.241.12.34"
        if (!authToken.isNullOrEmpty()) h["Authorization"] = "Bearer $authToken"
        return h
    }

    private fun buildToken(ts: Long): String {
        val ms = (ts % 1000).toString().padStart(3, '0')
        val rand = Random.nextInt(0, 1000).toString().padStart(3, '0')
        val st = "${ts / 1000}$ms" + "000" + rand
        return "$st.${md5Hex((CERT + SALT + st).toByteArray(Charsets.UTF_8))}"
    }

    internal fun canonicalPath(url: String): String {
        val uri = URI(url)
        val path = uri.rawPath ?: "/"
        val rawQuery = uri.rawQuery
        if (rawQuery.isNullOrEmpty()) return path
        val decoded = runCatching {
            URLDecoder.decode(rawQuery.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(rawQuery)
        val pairs = decoded.split("&")
            .filter { it.isNotEmpty() }
            .sortedBy { it.substringBefore("=") }
        return path + "?" + pairs.joinToString("&")
    }

    private fun md5Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format("%02x", b.toInt() and 0xFF))
        return sb.toString()
    }

    private fun randomHex(n: Int): String {
        val chars = "0123456789abcdef"
        return buildString(n) { repeat(n) { append(chars[Random.nextInt(16)]) } }
    }

    private fun randomGaid(): String =
        randomHex(8) + "-" + randomHex(4) + "-" + randomHex(4) + "-" + randomHex(4) + "-" + randomHex(12)

    // ------------------------------------------------------------ cache do subject

    private fun loadMatch(baseKey: String): Match? {
        memMatches[baseKey]?.takeIf { System.currentTimeMillis() - it.at <= MATCH_TTL_MS }?.let { return it }
        val raw = prefs?.getString(MATCH_PREFIX + baseKey, null) ?: return null
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val at = o.optLong("at", 0L)
        if (System.currentTimeMillis() - at > MATCH_TTL_MS) return null
        val sid = o.str("subjectId") ?: return null
        val m = Match(
            subjectId = sid,
            dubbed = o.optBoolean("dubbed", false),
            track = o.str("track") ?: "",
            title = o.str("title") ?: "",
            at = at,
            ptAudio = o.optBoolean("ptAudio", o.optBoolean("dubbed", false)),
        )
        memMatches[baseKey] = m
        return m
    }

    private fun saveMatch(baseKey: String, m: Match) {
        memMatches[baseKey] = m
        val o = JSONObject()
            .put("subjectId", m.subjectId)
            .put("dubbed", m.dubbed)
            .put("ptAudio", m.ptAudio)
            .put("track", m.track)
            .put("title", m.title)
            .put("at", m.at)
        prefs?.edit()?.putString(MATCH_PREFIX + baseKey, o.toString())?.apply()
        if (memMatches.size > 300) pruneMatches()
    }

    /** Remove matches vencidos (memória e prefs) para as chaves `mbm::` não crescerem sem limite. */
    private fun pruneMatches() {
        val now = System.currentTimeMillis()
        val cutoff = now - MATCH_TTL_MS
        memMatches.keys.toList().forEach { k ->
            if (now - (memMatches[k]?.at ?: 0L) > MATCH_TTL_MS) memMatches.remove(k)
        }
        val p = prefs ?: return
        runCatching {
            val ed = p.edit()
            var changed = false
            for (k in p.all.keys) {
                if (!k.startsWith(MATCH_PREFIX)) continue
                val raw = p.getString(k, null) ?: continue
                val at = runCatching { JSONObject(raw).optLong("at", 0L) }.getOrDefault(0L)
                if (at <= 0L || at < cutoff) {
                    ed.remove(k)
                    changed = true
                }
            }
            if (changed) ed.apply()
        }
    }
}
