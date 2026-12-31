package com.lumen.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

// Teto por add-on na busca de fontes. O player abre no primeiro que responder;
// quem passar disso fica de fora para não segurar o "Assistir". Com a fila maior
// e a ordenação por saúde, 5 s é suficiente para os add-ons bons e rápidos.
const val STREAM_ADDON_TIMEOUT_MS = SpeedTuning.STREAM_ADDON_TIMEOUT_MS

const val CINEMETA = "https://v3-cinemeta.strem.io/manifest.json"
const val OPENSUBTITLES = "https://opensubtitles-v3.strem.io/manifest.json"

// Add-ons padrão já pré-configurados: priorizam filmes e séries dublados em
// português do Brasil, 1080p/720p (melhor equilíbrio entre qualidade e
// velocidade) e fontes com mais sementes. As URLs antigas ficam abaixo apenas
// para a migração trocá-las uma vez pelos padrões configurados.
private const val LEGACY_FENIXFLIX = "https://fenixflix.fenixhub.online/manifest.json"
private const val LEGACY_TORRENTIO = "https://torrentio.strem.fun/manifest.json"
private const val LEGACY_STREAMING_CATALOGS =
    "https://7a82163c306e-stremio-netflix-catalog-addon.baby-beamup.club/manifest.json"
private const val LEGACY_BRAZUCA =
    "https://94c8cb9f702d-brazuca-torrents.baby-beamup.club/manifest.json"
private const val LEGACY_MAGNETAR = "https://7e2a912be9c9-magnetar.baby-beamup.club/manifest.json"
private const val LEGACY_TORRENTCLAW = "https://torrentclaw.com/api/stremio/manifest.json"

// FenixFlix: só dublado (com fallback automático se não houver), 4K/1080p/720p/480p.
// O 4K vem na mesma resposta rápida do 1080p; a política só abre nele se ele
// chegar junto das outras fontes, sem atrasar a reprodução.
const val FENIXFLIX = "https://fenixflix.fenixhub.online/" +
    "qualities=4k,1080p,720p,sd%7Caudio=dublado%7C" +
    "catalogs=populares_movie,populares_series,recentes_movie,recentes_series,sazonal_movie,episodios_novos%7C" +
    "fallback=1/manifest.json"
// URL sem 4K usada até a versão anterior; a migração stream_defaults_123 troca
// uma única vez pela de cima (incluindo o manifest guardado no aparelho).
private const val FENIXFLIX_1080 = "https://fenixflix.fenixhub.online/" +
    "qualities=1080p,720p,sd%7Caudio=dublado%7C" +
    "catalogs=populares_movie,populares_series,recentes_movie,recentes_series,sazonal_movie,episodios_novos%7C" +
    "fallback=1/manifest.json"

// Add-ons da lista "Top 10 Stremio Addons" (menos a USA TV, que é de canais
// dos Estados Unidos). Todos os manifests abaixo respondem 200 e foram testados.
// Torrentio: idioma português primeiro, melhores sementes, sem CAM/legendas/480p,
// limite de 50 fontes (as dubladas ficam todas na frente).
const val TORRENTIO = "https://torrentio.strem.fun/" +
    "sort=seeders%7Clanguage=portuguese%7Cqualityfilter=cam,scr,other,unknown,480p%7C" +
    "minseeders=1%7Climit=50/manifest.json"
const val COMET = "https://comet.elfhosted.com/manifest.json"
const val MEDIAFUSION = "https://mediafusion.elfhosted.com/manifest.json"
const val TRAKT_TV = "https://2ecbbd610840-trakt.baby-beamup.club/manifest.json"
// Streaming Catalogs: Netflix, Disney+, Prime Video, Apple TV+ e HBO Max, com os
// Top 10 Mundiais e do Brasil para os catálogos ficarem em pt-BR.
const val STREAMING_CATALOGS =
    "https://7a82163c306e-stremio-netflix-catalog-addon.baby-beamup.club/" +
        "bmZ4LGRucCxhbXAsYXRwLGhibTo6QlI6MTc2NjYwMDAwMDAwMDoxOjE6QlI/manifest.json"
// Brazuca Torrents: mesmo formato de configuração do Torrentio, com prioridade
// para português e sementes, sem CAM/legendas/480p.
const val BRAZUCA = "https://94c8cb9f702d-brazuca-torrents.baby-beamup.club/" +
    "sort=seeders%7Clanguage=portuguese%7Cqualityfilter=cam,scr,other,unknown,480p%7C" +
    "minseeders=1%7Climit=50/manifest.json"
// A Cyberflix foi descontinuada (a instância pública saiu do ar). A AIOMetadata
// é da mesma equipe e cobre os mesmos catálogos; o add-on do TMDB entra junto
// porque já funciona sem configuração e traz catálogos de verdade.
const val AIOMETADATA = "https://aiometadata.elfhosted.com/manifest.json"
const val TMDB = "https://94c8cb9f702d-tmdb-addon.baby-beamup.club/manifest.json"

// Fontes adicionadas depois de testar a lista comunitária (outubro/2026):
// Stravo entrega catálogos e links MP4 diretos; Magnetar, TorrentClaw e NoTorrent
// ampliam os catálogos de filmes/séries; CNCVerse traz outra rota de stream.
// Stravo já usa o perfil "local", indicado para aplicativos instaláveis.
const val STRAVO = "https://stravo.site/local/manifest.json"
// Magnetar: região Brasil, português (Portugal/Brasil), 4K/1080p/720p, torrents
// e links diretos, ordenados por sementes. Token Base64URL gerado pela config oficial.
const val MAGNETAR = "https://7e2a912be9c9-magnetar.baby-beamup.club/" +
    "eyJyZWdpb24iOiJCUiIsImxpbmtNb2RlIjoiYm90aCIsInF1YWxpdGllcyI6WyIyMTYwcCIsIjEwODBwIiwiNzIwcCJdLCJsYW5ndWFnZXMiOlsicG9ydHVndWVzIiwicG9ydHVndWVzLWJyIl0sImxhbmd1YWdlVmVyc2lvbiI6Miwic29ydCI6InNlZWRlcnMiLCJsaW1pdCI6NTB9/manifest.json"
// TorrentClaw: idioma pt-BR, títulos em português, qualidade mínima 720p e mais sementes.
const val TORRENTCLAW = "https://addon.torrentclaw.com/api/stremio/" +
    "eyJsYW5nIjoicHQtQlIiLCJtZXRhTGFuZyI6InB0IiwicXVhbGl0eSI6IjcyMHAiLCJzb3J0Ijoic2VlZGVycyJ9/manifest.json"
const val NOTORRENT = "https://addon.notorrent2.workers.dev/manifest.json"
const val CNCVERSE = "https://cncverse.dpdns.org/u/p_0w1h8kl2m1r1eu/manifest.json"
// Catálogos e links com faixa em português (inclusive caminhos "pt_Português.m3u8").
const val IRACEMAFLIX = "https://iracemaflix-addon.eu.cc/manifest.json"

// Fontes extras de terceiros que devolvem MP4 diretos e podem trazer faixa de
// audiodescrição. Ficam fora dos padrões e só são ativadas com a opção de
// audiodescrição ligada; ao desligar, só o que foi instalado por aqui sai.
const val HYPER = "https://hyper.stravo.site/local/manifest.json"
const val STREMY = "https://stremy.eu/manifest.json"
const val TARBOOSH = "https://tarboosh.wixct.cc/manifest.json"
private const val AD_PACK_VERSION = 3
// Fontes com faixas/arquivos de audiodescrição. O Torrentio saiu daqui e virou
// fonte geral padrão: entrega torrents dublados e em 4K mesmo com a AD desligada.
private val AD_ADDONS = listOf(HYPER, STREMY, TARBOOSH)

