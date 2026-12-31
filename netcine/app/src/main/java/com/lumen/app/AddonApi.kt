package com.lumen.app

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object Http {
    // Muitos add-ons (e servidores atrás de Cloudflare) bloqueiam clientes que não
    // parecem um navegador. Um User-Agent de navegador evita esse bloqueio.
    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    /** UA de navegador para o player e os downloads. Vários servidores devolvem 406 sem ele. */
    const val PLAYER_UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    // Alguns add-ons guardam sessão em cookie. Sem isso, a segunda chamada falha.
    // O jar guarda os cookies por host, mas a escolha de quais enviar é feita por
    // Cookie.matches(url), que respeita path, Secure, domínio e expiração: um
    // cookie de um add-on nunca vaza para outro add-on no mesmo host fora do path.
    private val cookies = HashMap<String, MutableList<Cookie>>()
    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookieList: List<Cookie>) {
            if (cookieList.isEmpty()) return
            synchronized(cookies) {
                val key = url.host.lowercase()
                val list = cookies.getOrPut(key) { ArrayList() }
                for (cookie in cookieList) {
                    list.removeAll {
                        it.name == cookie.name && it.path == cookie.path && it.domain == cookie.domain
                    }
                    if (cookie.expiresAt > System.currentTimeMillis()) list.add(cookie)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            synchronized(cookies) {
                val list = cookies[url.host.lowercase()] ?: return emptyList()
                list.removeAll { it.expiresAt <= now }
                return list.filter { it.matches(url) }
            }
        }
    }

    private const val MAX_REDIRECT_HOPS = 8

    /**
     * Barreira de destino para add-ons: cada requisição (inclusive cada salto
     * de um 30x) só segue para HTTPS em host público, nunca para localhost, IP
     * privado ou HTTP em texto claro. Os redirecionamentos são seguidos aqui,
     * um a um, porque o followRedirects do OkHttp pularia esta checagem.
     */
    private val destinationGuard = Interceptor { chain ->
        var request = chain.request()
        var hops = 0
        while (true) {
            try {
                AddonUrlPolicy.requirePublicHttpUrl(request.url.toString())
            } catch (e: IllegalArgumentException) {
                throw IOException(e.message ?: "Destino não permitido", e)
            }
            val response = chain.proceed(request)
            val code = response.code
            val isRedirect = code == 301 || code == 302 || code == 303 || code == 307 || code == 308
            val location = if (isRedirect) response.header("Location") else null
            if (!isRedirect || location == null) return@Interceptor response
            if (hops >= MAX_REDIRECT_HOPS) {
                response.close()
                throw IOException("Muitos redirecionamentos")
            }
            val nextUrl = request.url.resolve(location)
            if (nextUrl == null) return@Interceptor response
            val builder = request.newBuilder().url(nextUrl)
            // Cabeçalhos manuais de sessão não seguem para outro host.
            if (nextUrl.host != request.url.host) {
                builder.removeHeader("Authorization")
                builder.removeHeader("Cookie")
            }
            if (code == 303 || ((code == 301 || code == 302) && request.method == "POST")) {
                builder.method("GET", null)
                builder.removeHeader("Content-Type")
                builder.removeHeader("Content-Length")
                builder.removeHeader("Transfer-Encoding")
            }
            response.close()
            request = builder.build()
            hops++
        }
        throw IOException("Redirecionamento inválido")
    }

    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(65, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .cookieJar(cookieJar)
        .build()

    /** Cliente de add-ons: o guard faz o acompanhamento manual dos 30x validando cada destino. */
    val client: OkHttpClient = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(destinationGuard)
        .build()

    /**
     * Cliente para fontes públicas fixas (busca de trailers e metadados): segue
     * redirecionamentos normalmente e não passa pela barreira de add-ons, que
     * existe para URLs fornecidas por add-ons, pelo usuário ou por importação.
     */
    val openClient: OkHttpClient = baseClient.newBuilder()
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /**
     * Cliente do player: sem `callTimeout`, que encerraria a conexão no meio do
     * filme (o callTimeout vale para a chamada inteira, não para cada leitura).
     * Conexão e leitura mais curtas evitam ficar preso num servidor morto.
     * Não leva o guard de destinos públicos: o vídeo pode vir de CDN ou de um
     * servidor local escolhido pelo add-on; por isso os redirects automáticos
     * continuam ligados aqui.
     */
    val mediaClient: OkHttpClient = baseClient.newBuilder()
        // Fila própria para mídia: HLS/DASH pedem segmentos de áudio e vídeo ao
        // mesmo tempo, e downloads não podem ficar presos no limite padrão de
        // 5 conexões por host do OkHttp.
        .dispatcher(Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 8
        })
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private class HttpStatusException(val code: Int) : IOException("HTTP $code")

    /**
     * Chamada assíncrona de verdade: se o tempo limite da busca estourar, a
     * requisição é cancelada na hora, em vez de segurar a coroutine até o
     * readTimeout. É o que garante o teto de segundos no "Assistir".
     */
    private suspend fun callOnce(req: Request): String = suspendCancellableCoroutine { cont ->
        val call = client.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    try {
                        if (!resp.isSuccessful) {
                            cont.resumeWithException(HttpStatusException(resp.code))
                        } else {
                            // Teto de 8 MiB: um add-on malicioso não consegue derrubar o app por memória.
                            val body = resp.body?.boundedText() ?: throw IOException("Resposta vazia")
                            cont.resume(body.trimStart('\uFEFF', '\u200B'))
                        }
                    } catch (e: Exception) {
                        cont.resumeWithException(e)
                    }
                }
            }
        })
    }

    /**
     * GET com novas tentativas em falha de rede. Erros HTTP (4xx/5xx) não são
     * repetidos: se o add-on respondeu 404, insistir não resolve. `retries = 1`
     * é usado quando o tempo importa mais que a insistência (fontes e detalhes).
     *
     * Não há mais queda automática de HTTPS para HTTP: uma falha de TLS jamais
     * pode rebaixar a conexão para texto claro.
     */
    suspend fun get(url: String, retries: Int = 3): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8")
            .header("Cache-Control", "no-cache")
            .build()
        var lastError: IOException? = null
        for (attempt in 0 until retries.coerceAtLeast(1)) {
            try {
                return callOnce(req)
            } catch (e: HttpStatusException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt < retries - 1) delay(450L * (attempt + 1))
            }
        }
        throw lastError ?: IOException("Falha de conexão")
    }

    /** POST de JSON curto (usado só pela busca de duração dos episódios no IMDb). */
    suspend fun postJson(url: String, body: String, headers: Map<String, String> = emptyMap()): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return callOnce(req)
    }
}

