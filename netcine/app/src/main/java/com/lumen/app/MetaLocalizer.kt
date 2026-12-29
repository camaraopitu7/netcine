package com.lumen.app

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Sinopses curtas e títulos oficiais de episódios em pt-BR, no padrão dos
 * catálogos de streaming (texto curto, sem spoiler), consultados no catálogo
 * público do JustWatch para o Brasil e guardados no aparelho.
 *
 * - Fonte primária: `content(language: "pt-BR")` de filmes e séries, que já
 *   traz a sinopse curta localizada (a mesma publicada pela Netflix e demais
 *   streamings no Brasil) e, para séries, os títulos e sinopses de episódios.
 * - Reserva: se o JustWatch não tiver sinopse, tenta a página oficial do
 *   título na Netflix (quando há oferta Netflix), depois o texto do add-on
 *   (traduzido pelo app, como antes).
 * - O casamento é feito pelo id IMDb; sem id, pelo nome (original ou
 *   localizado), tipo e ano, evitando obras homônimas.
 */
object MetaLocalizer {
    data class Episode(val title: String?, val overview: String?)

    private data class TitleEntry(
        val synopsis: String,
        val at: Long,
        val known: Boolean,
        val originalLanguage: String? = null,
    )

    private val YEAR_RE = Regex("(19|20)\\d{2}")
    private val NETFLIX_DESC_RES = listOf(
        Regex("""<meta[^>]+(?:property|name)=["']og:description["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
        Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']og:description["']""", RegexOption.IGNORE_CASE),
    )

    private const val PREFS = "netcine_meta"
    private const val KEY_DATA = "data"
    private const val HIT_TTL = 7L * 24 * 60 * 60 * 1000
    private const val MISS_TTL = 24L * 60 * 60 * 1000
    private const val MAX_TITLES = 700
    private const val MAX_EPISODES = 9000

    private val lock = Any()
    private val titles = LinkedHashMap<String, TitleEntry>()
    private val episodes = LinkedHashMap<String, Episode>()
    private var prefs: SharedPreferences? = null
    private var loaded = false

    private val client = Http.client.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private val SEARCH_QUERY = """
        query Search(${'$'}country:Country!, ${'$'}language:Language!, ${'$'}first:Int!, ${'$'}query:String!) {
          popularTitles(country: ${'$'}country, first: ${'$'}first, filter: {searchQuery: ${'$'}query}) {
            edges {
              node {
                id
                objectType
                ... on Movie {
                  content(country: ${'$'}country, language: ${'$'}language) {
                    title
                    originalTitle
                    shortDescription
                    originalReleaseYear
                    productionCountries
                    externalIds { imdbId }
                  }
                  offers(country: ${'$'}country, platform: WEB) {
                    standardWebURL
                    package { clearName }
                  }
                }
                ... on Show {
                  content(country: ${'$'}country, language: ${'$'}language) {
                    title
                    originalTitle
                    shortDescription
                    originalReleaseYear
                    productionCountries
                    externalIds { imdbId }
                  }
                  offers(country: ${'$'}country, platform: WEB) {
                    standardWebURL
                    package { clearName }
                  }
                  episodes {
                    content(country: ${'$'}country, language: ${'$'}language) {
                      title
                      shortDescription
                      episodeNumber
                      seasonNumber
                    }
                  }
                }
              }
            }
          }
        }
    """.trimIndent()