// Os padrões atuais: só fontes que respondem e ajudam de verdade na busca,
// nos catálogos ou na reprodução. Add-ons de torrent sem debrid e os que
// respondiam vazio/erro saíram da lista padrão (seguem instaláveis pelo catálogo).
private val DEFAULT_ADDONS = listOf(
    CINEMETA,
    OPENSUBTITLES,
    FENIXFLIX,
    TORRENTIO,
    STREAMING_CATALOGS,
    STRAVO,
    MAGNETAR,
    TORRENTCLAW,
    NOTORRENT,
    CNCVERSE,
    IRACEMAFLIX,
    // O usuário pediu o Brazuca de volta: é referência em fontes dubladas.
    BRAZUCA,
)

// URLs antigas dos padrões que ganharam configuração. A migração stream_defaults_120
// troca cada uma pela versão configurada uma única vez, sem duplicar add-ons.
private val CONFIGURED_DEFAULT_URLS = mapOf(
    LEGACY_FENIXFLIX to FENIXFLIX,
    LEGACY_TORRENTIO to TORRENTIO,
    LEGACY_STREAMING_CATALOGS to STREAMING_CATALOGS,
    LEGACY_BRAZUCA to BRAZUCA,
    LEGACY_MAGNETAR to MAGNETAR,
    LEGACY_TORRENTCLAW to TORRENTCLAW,
)

data class CatalogRef(val addon: Addon, val catalog: CatalogDef)

class Repository(private val context: Context) {
    private val prefs = AppPrefs.open(context, "netcine")

    // Fontes embutidas no app (sempre presentes, não dá para remover).
    private val builtinAddons = listOfNotNull(
        ArchiveSource.addon,
        MovieBoxSource.addon.takeIf { MovieBoxSource.isConfigured },
    )

    init {
        MovieBoxSource.init(context)
        // Quem já usava a versão anterior ganha os add-ons padrão uma vez, para
        // o "Assistir" e os catálogos funcionarem sem instalação manual.
        if (!prefs.getBoolean("stream_defaults_071", false)) {
            val urls = installedUrls()
            val missing = DEFAULT_ADDONS.filter { it !in urls }
            if (missing.isNotEmpty()) save(urls + missing)
            prefs.edit().putBoolean("stream_defaults_071", true).apply()
        }
        // King Cine saiu do ar e o domínio do BXStreams não resolve mais; os dois
        // foram padrão em versões antigas e saem uma vez para o "Assistir" não
        // perder tempo esperando add-on morto. Quem quiser pode reinstalar depois.
        if (!prefs.getBoolean("stream_defaults_109", false)) {
            val dead = setOf(
                "https://king-cine.onrender.com/manifest.json",
                "https://bxteam.cloud/manifest.json",
            )
            val urls = installedUrls()
            val kept = urls.filter { it !in dead }
            if (kept.size != urls.size) save(kept)
            prefs.edit().putBoolean("stream_defaults_109", true).apply()
        }
        // Lista padrão revisada: troca os add-ons que só mandavam torrent/aviso ou
        // estavam fora do ar por fontes que respondem com catálogos e MP4 diretos
        // (Stravo/MovieBox, Magnetar, TorrentClaw, NoTorrent e CNCVerse). Roda uma
        // vez; quem quiser reinstalar algum dos antigos pode usar o catálogo.
        if (!prefs.getBoolean("stream_defaults_114", false)) {
            val retired = setOf(
                LEGACY_TORRENTIO, TORRENTIO, COMET, MEDIAFUSION, AIOMETADATA, TMDB, TRAKT_TV,
            )
            val urls = installedUrls()
            val kept = urls.filter { it !in retired }
            val missing = DEFAULT_ADDONS.filter { it !in kept }
            if (missing.isNotEmpty() || kept.size != urls.size) save(kept + missing)
            prefs.edit().putBoolean("stream_defaults_114", true).apply()
        }
        // Brazuca de volta: quem já tinha o app ganha o add-on uma vez, sem
        // mexer nos outros add-ons que a pessoa instalou ou removeu.
        if (!prefs.getBoolean("stream_defaults_115", false)) {
            val urls = installedUrls()
            if (BRAZUCA !in urls) save(urls + BRAZUCA)
            prefs.edit().putBoolean("stream_defaults_115", true).apply()
        }
        // Iracemaflix amplia os catálogos e as fontes com faixa em português.
        if (!prefs.getBoolean("stream_defaults_116", false)) {
            val urls = installedUrls()
            if (IRACEMAFLIX !in urls) save(urls + IRACEMAFLIX)
            prefs.edit().putBoolean("stream_defaults_116", true).apply()
        }
        // O Torrentio vira fonte geral padrão (dublado em pt-BR, 4K e reserva
        // quando o link direto falha), sem depender da audiodescrição.
        if (!prefs.getBoolean("stream_defaults_117", false)) {
            val urls = installedUrls()
            if (TORRENTIO !in urls) save(urls + TORRENTIO)
            prefs.edit().putBoolean("stream_defaults_117", true).apply()
        }
        // Padrões pré-configurados (pt-BR dublado, 1080p/720p, mais sementes):
        // troca as URLs antigas pelas configuradas uma única vez, preservando a
        // ordem e os add-ons extras da pessoa, sem duplicar nada.
        if (!prefs.getBoolean("stream_defaults_120", false)) {
            val urls = installedUrls()
            val converted = LinkedHashSet<String>()
            val replaced = ArrayList<String>()
            for (u in urls) {
                val mapped = CONFIGURED_DEFAULT_URLS[u] ?: u
                if (mapped != u) replaced += u
                converted += mapped
            }
            if (replaced.isNotEmpty() || converted.size != urls.size) save(converted.toList())
            replaced.forEach { prefs.edit().remove(cacheKey(it)).apply() }
            prefs.edit().putBoolean("stream_defaults_120", true).apply()
        }
        // Fase 6: o FenixFlix passa a pedir 4K (responde na mesma velocidade do
        // 1080p). Quem estava na URL sem 4K troca uma vez; o manifest antigo sai
        // do cache para o novo ser buscado com a configuração certa.
        if (!prefs.getBoolean("stream_defaults_123", false)) {
            val urls = installedUrls()
            val converted = urls.map { if (it == FENIXFLIX_1080) FENIXFLIX else it }.distinct()
            if (converted != urls) {
                save(converted)
                prefs.edit().remove(cacheKey(FENIXFLIX_1080)).apply()
            }
            prefs.edit().putBoolean("stream_defaults_123", true).apply()
        }
        // O pacote de audiodescrição segue a opção do aparelho/app: só entra
        // quando ligada e nunca é instalado em quem está com ela desligada.
        syncAdAddons(AppSettings(context).adDescription)
    }

    // Muitos add-ons ao mesmo tempo podem derrubar a rede do celular. Oito por vez
    // é suficiente para responder rápido sem parecer que o app travou.
    private val gate = Semaphore(8)

    // As fontes têm fila própria: não ficam atrás dos catálogos da tela inicial.
    // O tamanho cobre todos os add-ons padrão, então eles largam juntos.
    private val streamGate = Semaphore(SpeedTuning.STREAM_GATE)

    // Latência e falhas por add-on, aprendidas neste aparelho (fase 2).
    private val addonHealth = AddonHealthStore(prefs)

    // O tempo começa a contar depois da vez na fila: um add-on que esperou a vez
    // ainda ganha os seus segundos, e o limite vale para a chamada de verdade.
    private suspend fun <T> limited(ms: Long, block: suspend () -> T): T? =
        gate.withPermit { withTimeoutOrNull(ms) { block() } }

    private suspend fun <T> limitedStream(ms: Long, block: suspend () -> T): T? =
        streamGate.withPermit { withTimeoutOrNull(ms) { block() } }

    // ------------------------------------------------------------ add-ons instalados