/** Lê um texto do JSON tratando ausente, null e vazio como null. */
fun JSONObject.str(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).trim().ifEmpty { null }

fun JSONArray.strList(): List<String> =
    (0 until length()).mapNotNull { i -> if (isNull(i)) null else optString(i).ifEmpty { null } }

/** Cliente do protocolo de add-ons do Stremio (manifest, catalog, meta, stream). */
object AddonApi {

    fun normalizeUrl(input: String): String {
        var u = input.trim().trim('"', '\'', '<', '>', ' ')
        if (u.startsWith("stremio:", true)) {
            u = u.substring("stremio:".length)
            if (u.startsWith("//")) u = u.substring(2)
            if (u.contains("%3A%2F%2F", true)) runCatching { u = Uri.decode(u) }
        }
        if (u.startsWith("//")) u = "https:$u"
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) u = "https://$u"
        u = u.substringBefore('#')
        val qi = u.indexOf('?')
        val path = (if (qi >= 0) u.substring(0, qi) else u).trimEnd('/')
        val query = if (qi >= 0) u.substring(qi) else ""
        return if (path.endsWith("manifest.json", true)) path + query else "$path/manifest.json$query"
    }

    /** URL base do add-on, sem o manifest e sem perder a configuração que vem depois de "?". */
    fun baseUrlOf(transportUrl: String): String {
        val noQuery = transportUrl.substringBefore('?')
        return if (noQuery.endsWith("/manifest.json", true)) {
            noQuery.dropLast("/manifest.json".length)
        } else {
            noQuery.trimEnd('/')
        }
    }

    /** Endereço do add-on sem forçar /manifest.json (útil quando o usuário colou a página do site). */
    private fun toPageUrl(input: String): String {
        var u = input.trim().trim('"', '\'', '<', '>', ' ')
        if (u.startsWith("stremio:", true)) {
            u = u.substring("stremio:".length)
            if (u.startsWith("//")) u = u.substring(2)
            if (u.contains("%3A%2F%2F", true)) runCatching { u = Uri.decode(u) }
        }
        if (u.startsWith("//")) u = "https:$u"
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) u = "https://$u"
        return u.substringBefore('#')
    }

    private fun looksLikeManifest(raw: String): Boolean = runCatching {
        val o = JSONObject(raw)
        o.optJSONArray("resources") != null || o.optJSONArray("catalogs") != null ||
            (o.str("id") != null && o.str("name") != null)
    }.getOrDefault(false)

    private val URL_RE = Regex("""(?:stremio:(?://)?|https?://)[^\s"'<>\\]+""", RegexOption.IGNORE_CASE)

    /** Links de manifest encontrados em uma página HTML (ou em um arquivo salvo do site). */
    private fun manifestCandidates(text: String): List<String> {
        val clean = text
            .replace("\\/", "/")
            .replace("&amp;", "&")
            .replace("&#x2F;", "/")
            .replace("&#47;", "/")
        val out = LinkedHashSet<String>()
        URL_RE.findAll(clean).forEach { m ->
            val u = m.value.trimEnd('.', ',', ';', ')', ']', '}', '\\')
            if (u.startsWith("stremio:", true) || u.contains("manifest.json", true)) out += u
        }
        return out.toList()
    }

    /** Resolve links relativos devolvidos por alguns add-ons. */
    fun absoluteUrl(base: String, ref: String): String {
        val r = ref.trim()
        if (r.startsWith("http://", true) || r.startsWith("https://", true)) return r
        if (r.startsWith("//")) return "https:$r"
        return runCatching {
            val b = if (base.endsWith("/")) base else "$base/"
            java.net.URI(b).resolve(r).toString()
        }.getOrDefault(r)
    }

    /**
     * Aceita qualquer link de add-on: manifest direto, link stremio:// ou a página
     * do add-on no navegador. Nesse último caso procura o manifest real no HTML.
     */
    suspend fun fetchManifestWithRaw(rawInput: String): Pair<Addon, String> =
        withContext(Dispatchers.IO) { fetchManifestInner(rawInput) }

    // Download + parse do manifest ficam fora da thread principal (abertura/busca).
    private suspend fun fetchManifestInner(rawInput: String): Pair<Addon, String> {
        // Só HTTPS público: o link pode vir de fora (stremio://) ou de um HTML salvo.
        val directUrl = AddonUrlPolicy.validateForFetch(normalizeUrl(rawInput))
        val direct = runCatching { Http.get(directUrl) }.getOrNull()
        if (direct != null && looksLikeManifest(direct)) return parseManifest(directUrl, direct) to direct

        val pageUrl = AddonUrlPolicy.validateForFetch(toPageUrl(rawInput))
        val page = runCatching { Http.get(pageUrl) }.getOrNull()
        if (page != null) {
            if (looksLikeManifest(page)) return parseManifest(pageUrl, page) to page
            for (candidate in manifestCandidates(page)) {
                val url = runCatching { AddonUrlPolicy.validateForFetch(normalizeUrl(candidate)) }.getOrNull() ?: continue
                val raw = runCatching { Http.get(url) }.getOrNull() ?: continue
                if (looksLikeManifest(raw)) return parseManifest(url, raw) to raw
            }
        }
        throw IOException("Não encontrei um add-on válido nesse link. Use o endereço do manifest.json, a página do add-on ou importe o arquivo baixado do site.")
    }

    suspend fun fetchManifest(rawUrl: String): Addon = fetchManifestWithRaw(rawUrl).first

    /** Transforma o JSON do manifest em um Addon. Usado ao vivo e ao ler o cache. */
    fun parseManifest(url: String, raw: String): Addon {
        val o = JSONObject(raw)

        val resources = ArrayList<ResourceDef>()
        val ra = o.optJSONArray("resources")
        if (ra != null) {
            for (i in 0 until ra.length()) {
                when (val r = ra.opt(i)) {
                    is String -> if (r.isNotBlank()) resources += ResourceDef(r, null, null)
                    is JSONObject -> r.str("name")?.let { n ->
                        resources += ResourceDef(
                            n,
                            r.optJSONArray("types")?.strList(),
                            r.optJSONArray("idPrefixes")?.strList(),
                        )
                    }
                }
            }
        }

        val catalogs = ArrayList<CatalogDef>()
        val ca = o.optJSONArray("catalogs")
        if (ca != null) {
            for (i in 0 until ca.length()) {
                val c = ca.optJSONObject(i) ?: continue
                val supported = HashSet<String>()
                val required = HashSet<String>()
                var genres: List<String> = emptyList()
                val extras = c.optJSONArray("extra")
                if (extras != null) {
                    for (j in 0 until extras.length()) {
                        val e = extras.optJSONObject(j) ?: continue
                        val n = e.optString("name")
                        if (n.isEmpty()) continue
                        supported += n
                        if (e.optBoolean("isRequired")) required += n
                        if (n == "genre") genres = e.optJSONArray("options")?.strList() ?: emptyList()
                    }
                }
                c.optJSONArray("extraSupported")?.strList()?.let { supported += it }
                c.optJSONArray("extraRequired")?.strList()?.let { required += it }
                val cid = c.str("id") ?: continue
                catalogs += CatalogDef(
                    type = c.str("type") ?: "movie",
                    id = cid,
                    name = c.str("name") ?: cid,
                    searchable = "search" in supported,
                    requiredExtras = required,
                    genres = genres,
                )
            }
        }

        val id = o.str("id") ?: o.str("name") ?: url
        val name = o.str("name") ?: id
        val declaredTypes = o.optJSONArray("types")?.strList() ?: emptyList()
        val types = if (declaredTypes.isNotEmpty()) declaredTypes else
            (resources.flatMap { it.types ?: emptyList() } + catalogs.map { it.type }).distinct()
        val hints = o.optJSONObject("behaviorHints")

        return Addon(
            transportUrl = url,
            baseUrl = baseUrlOf(url),
            id = id,
            name = name,
            description = o.str("description") ?: "",
            version = o.str("version") ?: "",
            logo = o.str("logo"),
            types = types,
            catalogs = catalogs,
            resources = resources,
            idPrefixes = o.optJSONArray("idPrefixes")?.strList(),
            configurable = hints?.optBoolean("configurable") == true,
            configRequired = hints?.optBoolean("configurationRequired") == true,
        )
    }

    fun parseMeta(o: JSONObject, defaultType: String): Meta? {
        val id = o.str("id") ?: return null
        val name = o.str("name") ?: return null
        // Jogos disfarçados de filme/série não entram em busca, catálogos nem recomendações.
        if (ContentFilter.isGame(id, name)) return null

        val videos = ArrayList<Video>()
        val va = o.optJSONArray("videos")
        if (va != null) {
            for (i in 0 until va.length()) {
                val v = va.optJSONObject(i) ?: continue
                val season = v.optInt("season", 0)
                val episode = v.optInt("episode", v.optInt("number", 0))
                // Alguns add-ons não mandam o id do episódio; o padrão do Stremio é id:temporada:episódio.
                val vid = v.str("id") ?: if (season > 0 || episode > 0) "$id:$season:$episode" else continue
                videos += Video(
                    id = vid,
                    title = v.str("title") ?: v.str("name") ?: "Episódio",
                    season = season,
                    episode = episode,
                    released = v.str("released")?.take(10),
                    thumbnail = v.str("thumbnail"),
                    overview = v.str("overview") ?: v.str("description"),
                    seasonName = v.str("seasonName") ?: v.str("season_name"),
                    runtime = v.str("runtime")?.let { runtimeShort(it) },
                )
            }
        }
        videos.sortWith(compareBy<Video>({ it.season }, { it.episode }))

        val votes = run {
            val ratings = o.optJSONObject("app_extras")?.optJSONObject("ratings")
            val imdb = ratings?.optJSONObject("imdb")?.optLong("votes", 0L) ?: 0L
            val tmdb = ratings?.optJSONObject("tmdb")?.optLong("votes", 0L) ?: 0L
            maxOf(imdb, tmdb, o.optLong("votes", 0L))
        }.coerceAtLeast(0L)

        val parsed = Meta(
            id = id,
            type = o.str("type") ?: defaultType,
            name = name,
            poster = o.str("poster"),
            background = o.str("background"),
            logo = o.str("logo"),
            description = o.str("description"),
            releaseInfo = o.str("releaseInfo") ?: o.str("year"),
            rating = o.str("imdbRating") ?: o.str("rating"),
            votes = votes,
            runtime = o.str("runtime"),
            genres = run {
                val arr = o.optJSONArray("genres") ?: o.optJSONArray("genre")
                if (arr != null) arr.strList()
                else o.str("genres")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            },
            videos = videos,
            cast = run {
                fun readPeople(key: String): List<String> {
                    val arr = o.optJSONArray(key)
                    if (arr != null) {
                        val out = ArrayList<String>()
                        for (i in 0 until arr.length()) {
                            val n = when (val v = arr.opt(i)) {
                                is String -> v
                                is JSONObject -> v.str("name") ?: v.str("title")
                                else -> null
                            }?.trim()
                            if (!n.isNullOrEmpty() && n !in out) out += n
                        }
                        return out
                    }
                    val raw = o.opt(key)
                    return if (raw is String) {
                        raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                    } else emptyList()
                }
                val direct = readPeople("cast")
                if (direct.isNotEmpty()) direct else readPeople("credits_cast")
            },
            // Criadores explícitos quando o add-on oferece o campo certo. Nunca
            // derivamos "Criação" de director/writer do add-on: em séries esses
            // campos costumam ser diretores de episódio ou roteiristas convidados.
            creators = run {
                val out = ArrayList<String>()
                for (key in listOf("creators", "creator")) {
                    val arr = o.optJSONArray(key)
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val n = when (val v = arr.opt(i)) {
                                is String -> v
                                is JSONObject -> v.str("name") ?: v.str("title")
                                else -> null
                            }?.trim()
                            if (!n.isNullOrEmpty() && n !in out) out += n
                        }
                    } else {
                        val raw = o.opt(key)
                        if (raw is String) {
                            raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                                .forEach { if (it !in out) out += it }
                        }
                    }
                }
                out
            },
            director = run {
                val arr = o.optJSONArray("director")
                if (arr != null) {
                    val out = ArrayList<String>()
                    for (i in 0 until arr.length()) {
                        val n = when (val v = arr.opt(i)) {
                            is String -> v
                            is JSONObject -> v.str("name") ?: v.str("title")
                            else -> null
                        }?.trim()
                        if (!n.isNullOrEmpty() && n !in out) out += n
                    }
                    out.joinToString(", ").takeIf { it.isNotEmpty() }
                } else {
                    val raw = o.opt("director")
                    if (raw is String) raw.trim().takeIf { it.isNotEmpty() } else null
                }
            },
            ageRating = (o.str("certification") ?: o.str("contentRating") ?: o.str("classification") ?: o.str("rated"))
                ?.takeIf { it.isNotBlank() && !it.equals("N/A", true) && !it.equals("Not Rated", true) },
            posterShape = o.str("posterShape")?.takeIf { it.isNotBlank() },
            originalLanguage = listOf(
                "originalLanguage", "original_language", "originalLang", "original_language_code",
                "originalAudioLanguage", "original_audio_language",
            ).firstNotNullOfOrNull { k ->
                o.str(k)?.let { raw ->
                    normalizeLangTag(raw)?.let { primaryLangCode(it) }
                }
            },
        )
        return Titles.localizeMeta(parsed)
    }

    /** "53 min" / "53" / "1h 5min" -> "53m" / "1h 5m". */
    private fun runtimeShort(r: String): String {
        val n = Regex("(\\d+)").findAll(r).map { it.value.toInt() }.toList()
        if (n.isEmpty()) return r
        return if (r.contains('h') && n.size >= 2) "${n[0]}h ${n[1]}m" else if (r.contains('h')) "${n[0]}h" else "${n[0]}m"
    }

    /**
     * Ids de episódio do protocolo têm dois-pontos (tt123:2:5). Alguns add-ons
     * não decodificam %3A, então mantemos os dois-pontos e codificamos o resto.
     */
    private fun pathId(id: String): String = Uri.encode(id).replace("%3A", ":")

    // Guarda o Cinemeta consultado (rápido ou como add-on) para não repetir a
    // mesma chamada ao completar elenco/direção poucos instantes depois.
    // Também deduplica chamadas simultâneas para o mesmo título (single-flight).
    private val cinemetaCache = java.util.concurrent.ConcurrentHashMap<String, Meta>()
    private val cinemetaCacheAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val cinemetaInflight = java.util.concurrent.ConcurrentHashMap<String, Deferred<Meta?>>()
    private val cinemetaScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val CINEMETA_TTL_MS = 30 * 60_000L

    private suspend fun awaitCinemeta(d: Deferred<Meta?>): Meta? = try {
        d.await()
    } catch (e: CancellationException) {
        if (!currentCoroutineContext().isActive) throw e
        null
    } catch (_: Exception) {
        null
    }

    /** Metadados completos do Cinemeta pelo id IMDb: caminho rápido para os episódios de uma série. */
    suspend fun cinemetaMeta(type: String, id: String): Meta? =
        withContext(Dispatchers.Default) {
            val key = "$type:$id"
            val now = System.currentTimeMillis()
            cinemetaCache[key]?.let { cached ->
                val at = cinemetaCacheAt[key] ?: 0L
                if (now - at <= CINEMETA_TTL_MS) return@withContext cached
            }
            cinemetaInflight[key]?.let { existing ->
                return@withContext awaitCinemeta(existing)
            }
            val job = cinemetaScope.async { fetchCinemetaMeta(type, id) }
            val prev = cinemetaInflight.putIfAbsent(key, job)
            if (prev != null) {
                job.cancel()
                return@withContext awaitCinemeta(prev)
            }
            job.invokeOnCompletion { cinemetaInflight.remove(key, job) }
            val fetched = awaitCinemeta(job)
            if (fetched != null) {
                if (cinemetaCache.size > 400) {
                    cinemetaCache.clear()
                    cinemetaCacheAt.clear()
                }
                cinemetaCache[key] = fetched
                cinemetaCacheAt[key] = System.currentTimeMillis()
            }
            fetched
        }

    private suspend fun fetchCinemetaMeta(type: String, id: String): Meta? = runCatching {
        val body = Http.get("https://v3-cinemeta.strem.io/meta/$type/${pathId(id)}.json", retries = 1)
        val o = JSONObject(body).optJSONObject("meta") ?: return@runCatching null
        parseMeta(o, type)?.let { m ->
            m.copy(
                poster = m.poster?.let { Artwork.poster(it) },
                background = m.background?.let { Artwork.background(it) },
                logo = m.logo?.let { Artwork.logo(it) },
            )
        }
    }.getOrNull()

    /** Monta a URL de um recurso mantendo a configuração que vem depois de "?" no manifest. */
    private fun endpoint(a: Addon, path: String): String {
        val query = a.transportUrl.substringAfter('?', "")
        val suffix = if (query.isEmpty()) "" else "?$query"
        return "${a.baseUrl}/$path.json$suffix"
    }

    suspend fun catalog(a: Addon, c: CatalogDef, search: String? = null, skip: Int = 0): List<Meta> =
        withContext(Dispatchers.Default) {
            val extra = ArrayList<String>()
            if (!search.isNullOrBlank()) extra += "search=${Uri.encode(search)}"
            if (skip > 0) extra += "skip=$skip"
            val path = if (extra.isEmpty()) {
                "catalog/${c.type}/${pathId(c.id)}"
            } else {
                "catalog/${c.type}/${pathId(c.id)}/${extra.joinToString("&")}"
            }
            val arr = JSONObject(Http.get(endpoint(a, path), retries = 1)).optJSONArray("metas")
                ?: return@withContext emptyList()
            val out = ArrayList<Meta>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                parseMeta(o, c.type)?.let { m ->
                    // Alguns add-ons devolvem pôster/capa relativos ou em tamanho pequeno.
                    out += m.copy(
                        poster = m.poster?.takeIf { it.isNotBlank() }?.let { Artwork.poster(absoluteUrl(a.baseUrl, it)) },
                        background = m.background?.takeIf { it.isNotBlank() }?.let { Artwork.background(absoluteUrl(a.baseUrl, it)) },
                        logo = m.logo?.takeIf { it.isNotBlank() }?.let { Artwork.logo(absoluteUrl(a.baseUrl, it)) },
                    )
                }
            }
            out
        }

    suspend fun meta(a: Addon, type: String, id: String): Meta? = withContext(Dispatchers.Default) {
        val o = JSONObject(Http.get(endpoint(a, "meta/$type/${pathId(id)}"), retries = 1)).optJSONObject("meta")
            ?: return@withContext null
        parseMeta(o, type)?.let { m ->
            // Alguns add-ons devolvem pôster/capa relativos.
            m.copy(
                poster = m.poster?.takeIf { it.isNotBlank() }?.let { Artwork.poster(absoluteUrl(a.baseUrl, it)) },
                background = m.background?.takeIf { it.isNotBlank() }?.let { Artwork.background(absoluteUrl(a.baseUrl, it)) },
                logo = m.logo?.takeIf { it.isNotBlank() }?.let { Artwork.logo(absoluteUrl(a.baseUrl, it)) },
            )
        }
    }

    const val DIRECTORY_URL = "https://api.strem.io/addonscollection.json"

    /** Catálogo público de add-ons do Stremio, sem filtro: tudo o que está listado pode ser instalado. */
    suspend fun directory(): List<DirEntry> = withContext(Dispatchers.Default) {
        val arr = JSONArray(Http.get(DIRECTORY_URL))
        val out = ArrayList<DirEntry>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val url = e.str("transportUrl") ?: continue
            val m = e.optJSONObject("manifest") ?: continue
            val name = m.str("name") ?: m.str("id") ?: continue
            val res = ArrayList<String>()
            val ra = m.optJSONArray("resources")
            if (ra != null) {
                for (j in 0 until ra.length()) {
                    when (val r = ra.opt(j)) {
                        is String -> if (r.isNotBlank()) res += r
                        is JSONObject -> r.str("name")?.let { res += it }
                    }
                }
            }
            val hints = m.optJSONObject("behaviorHints")
            out += DirEntry(
                name = name,
                description = m.str("description") ?: "",
                logo = m.str("logo"),
                url = url,
                types = m.optJSONArray("types")?.strList() ?: emptyList(),
                resources = res,
                configurable = hints?.optBoolean("configurable") == true,
                configRequired = hints?.optBoolean("configurationRequired") == true,
            )
        }
        out.distinctBy { it.url }
    }

    suspend fun subtitles(a: Addon, type: String, id: String): List<SubtitleItem> = withContext(Dispatchers.Default) {
        val arr = JSONObject(Http.get(endpoint(a, "subtitles/$type/${pathId(id)}")))
            .optJSONArray("subtitles") ?: return@withContext emptyList()
        val out = ArrayList<SubtitleItem>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val url = s.str("url") ?: continue
            out += SubtitleItem(
                s.str("lang") ?: s.str("language") ?: "und",
                absoluteUrl(a.baseUrl, url),
            )
        }
        out
    }

    /** Resultado de uma consulta de fontes: links diretos e quantos itens não tocáveis vieram. */
    class RawStreams(val items: List<JSONObject>, val torrents: Int, val others: Int)

    private val VIDEO_EXT = Regex("""\.(mp4|m3u8|mpd|webm|mkv|mov|m4v|ts)(\?|#|$)""", RegexOption.IGNORE_CASE)

    private fun isDirectVideo(url: String): Boolean = VIDEO_EXT.containsMatchIn(url)

    // Links de apoio, pagamento, login e páginas externas que vários add-ons
    // misturam às fontes. Não são vídeo: tentar tocá-los primeiro só atrasava o
    // "Assistir" e fazia o player cair em failover à toa.
    private val JUNK_URL_PARTS = listOf(
        "paypal.com", "payments.", "stripe.com", "ko-fi.com", "patreon.com", "buymeacoffee.com",
        "discord.gg", "discord.com/invite", "t.me/", "wa.me/", "github.com/sponsors",
        "/donation", "/donate", "/upgrade", "/watch/", "/packages/", "/notice/", "/token-required", ".html",
    )
    private val JUNK_STREAM_TEXT = listOf(
        "support", "donat", "discord", "telegram", "paypal", "go premium", "premium", "upgrade",
        "token-required", "token required", "join the", "follow stravo", "🔒", "💎",
        "assine", "assinatura", "seja membro", "apoie", "pix",
    )

    private fun isJunkStream(url: String, s: JSONObject): Boolean {
        val lowUrl = url.lowercase()
        if (JUNK_URL_PARTS.any { it in lowUrl }) return true
        val text = ((s.str("name") ?: "") + " " + (s.str("title") ?: "")).lowercase()
        return JUNK_STREAM_TEXT.any { it in text }
    }

    private val FALLBACK_TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://explodie.org:6969/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://tracker.moeking.me:6969/announce",
        "udp://tracker.tiny-vps.com:6969/announce",
        "udp://tracker.dler.org:6969/announce",
        "http://tracker.openbittorrent.com:80/announce",
    )

    private fun normalizeHash(raw: String?): String? {
        val h = raw?.trim()?.lowercase().orEmpty()
        return if (h.length == 40 && h.all { it.isDigit() || it in 'a'..'f' }) h else null
    }

    private fun hashFromMagnet(magnet: String?): String? {
        if (magnet == null) return null
        val m = Regex("(?i)xt=urn:btih:([a-z0-9]+)").find(magnet) ?: return null
        val raw = m.groupValues[1]
        if (raw.length == 40) return normalizeHash(raw)
        if (raw.length != 32) return null
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        var buffer = 0
        var bits = 0
        val out = ArrayList<Byte>(20)
        for (c in raw.uppercase()) {
            val v = alphabet.indexOf(c)
            if (v < 0) return null
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.add(((buffer shr bits) and 0xFF).toByte())
            }
        }
        if (out.size < 20) return null
        return out.take(20).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun collectTrackers(s: JSONObject, hints: JSONObject?, magnet: String?): List<String> {
        val found = LinkedHashSet<String>()
        fun add(raw: String?) {
            var t = raw?.trim().orEmpty()
            if (t.startsWith("tracker:", true)) t = t.substring("tracker:".length).trim()
            if (t.startsWith("udp://", true) || t.startsWith("http://", true) || t.startsWith("https://", true)) {
                found.add(t)
            }
        }
        fun addArray(v: Any?) {
            when (v) {
                is JSONArray -> for (i in 0 until v.length()) add(v.optString(i))
                is String -> v.split(',', ' ', '\n').forEach { add(it) }
            }
        }
        addArray(s.opt("sources"))
        addArray(hints?.opt("sources"))
        addArray(s.opt("trackers"))
        addArray(hints?.opt("trackers"))
        if (!magnet.isNullOrBlank()) {
            runCatching { Uri.parse(magnet).getQueryParameters("tr").forEach { add(it) } }
        }
        val list = found.toList().take(30).ifEmpty { FALLBACK_TRACKERS }
        return list
    }

    private fun buildMagnet(hash: String, name: String, trackers: List<String>): String {
        val sb = StringBuilder("magnet:?xt=urn:btih:").append(hash)
        val dn = name.trim().take(120)
        if (dn.isNotEmpty()) sb.append("&dn=").append(Uri.encode(dn))
        trackers.forEach { sb.append("&tr=").append(Uri.encode(it)) }
        return sb.toString()
    }

    private val ptAudioRe = Regex(
        "(?i)(?:^|[^a-z])(?:pt[-_ ]?br|ptbr|pt|por|pob)(?:$|[^a-z])|" +
            "portugu[eê]s|portuguese|dublado|dublada|🇧🇷|🇵🇹"
    )

    private fun declaredPortuguese(audioLangs: JSONArray): Boolean {
        for (i in 0 until audioLangs.length()) {
            if (isPortugueseLang(normalizeLangTag(audioLangs.optString(i)))) return true
        }
        return false
    }

    private fun isPortuguese(audioLangs: JSONArray, text: String): Boolean {
        if (declaredPortuguese(audioLangs)) return true
        return text.lineSequence().any { line ->
            !subLineRe.containsMatchIn(line) && ptAudioRe.containsMatchIn(line)
        }
    }

    // Marcas fortes de áudio em português (dublagem/PT-BR). "pt" solto fica de
    // fora: em nomes de arquivo "Pt.1" costuma ser "parte 1".
    private val ptDubbedRe = Regex(
        "(?i)(?:^|[^a-z0-9])(?:pt[-_. ]?br|ptbr)(?:$|[^a-z0-9])|" +
            "dublado|dublada|dublagem|\\bdub\\b|dub\\s*pt|\\[pt\\]|" +
            "(?:á|a)udio\\s+(?:em\\s+)?portugu[eê]s|" +
            "portugu[eê]s\\s*(?:do\\s*)?brasil"
    )
    private val subLineRe = Regex("(?i)(?:\\bmulti\\s+subs?\\b|\\bsubs?\\b|\\bsubtitles?\\b|\\blegendas?\\b)")
    private val seederRe = Regex("👤\\s*(\\d+)")

    private val strongDubRe = Regex("(?i)dublado|dublada|dublagem")

    /**
     * Reconhece áudio dublado em português. Só confia em idioma declarado pelo
     * add-on ou em marcadores fortes de áudio; linhas de legenda ("Legendas
     * pt-BR", "Multi Subs") nunca contam como dublagem.
     */
    private fun hasPortugueseAudio(audioLangs: JSONArray, text: String): Boolean {
        if (declaredPortuguese(audioLangs)) return true
        for (line in text.lineSequence()) {
            val subtitleLine = subLineRe.containsMatchIn(line)
            // "Dublado | Legendas pt-BR" é dublado; "Legendas pt-BR" isolado não é.
            if (subtitleLine && !strongDubRe.containsMatchIn(line)) continue
            if (ptDubbedRe.containsMatchIn(line)) return true
            if ((line.contains("🇧🇷") || line.contains("🇵🇹")) && !subtitleLine) return true
        }
        return false
    }

    /** Devolve streams com link direto ou torrents (gerais ou com audiodescrição), no formato do ranking. */
    suspend fun streams(a: Addon, type: String, id: String): RawStreams = withContext(Dispatchers.Default) {
        val o = JSONObject(Http.get(endpoint(a, "stream/$type/${pathId(id)}"), retries = 1))
        val arr = o.optJSONArray("streams") ?: run {
            // Alguns add-ons respondem 200 com {"err": "..."} ou {"error": "..."}.
            val err = o.str("err") ?: o.str("error") ?: o.str("detail")
            if (!err.isNullOrBlank()) throw IOException("O add-on respondeu: $err")
            return@withContext RawStreams(emptyList(), 0, 0)
        }
        val out = ArrayList<JSONObject>()
        var torrents = 0
        var others = 0
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val hints = s.optJSONObject("behaviorHints")
            val rawUrl = s.str("url")
            val rawMagnet = rawUrl?.takeIf { it.startsWith("magnet:", true) }
            val directRaw = rawUrl?.takeIf { !it.startsWith("magnet:", true) }
            val extUrl = if (directRaw == null) {
                s.str("externalUrl")?.let { absoluteUrl(a.baseUrl, it) }
                    ?.takeIf { it.startsWith("http", true) && isDirectVideo(it) }
            } else null
            val infoHash = normalizeHash(s.str("infoHash") ?: hints?.str("infoHash")) ?: hashFromMagnet(rawMagnet)
            val descText = listOfNotNull(
                s.str("description"), s.str("filename"), s.str("file"), s.str("path"),
                hints?.str("filename"), hints?.str("bingeGroup"),
            ).joinToString(" ")

            // Vários add-ons marcam a audiodescrição em campos próprios (booleanos,
            // números ou texto, na fonte ou em behaviorHints) ou no nome/descrição.
            fun adValue(obj: JSONObject?, key: String): Boolean {
                if (obj == null || !obj.has(key) || obj.isNull(key)) return false
                return when (val v = obj.opt(key)) {
                    is Boolean -> v
                    is Number -> v.toInt() != 0
                    is String -> {
                        val t = v.trim().lowercase()
                        t.isNotEmpty() && t != "false" && t != "0" && t != "no" && t != "none" && t != "null"
                    }
                    is JSONArray -> (0 until v.length()).any { j ->
                        val t = v.optString(j).trim().lowercase()
                        t.isNotEmpty() && t != "false" && t != "0"
                    }
                    else -> false
                }
            }
            val adKeys = listOf(
                "audioDescription", "audio_description", "audioDesc", "audiodescricao",
                "audiodescrição", "audio-descricao", "hasAudioDescription", "has_ad",
                "hasAd", "isAd", "is_ad", "ad", "adAudio", "ad_audio",
            )
            val adFlag = adKeys.any { adValue(s, it) || adValue(hints, it) } || AudioDescription.matches(
                descText + " " + (s.str("name") ?: "") + " " + (s.str("title") ?: ""),
            )

            // Idiomas de áudio declarados pelo add-on (ex.: FenixFlix manda
            // ["pt-BR"]). Ajuda a reconhecer dublagem sem depender só do texto.
            val audioLangs = JSONArray()
            fun addLangs(v: Any?) {
                when (v) {
                    is JSONArray -> for (j in 0 until v.length()) {
                        val t = v.optString(j).trim()
                        if (t.isNotEmpty() && t != "null") audioLangs.put(t)
                    }
                    is String -> v.split(',', ';', '/', '|').forEach { part ->
                        val t = part.trim()
                        if (t.isNotEmpty()) audioLangs.put(t)
                    }
                }
            }
            addLangs(s.opt("audioLanguages"))
            addLangs(s.opt("audio_languages"))
            // "language" genérico costuma ser o idioma original/do catálogo, não
            // a faixa de áudio do stream; fica fora de audioLanguages.
            addLangs(s.opt("audioLanguage"))
            addLangs(s.opt("audio_language"))
            addLangs(hints?.opt("audioLanguages"))
            addLangs(hints?.opt("audio_languages"))

            // Evidência de idioma para áudio: quando o add-on declara a lista de
            // idiomas de áudio, ela é a autoridade (título "Dublado" não pode
            // contradizer audioLanguages=["en"]). Sem lista declarada, valem
            // rótulos humanos de name/title — nunca filename/URL/descrição.
            val declaredAudio = (0 until audioLangs.length())
                .mapNotNull { normalizeLangTag(audioLangs.optString(it)) }
            val audioText = listOfNotNull(s.str("name"), s.str("title")).joinToString(" ")
            val langsPt = if (declaredAudio.isNotEmpty()) {
                declaredAudio.any { primaryLangCode(it) == "pt" }
            } else {
                hasPortugueseAudio(audioLangs, audioText)
            }
            val ptAudio = adValue(s, "dubbed") || adValue(hints, "dubbed") || langsPt
            val adPortuguese = adFlag && (langsPt || ptAudio)

            val httpUrl = directRaw?.let { absoluteUrl(a.baseUrl, it) }?.takeIf { it.startsWith("http", true) }
            val playableHttp = if (httpUrl == null && directRaw == null && extUrl != null) extUrl else httpUrl

            // Torrent (magnet/infoHash): entram os gerais e os de audiodescrição.
            // Link HTTP direto continua tendo prioridade, mesmo que o add-on traga infoHash junto.
            if (rawMagnet != null || (playableHttp == null && infoHash != null)) {
                if (infoHash == null) {
                    others++
                    continue
                }
                torrents++
                val fileName = listOfNotNull(
                    s.str("filename"), hints?.str("filename"), s.str("file"),
                ).firstOrNull { it.isNotBlank() }.orEmpty()
                val fileIdx = when {
                    !s.has("fileIdx") || s.isNull("fileIdx") -> -1
                    else -> s.optInt("fileIdx", -1).let {
                        if (it >= 0) it else s.optString("fileIdx").trim().toIntOrNull() ?: -1
                    }
                }
                fun intField(obj: JSONObject?, keys: List<String>): Int? {
                    if (obj == null) return null
                    for (k in keys) {
                        if (!obj.has(k) || obj.isNull(k)) continue
                        when (val v = obj.opt(k)) {
                            is Number -> return v.toInt()
                            is String -> v.trim().toIntOrNull()?.let { return it }
                        }
                    }
                    return null
                }
                val seeders = intField(s, listOf("seeders", "seeds", "seed"))
                    ?: intField(hints, listOf("seeders", "seeds", "seed"))
                    ?: seederRe.find(s.str("title") ?: "")?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: -1
                val trackers = collectTrackers(s, hints, rawMagnet)
                val magnetName = fileName.ifBlank {
                    (s.str("title") ?: s.str("name") ?: infoHash).substringBefore('\n')
                }
                val magnet = buildMagnet(infoHash, magnetName, trackers)
                val addonKey = a.id.ifBlank { a.name }
                val binge = hints?.optString("bingeGroup")?.trim().orEmpty()
                val provider = if (binge.isNotEmpty()) "$addonKey:$binge" else addonKey
                out += JSONObject()
                    .put("addon", a.name)
                    .put("name", s.str("name") ?: "")
                    .put("title", s.str("title") ?: "")
                    .put("description", s.str("description") ?: s.str("filename") ?: "")
                    .put("url", magnet)
                    .put("headers", JSONObject())
                    .put("provider", provider)
                    .put("hls", false)
                    .put("dash", false)
                    .put("audioDescription", adFlag)
                    .put("adPortuguese", adPortuguese)
                    .put("dubbed", ptAudio)
                    .put("audioLanguages", audioLangs)
                    .put("notWebReady", false)
                    .put("torrent", true)
                    .put("infoHash", infoHash)
                    .put("torrentFileIdx", fileIdx)
                    .put("torrentFileName", fileName)
                    .put("seeders", seeders)
                continue
            }

            var url = playableHttp
            if (url == null) {
                others++
                continue
            }
            if (isJunkStream(url, s)) {
                others++
                continue
            }
            val headers = JSONObject()
            fun addHeaders(h: JSONObject?) {
                h?.keys()?.forEach { k ->
                    val v = h.optString(k)
                    // Cabeçalho inválido (vazio ou com quebra de linha) derrubaria o player.
                    if (k.isNotBlank() && v.isNotBlank() &&
                        !k.contains('\n') && !k.contains('\r') && !v.contains('\n') && !v.contains('\r')
                    ) headers.put(k, v)
                }
            }
            addHeaders(s.optJSONObject("headers"))
            addHeaders(hints?.optJSONObject("headers"))
            addHeaders(hints?.optJSONObject("proxyHeaders")?.optJSONObject("request"))

            // Identidade do "servidor" dentro do add-on (ex.: cada espelho do
            // FenixFlix tem um bingeGroup). Serve para lembrar quais fontes
            // falharam e mandá-las para o fim nas próximas buscas.
            val binge = hints?.optString("bingeGroup")?.trim().orEmpty()
            val addonKey = a.id.ifBlank { a.name }
            val provider = if (binge.isNotEmpty()) "$addonKey:$binge" else addonKey
            // Classificação única (MediaFormatPolicy): HLS aceita caminhos sem
            // extensão usados por alguns add-ons (ex.: ".../m"); DASH só pelo
            // endereço .mpd ou campo técnico explícito, nunca por "dash" no nome.
            val hls = MediaFormatPolicy.isHls(url, s.str("name") ?: "", s.str("title") ?: "")
            val dash = MediaFormatPolicy.isDash(url, s.str("mimeType") ?: "", s.str("type") ?: "")

            out += JSONObject()
                .put("addon", a.name)
                .put("name", s.str("name") ?: "")
                .put("title", s.str("title") ?: "")
                .put("description", s.str("description") ?: s.str("filename") ?: "")
                .put("url", url)
                .put("headers", headers)
                .put("provider", provider)
                .put("hls", hls)
                .put("dash", dash)
                .put("audioDescription", adFlag)
                .put("adPortuguese", adPortuguese)
                .put("dubbed", ptAudio)
                .put("audioLanguages", audioLangs)
                .put("notWebReady", hints?.optBoolean("notWebReady", false) ?: false)
        }
        RawStreams(out, torrents, others)
    }
}