    fun init(ctx: Context) {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            prefs = runCatching { AppPrefs.open(ctx.applicationContext, PREFS) }.getOrNull()
            val raw = prefs?.getString(KEY_DATA, null) ?: return
            runCatching {
                val root = JSONObject(raw)
                val arrT = root.optJSONArray("titles") ?: JSONArray()
                for (i in 0 until arrT.length()) {
                    val row = arrT.optJSONArray(i) ?: continue
                    val k = row.optString(0).trim()
                    if (k.isEmpty()) continue
                    titles[k] = TitleEntry(
                        synopsis = row.optString(1).trim(),
                        at = row.optLong(2, 0L),
                        known = row.optBoolean(3, true),
                        originalLanguage = row.optString(4).trim().ifEmpty { null },
                    )
                }
                val arrE = root.optJSONArray("eps") ?: JSONArray()
                for (i in 0 until arrE.length()) {
                    val row = arrE.optJSONArray(i) ?: continue
                    val tk = row.optString(0).trim()
                    val s = row.optInt(1, 0)
                    val e = row.optInt(2, 0)
                    if (tk.isEmpty() || s <= 0 || e <= 0) continue
                    val t = row.optString(3).trim().ifEmpty { null }
                    val o = row.optString(4).trim().ifEmpty { null }
                    if (t != null || o != null) episodes[epKey(tk, s, e)] = Episode(t, o)
                }
                trimLocked()
            }
        }
    }

    /** Chave estável do título: id IMDb quando houver, senão nome/tipo/ano normalizados. */
    fun keyFor(m: Meta): String? {
        val imdb = Artwork.imdbId(m.id)?.lowercase()
        if (imdb != null) return imdb
        val norm = SearchRank.norm(m.name)
        if (norm.isBlank()) return null
        val year = YEAR_RE.find(m.releaseInfo.orEmpty())?.value.orEmpty()
        return "q:${m.type}:$norm:$year"
    }

    /** Idioma original da obra (ISO-2) guardado na consulta oficial, se conhecido. */
    fun originalLanguage(key: String?): String? {
        if (key.isNullOrBlank()) return null
        synchronized(lock) { return titles[key]?.originalLanguage }
    }

    private fun epKey(key: String, season: Int, episode: Int): String = "$key|$season|$episode"

    /** Sinopse curta oficial em pt-BR já guardada, ou null se ainda não há. */
    fun synopsis(key: String?): String? {
        if (key.isNullOrBlank()) return null
        synchronized(lock) { return titles[key]?.synopsis?.takeIf { it.isNotBlank() } }
    }

    /** Título/sinopse oficial do episódio já guardado. */
    fun episode(key: String?, season: Int, episode: Int): Episode? {
        if (key.isNullOrBlank() || season <= 0 || episode <= 0) return null
        synchronized(lock) { return episodes[epKey(key, season, episode)] }
    }

    /** Precisa consultar agora? (Nunca consultado, ou cache vencido.) */
    fun shouldFetch(key: String?): Boolean {
        if (key.isNullOrBlank()) return false
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val r = titles[key] ?: return true
            val ttl = if (r.synopsis.isNotBlank()) HIT_TTL else MISS_TTL
            return now - r.at > ttl
        }
    }

    private val inFlight = SingleFlight<String, Boolean>()

    /**
     * Consulta o JustWatch para o título e guarda sinopse e episódios.
     * Devolve true quando a consulta teve resposta (achou ou não o título) e
     * false em falha de rede, para o chamador poder tentar de novo depois.
     * Chamadas concorrentes para o mesmo título compartilham a mesma consulta.
     */
    suspend fun fetch(m: Meta): Boolean {
        val key = keyFor(m) ?: return true
        if (!shouldFetch(key)) return true
        return inFlight.run(key) {
            withContext(Dispatchers.IO) { fetchNow(m, key) }
        }.getOrDefault(false)
    }

    private suspend fun fetchNow(m: Meta, key: String): Boolean {
        if (!shouldFetch(key)) return true
        val imdb = Artwork.imdbId(m.id)?.lowercase()
        val names = LinkedHashSet<String>()
        m.name.trim().takeIf { it.isNotEmpty() }?.let { names += it }
        TitleLocalizer.localizeName(m.name, m.id, m.releaseInfo, m.genres)
            .trim().takeIf { it.isNotEmpty() }?.let { names += it }
        Titles.titleSearchNames(m.name).take(2).forEach { it.trim().takeIf { s -> s.isNotEmpty() }?.let { names += it } }

        var matched: JSONObject? = null
        for (q in names.take(3)) {
            val edges = searchEdges(q) ?: return false
            matched = pickCandidate(edges, m, imdb, names)
            if (matched != null) break
        }
        val now = System.currentTimeMillis()
        if (matched == null) {
            synchronized(lock) {
                titles.remove(key)
                titles[key] = TitleEntry("", now, true, primaryLangCode(m.originalLanguage))
                trimLocked()
                persistLocked()
            }
            return true
        }
        val node = matched ?: return true
        val content = node.optJSONObject("content")
        // Idioma original: países de produção do JustWatch (fonte oficial) ou o campo
        // já informado pelo add-on/metadados.
        val originalLanguage = langFromProductionCountries(content?.optJSONArray("productionCountries"))
            ?: primaryLangCode(m.originalLanguage)
        var synopsis = Synopsis.short(content?.optString("shortDescription")).orEmpty()
        if (synopsis.isBlank() || Translator.looksEnglish(synopsis)) {
            netflixUrl(node)?.let { u ->
                val nf = Synopsis.short(fetchNetflixDescription(u)).orEmpty()
                if (nf.isNotBlank() && !Translator.looksEnglish(nf)) synopsis = nf
            }
        }
        val epRows = ArrayList<Triple<Int, Int, Episode>>()
        val eps = node.optJSONArray("episodes")
        if (eps != null) {
            for (i in 0 until eps.length()) {
                val c = eps.optJSONObject(i)?.optJSONObject("content") ?: continue
                val s = c.optInt("seasonNumber", 0)
                val e = c.optInt("episodeNumber", 0)
                if (s <= 0 || e <= 0) continue
                val t = c.optString("title").trim().ifEmpty { null }
                val o = Synopsis.short(c.optString("shortDescription"))
                if (t != null || o != null) epRows += Triple(s, e, Episode(t, o))
            }
        }
        synchronized(lock) {
            titles.remove(key)
            titles[key] = TitleEntry(synopsis, now, true, originalLanguage)
            for ((s, e, info) in epRows) {
                val ek = epKey(key, s, e)
                episodes.remove(ek)
                episodes[ek] = info
            }
            trimLocked()
            persistLocked()
        }
        return true
    }

    private suspend fun searchEdges(query: String): JSONArray? {
        val body = JSONObject()
            .put("query", SEARCH_QUERY)
            .put(
                "variables",
                JSONObject()
                    .put("country", "BR")
                    .put("language", "pt-BR")
                    .put("first", 6)
                    .put("query", query),
            )
            .toString()
        val raw = withTimeoutOrNull(7_000) {
            try {
                Http.postJson(
                    "https://apis.justwatch.com/graphql", body,
                    mapOf("Accept-Language" to "pt-BR,pt;q=0.9,en;q=0.7"),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } ?: return null
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (root.has("errors")) return null
        return root.optJSONObject("data")
            ?.optJSONObject("popularTitles")
            ?.optJSONArray("edges")
            ?: return null
    }

    private fun pickCandidate(
        edges: JSONArray,
        m: Meta,
        imdb: String?,
        names: Collection<String>,
    ): JSONObject? {
        val normNames = names.map { SearchRank.norm(it) }.filter { it.isNotEmpty() }.toSet()
        val year = YEAR_RE.find(m.releaseInfo.orEmpty())?.value?.toIntOrNull()
        val wantShow = m.type == "series" || m.type == "tv"
        var best: JSONObject? = null
        var bestScore = -1
        for (i in 0 until edges.length()) {
            val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
            val c = node.optJSONObject("content") ?: continue
            val candImdb = c.optJSONObject("externalIds")?.optString("imdbId")?.trim()
            if (imdb != null && !candImdb.isNullOrBlank() && candImdb.equals(imdb, true)) return node
            val type = node.optString("objectType").uppercase()
            val typeOk = if (wantShow) type == "SHOW" else type == "MOVIE"
            if (!typeOk) continue
            val t = SearchRank.norm(c.optString("title"))
            val o = SearchRank.norm(c.optString("originalTitle"))
            val nameMatch = (t.isNotEmpty() && t in normNames) || (o.isNotEmpty() && o in normNames)
            if (!nameMatch) continue
            val cy = c.optInt("originalReleaseYear", 0)
            var score = 10
            if (t in normNames) score += 4
            if (year != null && cy > 0) {
                if (cy == year) score += 8
                else if (kotlin.math.abs(cy - year) <= 1) score += 5
                else score -= 8
            }
            if (candImdb != null && imdb == null) score += 1
            if (score > bestScore) {
                bestScore = score
                best = node
            }
        }
        return if (bestScore >= 0) best else null
    }

    /**
     * Traduz os países de produção do JustWatch para o idioma original provável.
     * O primeiro país costuma ser o país de origem da obra (ex.: Cidade de Deus
     * ["BR","DE","FR"] -> "pt"; La Casa de Papel ["ES"] -> "es").
     */
    private fun langFromProductionCountries(arr: JSONArray?): String? {
        if (arr == null) return null
        for (i in 0 until arr.length()) {
            val raw = when (val v = arr.opt(i)) {
                is String -> v
                is JSONObject -> v.optString("code").ifBlank { v.optString("country") }
                else -> arr.optString(i, "")
            }
            langForCountry(raw)?.let { return it }
        }
        return null
    }

    private fun langForCountry(raw: String?): String? {
        val c = raw?.trim()?.uppercase(Locale.ROOT) ?: return null
        if (c.length != 2) return null
        val lang = when (c) {
            "BR", "PT" -> "pt"
            "US", "GB", "UK", "AU", "CA", "NZ", "IE", "ZA" -> "en"
            "ES", "MX", "AR", "CO", "CL", "PE", "VE", "EC", "GT", "CU", "BO", "DO", "HN", "PY", "SV", "NI", "CR", "PA", "UY", "PR" -> "es"
            "FR", "BE", "SN", "CI", "CM", "ML", "BF", "NE", "TG", "BJ", "GA", "CG", "CD", "MG", "HT", "LU" -> "fr"
            "DE", "AT", "CH", "LI" -> "de"
            "IT", "SM" -> "it"
            "JP" -> "ja"
            "KR" -> "ko"
            "CN", "TW", "HK", "SG" -> "zh"
            "RU", "BY", "KZ" -> "ru"
            "IN", "PK" -> "hi"
            "SA", "AE", "EG", "DZ", "MA", "TN", "LY", "JO", "LB", "SY", "IQ", "KW", "QA", "BH", "OM", "YE", "SD" -> "ar"
            "TR" -> "tr"
            "NL" -> "nl"
            "PL" -> "pl"
            "SE" -> "sv"
            "NO" -> "no"
            "DK" -> "da"
            "FI" -> "fi"
            "GR", "CY" -> "el"
            "IL" -> "he"
            "TH" -> "th"
            "ID" -> "id"
            "VN" -> "vi"
            "UA" -> "uk"
            "RO", "MD" -> "ro"
            "CZ", "SK" -> "cs"
            "HU" -> "hu"
            else -> null
        }
        return lang?.let { primaryLangCode(it) }
    }

    private fun netflixUrl(node: JSONObject): String? {
        val offers = node.optJSONArray("offers") ?: return null
        for (i in 0 until offers.length()) {
            val o = offers.optJSONObject(i) ?: continue
            val pkg = o.optJSONObject("package")?.optString("clearName").orEmpty()
            val u = o.optString("standardWebURL").trim()
            if (pkg.contains("netflix", true) && u.startsWith("http", true)) return u
        }
        return null
    }

    /** Lê a descrição oficial da página do título na Netflix (og:description). */
    private suspend fun fetchNetflixDescription(url: String): String? {
        // O UA de celular faz a Netflix responder com um redirecionamento para o
        // app instalado; o parâmetro extra mantém a página comum, e um UA de
        // computador devolve o HTML com as meta tags de descrição em pt-BR.
        val fixed = url + (if (url.contains("?")) "&" else "?") + "preventIntent=true"
        val req = Request.Builder()
            .url(fixed)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            )
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.7")
            .build()
        val html = withTimeoutOrNull(4_500) {
            try {
                getText(req)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } ?: return null
        for (re in NETFLIX_DESC_RES) {
            val s = re.find(html)?.groupValues?.getOrNull(1) ?: continue
            return s.replace("&amp;", "&", true)
                .replace("&quot;", "\"", true)
                .replace("&#39;", "'", true)
                .replace("&apos;", "'", true)
                .replace("&lt;", "<", true)
                .replace("&gt;", ">", true)
                .trim()
                .ifEmpty { null }
        }
        return null
    }

    private suspend fun getText(req: Request): String = suspendCancellableCoroutine { cont ->
        val call: Call = client.newCall(req)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    if (!cont.isActive) return@use
                    runCatching {
                        if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                        val src = resp.body?.source()
                        if (src == null) "" else {
                            // A página da Netflix passa de 1 MB e as meta tags ficam no
                            // começo: lê só o necessário para não gastar tempo/dados.
                            val limit = 196_608
                            val buf = ByteArray(limit)
                            var total = 0
                            while (total < limit) {
                                val n = src.read(buf, total, limit - total)
                                if (n < 0) break
                                total += n
                            }
                            String(buf, 0, total, Charsets.UTF_8)
                        }
                    }.onSuccess { if (cont.isActive) cont.resume(it) }
                        .onFailure { if (cont.isActive) cont.resumeWithException(it) }
                }
            }
        })
    }

    private fun trimLocked() {
        while (titles.size > MAX_TITLES) titles.remove(titles.keys.first())
        while (episodes.size > MAX_EPISODES) episodes.remove(episodes.keys.first())
    }

    private fun persistLocked() {
        val p = prefs ?: return
        runCatching {
            val root = JSONObject()
            val ta = JSONArray()
            for ((k, v) in titles) {
                ta.put(JSONArray().put(k).put(v.synopsis).put(v.at).put(v.known).put(v.originalLanguage ?: ""))
            }
            val ea = JSONArray()
            for ((k, v) in episodes) {
                val parts = k.split('|')
                if (parts.size != 3) continue
                val s = parts[1].toIntOrNull() ?: continue
                val e = parts[2].toIntOrNull() ?: continue
                ea.put(JSONArray().put(parts[0]).put(s).put(e).put(v.title ?: "").put(v.overview ?: ""))
            }
            root.put("titles", ta)
            root.put("eps", ea)
            p.edit().putString(KEY_DATA, root.toString()).apply()
        }
    }
}