    private fun installedUrls(): List<String> {
        val raw = prefs.getString("addons", null) ?: return DEFAULT_ADDONS
        return try { JSONArray(raw).strList() } catch (e: Exception) { DEFAULT_ADDONS }
    }

    private fun save(urls: List<String>) {
        prefs.edit().putString("addons", JSONArray(urls).toString()).apply()
    }

    // O manifest fica guardado no aparelho. Se a internet falhar na abertura do app,
    // o add-on continua instalado com os recursos que já conhecemos.
    private fun cacheKey(url: String) = "m::$url"
    private fun cacheAtKey(url: String) = "mat::$url"

    private fun cacheManifest(url: String, raw: String) {
        prefs.edit()
            .putString(cacheKey(url), raw)
            .putLong(cacheAtKey(url), System.currentTimeMillis())
            .apply()
    }

    private fun cachedAddon(url: String): Addon? {
        val raw = prefs.getString(cacheKey(url), null) ?: return null
        return runCatching { AddonApi.parseManifest(url, raw) }.getOrNull()
    }

    /** Manifest guardado e há quanto tempo (Long.MAX_VALUE quando não há registro de data). */
    private fun cachedAddonAge(url: String): Long = runCatching {
        val raw = prefs.getString(cacheKey(url), null) ?: return Long.MAX_VALUE
        val at = prefs.getLong(cacheAtKey(url), 0L)
        if (at <= 0L) Long.MAX_VALUE else (System.currentTimeMillis() - at).coerceAtLeast(0L)
    }.getOrDefault(Long.MAX_VALUE)

    /** Add-on que não respondeu e não tem cache: aparece na lista para poder tentar de novo. */
    private fun offlineAddon(url: String): Addon {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: url
        return Addon(
            transportUrl = url,
            baseUrl = AddonApi.baseUrlOf(url),
            id = url,
            name = host,
            description = "Não consegui carregar este add-on agora. O servidor dele pode estar fora do ar — toque em “Tentar de novo”.",
            version = "",
            logo = null,
            types = emptyList(),
            catalogs = emptyList(),
            resources = emptyList(),
            idPrefixes = null,
            loadError = "Sem resposta do add-on",
        )
    }

    /** Add-ons já conhecidos no aparelho, sem esperar a internet: a tela abre preenchida na hora. */
    fun cachedAddons(): List<Addon> =
        (builtinAddons + installedUrls().mapNotNull { cachedAddon(it) }).distinctBy { it.transportUrl }

    /**
     * Embutido + instalados. Manifest guardado há pouco tempo (janela curta de
     * [SpeedTuning.manifestCache]) é usado sem tocar a rede; um manifest vencido
     * é buscado de novo e, se a internet falhar, o último guardado continua valendo.
     */
    suspend fun loadAddons(): List<Addon> = withContext(Dispatchers.IO) { coroutineScope {
        val remote = installedUrls()
            .map { url ->
                async {
                    val cached = cachedAddon(url)
                    val age = cachedAddonAge(url)
                    if (cached != null && SpeedTuning.manifestCache.verdict(age) == CacheVerdict.FRESH) {
                        return@async cached
                    }
                    val t0 = System.nanoTime()
                    val fetched = runCatching {
                        limited(8_000) { AddonApi.fetchManifestWithRaw(url) }
                    }.getOrNull()
                    val elapsed = (System.nanoTime() - t0) / 1_000_000L
                    if (fetched != null) {
                        addonHealth.record(fetched.first.transportUrl, elapsed, ok = true)
                        cacheManifest(fetched.first.transportUrl, fetched.second)
                        fetched.first
                    } else {
                        addonHealth.record(url, elapsed, ok = false)
                        cached ?: offlineAddon(url)
                    }
                }
            }
            .awaitAll()
        (builtinAddons + remote).distinctBy { it.transportUrl }
    } }

    /** Guarda nome e ano do título para os provedores nativos (MovieBox) o acharem pelo id IMDb/TMDB. */
    fun rememberTitle(type: String, id: String, name: String, releaseInfo: String?) {
        if (id.isNotBlank() && name.isNotBlank()) TitleHints.remember(type, id, name, releaseInfo)
    }

    /** Resumo curto da saúde observada de um add-on, para a tela de Add-ons. */
    fun addonHealthSummary(url: String): String? {
        val s = runCatching { addonHealth.stat(url) }.getOrNull() ?: return null
        if (s.ok == 0 && s.fail == 0) return null
        val parts = ArrayList<String>()
        if (s.ok > 0) parts += "respondeu ${s.ok}x"
        if (s.fail > 0) parts += "falhou ${s.fail}x"
        if (s.ok > 0 && s.latencyMs > 0L) parts += "~${s.latencyMs / 1000.0} s"
        return parts.joinToString(" · ")
    }

    suspend fun install(rawUrl: String): Addon {
        val (addon, raw) = AddonApi.fetchManifestWithRaw(rawUrl)
        val urls = installedUrls()
        if (addon.transportUrl !in urls) save(urls + addon.transportUrl)
        cacheManifest(addon.transportUrl, raw)
        return addon
    }

    fun remove(transportUrl: String) {
        save(installedUrls().filter { it != transportUrl })
        val auto = adAutoUrls()
        if (transportUrl in auto) {
            val kept = auto.filter { it != transportUrl }
            prefs.edit().putString("ad_auto_addons", JSONArray(kept).toString()).apply()
        }
        prefs.edit().remove(cacheKey(transportUrl)).remove(cacheAtKey(transportUrl)).apply()
        addonHealth.remove(transportUrl)
    }

    private fun adAutoUrls(): List<String> {
        val raw = prefs.getString("ad_auto_addons", null) ?: return emptyList()
        return try { JSONArray(raw).strList() } catch (e: Exception) { emptyList() }
    }

    /**
     * Instala ou remove o pacote extra de audiodescrição conforme a opção do
     * aparelho/app. Só remove os add-ons que este pacote instalou sozinho:
     * os que a pessoa instalou por conta própria permanecem.
     */
    fun syncAdAddons(enabled: Boolean) {
        val urls = installedUrls()
        val auto = adAutoUrls()
        if (enabled) {
            if (prefs.getInt("ad_pack_version", 0) == AD_PACK_VERSION) return
            val added = AD_ADDONS.filter { it !in urls }
            if (added.isNotEmpty()) save(urls + added)
            // O Torrentio virou fonte geral padrão: nunca entra na lista de remoção do pacote.
            val autoNext = (auto + added).filter { it != TORRENTIO }.distinct()
            prefs.edit()
                .putString("ad_auto_addons", JSONArray(autoNext).toString())
                .putInt("ad_pack_version", AD_PACK_VERSION)
                .apply()
        } else {
            // Só sai o que o pacote marcou como instalado automaticamente; o que
            // a pessoa instalou por conta própria (e o Torrentio, agora padrão) permanece.
            val removable = auto.filter { it != TORRENTIO }
            if (removable.isNotEmpty()) {
                val gone = removable.toSet()
                val kept = urls.filter { it !in gone }
                if (kept.size != urls.size) save(kept)
                removable.forEach {
                    prefs.edit().remove(cacheKey(it)).remove(cacheAtKey(it)).apply()
                    addonHealth.remove(it)
                }
            }
            prefs.edit()
                .putString("ad_auto_addons", "[]")
                .putInt("ad_pack_version", 0)
                .apply()
        }
    }

    /**
     * Catálogo completo: a lista oficial do Stremio mais a lista comunitária
     * embutida no app. Nada é filtrado: todo add-on aparece e pode ser instalado.
     */
    suspend fun directory(): List<DirEntry> = withContext(Dispatchers.IO) {
        val official = runCatching {
            limited(20_000) { AddonApi.directory() }
        }.getOrNull().orEmpty()
        (official + bundledDirectory()).distinctBy { it.url }
    }

    /** Lê a lista comunitária que vem dentro do APK, para funcionar mesmo sem internet. */
    private fun bundledDirectory(): List<DirEntry> = runCatching {
        val raw = context.assets.open("addons_extra.json").bufferedReader().use { it.readText() }
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = o.str("url") ?: return@mapNotNull null
            DirEntry(
                name = o.str("name") ?: url,
                description = o.str("description") ?: "",
                logo = o.str("logo"),
                url = url,
                types = o.optJSONArray("types")?.strList() ?: emptyList(),
                resources = o.optJSONArray("resources")?.strList() ?: emptyList(),
                configurable = o.optBoolean("configurable", false),
                configRequired = o.optBoolean("configRequired", false),
            )
        }
    }.getOrDefault(emptyList())

    // ------------------------------------------------------------ progresso do player

    fun progress(key: String): Long = prefs.getLong("p_$key", 0L)

    /** Guarda onde o usuário parou. Início (menos de 15 s) e fim (95%) não contam. */
    fun saveProgress(key: String, pos: Long, dur: Long) {
        if (key.isBlank() || dur <= 0L) return
        val e = prefs.edit()
        if (pos < 15_000L || pos > dur * 0.95) e.remove("p_$key") else e.putLong("p_$key", pos)
        e.apply()
    }

    /**
     * Add-ons que podem responder por este recurso. Primeiro os que declaram
     * compatibilidade exata; depois os que têm o recurso para o tipo, mas cujos
     * prefixos de id estão desatualizados (acontece em muitos add-ons da comunidade).
     */
    private fun pick(addons: List<Addon>, resource: String, type: String, id: String): List<Addon> {
        val strict = addons.filter { it.supports(resource, type, id) }
        val loose = addons.filter { !it.builtin && it.hasResource(resource) && it.supportsType(resource, type) }
        return (strict + loose).distinctBy { it.transportUrl }
    }

    suspend fun subtitles(addons: List<Addon>, type: String, id: String): List<SubtitleItem> = coroutineScope {
        val candidates = pick(addons, "subtitles", type, id)
        // Add-ons de legenda problemáticos vão para o fim, como nas fontes.
        val health = addonHealth.snapshot(candidates.map { it.transportUrl })
        val asked = AddonHealthPolicy.sort(candidates, { it.transportUrl }, health)
        val lists = asked.map { a ->
            async {
                val t0 = System.nanoTime()
                val result = limited(15_000) {
                    try {
                        AddonApi.subtitles(a, type, id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                val elapsed = (System.nanoTime() - t0) / 1_000_000L
                if (result == null) {
                    addonHealth.record(a.transportUrl, elapsed, ok = false)
                } else if (result.isNotEmpty()) {
                    addonHealth.record(a.transportUrl, elapsed, ok = true)
                }
                result ?: emptyList()
            }
        }.awaitAll()
        lists.flatten()
            .distinctBy { it.url }
            .sortedBy {
                if (it.lang.startsWith("por", true) || it.lang.startsWith("pt", true) || it.lang.startsWith("pob", true)) 0 else 1
            }
            .take(20)
    }

    // ------------------------------------------------------------ catálogos

    fun homeCatalogs(addons: List<Addon>): List<CatalogRef> {
        val external = addons.filter { !it.builtin }.flatMap { a ->
            // Até três fileiras por add-on: mais títulos para explorar no Início
            // sem que um único add-on ocupe todas as fileiras. A tela inicial é de
            // filmes e séries; catálogos de canais (IPTV) continuam disponíveis na
            // busca e na área de canais, sem ocupar as fileiras daqui.
            a.catalogs.filter {
                it.requiredExtras.isEmpty() && (it.type == "movie" || it.type == "series")
            }.take(3).map { CatalogRef(a, it) }
        }
        return external.take(26)
    }

    // Um mesmo catálogo pode ser pedido por Home, busca e seletores ao mesmo tempo:
    // compartilha a requisição em andamento em vez de duplicar a rede.
    private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val catalogInflight = ConcurrentHashMap<String, Deferred<List<Meta>>>()

    suspend fun fetchCatalog(ref: CatalogRef, search: String? = null, skip: Int = 0): List<Meta> {
        val key = "${ref.addon.transportUrl}|${ref.catalog.type}|${ref.catalog.id}|${search.orEmpty()}|$skip"
        while (true) {
            catalogInflight[key]?.let { existing ->
                return try {
                    existing.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            }
            val job = fetchScope.async { fetchCatalogInner(ref, search, skip) }
            val prev = catalogInflight.putIfAbsent(key, job)
            if (prev == null) {
                job.invokeOnCompletion { catalogInflight.remove(key, job) }
                return try {
                    job.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            }
            job.cancel()
        }
    }

    private suspend fun fetchCatalogInner(ref: CatalogRef, search: String?, skip: Int): List<Meta> {
        val items = limited(10_000) {
            if (ref.addon.builtin) {
                ArchiveSource.catalog(ref.catalog.id, search, skip)
            } else {
                AddonApi.catalog(ref.addon, ref.catalog, search, skip)
            }
        }
        // Gravar o catálogo em arquivo (JSON de até 120 títulos) não pode rodar na tela principal.
        if (!items.isNullOrEmpty() && search == null && skip == 0) {
            withContext(Dispatchers.IO) { saveCatalog(ref, items) }
        }
        return items.orEmpty()
    }

    /** Escrita atômica em disco: um arquivo parcial nunca substitui o cache válido. */
    private fun writeAtomic(file: java.io.File, text: String) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = java.io.File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) {
                    file.writeText(text)
                    tmp.delete()
                }
            }
        }
    }

    // ---- catálogos guardados no aparelho (abertura instantânea e capas já em cache)

    private fun catalogFile(ref: CatalogRef): java.io.File {
        val key = "${ref.addon.transportUrl}|${ref.catalog.type}|${ref.catalog.id}"
        return java.io.File(context.filesDir, "cat_" + safeHash(key) + ".json")
    }

    /** Nome de arquivo estável e sem colisões de hashCode (SHA-256 truncado, só hex). */
    private fun safeHash(text: String): String = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        md.digest(text.toByteArray(Charsets.UTF_8)).take(16).joinToString("") { "%02x".format(it) }
    }.getOrDefault(Integer.toHexString(text.hashCode()))

    private fun metaToJson(m: Meta): JSONObject = JSONObject().apply {
        put("id", m.id)
        put("type", m.type)
        put("name", m.name)
        put("poster", m.poster ?: JSONObject.NULL)
        put("background", m.background ?: JSONObject.NULL)
        put("logo", m.logo ?: JSONObject.NULL)
        put("description", m.description ?: JSONObject.NULL)
        put("releaseInfo", m.releaseInfo ?: JSONObject.NULL)
        put("rating", m.rating ?: JSONObject.NULL)
        put("votes", m.votes)
        put("runtime", m.runtime ?: JSONObject.NULL)
        put("genres", JSONArray(m.genres))
        put("cast", JSONArray(m.cast))
        put("creators", JSONArray(m.creators))
        put("director", m.director ?: JSONObject.NULL)
        put("ageRating", m.ageRating ?: JSONObject.NULL)
        put("posterShape", m.posterShape ?: JSONObject.NULL)
    }

    /** Idade do catálogo guardado em disco (Long.MAX_VALUE quando ainda não existe). */
    private fun catalogAgeMs(ref: CatalogRef): Long {
        val f = catalogFile(ref)
        if (!f.exists()) return Long.MAX_VALUE
        return (System.currentTimeMillis() - f.lastModified()).coerceAtLeast(0L)
    }

    /** Lê da memória do aparelho a última lista de um catálogo da tela inicial. */
    private fun cachedCatalog(ref: CatalogRef): List<Meta> = runCatching {
        val f = catalogFile(ref)
        if (!f.exists() || f.length() > 5_000_000L) return emptyList()
        // Stale-while-revalidate: o catálogo guardado vale por até 14 dias; a
        // atualização em segundo plano decide quando buscar de novo.
        val age = (System.currentTimeMillis() - f.lastModified()).coerceAtLeast(0L)
        if (age > SpeedTuning.catalogCache.maxStaleMs) return emptyList()
        val arr = JSONArray(f.readText())
        val out = ArrayList<Meta>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            AddonApi.parseMeta(o, ref.catalog.type)?.let { out += it }
        }
        out
    }.getOrDefault(emptyList())

    private fun saveCatalog(ref: CatalogRef, list: List<Meta>) {
        runCatching {
            if (list.isEmpty()) return
            val arr = JSONArray()
            list.take(120).forEach { arr.put(metaToJson(it)) }
            writeAtomic(catalogFile(ref), arr.toString())
            pruneCatalogFiles()
        }
    }

    /** Mantém no máximo 160 catálogos em disco: remove os mais antigos e `.tmp` órfãos. */
    private fun pruneCatalogFiles() {
        runCatching {
            val files = context.filesDir.listFiles { f ->
                f.isFile && (f.name.startsWith("cat_") || f.name.endsWith(".tmp"))
            } ?: return
            val now = System.currentTimeMillis()
            for (f in files) {
                if (f.name.endsWith(".tmp") && now - f.lastModified() > 60_000L) f.delete()
            }
            val cats = files.filter { it.name.startsWith("cat_") && it.name.endsWith(".json") }
            if (cats.size > 160) {
                cats.sortedBy { it.lastModified() }.take(cats.size - 160).forEach { it.delete() }
            }
        }
    }

    /** Linhas guardadas da Home e a idade de cada uma (para decidir o que revalidar). */
    class CachedHomeState(val rows: List<HomeRow>, val ages: Map<String, Long>)

    suspend fun cachedHomeState(addons: List<Addon>): CachedHomeState = withContext(Dispatchers.IO) {
        val rows = ArrayList<HomeRow>()
        val ages = HashMap<String, Long>()
        homeCatalogs(addons).forEach { ref ->
            val title = rowTitle(ref)
            ages[title] = catalogAgeMs(ref)
            val items = cachedCatalog(ref)
            if (items.isNotEmpty()) rows += HomeRow(title, items)
        }
        CachedHomeState(rows, ages)
    }

    /** Idade de cada catálogo da Home em disco, sem reler o JSON (barato para decidir o que revalidar). */
    suspend fun cachedCatalogAges(addons: List<Addon>): Map<String, Long> = withContext(Dispatchers.IO) {
        val ages = HashMap<String, Long>()
        homeCatalogs(addons).forEach { ref -> ages[rowTitle(ref)] = catalogAgeMs(ref) }
        ages
    }

    /** Linhas da tela inicial já guardadas, para aparecerem antes da internet responder. */
    suspend fun cachedHomeRows(addons: List<Addon>): List<HomeRow> = cachedHomeState(addons).rows

    // ---- catálogo editorial canônico (JSON estático, fase 5)

    private fun canonicalAssetRows(): List<HomeRow> = runCatching {
        val raw = context.assets.open(CanonicalCatalog.ASSET_NAME)
            .bufferedReader().use { it.readText() }
        CanonicalCatalog.parse(raw)
    }.getOrDefault(emptyList())

    private fun canonicalCachedRows(): List<HomeRow> = runCatching {
        val f = java.io.File(context.filesDir, CanonicalCatalog.CACHE_FILE)
        if (!f.exists() || f.length() > 3_000_000L) return emptyList()
        val raw = f.readText()
        val rows = CanonicalCatalog.parse(raw)
        rows
    }.getOrDefault(emptyList())

    /** Fileiras editoriais disponíveis agora: cache atualizado em disco ou o JSON embutido no APK. */
    suspend fun canonicalRows(): List<HomeRow> = withContext(Dispatchers.IO) {
        canonicalCachedRows().ifEmpty { canonicalAssetRows() }
    }

    /**
     * Revalida o catálogo canônico contra o arquivo estático publicado (GitHub).
     * Só age quando o cache tem mais de [CanonicalCatalog.REFRESH_AFTER_MS] horas
     * ou não existe; nunca bloqueia a Home por muito tempo e cai no embutido se falhar.
     */
    suspend fun refreshCanonicalCatalog(): List<HomeRow>? = withContext(Dispatchers.IO) {
        val file = java.io.File(context.filesDir, CanonicalCatalog.CACHE_FILE)
        val now = System.currentTimeMillis()
        val needs = !file.exists() || now - file.lastModified() > CanonicalCatalog.REFRESH_AFTER_MS
        if (!needs) return@withContext null
        val raw = runCatching {
            withTimeoutOrNull(4_000) { Http.get(CanonicalCatalog.REMOTE_URL, retries = 1) }
        }.getOrNull() ?: return@withContext null
        val rows = CanonicalCatalog.parse(raw)
        if (rows.isEmpty()) return@withContext null
        val current = canonicalCachedRows().ifEmpty { canonicalAssetRows() }
        if (rows == current) {
            writeAtomic(file, raw)
            return@withContext null
        }
        writeAtomic(file, raw)
        if (!file.exists()) return@withContext null
        rows
    }

    fun rowTitle(ref: CatalogRef): String {
        val name = catalogNamePt(ref.catalog.name)
        return if (ref.addon.builtin) name else "$name · ${typeLabel(ref.catalog.type)}"
    }

    // A busca tem fila própria: não espera a tela inicial terminar de carregar os catálogos.
    private val searchGate = Semaphore(16)

    /**
     * Catálogos que aceitam busca por texto. Filmes e séries vêm primeiro; dos
     * canais de TV fica só o catálogo principal de cada add-on (os demais repetem
     * os mesmos canais e só atrasavam a busca).
     */
    private fun searchRefs(addons: List<Addon>): List<CatalogRef> {
        val all = addons.filter { !it.builtin }.flatMap { a ->
            a.catalogs
                .filter { it.searchable && it.requiredExtras.all { r -> r == "search" || r == "skip" } }
                .map { CatalogRef(a, it) }
        }
        if (all.isEmpty()) {
            // Nenhum manifest em memória se declarou pesquisável (cache antigo ou
            // add-on que respondeu sem catálogos). Quase todos aceitam "search=" no
            // catálogo principal mesmo sem anunciar isso no manifest; é melhor
            // tentar do que devolver busca vazia.
            return addons.filter { !it.builtin }
                .flatMap { a ->
                    a.catalogs
                        .filter { it.type == "movie" || it.type == "series" }
                        .filter { it.requiredExtras.all { r -> r == "search" || r == "skip" } }
                        .map { CatalogRef(a, it) }
                }
                .groupBy { it.addon.transportUrl to it.catalog.type }
                .map { it.value.first() }
        }
        val (tv, main) = all.partition { it.catalog.type == "tv" }
        val keptTv = tv.groupBy { it.addon.transportUrl }.flatMap { (_, list) ->
            listOfNotNull(list.firstOrNull { it.catalog.id == "kingcine-tv" } ?: list.firstOrNull())
        }
        // Vários catálogos de busca do mesmo add-on (ex.: Iracemaflix com o
        // catálogo principal + quatro rankings de filmes e quatro de séries)
        // devolvem os mesmos títulos e só triplicavam resultados e tempo de busca.
        // Fica um catálogo por add-on e tipo, preferindo o principal aos rankings.
        fun isRanking(c: CatalogDef): Boolean {
            val raw = (c.id + " " + c.name).lowercase()
            return listOf("ranking", "rank", "trending", "em alta", "popular", "featured", "top ").any { raw.contains(it) }
        }
        fun preferType(c: CatalogDef): Boolean {
            val raw = (c.id + " " + c.name).lowercase()
            val word = if (c.type == "series") listOf("series", "serie", "show", "tv") else listOf("movie", "filme", "film")
            return word.any { raw.contains(it) }
        }
        val keptMain = main.groupBy { it.addon.transportUrl to it.catalog.type }.map { (_, list) ->
            list.sortedWith(
                compareBy<CatalogRef>(
                    { if (isRanking(it.catalog)) 1 else 0 },
                    { if (preferType(it.catalog)) 0 else 1 },
                ),
            ).first()
        }
        return keptMain + keptTv
    }

    private suspend fun searchCatalog(ref: CatalogRef, text: String): List<Meta> =
        withTimeoutOrNull(9_000) {
            searchGate.withPermit {
                if (ref.addon.builtin) ArchiveSource.catalog(ref.catalog.id, text, 0)
                else AddonApi.catalog(ref.addon, ref.catalog, text, 0)
            }
        } ?: emptyList()

    /** Resultados em etapas: cada add-on que responde já faz a lista crescer, sem esperar o mais lento. */
    fun searchStream(
        addons: List<Addon>,
        query: String,
    ): Flow<List<Meta>> = channelFlow {
        val refs = searchRefs(addons)
        val acc = ArrayList<Meta>()
        val lock = Mutex()
        refs.map { ref ->
            launch {
                val got = runCatching { searchCatalog(ref, query) }.getOrDefault(emptyList())
                if (got.isNotEmpty()) lock.withLock {
                    acc += got
                    send(dedupeMetas(acc))
                }
            }
        }.joinAll()
    }

    suspend fun search(
        addons: List<Addon>,
        query: String,
    ): List<Meta> = coroutineScope {
        val refs = searchRefs(addons)
        val lists = refs
            .map { ref -> async { runCatching { searchCatalog(ref, query) }.getOrDefault(emptyList()) } }
            .awaitAll()
        // Canônico: o mesmo filme/série com ids ou nomes diferentes entre add-ons
        // aparece uma vez só, já com o nome em pt-BR e os melhores metadados.
        dedupeMetas(lists.flatten())
    }

    /** Remove repetidos (mesmo id vindo de add-ons diferentes) usando o núcleo em Rust. */
    private fun dedupe(list: List<Meta>): List<Meta> {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id)) }
        val kept = JSONArray(NativeCore.dedupeMetas(arr.toString()))
        val firstById = list.asReversed().associateBy { it.id } // o último do inverso é o primeiro original
        return (0 until kept.length()).mapNotNull { i -> firstById[kept.optJSONObject(i)?.optString("id")] }
    }

    // ------------------------------------------------------------ detalhes e fontes

    /** Add-ons de metadados em português (TMDB) têm prioridade sobre os que só trazem inglês. */
    private fun metaOrder(a: Addon): Int =
        if ((a.id + a.name).contains("tmdb", ignoreCase = true) || (a.id + a.name).contains("movie database", ignoreCase = true)) 0 else 1

    // Detalhes completos: cache curto + single-flight para Home/detalhes/elenco não
    // repetirem a mesma consulta a cada abertura da tela.
    private val metaCache = ConcurrentHashMap<String, Meta>()
    private val metaCacheAt = ConcurrentHashMap<String, Long>()
    private val metaInflight = ConcurrentHashMap<String, Deferred<Meta?>>()
    private val META_TTL_MS = 10 * 60_000L

    private suspend fun awaitMeta(d: Deferred<Meta?>): Meta? = try {
        d.await()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    suspend fun meta(addons: List<Addon>, type: String, id: String): Meta? {
        val key = addons.map { it.transportUrl }.sorted().joinToString("|") + "|" + type + "|" + id
        val now = System.currentTimeMillis()
        metaCache[key]?.let { cached ->
            val at = metaCacheAt[key] ?: 0L
            if (now - at <= META_TTL_MS) return cached
        }
        metaInflight[key]?.let { return awaitMeta(it) }
        val job = fetchScope.async { metaUncached(addons, type, id) }
        val prev = metaInflight.putIfAbsent(key, job)
        if (prev != null) {
            job.cancel()
            return awaitMeta(prev)
        }
        job.invokeOnCompletion { metaInflight.remove(key, job) }
        val fetched = awaitMeta(job)
        if (fetched != null) {
            if (metaCache.size > 300) {
                metaCache.clear()
                metaCacheAt.clear()
            }
            metaCache[key] = fetched
            metaCacheAt[key] = System.currentTimeMillis()
        }
        return fetched
    }

    private suspend fun metaUncached(addons: List<Addon>, type: String, id: String): Meta? = coroutineScope {
        val candidates = pick(addons, "meta", type, id).sortedBy { metaOrder(it) }
        // Consulta todos ao mesmo tempo: o detalhe abre no ritmo do mais rápido, não
        // na soma dos tempos de cada add-on.
        val results = candidates
            .map { a ->
                async {
                    a to limited(4_000) {
                        runCatching {
                            if (a.builtin) {
                                if (a.id == MovieBoxSource.ID) null else ArchiveSource.meta(id)
                            } else if (a.id.equals("com.linvo.cinemeta", true) ||
                                a.baseUrl.contains("cinemeta.strem.io", ignoreCase = true)
                            ) {
                                // Passa pelo mesmo cache usado para completar créditos.
                                AddonApi.cinemetaMeta(type, id)
                            } else {
                                AddonApi.meta(a, type, id)
                            }
                        }.getOrNull()
                    }
                }
            }
            .awaitAll()
        val found = results.mapNotNull { it.second }
        if (found.isEmpty()) return@coroutineScope null
        // Em séries, um add-on pode ter a capa mas não os episódios. O primeiro com
        // vídeos (ou com metadados de filme) é a base; os outros completam o que faltar.
        val base = found.firstOrNull { it.videos.isNotEmpty() || type != "series" } ?: found.first()
        val other = found.filter { it !== base }
        var merged = base.copy(
            poster = base.poster ?: other.firstNotNullOfOrNull { it.poster },
            background = base.background ?: other.firstNotNullOfOrNull { it.background },
            logo = base.logo ?: other.firstNotNullOfOrNull { it.logo },
            description = bestDescription(listOf(base.description) + other.map { it.description }),
            releaseInfo = base.releaseInfo ?: other.firstNotNullOfOrNull { it.releaseInfo },
            rating = base.rating ?: other.firstNotNullOfOrNull { it.rating },
            votes = maxOf(base.votes, other.maxOfOrNull { it.votes } ?: 0L),
            runtime = base.runtime ?: other.firstNotNullOfOrNull { it.runtime },
            genres = base.genres.ifEmpty { other.firstNotNullOfOrNull { it.genres.takeIf { g -> g.isNotEmpty() } } ?: emptyList() },
            cast = base.cast.ifEmpty { other.firstNotNullOfOrNull { it.cast.takeIf { c -> c.isNotEmpty() } } ?: emptyList() },
            creators = base.creators.ifEmpty { other.firstNotNullOfOrNull { it.creators.takeIf { c -> c.isNotEmpty() } } ?: emptyList() },
            director = base.director ?: other.firstNotNullOfOrNull { it.director },
            ageRating = base.ageRating ?: other.firstNotNullOfOrNull { it.ageRating },
            posterShape = base.posterShape ?: other.firstNotNullOfOrNull { it.posterShape },
            originalLanguage = base.originalLanguage ?: other.firstNotNullOfOrNull { it.originalLanguage },
        )
        if (other.any { it.videos.isNotEmpty() }) {
            // Une os episódios de todas as fontes: completa sinopse e miniatura sem
            // perder temporadas que só uma delas mandou.
            merged = merged.copy(videos = mergeVideoLists(merged.videos, other.flatMap { it.videos }))
        }
        merged
    }

    /**
     * Completa metadados de um título abrindo outra fonte pelo nome. Serve quando o
     * add-on escolhido devolve o título sem sinopse ou com episódios sem resumo.
     */
    suspend fun fallbackMeta(addons: List<Addon>, type: String, id: String, name: String, base: Meta? = null): Meta? {
        val clean = name.trim()
        val keys = Titles.titleSearchNames(clean).map { SearchRank.norm(it) }.filter { it.isNotEmpty() }.toSet()
        if (keys.isEmpty()) return null
        val baseYear = base?.let { titleYear(it) }
        val found = runCatching { search(addons, clean) }.getOrDefault(emptyList())
        val cands = found
            .filter { it.id != id && it.type == type && !ContentFilter.isGame(it.id, it.name) }
            .filter {
                val m = SearchRank.norm(it.name)
                keys.any { k -> m == k || m.startsWith(k) || k.startsWith(m) }
            }
            // Mesmo nome localizado em outra fonte, mas ano diferente: é outra obra
            // (ex.: Avatar animação 2005 x Avatar live action 2024). Tolera ±1 ano,
            // como na identidade canônica, para não perder a mesma obra entre fontes.
            .filter {
                val y = titleYear(it)?.toIntOrNull()
                val by = baseYear?.toIntOrNull()
                by == null || y == null || kotlin.math.abs(y - by) <= 1
            }
            .sortedByDescending { SearchRank.score(it, clean) }
            .distinctBy { metaStateKey(it) }
            .take(2)
        var best: Meta? = null
        for (c in cands) {
            val full = runCatching { meta(addons, type, c.id) }.getOrNull() ?: continue
            best = if (best == null) full else mergeSameTitle(best, full)
        }
        return best
    }

    private fun mergeSameTitle(a: Meta, b: Meta): Meta {
        val rich = if (metaWeight(a) >= metaWeight(b)) a else b
        val poor = if (rich === a) b else a
        return rich.copy(
            poster = rich.poster ?: poor.poster,
            background = rich.background ?: poor.background,
            logo = rich.logo ?: poor.logo,
            description = bestDescription(listOf(a.description, b.description)) ?: rich.description ?: poor.description,
            releaseInfo = rich.releaseInfo ?: poor.releaseInfo,
            rating = rich.rating ?: poor.rating,
            votes = maxOf(rich.votes, poor.votes),
            runtime = rich.runtime ?: poor.runtime,
            genres = (rich.genres + poor.genres).distinct(),
            videos = mergeVideoLists(rich.videos, poor.videos),
            cast = (rich.cast + poor.cast).distinct(),
            creators = (rich.creators + poor.creators).distinct(),
            director = rich.director ?: poor.director,
            ageRating = rich.ageRating ?: poor.ageRating,
            posterShape = rich.posterShape ?: poor.posterShape,
            originalLanguage = rich.originalLanguage ?: poor.originalLanguage,
        )
    }

    private fun metaWeight(m: Meta): Int =
        (if (!m.description.isNullOrBlank()) 30 else 0) +
            (if (m.videos.isNotEmpty()) 20 else 0) +
            m.videos.count { !it.overview.isNullOrBlank() } * 2 +
            m.genres.size * 3 +
            (if (m.poster != null) 4 else 0) +
            (if (m.background != null) 4 else 0)

    /** Fontes encontradas e um resumo do que aconteceu, para explicar a falta de vídeo com clareza. */
    class StreamsResult(
        val items: List<StreamItem>,
        val askedAddons: Int,
        val torrents: Int,
        val failedAddons: Int,
        val others: Int = 0,
        val final: Boolean = false,
        /** Add-ons de audiodescrição que ainda não responderam. */
        val pendingAd: Int = 0,
    )

    private fun resolutionOf(text: String): Int = when {
        "2160" in text || "4k" in text || "uhd" in text -> 2160
        "1080" in text -> 1080
        "720" in text -> 720
        "480" in text || "576" in text -> 480
        "360" in text -> 360
        else -> 0
    }

    private fun qualityLabel(res: Int): String = when (res) {
        2160 -> "4K"; 1080 -> "1080p"; 720 -> "720p"; 480 -> "480p"; 360 -> "360p"; else -> ""
    }

    private val seedersRe = Regex("👤\\s*(\\d+)")

    private fun audioLangsOf(o: JSONObject): List<String> {
        val out = LinkedHashSet<String>()
        fun add(v: Any?) {
            when (v) {
                is JSONArray -> for (j in 0 until v.length()) add(v.optString(j))
                is String -> v.split(',', ';', '/', '|').forEach { part ->
                    normalizeLangTag(part)?.let { out += it }
                }
            }
        }
        add(o.opt("audioLanguages"))
        add(o.opt("audio_languages"))
        return out.toList()
    }

    private fun mergeMagnetTrackers(primary: String, extra: String): String {
        if (primary.isBlank() || extra.isBlank()) return primary
        val seen = LinkedHashSet<String>()
        runCatching { Uri.parse(primary).getQueryParameters("tr").forEach { seen += it } }
        val missing = ArrayList<String>()
        runCatching {
            Uri.parse(extra).getQueryParameters("tr").forEach { t ->
                if (seen.add(t)) missing += t
            }
        }
        if (missing.isEmpty()) return primary
        val sb = StringBuilder(primary)
        missing.forEach { sb.append("&tr=").append(Uri.encode(it)) }
        return sb.toString()
    }

    /**
     * Torrents gerais e de AD: dublados em pt-BR primeiro, depois a qualidade
     * (1080p/4K...) com bons seeds; cópias CAM/TS e torrents sem seeds descem
     * na ordem, mas continuam na lista (a escolha automática evita-os).
     * Para o mesmo torrent vindo de dois add-ons, junta os trackers.
     */
    private fun rankTorrents(raw: List<JSONObject>): List<StreamItem> {
        val valid = raw.filter { o ->
            o.optBoolean("torrent") &&
                o.optString("url").startsWith("magnet:", true) &&
                o.optString("infoHash").length == 40
        }
        fun ptOf(o: JSONObject): Boolean {
            // Lista declarada de idiomas de áudio é a autoridade; sem ela valem
            // os flags do add-on.
            val declared = audioLangsOf(o)
            if (declared.isNotEmpty()) return declared.any { primaryLangCode(it) == "pt" }
            return o.optBoolean("dubbed") || o.optBoolean("adPortuguese")
        }
        fun seedOf(o: JSONObject): Int =
            if (o.has("seeders") && !o.isNull("seeders")) {
                o.optInt("seeders", -1)
            } else {
                seedersRe.find(o.optString("title"))?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
            }
        fun searchText(o: JSONObject): String =
            (o.optString("name") + " " + o.optString("title") + " " +
                o.optString("description") + " " + o.optString("torrentFileName")).lowercase()
        // Fase 6: dublado pt-BR primeiro, sem CAM/TS, 4K > 1080p > 720p > 480p;
        // sementes só desempatam dentro da mesma qualidade (não passam na frente
        // de uma resolução melhor).
        val sorted = valid.sortedWith(
            compareByDescending<JSONObject> { ptOf(it) }
                .thenByDescending { o -> if (badMarks.any { it in searchText(o) }) 0 else 1 }
                .thenByDescending { o -> resolutionOf(searchText(o)) }
                .thenByDescending { o -> if (seedOf(o) == 0) 0 else 1 }
                .thenByDescending { o -> seedOf(o) }
        )
        // Mantém a ordem do ranking e, para o mesmo torrent vindo de dois add-ons,
        // fica com a versão que informa o nome do arquivo e junta os trackers das duas.
        val byHash = LinkedHashMap<String, JSONObject>()
        for (o in sorted) {
            // O mesmo torrent pode trazer arquivos diferentes (temporadas/episódios):
            // a identidade é (infoHash, fileIdx), nunca só o hash.
            val h = o.optString("infoHash") + "#" + o.optInt("torrentFileIdx", -1)
            val cur = byHash[h]
            if (cur == null) {
                byHash[h] = o
                continue
            }
            val keep = if (cur.optString("torrentFileName").isBlank() &&
                o.optString("torrentFileName").isNotBlank()
            ) o else cur
            val other = if (keep === o) cur else o
            val merged = mergeMagnetTrackers(keep.optString("url"), other.optString("url"))
            if (merged != keep.optString("url")) keep.put("url", merged)
            if (cur.optBoolean("dubbed") || o.optBoolean("dubbed")) keep.put("dubbed", true)
            if (cur.optBoolean("audioDescription") || o.optBoolean("audioDescription")) keep.put("audioDescription", true)
            if (cur.optBoolean("adPortuguese") || o.optBoolean("adPortuguese")) keep.put("adPortuguese", true)
            val mergedLangs = LinkedHashSet<String>()
            mergedLangs += audioLangsOf(cur)
            mergedLangs += audioLangsOf(o)
            if (mergedLangs.isNotEmpty()) keep.put("audioLanguages", JSONArray(mergedLangs.toList()))
            if (seedOf(other) > seedOf(keep)) keep.put("seeders", seedOf(other))
            byHash[h] = keep
        }
        return byHash.values.map { o ->
            val text = searchText(o)
            val res = resolutionOf(text)
            val pt = ptOf(o)
            StreamItem(
                source = o.optString("addon"),
                name = o.optString("name").trim(),
                title = listOf(o.optString("title"), o.optString("description"))
                    .filter { it.isNotBlank() }
                    .joinToString("\n"),
                url = o.optString("url"),
                quality = qualityLabel(res),
                dubbed = pt,
                audioDescription = o.optBoolean("audioDescription"),
                headers = emptyMap(),
                provider = o.optString("provider"),
                hls = false,
                dash = false,
                torrent = true,
                adPortuguese = o.optBoolean("adPortuguese"),
                infoHash = o.optString("infoHash"),
                torrentFileIdx = o.optInt("torrentFileIdx", -1),
                torrentFileName = o.optString("torrentFileName"),
                seeders = seedOf(o),
                audioLanguages = audioLangsOf(o),
            )
        }
    }

    private val badMarks = listOf(
        "hdcam", "camrip", "telesync", "hdts", "telecine", " cam ",
    )

    /** Converte o que os add-ons mandaram: HTTP pelo núcleo, torrents gerais e AD em Kotlin. */
    private fun rankStreams(raw: List<JSONObject>): List<StreamItem> {
        val http = ArrayList<JSONObject>()
        val torrents = ArrayList<JSONObject>()
        for (o in raw) {
            if (o.optBoolean("torrent") || o.optString("url").startsWith("magnet:", true)) torrents += o
            else http += o
        }
        val ranked = runCatching {
            JSONArray(NativeCore.rankStreams(JSONArray(http).toString()))
        }.getOrDefault(JSONArray())
        val out = ArrayList<StreamItem>()
        for (i in 0 until ranked.length()) {
            val o = ranked.optJSONObject(i) ?: continue
            val headers = HashMap<String, String>()
            o.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> headers[k] = h.optString(k) } }
            out += StreamItem(
                source = o.optString("addon"),
                name = o.optString("name").trim(),
                title = listOf(o.optString("title"), o.optString("description"))
                    .filter { it.isNotBlank() }
                    .joinToString("\n"),
                url = o.optString("url"),
                quality = o.optString("quality"),
                dubbed = o.optBoolean("dubbed"),
                audioDescription = o.optBoolean("audioDescription"),
                headers = headers,
                provider = o.optString("provider"),
                hls = o.optBoolean("hls"),
                dash = o.optBoolean("dash"),
                adPortuguese = o.optBoolean("adPortuguese"),
                audioLanguages = audioLangsOf(o),
            )
        }
        out += rankTorrents(torrents)
        return out
    }

    /**
     * Emite as fontes a cada add-on que responde, da mais rápida para a mais lenta,
     * para o player começar no primeiro resultado bom sem esperar quem está lento.
     * O último lote vem com final = true.
     */
    fun streamsFlow(addons: List<Addon>, type: String, id: String): Flow<StreamsResult> = channelFlow {
        val flowStart = System.nanoTime()
        val candidates = pick(addons, "stream", type, id)
        val health = addonHealth.snapshot(candidates.map { it.transportUrl })
        val asked = AddonHealthPolicy.sort(candidates, { it.transportUrl }, health)
        if (asked.isEmpty()) {
            send(StreamsResult(emptyList(), 0, 0, 0, final = true))
            return@channelFlow
        }
        val adAsked = asked.count { it.transportUrl in AD_ADDONS }
        fun streamTimeoutMs(a: Addon): Long = when {
            a.builtin && a.id == MovieBoxSource.ID -> 10_000L
            (a.transportUrl + " " + a.name).contains("iracema", ignoreCase = true) -> 9_000L
            else -> STREAM_ADDON_TIMEOUT_MS
        }
        // Cada resultado atualiza o agregado e é emitido sob o mesmo mutex: o
        // ranking (JNI + JSON) continua fora da busca concorrente dos add-ons,
        // mas um lote antigo nunca sobrescreve o novo nem sai depois do final.
        val aggregation = StreamsAggregation<JSONObject>(asked.size, adAsked) { rankStreams(it) }
        val emitMutex = Mutex()
        coroutineScope {
            asked.forEach { a ->
                launch {
                    val t0 = System.nanoTime()
                    val r = try {
                        if (a.builtin) {
                            // O provedor embutido também respeita o teto por add-on.
                            limitedStream(streamTimeoutMs(a)) {
                                val items = if (a.id == MovieBoxSource.ID) {
                                    MovieBoxSource.streams(type, id)
                                } else {
                                    ArchiveSource.streams(id)
                                }
                                AddonApi.RawStreams(items, 0, 0)
                            }
                        } else {
                            // Teto por add-on (5 s padrão; mais para provedores
                            // sabidamente lentos como Iracemaflix). Quem não
                            // respondeu até aqui não segura o "Assistir".
                            limitedStream(streamTimeoutMs(a)) { AddonApi.streams(a, type, id) }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Um add-on fora do ar não pode derrubar o app nem os outros add-ons.
                        null
                    }
                    val elapsed = (System.nanoTime() - t0) / 1_000_000L
                    // HTTP 200 sem nenhuma fonte não é sucesso nem falha de rede:
                    // não deixa a saúde do add-on melhor (ou pior) sem evidência.
                    if (r == null) {
                        addonHealth.record(a.transportUrl, elapsed, ok = false)
                    } else if (r.items.isNotEmpty()) {
                        addonHealth.record(a.transportUrl, elapsed, ok = true)
                    }
                    PerfMetrics.record("stream.addon.${a.name}", elapsed)
                    emitMutex.withLock {
                        val emission = aggregation.record(
                            items = if (r == null) null else r.items,
                            torrentsDelta = r?.torrents ?: 0,
                            othersDelta = r?.others ?: 0,
                            isAd = a.transportUrl in AD_ADDONS,
                        )
                        if (emission != null) {
                            if (emission.first) PerfMetrics.record("streams.first_ms", (System.nanoTime() - flowStart) / 1_000_000L)
                            if (emission.last) PerfMetrics.record("streams.final_ms", (System.nanoTime() - flowStart) / 1_000_000L)
                            send(emission.result)
                        }
                    }
                }
            }
        }
        // A ordenação (núcleo Rust + JSON) roda fora da thread principal: cada
        // add-on que responde reordena a lista, inclusive enquanto o vídeo toca.
    }.flowOn(Dispatchers.Default)

    /** Reúne todos os lotes (usado pelo download e pela lista de fontes). */
    suspend fun streams(addons: List<Addon>, type: String, id: String): StreamsResult {
        var last: StreamsResult? = null
        streamsFlow(addons, type, id).collect { last = it }
        return last ?: StreamsResult(emptyList(), 0, 0, 0, final = true)
    }
}
