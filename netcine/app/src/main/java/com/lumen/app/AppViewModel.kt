package com.lumen.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lumen.app.ui.DlLook
import com.lumen.app.ui.Preload
import com.lumen.app.ui.dlLook
import com.lumen.app.ui.dlLookOf
import com.lumen.app.ui.updateBannerStore
import com.lumen.app.cloud.CloudManager
import com.lumen.app.cloud.CloudProfileSyncService
import com.lumen.app.cloud.CloudProfileWriteGate
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

class DetailState(val seed: Meta) {
    var meta by mutableStateOf<Meta?>(null)
    var loading by mutableStateOf(true)
    var season by mutableIntStateOf(-1)
    var tab by mutableIntStateOf(0)
}

/** O que o botão "Assistir/Continuar" vai tocar. */
data class ResumeTarget(
    val video: Video?,
    val entry: WatchEntry?,
    val resume: Boolean,
    val isNext: Boolean,
)

/** Pedido de download feito em dados móveis com "somente Wi-Fi" ligado. */
data class WifiPrompt(val m: Meta, val video: Video?, val season: Int)

/** Um aviso da página de notificações do aplicativo. */
data class NotifItem(
    val title: String,
    val text: String,
    val whenMs: Long,
    val thumb: String?,
    val id: String,
    val meta: Meta,
    val stacked: Boolean = false,
)

private const val LOCAL_PROFILE = "perfil"
private const val GB = 1024f * 1024f * 1024f
private val SEARCH_SPACES = Regex("\\s+")
private const val TITLE_BATCH = 25
private const val TITLE_RETRY_MS = 10 * 60 * 1000L

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = Repository(app)
    private val users = UserStore(app)
    /** Conta e sincronização em nuvem (Fase 4); criado no init depois do armazenamento local. */
    var cloudManager by mutableStateOf<CloudManager?>(null); private set
    private val downloads = Downloads(app)
    private val appSettings = AppSettings(app)
    var wifiOnlyPlay by mutableStateOf(appSettings.wifiOnlyPlay); private set
    var wifiOnlyDownload by mutableStateOf(appSettings.wifiOnlyDownload); private set
    var notificationsOn by mutableStateOf(appSettings.notifications); private set
    /** Audiodescrição ligada neste aparelho (desligada por padrão; segue a opção do sistema). */
    var adOn by mutableStateOf(appSettings.adDescription); private set
    /** Legendas ligadas por padrão no player (desligadas por padrão). */
    var subsOn by mutableStateOf(appSettings.subtitlesOn); private set
    fun changeSubtitles(v: Boolean) {
        if (subsOn == v) return
        subsOn = v
        appSettings.subtitlesOn = v
    }
    fun changeAdMode(v: Boolean) {
        if (adOn == v) return
        adOn = v
        appSettings.adDescription = v
        viewModelScope.launch(safeHandler) {
            withContext(Dispatchers.IO) { runCatching { repo.syncAdAddons(v) } }
            clearStreamCaches()
            // Carrega os manifests dos add-ons de AD agora: assim a próxima busca
            // já inclui essas fontes, sem depender do recarregamento em segundo plano.
            runCatching { repo.loadAddons() }.getOrNull()?.let { fresh ->
                if (adOn == v) addons = fresh
            }
            reload()
        }
    }
    fun changeWifiOnlyPlay(v: Boolean) { wifiOnlyPlay = v; appSettings.wifiOnlyPlay = v }
    fun changeWifiOnlyDownload(v: Boolean) {
        wifiOnlyDownload = v
        appSettings.wifiOnlyDownload = v
        downloads.wifiOnly = v
        dlWifiOnly = v
        if (!v) viewModelScope.launch(safeHandler) { resumeWaiting() }
    }
    fun changeNotifications(v: Boolean) { notificationsOn = v; appSettings.notifications = v }

    /** Outros títulos da mesma coleção/franquia (universo real pelo Wikidata, sem nomes parecidos). */
    private val collectionCache = ConcurrentHashMap<String, List<Meta>>()

    suspend fun collectionOf(m: Meta): List<Meta> {
        collectionCache[m.id]?.let { return it }
        val out = dedupeMetas(
            runCatching { Collections.load(m, addons, repo) }.getOrDefault(emptyList()),
        ).filter { it.id != m.id && !sameTitle(it, m) }
        if (out.isNotEmpty()) collectionCache[m.id] = out
        return out
    }

    // ---------------------------------------------------------------- estado geral
    var user by mutableStateOf<UserData?>(null); private set
    /**
     * Prévia automática do perfil ativo como estado observável do Compose.
     * Antes os detalhes liam ProfilePrefs direto na composição e não reagiam
     * ao interruptor da tela de edição (celular e TV).
     */
    var autoPreview by mutableStateOf(true); private set
    fun setAutoPreview(name: String, v: Boolean) {
        ProfilePrefs.setAutoPreview(name, v)
        val active = user?.name ?: return
        if (ProfilePrefs.normalizeName(active).equals(ProfilePrefs.normalizeName(name), ignoreCase = true)) {
            autoPreview = v
        }
    }
    private fun refreshAutoPreview() {
        autoPreview = user?.let { ProfilePrefs.autoPreview(it.name) } ?: true
    }
    var tab by mutableIntStateOf(0)
    var page by mutableStateOf<String?>(null)          // subpágina de Minha Netcine
    var pageForward by mutableStateOf(true); private set
    var downloadsOpen by mutableStateOf(false)         // tela de Downloads aberta pelo Início
    var toastMsg by mutableStateOf<String?>(null); private set

    // Preferências de download aplicadas de verdade no momento de baixar.
    var dlWifiOnly by mutableStateOf(downloads.wifiOnly); private set
    var dlSaver by mutableStateOf(downloads.saver); private set

    var addons by mutableStateOf(
        listOfNotNull(ArchiveSource.addon, MovieBoxSource.addon.takeIf { MovieBoxSource.isConfigured }),
    ); private set
    var homeRows by mutableStateOf<List<HomeRow>>(emptyList()); private set
    /**
     * Fileiras exibidas na Home: "Em alta" real (intacto) + editoriais
     * personalizadas. [homeRows] continua sendo o pool bruto de candidatos
     * (busca, recomendações, downloads) para a personalização não encolher o catálogo.
     */
    var homeFeed by mutableStateOf<List<HomeRow>>(emptyList()); private set
    /** "Escolhas para você": mistura do algoritmo com descobertas do catálogo editorial. */
    var homePicks by mutableStateOf<List<Meta>>(emptyList()); private set
    /** Já existe um feed calculado para o perfil/catálogo atual (evita piscar "vazio" ao abrir). */
    var homeFeedReady by mutableStateOf(false); private set
    var homeLoading by mutableStateOf(true); private set
    // Fileiras editoriais canônicas (JSON estático): ficam no topo da Home e
    // servem de catálogo de emergência mesmo sem add-ons. Só entram quando há
    // add-on externo instalado (sem add-ons de conteúdo, a Home fica vazia).
    private var canonicalRows: List<HomeRow> = emptyList()
    private var canonicalRefreshJob: Job? = null
    private fun editorialEnabled(): Boolean = addons.any { !it.builtin }
    var homeFilter by mutableStateOf<String?>(null)    // null, "series", "movie", "list"
    // Estado da abertura preservado ao trocar de aba: não recria o destaque nem
    // as linhas "Porque você..." a cada volta ao Início.
    var homeHero by mutableStateOf<Meta?>(null); private set
    var homeLikeLoved by mutableStateOf<List<Meta>>(emptyList()); private set
    var homeSimilar by mutableStateOf<List<Meta>>(emptyList()); private set
    fun updateHomeHero(m: Meta?) { homeHero = m }
    fun updateHomeLikeLoved(list: List<Meta>) { homeLikeLoved = list }
    fun updateHomeSimilar(list: List<Meta>) { homeSimilar = list }

    var query by mutableStateOf(""); private set
    var results by mutableStateOf<List<Meta>>(emptyList()); private set
    var searching by mutableStateOf(false); private set
    var searched by mutableStateOf(false); private set

    /**
     * Recomendações estáveis da sessão: calculadas uma vez quando os catálogos
     * chegam e só mudam em ações do usuário (busca, avaliação, lista, consumo).
     * Todas as abas usam a mesma lista para nada ficar trocando de lugar sozinho.
     */
    var recs by mutableStateOf<List<Meta>>(emptyList()); private set

    /**
     * Feed curado da aba Clipes: destaques famosos/lançamentos e parecidos com o
     * que está sendo assistido, com os trailers dublados em pt-BR primeiro.
     */
    var clipFeed by mutableStateOf<List<Meta>>(emptyList()); private set
    var clipsLoading by mutableStateOf(false); private set
    private var clipsJob: Job? = null
    private var clipsDeferred = false
    // A curadoria dos Clipes (dezenas de buscas de trailers) só começa quando a aba abre.
    private var clipsWanted = false
    private var clipSeq = 0L
    // Primeiros clipes cujo trailer/endereço/primeiros segundos já foram aquecidos ao montar o feed.
    private val clipPrewarmed = HashSet<String>()

    // Teclado automático da aba Buscar (primeira abertura ou volta pelo "voltar").
    var searchFocusPending by mutableStateOf(false); private set
    private var searchOpenedOnce = false
    private var searchLeftByBack = false

    fun consumeSearchFocus(): Boolean {
        if (!searchFocusPending) return false
        searchFocusPending = false
        return true
    }

    var detail by mutableStateOf<DetailState?>(null); private set

    // Histórico real de navegação: cada voltar desfaz exatamente um passo do
    // caminho do usuário, preservando a aba/coleção/anterior de onde veio.
    private class DetailSnap(
        val tab: Int,
        val page: String?,
        val detail: DetailState?,
        val homeFilter: String?,
        val downloadsOpen: Boolean,
    )
    private val detailStack = mutableListOf<DetailSnap>()
    private val tabStack = mutableListOf<Int>()
    private val pageStack = mutableListOf<String?>()
    private var pageReturnToTab = false

    /** Troca de aba pela barra inferior guardando a aba anterior. */
    fun selectTab(index: Int) {
        if (index == tab) {
            if (index == 3) page = null
            return
        }
        if (tab == 2) {
            // Saiu da Buscar tocando em outra aba: não é mais "primeira abertura".
            searchFocusPending = false
            searchLeftByBack = false
        }
        if (index == 2) {
            val wantFocus = !searchOpenedOnce || searchLeftByBack
            searchOpenedOnce = true
            searchLeftByBack = false
            searchFocusPending = wantFocus
        }
        tabStack.add(tab)
        if (tabStack.size > 30) tabStack.removeAt(0)
        tab = index
        // Aba de clipes: monta o feed só agora (não durante a abertura do perfil)
        // e já deixa os três primeiros trailers, endereços e primeiros segundos
        // em cache. Os seguintes entram pela janela de pré-carga da própria tela.
        if (index == 1) {
            ensureClipFeed()
            warmClips(3)
        }
        downloadsOpen = false
        page = null
        pageStack.clear()
        pageReturnToTab = false
    }

    /** Voltar na barra de abas: volta à aba anterior (ou Início, se não houver). */
    fun goBackTab() {
        val leaving = tab
        downloadsOpen = false
        page = null
        pageStack.clear()
        pageReturnToTab = false
        detail = null
        tab = if (tabStack.isNotEmpty()) tabStack.removeAt(tabStack.size - 1) else 0
        if (leaving == 2) {
            // Voltar (gesto/botão) até o Início: a próxima abertura da Buscar é nova.
            searchLeftByBack = true
            searchFocusPending = false
        }
    }

    /** Vai para o Início limpando o caminho (usado pelo atalho de Downloads). */
    fun goHome() {
        if (tab == 2) searchLeftByBack = false
        searchFocusPending = false
        downloadsOpen = false
        page = null
        detail = null
        tabStack.clear()
        pageStack.clear()
        pageReturnToTab = false
        tab = 0
    }

    /** Abre uma subpágina de Minha Netcine guardando a página anterior. */
    fun openPage(p: String) {
        if (tab == 2) {
            searchLeftByBack = false
            searchFocusPending = false
        }
        if (tab != 3) {
            tabStack.add(tab)
            tab = 3
            pageStack.clear()
            page = null
        }
        if (page != p) {
            pageStack.add(page)
            page = p
            pageForward = true
        }
        downloadsOpen = false
        detail = null
    }

    /** Abre direto a página de Downloads, inclusive a partir da notificação de conclusão. */
    fun openDownloads() {
        tab = 0
        page = null
        pageStack.clear()
        detail = null
        downloadsOpen = true
    }
    var playing by mutableStateOf<PlayRequest?>(null); private set
    var preparing by mutableStateOf(false); private set
    /**
     * Tela de reprodução já aberta (preta, carregando) enquanto a fonte ainda é
     * resolvida. O player em si só é montado quando [playing] chega.
     */
    var playerOpening by mutableStateOf(false); private set
    var playError by mutableStateOf<String?>(null); private set

    var installBusy by mutableStateOf(false); private set
    var installMessage by mutableStateOf<String?>(null); private set
    /** Add-on aguardando confirmação explícita antes de ser instalado (link externo ou URL colada). */
    var pendingInstall by mutableStateOf<PendingAddonInstall?>(null); private set
    /** Links extraídos de um arquivo importado, aguardando confirmação antes de instalar. */
    var pendingImport by mutableStateOf<List<String>?>(null); private set

    // ---------------------------------------------------------------- controle parental

    /** Muda quando o limite parental é editado, para a interface recompor os filtros. */
    var parentalVersion by mutableStateOf(0); private set

    fun refreshParental() { parentalVersion++ }

    /**
     * Classificação máxima permitida no perfil atual (null = sem restrição).
     * Sem perfil autenticado, fail-closed: teto máximo ("18") e [allowsMeta] nega tudo.
     */
    fun parentalSetting(): String =
        user?.let { ProfilePrefs.parental(it.name) } ?: ParentalPolicy.NO_PROFILE

    /** O título respeita o controle parental do perfil atual? Sem perfil, nunca. */
    fun allowsMeta(m: Meta): Boolean =
        user != null && ParentalPolicy.allows(parentalSetting(), m.ageRating)

    /** Filtra fileiras da Home pelo controle parental do perfil atual. */
    fun allowedRows(rows: List<HomeRow>): List<HomeRow> {
        if (ParentalPolicy.limitAge(parentalSetting()) == null) return rows
        return rows.map { row -> row.copy(items = row.items.filter(::allowsMeta)) }.filter { it.items.isNotEmpty() }
    }

    /** Filtra uma lista de títulos pelo controle parental do perfil atual. */
    fun allowedMetas(items: List<Meta>): List<Meta> =
        if (ParentalPolicy.limitAge(parentalSetting()) == null) items else items.filter(::allowsMeta)

    fun parentalBlockedMessage(): String = "Este título não é permitido pelo controle parental deste perfil."
    var directory by mutableStateOf<List<DirEntry>>(emptyList()); private set
    var directoryLoading by mutableStateOf(false); private set
    var directoryError by mutableStateOf<String?>(null); private set
    private var directoryJob: Job? = null

    // Perfis deste aparelho (até 5), como na Netflix.
    var profiles by mutableStateOf<List<String>>(emptyList()); private set
    /** true depois que o armazenamento foi lido/migrado e o índice de perfis está confiável. */
    var profilesLoaded by mutableStateOf(false); private set
    var signedOut by mutableStateOf(false); private set
    var showProfileSheet by mutableStateOf(false)
    /** Abre o menu de perfil sem animação (usado ao voltar de Configurações, Conta ou Ajuda). */
    var profileSheetInstant by mutableStateOf(false)

    /**
     * Audiodescrição ligada para este título/série: escolha feita no menu do
     * player ou, sem escolha explícita, a opção global do aparelho/app.
     */
    fun isAdTitle(m: Meta): Boolean {
        val u = user ?: return adOn
        val keys = adAliases(u, m)
        if (hasAdMark(u.adTitles, keys)) return true
        return adOn && !hasAdMark(u.adOffTitles, keys)
    }

    /** Chaves canônicas do título/série, incluindo o registro salvo no perfil quando houver. */
    private fun adAliases(u: UserData, m: Meta): Set<String> = buildSet {
        fun addMeta(x: Meta) {
            add(metaStateKey(x))
            Artwork.imdbId(x.id)?.let { add("imdb:${it.lowercase()}"); add(it) }
            add(x.id)
            add(normalizeStateKey(x.id))
        }
        addMeta(m)
        (u.list + u.trailers + u.ratedTitles).firstOrNull { sameTitle(it.toMeta(), m) }?.toMeta()?.let { addMeta(it) }
        u.history.values.firstOrNull { sameTitle(it.toMeta(), m) }?.toMeta()?.let { addMeta(it) }
    }

    private fun hasAdMark(marks: Set<String>, keys: Set<String>): Boolean =
        marks.any { it in keys || normalizeStateKey(it) in keys }

    /** Guarda a escolha de audiodescrição do título aberto; na série vale para todos os episódios. */
    fun setAdForCurrentTitle(on: Boolean) {
        val m = curMeta ?: return
        val key = metaStateKey(m)
        update { u ->
            val variants = adAliases(u, m) + key + normalizeStateKey(m.id)
            val restAd = u.adTitles.filterNot { it in variants || normalizeStateKey(it) in variants }
            val restOff = u.adOffTitles.filterNot { it in variants || normalizeStateKey(it) in variants }
            u.copy(
                adTitles = if (on) (restAd + key).toSet() else restAd.toSet(),
                adOffTitles = if (on) restOff.toSet() else (restOff + key).toSet(),
            )
        }
    }

    private var searchJob: Job? = null
    private var homeJob: Job? = null
    private var playJob: Job? = null
    /** Geração da tentativa de reprodução atual: evita que um job cancelado mexa no estado novo. */
    private var playToken = 0L
    /** Momento do toque em Assistir/Continuar, só para medir toque→PlayRequest. */
    private var playTapAt = 0L
    /**
     * Fila única para mexer no motor de torrent fora da thread principal. Mantém
     * a ordem das chamadas (parar → preparar nova fonte) mesmo com release async.
     */
    private val torrentDispatcher = java.util.concurrent.Executors
        .newSingleThreadExecutor { r -> Thread(r, "netcine-torrent-ctl").apply { isDaemon = true } }
        .asCoroutineDispatcher()
    /** Muda a cada troca/saída de perfil: invalida respostas atrasadas do perfil antigo. */
    private var profileSession = 0L
    // Lidas e escritas por corrotinas diferentes (detalhe, player, catálogos).
    private val streamCache = ConcurrentHashMap<String, List<StreamItem>>()
    private val streamCacheAt = ConcurrentHashMap<String, Long>()
    private val streamRefreshJobs = ConcurrentHashMap<String, Job>()

    /** Idioma de áudio preferido do perfil é português (padrão). */
    private fun prefersPtAudio(): Boolean = AudioLanguagePolicy.prefersPortuguese(ProfilePrefs.audioLang(user?.name))

    /** Idioma preferido efetivo do perfil ativo, já normalizado. */
    private fun audioProfileLang(): String = ProfilePrefs.audioLang(user?.name)

    /** Idioma preferido do perfil ativo para players secundários (trailers, clipes). */
    fun preferredAudioLang(): String = audioProfileLang()

    /** Idioma que downloads devem buscar: escolha manual do título > perfil. */
    private fun downloadAudioLangFor(titleId: String): String {
        val manual = manualAudioFor(titleId)
        return manual?.let { normalizeLangTag(it.langTag) ?: AudioLanguagePolicy.inferTagFromLabel(it.label) }
            ?: audioProfileLang()
    }

    /** Fontes de download com evidência do idioma escolhido à frente. */
    private fun downloadOrdered(titleId: String, sources: List<StreamItem>): List<StreamItem> {
        val base = downloadOrder(pick(sources))
        val manual = manualAudioFor(titleId)
        val tag = manual?.let {
            normalizeLangTag(it.langTag) ?: AudioLanguagePolicy.inferTagFromLabel(it.label)
        } ?: audioProfileLang()
        val primary = primaryLangCode(normalizeLangTag(tag) ?: "pt") ?: return base
        return StreamAudioPolicy.orderByEvidence(base, primary)
    }

    // Escolha manual de áudio do espectador por perfil/título (metaId). Sobrevive a
    // failover, troca de fonte, avanço para o episódio seguinte e reinício do app.
    private val manualAudioByTitle = HashMap<String, AudioManualChoice>()
    private val manualAudioPrefs by lazy { AppPrefs.open(getApplication<Application>(), "netcine_audio_manual") }

    private fun manualAudioKey(id: String): String {
        val profile = user?.let { profileKey(it) } ?: "sem-perfil"
        return "$profile|$id"
    }

    private fun manualAudioFor(id: String): AudioManualChoice? {
        val key = manualAudioKey(id)
        // A escolha manual vale para o idioma de perfil em que foi feita: ao
        // trocar o idioma do perfil, escolhas antigas não podem prender o áudio
        // antigo (o perfil volta a mandar).
        val savedProfile = manualAudioPrefs.getString("$key#lang", null)
        if (savedProfile != null && savedProfile != audioProfileLang()) {
            manualAudioByTitle.remove(key)
            runCatching { manualAudioPrefs.edit().remove(key).remove("$key#lang").apply() }
            return null
        }
        manualAudioByTitle[key]?.let { return it }
        val saved = runCatching {
            ManualAudioCodec.decode(manualAudioPrefs.getString(key, null))
        }.getOrNull() ?: return null
        if (manualAudioByTitle.size >= 64) manualAudioByTitle.clear()
        manualAudioByTitle[key] = saved
        return saved
    }

    /**
     * Última escolha manual feita nesta sessão (id do título → escolha; null =
     * voltar ao Automático). O player observa isso sem recriar o ExoPlayer e o
     * valor sobrevive à recriação da Activity enquanto o ViewModel viver.
     */
    var manualAudioLive by mutableStateOf<Pair<String, AudioManualChoice?>?>(null)
        private set

    /**
     * Escolha manual viva para o player, já filtrada pela validade: se o idioma
     * de áudio do perfil mudou (inclusive por sincronização da nuvem), a escolha
     * feita no idioma antigo não pode voltar pelo atalho de memória.
     */
    val manualAudioHint: Pair<String, AudioManualChoice?>?
        get() {
            val live = manualAudioLive ?: return null
            val choice = live.second ?: return live
            val key = manualAudioKey(live.first)
            val savedProfile = runCatching { manualAudioPrefs.getString("$key#lang", null) }.getOrNull()
            // Idioma do perfil mudou: devolve (título, null) para o player vivo
            // voltar ao Automático em vez de manter a escolha antiga presa.
            return if (savedProfile != null && savedProfile != audioProfileLang()) live.first to null else live
        }

    /** Estado real da faixa de áudio no player atual (reportado pelo PlayerOverlay). */
    var audioState by mutableStateOf<AudioRuntimeState?>(null)
        private set

    fun onAudioState(state: AudioRuntimeState) {
        audioState = state
    }

    /** Idioma que o failover não pode abandonar silenciosamente (escolha manual > perfil). */
    private fun protectedAudioLang(m: Meta): String {
        val manual = manualAudioFor(m.id)
        val manualTag = manual?.let { normalizeLangTag(it.langTag) ?: AudioLanguagePolicy.inferTagFromLabel(it.label) }
        return manualTag ?: audioProfileLang()
    }

    fun setManualAudioChoice(choice: AudioManualChoice?) {
        val id = curMeta?.id ?: playing?.metaId ?: return
        val key = manualAudioKey(id)
        manualAudioLive = id to choice
        if (choice == null) {
            manualAudioByTitle.remove(key)
            runCatching { manualAudioPrefs.edit().remove(key).remove("$key#lang").apply() }
            return
        }
        if (manualAudioByTitle.size >= 64 && key !in manualAudioByTitle) manualAudioByTitle.clear()
        manualAudioByTitle[key] = choice
        ManualAudioCodec.encode(choice)?.let { encoded ->
            runCatching {
                manualAudioPrefs.edit()
                    .putString(key, encoded)
                    .putString("$key#lang", audioProfileLang())
                    .apply()
            }
        }
    }

    /**
     * Cache de fontes com validade curta (links de alguns add-ons, como o
     * FenixFlix, expiram). Até [SpeedTuning.streamsCache] softTtl é usado direto;
     * depois disso ainda é servido na hora enquanto uma renovação roda em segundo
     * plano (stale-while-revalidate), até o limite de 25 min.
     */
    private fun cachedStreamList(key: String): List<StreamItem>? {
        val list = streamCache[key] ?: return null
        val at = streamCacheAt[key] ?: 0L
        val now = System.currentTimeMillis()
        val verdict = SpeedTuning.streamsCache.verdict(now - at)
        if (!SpeedTuning.streamsCache.usable(verdict)) {
            streamCache.remove(key)
            streamCacheAt.remove(key)
            return null
        }
        // Link assinado que já venceu pelo próprio endereço não pode ser
        // oferecido de novo: sai do cache e a próxima busca traz outro.
        val usable = list.filterNot { SignedUrlExpiryPolicy.isExpired(it.url, now) }
        if (usable.size != list.size) {
            if (usable.isEmpty()) {
                streamCache.remove(key)
                streamCacheAt.remove(key)
                return null
            }
            streamCache[key] = usable
        }
        return usable
    }

    private fun streamCacheNeedsRefresh(key: String): Boolean {
        val at = streamCacheAt[key] ?: return false
        return SpeedTuning.streamsCache.needsRefresh(System.currentTimeMillis() - at)
    }

    /** Renova a lista de fontes em segundo plano sem tirar o cache que já está pronto. */
    private fun refreshStreamsInBackground(key: String, type: String, id: String) {
        if (streamWaiters[key]?.isActive == true) return
        if (streamRefreshJobs[key]?.isActive == true) return
        val job = viewModelScope.launch(safeHandler) {
            try {
                withTimeoutOrNull(SpeedTuning.WARM_STREAMS_TIMEOUT_MS) {
                    repo.streamsFlow(addons, type, id).collect { r ->
                        streamInfo[key] = r
                        if (r.items.isNotEmpty()) putStreamCache(key, r.items)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        streamRefreshJobs[key] = job
        job.invokeOnCompletion { streamRefreshJobs.remove(key, job) }
    }

    private fun putStreamCache(key: String, items: List<StreamItem>) {
        streamCache[key] = items
        streamCacheAt[key] = System.currentTimeMillis()
    }

    private fun invalidateStreamCache(key: String) {
        streamCache.remove(key)
        streamCacheAt.remove(key)
    }
    // Um único carregamento por título/episódio: detalhe, player e próximo episódio
    // aproveitam a mesma busca em vez de repetir as requisições aos add-ons.
    private val streamWaiters = ConcurrentHashMap<String, CompletableDeferred<List<StreamItem>>>()
    private val streamJobs = ConcurrentHashMap<String, Job>()
    private val subCache = ConcurrentHashMap<String, List<SubtitleItem>>()
    private val subCacheAt = ConcurrentHashMap<String, Long>()
    private val subJobs = ConcurrentHashMap<String, Deferred<List<SubtitleItem>>>()

    private fun putSubCache(key: String, items: List<SubtitleItem>) {
        if (items.isEmpty()) return
        subCache[key] = items
        subCacheAt[key] = System.currentTimeMillis()
    }

    /** Legendas em cache ainda válidas; URL assinada vencida ou cache antigo sai na hora. */
    private fun cachedSubtitles(key: String, now: Long = System.currentTimeMillis()): List<SubtitleItem>? {
        val list = subCache[key] ?: return null
        val at = subCacheAt[key] ?: 0L
        val usable = SubtitleCachePolicy.usable(list, at, now)
        if (usable.isEmpty()) {
            subCache.remove(key)
            subCacheAt.remove(key)
            return null
        }
        if (usable.size != list.size) subCache[key] = usable
        return usable
    }

    // para o player
    private var curMeta: Meta? = null
    private var curVideo: Video? = null
    private var cand: List<StreamItem> = emptyList()
    private var candIdx = 0
    // A lista de fontes ainda está chegando enquanto a fonte lembrada já toca.
    private var candPending = false
    // URLs que já falharam nesta reprodução: nunca são tentadas de novo na troca.
    private val failedStreamUrls = HashSet<String>()
    // Servidores/mirrors que falharam recentemente (chave -> quando falhou).
    // São jogados para o fim da lista nas próximas buscas em vez de derrubar o início.
    private val badProviders = ConcurrentHashMap<String, Long>()
    private val badProviderTtl = 30 * 60 * 1000L

    // tradução automática para português (texto original -> texto traduzido)
    private val trMap = mutableStateMapOf<String, String>()
    private val trAsked = HashSet<String>()
    private val trFailed = mutableStateMapOf<String, Boolean>()
    private val trGate = Semaphore(4)

    // trailers: estado por título (id do clipe principal + lista), separado por chave.
    // Cada título tem o próprio estado Compose: confirmar um trailer em segundo plano
    // não invalida a página atual dos Clipes nem outras telas abertas.
    private data class TrailerSlot(
        val id: String? = null,          // null = ainda não consultado; "" = sem resultado
        val list: List<TrailerClip>? = null,
    )
    private val trailerSlots = ConcurrentHashMap<String, MutableState<TrailerSlot>>()
    private fun trailerSlot(key: String): TrailerSlot = trailerSlots[key]?.value ?: TrailerSlot()
    private fun trailerState(key: String): MutableState<TrailerSlot> =
        trailerSlots.computeIfAbsent(key) { mutableStateOf(TrailerSlot()) }
    private fun updateTrailerSlot(key: String, transform: (TrailerSlot) -> TrailerSlot) {
        val state = trailerState(key)
        val next = transform(state.value)
        if (next != state.value) state.value = next
    }
    private val streamInfo = ConcurrentHashMap<String, Repository.StreamsResult>()
    private val trailerListCache = ConcurrentHashMap<String, List<TrailerClip>>()
    /** Quando a busca de trailer terminou sem resultado (sucesso vazio ou falha): permite tentar de novo depois. */
    private val trailerMissAt = ConcurrentHashMap<String, Long>()
    private val trailerMissTtl = ConcurrentHashMap<String, Long>()
    private val trailerRetryMs = 10 * 60 * 1000L
    // Falha de rede/timeout é passageira: tenta de novo logo em vez de esconder o
    // trailer como "indisponível" por 10 minutos.
    private val trailerTransientRetryMs = 20 * 1000L
    private fun markTrailerMiss(key: String, retryMs: Long = trailerRetryMs) {
        if (hasActiveTrailerJob(key)) return
        val cur = trailerSlot(key)
        if (cur.id.isNullOrEmpty() && cur.list.isNullOrEmpty()) {
            updateTrailerSlot(key) { it.copy(id = "", list = emptyList()) }
            trailerMissAt[key] = System.currentTimeMillis()
            trailerMissTtl[key] = retryMs
        }
    }
    private fun trailerMissRecent(key: String): Boolean {
        val at = trailerMissAt[key] ?: return false
        val ttl = trailerMissTtl[key] ?: trailerRetryMs
        val fresh = System.currentTimeMillis() - at < ttl
        if (!fresh) {
            trailerMissAt.remove(key, at)
            trailerMissTtl.remove(key)
        }
        return fresh
    }
    private val runtimeLoading = ConcurrentHashMap.newKeySet<String>()
    private val creditsLoading = ConcurrentHashMap.newKeySet<String>()
    private val trailerFullLoading = ConcurrentHashMap.newKeySet<String>()
    private val trailerFailedIds = ConcurrentHashMap<String, MutableSet<String>>()

    // Single-flight real: todos os pedidos do mesmo título (feed, detalhes, TV)
    // aguardam a mesma busca em vez de duplicar rede ou desistir depois de 7s.
    private class TrailerJob(
        val id: Long,
        val full: Boolean,
        val result: CompletableDeferred<List<TrailerClip>?>,
        var job: Job? = null,
    )
    private val trailerJobs = HashMap<String, TrailerJob>()
    private val trailerJobLock = Any()
    private var trailerJobSeq = 0L
    private val trailerFullAttempted = ConcurrentHashMap.newKeySet<String>()
    private val trailerUpgrading = ConcurrentHashMap.newKeySet<String>()

    // O mesmo título pode vir de add-ons com ids diferentes; trailer, lista e
    // falhas usam a identidade canônica para reaproveitar o trabalho entre eles.
    private fun trailerKey(m: Meta): String = metaStateKey(m)

    // Recomendações: trabalho de montagem e sinais da última busca.
    private var recsJob: Job? = null
    private var homeFeedJob: Job? = null
    private var recsBuiltFor: String? = null
    private var recSearchSeed: List<Meta> = emptyList()
    /** Recomendações disparadas durante o player: só atualiza quando a reprodução acaba. */
    private var recsAfterPlay = false
    private var metaMergeJob: Job? = null
    private var profileEntered = false
    private val pendingTr = LinkedHashSet<String>()

    init {
        Translator.init(app)
        TitleLocalizer.init(app)
        MetaLocalizer.init(app)
        TrailerSources.init(app)
        TrailerMediaCache.init(app)
        ProfilePrefs.init(app)
        ProfilePrefs.bindDirectory(users.directory)
        IconCast.init(app)
        TrailerSound.init(app)
        // Conta/nuvem: o gerenciador é opcional (sem conta na nuvem configurada, available=false).
        val cm = runCatching {
            CloudManager(
                context = app,
                users = users,
                scope = viewModelScope,
                currentProfileId = { user?.profileId },
                writeGate = object : CloudProfileWriteGate {
                    override fun <T> withProfile(profileId: String, block: () -> T): T =
                        withCloudProfileWrite(profileId, block)
                },
                onProfileApplied = { id -> onCloudProfileApplied(id) },
                onProfileDetached = { _ -> },
                onProfileImported = { _ -> refreshCloudProfileList() },
                onProfilesChanged = { refreshCloudProfileList() },
                onNotice = { msg -> toast(msg) },
            )
        }.getOrNull()
        cloudManager = cm
        ProfilePrefs.setSyncableChangedListener { id -> cm?.onLocalDataChanged(id) }
        // O armazenamento v2 é lido/migrado fora da thread principal. Nenhum perfil é
        // carregado automaticamente: a escolha (e o PIN, se houver) vem sempre primeiro.
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    users.prepare()
                    migrateSmartQuotas()
                }
            }
            profiles = users.knownUsers()
            profilesLoaded = true
        }
        if (!MovieBoxSource.isConfigured) {
            // Sem credenciais configuradas no build, o provedor embutido fica desligado.
            toast("Provedor MovieBox desabilitado: credenciais não configuradas neste build.")
        }
        // Nada de catálogos/rede antes de um perfil ser escolhido: a abertura fica só
        // com o necessário para mostrar a abertura e a tela de perfis. O carregamento
        // da Home (cache local primeiro) começa em enterProfile.
    }

    fun toast(msg: String) {
        if (msg.isBlank()) return
        // Não repete a mesma mensagem em sequência (evita chuva de avisos).
        if (toastMsg == msg) return
        toastMsg = msg
    }

    fun clearToast() {
        toastMsg = null
    }

    // ---------------------------------------------------------------- conta/nuvem (callbacks)

    /** Ao subir/voltar ao app: o gerenciador agenda o sync contínuo (debounce + backoff). */
    fun onAppForeground() {
        cloudManager?.onForeground()
    }

    private fun refreshCloudProfileList() {
        profiles = users.knownUsers()
        profilesLoaded = true
    }

    /**
     * Sync aplicou mudanças remotas no perfil ativo: recarrega os dados e o filtro parental.
     * Se o usuário editou o perfil enquanto o sync aplicava (gravação ainda na fila), faz o
     * merge de três vias entre o estado base do sync, o estado recém-gravado (remoto
     * aplicado) e o estado em memória, para não perder a edição local nem a mudança remota.
     */
    private fun onCloudProfileApplied(profileId: String) {
        val cur = user
        if (cur == null || cur.profileId != profileId) return
        val state = loadCloudAppliedState(profileId)
        val fresh = state.fresh ?: return
        val base = state.base
        // "applied" é o estado que o sync gravou; "fresh" pode já ter sido sobrescrito por
        // uma gravação local feita depois que o gate foi liberado.
        val remote = state.applied ?: fresh
        val localChanged = state.dirty || cur != base
        if (localChanged && base != null) {
            val name = if (cur.name != base.name) cur.name else remote.name
            val merged = CloudProfileSyncService.mergeUserData(cur, base, remote).copy(
                name = name,
                profileId = profileId,
                searches = cur.searches,
                ts = maxOf(cur.ts, remote.ts, System.currentTimeMillis()),
            )
            user = merged
            persist(merged)
        } else {
            user = fresh
        }
        refreshParental()
        refreshAutoPreview()
    }

    private data class CloudAppliedState(
        val fresh: UserData?,
        val base: UserData?,
        val applied: UserData?,
        val dirty: Boolean,
    )

    private fun loadCloudAppliedState(profileId: String): CloudAppliedState {
        synchronized(diskLock) {
            val fresh = runCatching { users.loadById(profileId) }.getOrNull()
            synchronized(saveLock) {
                val base = syncBaseByProfile[profileId]
                val applied = syncAppliedByProfile[profileId]
                val dirty = saveQueued.containsKey(profileId) ||
                    (saveGen[profileId] ?: 0L) != (persistedGen[profileId] ?: 0L)
                return CloudAppliedState(fresh, base, applied, dirty)
            }
        }
    }

    /**
     * Devolve o texto em português. Se estiver em inglês e a tradução ainda não
     * chegou, devolve null (a tela segura o texto em vez de piscar em inglês) e
     * traduz em segundo plano; quando a tradução falha, mostra o original.
     */
    fun pt(text: String?): String? {
        if (text.isNullOrBlank()) return text
        trMap[text]?.let { return it }
        if (!Translator.looksEnglish(text)) return text
        Translator.cached(text)?.let { trMap[text] = it; return it }
        if (text in trFailed) return text
        if (text !in trAsked) viewModelScope.launch(safeHandler) { ensurePt(text) }
        return null
    }

    /**
     * Título oficial no Brasil quando conhecido. Os títulos resolvidos pelo
     * IMDb ficam em [TitleLocalizer] (memória + aparelho) e a tabela curada em
     * [Titles] serve de reserva imediata/offline. Nomes nunca passam pela
     * tradução automática, que estragava títulos como "It: Bem-vindos a Derry".
     *
     * [titleTick] é lido aqui para a tela recompor assim que um lote do IMDb
     * chega; o trabalho de rede roda em segundo plano, sem travar a abertura.
     */
    var titleTick by mutableIntStateOf(0); private set
    private val titleLock = Any()
    private val titleQueue = LinkedHashMap<String, String>()
    private val titleFailedAt = ConcurrentHashMap<String, Long>()
    private var titleJob: Job? = null

    private fun hasInternetNow(): Boolean {
        val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun queueTitle(id: String?, name: String?): Boolean {
        val imdb = Artwork.imdbId(id)?.lowercase() ?: return false
        val raw = name?.trim().orEmpty()
        if (raw.isEmpty() || TitleLocalizer.has(imdb)) return false
        val now = System.currentTimeMillis()
        synchronized(titleLock) {
            if (titleQueue.containsKey(imdb)) return false
            val failed = titleFailedAt[imdb]
            if (failed != null && now - failed < TITLE_RETRY_MS) return false
            titleQueue[imdb] = raw
        }
        return true
    }

    private fun ensureTitle(id: String?, name: String?) {
        if (queueTitle(id, name)) startTitleWorker()
    }

    private fun ensureTitles(items: List<Meta>) {
        var queued = false
        for (m in items) if (queueTitle(m.id, m.name)) queued = true
        if (queued) startTitleWorker()
    }

    /** Um lote por vez (até 25 ids), com espera curta para juntar vários pedidos da mesma tela. */
    private fun startTitleWorker() {
        synchronized(titleLock) {
            if (titleJob?.isActive == true || titleQueue.isEmpty()) return
            titleJob = viewModelScope.launch(safeHandler) {
                try {
                    delay(80)
                    while (isActive) {
                        val batch = synchronized(titleLock) {
                            if (titleQueue.isEmpty()) return@launch
                            val out = LinkedHashMap<String, String>()
                            val it = titleQueue.entries.iterator()
                            while (it.hasNext() && out.size < TITLE_BATCH) {
                                val e = it.next()
                                out[e.key] = e.value
                                it.remove()
                            }
                            out
                        }
                        if (batch.isEmpty()) break
                        val now = System.currentTimeMillis()
                        if (!hasInternetNow()) {
                            batch.keys.forEach { titleFailedAt[it] = now }
                            continue
                        }
                        val got = runCatching { TitleLocalizer.fetch(batch) }.getOrDefault(emptyMap())
                        if (got.isNotEmpty()) {
                            TitleLocalizer.remember(batch, got)
                            got.keys.forEach { titleFailedAt.remove(it) }
                            titleTick++
                        }
                        // Ids sem resultado também entram em espera para não repetir
                        // a consulta a cada recomposição enquanto o add-on estiver fora.
                        val done = System.currentTimeMillis()
                        batch.keys.forEach { if (it !in got) titleFailedAt[it] = done }
                    }
                } finally {
                    synchronized(titleLock) { titleJob = null }
                    startTitleWorker()
                }
            }
        }
    }

    /** Quando a rede volta, tenta de novo os títulos que ficaram sem consulta. */
    private fun retryTitles() {
        titleFailedAt.clear()
        titleTick++
    }

    fun title(name: String?): String {
        titleTick
        return TitleLocalizer.localizeName(name)
    }

    /** Título de um [Meta]: usa o id IMDb, enfileira a consulta se faltar e cai na reserva curada. */
    fun title(m: Meta): String {
        titleTick
        ensureTitle(m.id, m.name)
        return TitleLocalizer.localizeName(m.name, m.id, m.releaseInfo, m.genres)
    }

    /** Para entradas salvas (histórico, lista, downloads) que guardam nome + id do título. */
    fun title(name: String?, id: String?): String {
        titleTick
        ensureTitle(id, name)
        return TitleLocalizer.localizeName(name, id)
    }

    // ------------------------------------------------ sinopses curtas e episódios oficiais (pt-BR)
    var metaTick by mutableIntStateOf(0); private set
    private val metaLock = Any()
    private val metaQueue = LinkedHashMap<String, Meta>()
    private val metaFailedAt = ConcurrentHashMap<String, Long>()
    private var metaJob: Job? = null

    private fun queueMeta(m: Meta): Boolean {
        val key = MetaLocalizer.keyFor(m) ?: return false
        if (!MetaLocalizer.shouldFetch(key)) return false
        val now = System.currentTimeMillis()
        synchronized(metaLock) {
            if (metaQueue.containsKey(key)) return false
            val failed = metaFailedAt[key]
            if (failed != null && now - failed < TITLE_RETRY_MS) return false
            metaQueue[key] = m
        }
        return true
    }

    private fun ensureMeta(m: Meta) {
        if (queueMeta(m)) startMetaWorker()
    }

    private fun startMetaWorker() {
        synchronized(metaLock) {
            if (metaJob?.isActive == true || metaQueue.isEmpty()) return
            metaJob = viewModelScope.launch(safeHandler) {
                try {
                    delay(60)
                    while (isActive) {
                        val batch = synchronized(metaLock) {
                            if (metaQueue.isEmpty()) return@launch
                            val out = ArrayList<Meta>()
                            val it = metaQueue.entries.iterator()
                            while (it.hasNext() && out.size < 4) {
                                out += it.next().value
                                it.remove()
                            }
                            out
                        }
                        if (batch.isEmpty()) break
                        if (!hasInternetNow()) {
                            val now = System.currentTimeMillis()
                            batch.forEach { m -> MetaLocalizer.keyFor(m)?.let { metaFailedAt[it] = now } }
                            continue
                        }
                        coroutineScope {
                            batch.map { m ->
                                async {
                                    val key = MetaLocalizer.keyFor(m) ?: return@async
                                    val ok = runCatching {
                                        withTimeoutOrNull(9_000) { MetaLocalizer.fetch(m) } ?: false
                                    }.getOrDefault(false)
                                    if (ok) {
                                        metaFailedAt.remove(key)
                                        metaTick++
                                    } else {
                                        metaFailedAt[key] = System.currentTimeMillis()
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                } finally {
                    synchronized(metaLock) { metaJob = null }
                    startMetaWorker()
                }
            }
        }
    }

    /**
     * Sinopse curta do título em pt-BR: primeiro a oficial/curta do catálogo de
     * streaming; depois a descrição do add-on (traduzida como antes). Enquanto
     * uma tradução necessária ainda não chegou, devolve "" para não piscar o
     * inglês; sem texto nenhum, devolve a descrição-reserva local.
     */
    fun synopsis(m: Meta): String {
        metaTick
        ensureMeta(m)
        val official = MetaLocalizer.synopsis(MetaLocalizer.keyFor(m))
        if (official != null) {
            if (!Translator.looksEnglish(official)) return official
            return pt(official) ?: ""
        }
        val raw = Synopsis.short(m.description) ?: return Synopsis.fallbackTitle(m)
        return pt(raw) ?: ""
    }

    /** Sinopse curta do episódio em pt-BR; null quando não há texto (usa a reserva da tela). */
    fun episodeSynopsis(m: Meta, v: Video): String? {
        metaTick
        ensureMeta(m)
        val official = MetaLocalizer.episode(MetaLocalizer.keyFor(m), v.season, v.episode)?.overview
        if (!official.isNullOrBlank()) {
            if (!Translator.looksEnglish(official)) return official
            return pt(official) ?: ""
        }
        val raw = Synopsis.short(v.overview) ?: return null
        return pt(raw) ?: ""
    }

    /** Título oficial do episódio em pt-BR quando existe; senão, o comportamento anterior. */
    fun episodeTitle(m: Meta, v: Video): String {
        metaTick
        ensureMeta(m)
        val official = MetaLocalizer.episode(MetaLocalizer.keyFor(m), v.season, v.episode)?.title
        // Só usa quando veio traduzido/adaptado em pt-BR: um título em inglês não é tradução oficial.
        if (!official.isNullOrBlank() && !Translator.looksEnglish(official)) return official
        return title(v.title)
    }

    /** Título oficial do episódio atual no player (usa os metadados do título aberto). */
    fun curEpisodeTitle(v: Video): String {
        val m = curMeta ?: return title(v.title)
        return episodeTitle(m, v)
    }

    private suspend fun ensurePt(text: String?) {
        if (text.isNullOrBlank()) return
        trMap[text]?.let { return }
        if (!Translator.looksEnglish(text)) return
        Translator.cached(text)?.let { trMap[text] = it; return }
        if (!trAsked.add(text)) return
        val out = trGate.withPermit { Translator.translate(text) }
        if (out != null) {
            trMap[text] = out
            trFailed.remove(text)
        } else {
            trAsked.remove(text)
            trFailed[text] = true
        }
    }

    /** Traduz em segundo plano a sinopse e as sinopses dos primeiros episódios do título aberto. */
    private fun warmTranslations(m: Meta) {
        ensureTitles(listOf(m))
        ensureMeta(m)
        val texts = ArrayList<String>()
        // Nomes de títulos e de episódios não passam pela tradução automática:
        // só entram aqui os textos de sinopse.
        Synopsis.short(m.description)?.let { texts += it }
        sortedVideos(m).take(8).forEach { v ->
            Synopsis.short(v.overview)?.let { texts += it }
        }
        // O episódio em destaque no topo dos detalhes (onde a pessoa continuou)
        // também precisa chegar já traduzido.
        target(m).video?.let { v ->
            if (v.overview != null) Synopsis.short(v.overview)?.let { texts += it }
        }
        val todo = texts.distinct().filter { it !in trAsked && it !in trFailed && trMap[it] == null && Translator.cached(it) == null }
        queueOrWarmTranslations(todo)
    }

    /** Aquece traduções, ou guarda para depois quando o player está abrindo/tocando. */
    private fun queueOrWarmTranslations(todo: List<String>) {
        if (todo.isEmpty()) return
        if (preparing || playing != null) {
            synchronized(pendingTr) { pendingTr.addAll(todo) }
            return
        }
        viewModelScope.launch(safeHandler) {
            todo.chunked(4).forEach { chunk ->
                coroutineScope { chunk.forEach { async { ensurePt(it) } } }
            }
        }
    }

    private fun flushPendingTranslations() {
        val todo = synchronized(pendingTr) {
            if (pendingTr.isEmpty()) return
            pendingTr.toList().also { pendingTr.clear() }
        }
        val fresh = todo.filter {
            it !in trAsked && it !in trFailed && trMap[it] == null &&
                Translator.cached(it) == null && Translator.looksEnglish(it)
        }
        if (fresh.isEmpty()) return
        viewModelScope.launch(safeHandler) {
            fresh.chunked(4).forEach { chunk ->
                coroutineScope { chunk.forEach { async { ensurePt(it) } } }
            }
        }
    }

    /** Aquece os títulos (e algumas sinopses) de uma lista que acabou de chegar do catálogo. */
    private fun warmCatalogTranslations(items: List<Meta>) {
        // Só o topo de cada lista: o resto é traduzido sob demanda quando aparece na tela.
        // Antes eram até 80 títulos e 48 sinopses por catálogo, o que enfileirava centenas
        // de chamadas ao IMDb/Google e disputava rede e CPU com a abertura da Home.
        if (items.isNotEmpty()) ensureTitles(items.take(24))
        val texts = ArrayList<String>()
        items.take(12).forEach { m ->
            val d = Synopsis.short(m.description) ?: return@forEach
            if (d.length <= 420 && texts.size < 16) texts += d
        }
        val todo = texts.distinct().filter { it !in trAsked && it !in trFailed && trMap[it] == null && Translator.cached(it) == null && Translator.looksEnglish(it) }
        queueOrWarmTranslations(todo)
    }

    private fun clipRaw(c: TrailerClip): String = TrailerPolicy.clipRaw(c)
    private fun clipDesc(c: TrailerClip): String = TrailerPolicy.clipDesc(c)
    private fun isDubbed(c: TrailerClip): Boolean = TrailerPolicy.isDubbed(c)
    private fun isPortugueseClip(c: TrailerClip): Boolean = TrailerPolicy.isPortugueseClip(c)
    private fun isSpanishClip(c: TrailerClip): Boolean = TrailerPolicy.isSpanishClip(c)
    private fun clipTitleKey(c: TrailerClip): String = TrailerPolicy.clipTitleKey(c)
    private fun clipSignature(c: TrailerClip): String = TrailerPolicy.clipSignature(c)
    private fun dedupeClips(list: List<TrailerClip>): List<TrailerClip> = TrailerPolicy.dedupeClips(list)
    private fun clipMatch(aliases: List<String>, c: TrailerClip, isSeries: Boolean, year: String?): Int =
        TrailerPolicy.clipMatch(aliases, c, isSeries, year)
    private fun clipScore(c: TrailerClip, aliases: List<String>, year: String?, isSeries: Boolean): Int =
        TrailerPolicy.clipScore(c, aliases, year, isSeries)
    private fun isEnglishAudio(c: TrailerClip): Boolean = TrailerPolicy.isEnglishAudio(c)
    private fun isConfidentPortuguese(c: TrailerClip): Boolean = TrailerPolicy.isConfidentPortuguese(c)
    private fun isPortugueseSubbed(c: TrailerClip): Boolean = TrailerPolicy.isPortugueseSubbed(c)
    private fun languageTier(c: TrailerClip): Int = TrailerPolicy.languageTier(c)
    private fun bestLanguageClips(list: List<TrailerClip>): List<TrailerClip> = TrailerPolicy.bestLanguageClips(list)
    private fun rankedRelevant(
        list: List<TrailerClip>,
        aliases: List<String>,
        year: String?,
        isSeries: Boolean,
        ok: (TrailerClip) -> Boolean,
    ): List<TrailerClip> = TrailerPolicy.rankedRelevant(list, aliases, year, isSeries, ok)
    private fun isPromoOrAnnouncement(c: TrailerClip): Boolean = TrailerPolicy.isPromoOrAnnouncement(c)
    private fun clipRelevant(aliases: List<String>, c: TrailerClip, year: String? = null, isSeries: Boolean = false): Boolean =
        TrailerPolicy.clipRelevant(aliases, c, year, isSeries)
    private fun mentionsSeason(title: String, season: Int): Boolean = TrailerPolicy.mentionsSeason(title, season)
    private fun labelClips(list: List<TrailerClip>): List<TrailerClip> = TrailerPolicy.labelClips(list)

    /** Nomes do título para busca: pt-BR + original em inglês (ou localizado em outra fonte). */
    private suspend fun aliasesFor(m: Meta, year: String?): List<String> = coroutineScope {
        val known = Titles.titleSearchNames(m.name)
        if (known.size > 1) return@coroutineScope known
        val looked = runCatching {
            withTimeoutOrNull(2_000) { TrailerSources.titles(m.name, Artwork.imdbId(m.id), year) }
        }.getOrNull().orEmpty()
        val out = LinkedHashSet<String>()
        out += m.name.trim()
        known.forEach { out += it }
        looked.forEach { out += it }
        out.toList()
    }

    /** Clipe principal do título (já pronto para o player), ou null se ainda não há trailer. */
    fun trailerClip(m: Meta): TrailerClip? {
        // Lê apenas o estado do próprio título: trailer chegando para outro item do
        // feed não recompõe a página atual.
        val slot = trailerState(trailerKey(m)).value
        val list = slot.list ?: return null
        val id = slot.id
        return list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }

    fun trailerOf(m: Meta): String? = trailerClip(m)?.id

    /** Verdadeiro enquanto a busca do trailer deste título ainda não terminou. */
    fun trailerPending(m: Meta): Boolean {
        val slot = trailerState(trailerKey(m)).value
        return slot.id == null && slot.list == null
    }

    /** Lista para a aba "Trailers e mais". */
    fun trailersFor(m: Meta): List<TrailerClip> =
        trailerState(trailerKey(m)).value.list.orEmpty()

    /** Mantém o clipe atual se ele já tem a melhor faixa de idioma; senão sobe para o melhor. */
    private fun bestClipChoice(list: List<TrailerClip>, currentId: String?): TrailerClip? {
        if (list.isEmpty()) return null
        val best = list.first()
        val cur = list.firstOrNull { it.id == currentId } ?: return best
        return if (languageTier(cur) >= languageTier(best)) cur else best
    }

    private fun yearOf(m: Meta): String? =
        m.releaseInfo?.take(4)?.takeIf { it.length == 4 && it.all { ch -> ch.isDigit() } }

    /** Formas de pedir trailer dublado em pt-BR (clássicos e cenas também). */
    private fun dubQueries(name: String, extra: Boolean = false): List<String> = buildList {
        add("$name trailer dublado")
        add("$name trailer oficial dublado")
        add("$name trailer final dublado")
        add("$name dublado")
        if (extra) {
            add("$name trailer dublado pt br")
            add("$name teaser dublado")
            add("$name trailer classico dublado")
            add("$name cena dublada")
            add("$name melhores cenas dublado")
        }
    }

    /**
     * Busca do trailer principal (feed e detalhes): prioriza dublado pt-BR;
     * se não houver, aceita pt-BR/legendado e por fim trailer original não
     * espanhol, sempre do título certo e sem paródia/fan edit/resumo/anúncio.
     * No modo [fast] (feed) faz uma rodada curta e aceita o melhor fallback;
     * no modo completo continua procurando um dublado antes de cair no fallback.
     */
    private suspend fun quickTrailerList(m: Meta, fast: Boolean = false): List<TrailerClip>? = coroutineScope {
        if (Artwork.isChannel(m) || m.name.isBlank()) return@coroutineScope emptyList()
        // Buscas de trailer em segundo plano não competem com o vídeo principal abrindo.
        withTimeoutOrNull(2_500L) { awaitPlaybackIdle() }
        val key = trailerKey(m)
        val failed = trailerFailedIds[key]
        fun ok(c: TrailerClip) = c.id.isNotBlank() && failed?.contains(c.id) != true
        val year = yearOf(m)
        val isSeries = m.type == "series"
        val sem = Semaphore(if (fast) 4 else 6)
        // null = falha/timeout de rede; lista vazia = consulta respondeu sem vídeos.
        suspend fun search(q: String, limit: Int = 8): List<TrailerClip>? =
            sem.withPermit {
                try {
                    TrailerSources.searchDailymotion(q, limit, timeoutMs = 4_000L)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            }
        // O YouTube costuma ser a fonte oficial mais confiável, mas a página HTML
        // mobile leva ~1,5 s aquecida e pode passar de 2,5 s em rede fria/instável:
        // o prazo precisa comportar a resposta real para o trailer não sumir.
        val ytTimeout = if (fast) 4_500L else 5_500L
        val ownerTimeout = if (fast) 2_500L else 3_000L
        suspend fun searchYt(q: String, limit: Int = 6): List<TrailerClip>? =
            try {
                TrailerSources.searchYouTube(q, limit, timeoutMs = ytTimeout)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        // Aliases curados + títulos já localizados no aparelho entram na hora, sem rede.
        val names = LinkedHashSet<String>()
        names += m.name.trim()
        Titles.titleSearchNames(m.name).forEach { names += it }
        runCatching { TrailerSources.cachedTitles(m.name, Artwork.imdbId(m.id)) }
            .getOrNull().orEmpty().forEach { names += it }
        val known = names.filter { it.isNotBlank() }.take(5)
        val aliasJob = if (fast) null else async { aliasesFor(m, year) }
        val collected = ArrayList<TrailerClip>()
        var anyOk = false
        // Dispara a rodada em paralelo e espera todas as consultas: sair cedo ao
        // ver o primeiro dublado descartava um dublado melhor/mais limpo que
        // ainda estava chegando de outra consulta. Se houver dublado, devolve a
        // melhor escolha; se não, o chamador decide o fallback.
        suspend fun runRound(
            queries: List<String>,
            targetNames: List<String>,
            ytQueries: List<String> = emptyList(),
        ): List<TrailerClip>? =
            coroutineScope {
                if (queries.isEmpty() && ytQueries.isEmpty()) return@coroutineScope null
                val dmJobs = queries.map { q -> async { search(q, 8) } }
                val ytJobs = ytQueries.map { q -> async { searchYt(q, 6) } }
                val raws = dmJobs.awaitAll() + ytJobs.awaitAll()
                raws.forEach { raw ->
                    if (raw != null) {
                        anyOk = true
                        collected += raw
                    }
                }
                // A pontuação/relevância percorre as listas retornadas: sai da
                // thread principal para o swipe continuar fluido durante a busca.
                val ranked = withContext(Dispatchers.Default) {
                    rankedRelevant(collected, targetNames, year, isSeries, ::ok)
                }
                val hits = withContext(Dispatchers.Default) {
                    labelClips(bestLanguageClips(ranked).take(3))
                }
                if (hits.any { isDubbed(it) }) hits else null
            }
        suspend fun fallback(namesUsed: List<String>): List<TrailerClip> = withContext(Dispatchers.Default) {
            val ranked = rankedRelevant(collected, namesUsed, year, isSeries, ::ok)
            labelClips(bestLanguageClips(ranked).take(3))
        }
        val firstKnown = known.take(2).ifEmpty { listOf(m.name) }
        val primary = known.firstOrNull() ?: m.name
        val secondary = known.drop(1).firstOrNull()
        // Rodada curta: dublado pelo nome/alias + trailer pelo nome/alias. Assim o
        // feed acha dublado quando existe e fallback original quando não existe.
        val fastQueries = buildList {
            add("$primary trailer dublado")
            if (secondary != null) add("$secondary trailer dublado") else add("$primary dublado")
            add("$primary trailer")
            if (secondary != null) add("$secondary trailer") else add("$primary trailer oficial")
        }.distinct()
        // Título localizado em pt-BR (ex.: Wednesday -> Wandinha): é por ele que
        // os canais oficiais brasileiros (YouTube e Dailymotion) batizam o trailer.
        val localized = known.drop(1).firstOrNull {
            SearchRank.norm(it) != SearchRank.norm(primary)
        } ?: primary
        val ytQueries = listOf("$localized trailer dublado", "$localized trailer oficial dublado").distinct()
        // Primeira leva: Dailymotion global, canais oficiais e YouTube correm
        // juntos. O primeiro dublado relevante já libera o trailer sem esperar a
        // consulta mais lenta; sem dublado, espera todas (cada uma com prazo
        // próprio) e o restante da busca decide o fallback.
        suspend fun raceFirstPhase(targetNames: List<String>, graceMs: Long): List<TrailerClip>? {
            val results = kotlinx.coroutines.channels.Channel<Pair<String, List<TrailerClip>?>>(
                kotlinx.coroutines.channels.Channel.UNLIMITED,
            )
            val jobs = ArrayList<Job>()
            fastQueries.forEach { q ->
                jobs += launch(start = CoroutineStart.UNDISPATCHED) {
                    results.send("dm" to search(q, 8))
                }
            }
            jobs += launch(start = CoroutineStart.UNDISPATCHED) {
                val owners = try {
                    TrailerSources.searchDailymotionOfficial("$localized trailer dublado", limit = 5, timeoutMs = ownerTimeout)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                results.send("owners" to owners)
            }
            ytQueries.forEach { q ->
                jobs += launch(start = CoroutineStart.UNDISPATCHED) {
                    results.send("yt" to searchYt(q, 6))
                }
            }
            var completed = 0
            var dubbed = false
            var graceUntil = 0L
            while (completed < jobs.size) {
                val item: Pair<String, List<TrailerClip>?>? = if (dubbed) {
                    val left = graceUntil - System.currentTimeMillis()
                    if (left <= 0L) break
                    withTimeoutOrNull(left) { results.receive() }
                } else {
                    results.receive()
                }
                if (item == null) break
                completed++
                val list = item.second
                if (list != null) {
                    anyOk = true
                    collected += list
                }
                if (!dubbed && list != null && list.isNotEmpty()) {
                    val hits = withContext(Dispatchers.Default) {
                        labelClips(bestLanguageClips(rankedRelevant(collected, targetNames, year, isSeries, ::ok)).take(3))
                    }
                    if (hits.any { isDubbed(it) }) {
                        dubbed = true
                        // Janela curta para um dublado oficial/melhor que já estava
                        // chegando entrar na escolha, sem esperar rede lenta.
                        graceUntil = System.currentTimeMillis() + graceMs
                    }
                }
            }
            val hits = withContext(Dispatchers.Default) {
                labelClips(bestLanguageClips(rankedRelevant(collected, targetNames, year, isSeries, ::ok)).take(3))
            }
            jobs.forEach { it.cancel() }
            results.close()
            return if (dubbed && hits.any { isDubbed(it) }) hits else null
        }
        if (fast) {
            aliasJob?.cancel()
            val hits = raceFirstPhase(firstKnown, graceMs = 150L)
            if (hits != null) return@coroutineScope hits
            if (!anyOk) return@coroutineScope null
            return@coroutineScope fallback(firstKnown)
        }
        val firstHits = raceFirstPhase(firstKnown, graceMs = 250L)
        if (firstHits != null) {
            aliasJob?.cancel()
            return@coroutineScope firstHits
        }
        // Nenhuma busca respondeu (rede fora/instável): falha curta em vez de
        // repetir o mesmo problema em mais rodadas.
        if (!anyOk) {
            aliasJob?.cancel()
            return@coroutineScope null
        }
        withTimeoutOrNull(2_500L) { awaitPlaybackIdle() }
        // Completa as variações dubladas do próprio nome antes de aceitar fallback.
        val extraDub = buildList {
            add("$primary trailer oficial dublado")
            add("$primary trailer final dublado")
            add("$primary dublado")
            secondary?.let { add("$it trailer oficial dublado") }
        }.distinct().filterNot { it in fastQueries }
        // Repete o YouTube junto das variações dubladas: se a primeira consulta
        // estourou o prazo (sem cache), aqui ela ainda pode responder e trazer o
        // canal oficial; se já respondeu, o cache devolve na hora sem rede.
        runRound(extraDub, firstKnown, ytQueries = ytQueries)?.let { hits ->
            aliasJob?.cancel()
            return@coroutineScope hits
        }
        val aliases = aliasJob?.await()?.ifEmpty { null } ?: known.ifEmpty { listOf(m.name) }
        val aliasNames = aliases.drop(1)
            .filter { SearchRank.norm(it) != SearchRank.norm(m.name) }
            .take(3)
        val aliasQueries = aliasNames.take(2).flatMap { dubQueries(it) }
            .distinct().filterNot { it in fastQueries || it in extraDub }.take(4)
        runRound(aliasQueries, aliases)?.let { return@coroutineScope it }
        val soFar = fallback(aliases)
        if (soFar.isNotEmpty() && isDubbed(soFar.first())) return@coroutineScope soFar
        withTimeoutOrNull(2_500L) { awaitPlaybackIdle() }
        // Buscas de trailer original/legendado caso não exista dublado relevante.
        val originalQueries = buildList {
            add("$primary trailer oficial")
            add("$primary teaser")
            secondary?.let { add("$it trailer oficial") }
            add("$primary trailer legendado")
        }.distinct().filterNot { it in fastQueries || it in extraDub || it in aliasQueries }
        runRound(
            originalQueries.take(4),
            aliases,
            ytQueries = listOf("$localized trailer oficial"),
        )?.let { return@coroutineScope it }
        val moreQueries = (dubQueries(m.name, extra = true) + aliasNames.drop(2).flatMap { dubQueries(it) })
            .distinct()
            .filterNot { it in fastQueries || it in extraDub || it in aliasQueries || it in originalQueries }
            .take(4)
        runRound(moreQueries, aliases)?.let { return@coroutineScope it }
        fallback(aliases)
    }

    /**
     * Carrega vários trailers de terceiros para a aba "Trailers e mais": Dailymotion
     * (por temporada, oficial, dublado e legendado) e Internet Archive como reserva.
     */
    fun requestTrailers(m: Meta) {
        val key = trailerKey(m)
        val cached = trailerListCache[key]
        if (cached != null) {
            if (cached.isNotEmpty()) {
                val ordered = bestLanguageClips(dedupeClips(cached))
                val cur = trailerSlot(key)
                val chosen = bestClipChoice(ordered, cur.id)?.id ?: ""
                if (cur.list !== ordered || cur.id != chosen) {
                    updateTrailerSlot(key) { it.copy(id = chosen, list = ordered) }
                }
                trailerMissAt.remove(key)
                trailerMissTtl.remove(key)
                return
            }
            // Lista vazia antiga: só reaproveita por um tempo, depois tenta buscar de novo.
            if (trailerMissRecent(key) || trailerFullLoading.contains(key)) return
            trailerListCache.remove(key)
        }
        if (!trailerFullLoading.add(key)) return
        viewModelScope.launch(safeHandler) {
            try {
                val out = buildTrailerList(m)
                val cur = trailerSlot(key)
                val prev = cur.list.orEmpty()
                val merged = if (out.isEmpty()) {
                    bestLanguageClips(dedupeClips(prev))
                } else {
                    bestLanguageClips(dedupeClips(out + prev)).take(24)
                }
                if (merged.isNotEmpty()) {
                    trailerListCache[key] = merged
                    val chosen = bestClipChoice(merged, cur.id)?.id ?: ""
                    updateTrailerSlot(key) { it.copy(id = chosen, list = merged) }
                    trailerMissAt.remove(key)
                    trailerMissTtl.remove(key)
                    trailerFullAttempted.add(key)
                    TrailerSources.saveList(key, merged)
                    prefetchTrailerStreams(merged)
                } else if (out.isEmpty() && prev.isEmpty()) {
                    // Fim normal sem trailers, ou falha parcial: não guarda "vazio" para sempre.
                    trailerListCache.remove(key)
                    markTrailerMiss(key)
                } else if (prev.isNotEmpty()) {
                    // Mantém a lista anterior sem regravar à toa o estado observado.
                    if (cur.list != prev) updateTrailerSlot(key) { it.copy(list = prev) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Falha de rede: mantém o estado "sem resultado" só por um tempo, permitindo tentar de novo.
                markTrailerMiss(key)
            } finally {
                trailerFullLoading.remove(key)
            }
        }
    }

    private suspend fun buildTrailerList(m: Meta): List<TrailerClip> {
        if (Artwork.isChannel(m) || m.name.isBlank()) return emptyList()
        val failed = trailerFailedIds[trailerKey(m)]
        fun ok(c: TrailerClip) = c.id.isNotBlank() && failed?.contains(c.id) != true
        val isSeries = m.type == "series"
        val year = yearOf(m)
        val aliases = aliasesFor(m, year).ifEmpty { listOf(m.name) }
        val ptName = aliases.drop(1).firstOrNull { SearchRank.norm(it) != SearchRank.norm(m.name) }

        val seasons = if (m.type == "series") seasonsOf(m).filter { it > 0 }.take(8) else emptyList()
        val queries = LinkedHashSet<Pair<String, Int?>>()
        fun add(q: String, season: Int?) { queries += q to season }
        if (m.type == "series" && seasons.size > 1) {
            seasons.forEach { s ->
                add("${m.name} temporada $s trailer dublado", s)
                ptName?.let { add("$it temporada $s trailer dublado", s) }
            }
        }
        add("${m.name} trailer dublado", null)
        aliases.drop(1).take(3).forEach { add("$it trailer dublado", null) }
        add("${m.name} trailer final dublado", null)
        add("${m.name} trailer oficial dublado", null)
        aliases.drop(1).take(2).forEach { add("$it dublado", null) }
        aliases.drop(1).take(1).forEach { add("$it trailer final dublado", null) }
        add("${m.name} trailer dublado pt br", null)
        add("${m.name} teaser dublado", null)
        // Fallback real: trailer oficial/legendado quando não há dublado relevante.
        add("${m.name} trailer", null)
        add("${m.name} trailer oficial", null)
        aliases.drop(1).take(2).forEach { add("$it trailer", null) }
        aliases.drop(1).take(1).forEach { add("$it trailer oficial", null) }
        add("${m.name} trailer classico dublado", null)
        add("${m.name} cena dublada", null)
        add("${m.name} melhores cenas dublado", null)
        ptName?.let { add("$it trailer classico dublado", null) }

        val sem = Semaphore(6)
        val localizedName = ptName ?: m.name
        val results = coroutineScope {
            val dm = queries.take(28).map { (q, season) ->
                async {
                    val clips = sem.withPermit {
                        try {
                            // O limite de tempo fica dentro de searchDailymotion e só
                            // começa depois da vaga na fila global: esperar na fila
                            // não pode virar falha de rede nem condenar a consulta.
                            TrailerSources.searchDailymotion(q, 8, timeoutMs = 4_000L).orEmpty()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            emptyList()
                        }
                    }
                    season to clips
                }
            }
            // Canais oficiais brasileiros entram em paralelo com as buscas globais:
            // AdoroCinema/Filmow/Ingresso.com no Dailymotion e YouTube oficial.
            val owners = async {
                try {
                    TrailerSources.searchDailymotionOfficial("$localizedName trailer dublado", 5, 3_000L).orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    emptyList()
                }
            }
            val yt = async {
                try {
                    listOf(
                        "$localizedName trailer dublado",
                        "$localizedName trailer oficial dublado",
                    ).distinct().map { q ->
                        async {
                            try {
                                TrailerSources.searchYouTube(q, 6, 5_500L).orEmpty()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                emptyList()
                            }
                        }
                    }.awaitAll().flatten().distinctBy { it.id }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    emptyList()
                }
            }
            dm.awaitAll() + (null to owners.await()) + (null to yt.await())
        }

        val seasonClips = LinkedHashMap<Int, MutableList<TrailerClip>>()
        fun addSeasonClip(s: Int, c: TrailerClip) {
            val list = seasonClips.getOrPut(s) { ArrayList() }
            // Guarda todos os candidatos relevantes da temporada (até um limite
            // seguro) para escolher depois o idioma certo sem perder um dublado
            // que tenha aparecido numa busca seguinte.
            if (list.size < 24 && list.none { it.id == c.id || clipSignature(it) == clipSignature(c) }) list += c.copy(season = s)
        }
        val generic = ArrayList<TrailerClip>()
        for ((season, clips) in results) {
            val ranked = clips.sortedWith(compareByDescending<TrailerClip> { clipScore(it, aliases, year, isSeries) })
            for (c in ranked) {
                if (!ok(c) || isSpanishClip(c) || !clipRelevant(aliases, c, year, isSeries)) continue
                val title = c.sourceTitle ?: c.title
                if (season != null) {
                    if (mentionsSeason(title, season)) addSeasonClip(season, c)
                    else {
                        val other = seasons.firstOrNull { it != season && mentionsSeason(title, it) }
                        if (other != null) addSeasonClip(other, c) else generic += c
                    }
                } else if (m.type == "series" && seasons.size > 1) {
                    val matched = seasons.firstOrNull { mentionsSeason(title, it) }
                    if (matched != null) addSeasonClip(matched, c) else generic += c
                } else {
                    generic += c
                }
            }
        }

        val final = LinkedHashMap<String, TrailerClip>()
        val usedSigs = HashSet<String>()
        fun put(c: TrailerClip, label: String, season: Int? = null): Boolean {
            if (final.size >= 24 || final.containsKey(c.id)) return false
            val sig = clipSignature(c)
            if (!usedSigs.add(sig)) return false
            final[c.id] = c.copy(title = label, season = season)
            return true
        }

        // Dublado pt-BR primeiro; sem dublado, trailer pt-BR/original não espanhol.
        fun bestFor(list: List<TrailerClip>): List<TrailerClip> = bestLanguageClips(list)

        val rankedGeneric = bestFor(rankedRelevant(generic, aliases, year, isSeries, ::ok))
        rankedGeneric.firstOrNull()?.let { put(it, "Trailer oficial") }

        seasonClips.toSortedMap().forEach { (s, list) ->
            val sorted = bestFor(rankedRelevant(list, aliases, year, isSeries, ::ok)).take(3)
            sorted.forEachIndexed { i, c ->
                val label = if (sorted.size == 1) "Temporada $s" else "Temporada $s · ${i + 1}"
                put(c, label, s)
            }
        }

        var extras = 0
        for (c in rankedGeneric) {
            if (final.size >= 24 || extras >= 10) break
            if (final.containsKey(c.id)) continue
            extras++
            put(c, "Trailer ${extras + 1}")
        }

        return final.values.toList()
    }

    /** Publica a melhor lista disponível sem rebaixar um dublado já encontrado para fallback. */
    private fun publishTrailerList(key: String, list: List<TrailerClip>) {
        if (list.isEmpty()) return
        val cur = trailerSlot(key)
        val existing = cur.list.orEmpty()
        val ordered = dedupeClips(bestLanguageClips(list + existing))
        val selected = ordered.take(12)
        if (selected.isEmpty()) return
        val chosen = bestClipChoice(selected, cur.id)?.id ?: ""
        if (cur.id != chosen || cur.list != selected) {
            updateTrailerSlot(key) { it.copy(id = chosen, list = selected) }
        }
        trailerMissAt.remove(key)
        trailerMissTtl.remove(key)
        TrailerSources.saveList(key, selected)
        prefetchTrailerStreams(selected)
    }

    private fun applyTrailerOutcome(key: String, list: List<TrailerClip>?, fast: Boolean) {
        val fullDone = trailerListCache[key]
        if (fullDone != null && fullDone.isNotEmpty()) {
            publishTrailerList(key, fullDone)
            return
        }
        if (list == null) {
            if (fast) markFastMiss(key) else markTrailerMiss(key, trailerTransientRetryMs)
            return
        }
        if (list.isNotEmpty()) {
            publishTrailerList(key, list)
        } else if (!fast) {
            markTrailerMiss(key)
        } else {
            markFastMiss(key)
        }
    }

    private suspend fun awaitTrailerJob(job: TrailerJob): List<TrailerClip>? =
        try {
            job.result.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    /**
     * Pega a busca em andamento do título ou inicia uma única busca compartilhada.
     * O job vive no viewModelScope: fechar a tela não cancela a busca que o feed
     * ou outra tela também aguarda, e nenhum chamador desiste com timeout fixo.
     */
    private fun acquireTrailerJob(m: Meta, fast: Boolean): TrailerJob {
        val key = trailerKey(m)
        synchronized(trailerJobLock) {
            trailerJobs[key]?.let { return it }
            val token = ++trailerJobSeq
            val result = CompletableDeferred<List<TrailerClip>?>()
            val job = TrailerJob(token, full = !fast, result)
            trailerJobs[key] = job
            val launched = viewModelScope.launch(safeHandler, start = CoroutineStart.LAZY) {
                var out: List<TrailerClip>? = null
                try {
                    out = quickTrailerList(m, fast)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    out = null
                } finally {
                    synchronized(trailerJobLock) {
                        if (trailerJobs[key]?.id == token) trailerJobs.remove(key)
                    }
                    if (!result.isCompleted) result.complete(out)
                }
            }
            job.job = launched
            launched.start()
            return job
        }
    }

    /** Busca completa: tenta achar um dublado/pt-BR antes de aceitar o fallback original. */
    private suspend fun fullTrailerSearch(m: Meta) {
        val key = trailerKey(m)
        var attempts = 0
        while (attempts < 3) {
            attempts++
            val job = acquireTrailerJob(m, fast = false)
            val list = awaitTrailerJob(job)
            applyTrailerOutcome(key, list, fast = !job.full)
            if (job.full) {
                if (list != null) trailerFullAttempted.add(key)
                return
            }
            // Veio de uma rodada curta iniciada pelo feed: se ela já achou um
            // dublado ótimo; senão assume agora a rodada completa.
            if (list != null && list.firstOrNull()?.let { isDubbed(it) } == true) {
                trailerFullAttempted.add(key)
                return
            }
        }
    }

    /** Em segundo plano, sobe um fallback para dublado/pt-BR se a busca completa achar um. */
    private fun upgradeTrailerIfNeeded(m: Meta) {
        val key = trailerKey(m)
        if (trailerFullAttempted.contains(key) || trailerUpgrading.contains(key)) return
        val cur = trailerClip(m) ?: return
        if (isDubbed(cur)) return
        if (!trailerUpgrading.add(key)) return
        viewModelScope.launch(safeHandler) {
            try {
                fullTrailerSearch(m)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            } finally {
                trailerUpgrading.remove(key)
            }
        }
    }

    /** Busca o trailer principal para o feed de clipes e para os detalhes. */
    suspend fun loadTrailer(m: Meta, fast: Boolean = false) {
        try {
            loadTrailerInternal(m, fast)
        } finally {
            val key = trailerKey(m)
            val slot = trailerSlot(key)
            // Qualquer saída sem estado (cancelamento, erro inesperado ou caminho
            // sem resultado) não pode deixar o título "carregando" para sempre:
            // sem um job ativo, vira "sem resultado" e mostra o botão de tentar.
            if (slot.id == null && slot.list == null && !hasActiveTrailerJob(key)) {
                markFastMiss(key)
            }
        }
    }

    private suspend fun loadTrailerInternal(m: Meta, fast: Boolean = false) {
        if (Artwork.isChannel(m) || m.name.isBlank()) return
        val key = trailerKey(m)
        val cachedId = trailerSlot(key).id
        // Já encontrado: não repete a busca. Se for fallback e a tela pediu a busca
        // completa, tenta subir para dublado em segundo plano sem atrasar o play.
        if (!cachedId.isNullOrEmpty()) {
            trailerClip(m)?.let { warmTrailerStream(it) }
            if (!fast) upgradeTrailerIfNeeded(m)
            return
        }
        if (cachedId != null) {
            // Sentinela de "sem resultado": falha completa respeita o TTL curto;
            // a rodada curta do feed não bloqueia a busca completa dos detalhes.
            if (trailerMissRecent(key)) return
            updateTrailerSlot(key) { it.copy(id = null, list = null) }
        }
        trailerSlot(key).list?.firstOrNull()?.let { c ->
            updateTrailerSlot(key) { it.copy(id = c.id) }
            trailerMissAt.remove(key)
            trailerMissTtl.remove(key)
            warmTrailerStream(c)
            if (!fast) upgradeTrailerIfNeeded(m)
            return
        }
        // Lista já escolhida antes (mesmo depois de fechar o app): abre na hora e
        // só resolve o endereço do vídeo, sem repetir a busca na internet.
        if (trailerListCache[key] == null) {
            val failedNow = trailerFailedIds[key]
            // A preferência guardada é JSON: ler e filtrar fora da thread principal.
            val savedState = withContext(Dispatchers.IO) {
                TrailerSources.cachedList(key)
                    ?.filter {
                        failedNow?.contains(it.id) != true && !isPromoOrAnnouncement(it) &&
                            !it.spam && !isSpanishClip(it) && TrailerPolicy.isOfficialTrailerSource(it)
                    }
                    ?.let { bestLanguageClips(it) } to TrailerSources.cachedListNeedsRefresh(key)
            }
            val saved = savedState?.first
            if (!saved.isNullOrEmpty()) {
                publishTrailerList(key, saved)
                // Stale-while-revalidate: lista antiga abre na hora e é revalidada
                // em segundo plano (sem travar o primeiro clipe nem o player).
                if (savedState?.second == true) {
                    refreshTrailerListInBackground(m)
                } else if (!fast) {
                    upgradeTrailerIfNeeded(m)
                }
                return
            }
        }
        if (!fast) {
            fullTrailerSearch(m)
            return
        }
        val job = acquireTrailerJob(m, fast = true)
        val list = awaitTrailerJob(job)
        applyTrailerOutcome(key, list, fast = !job.full)
        if (job.full && list != null) trailerFullAttempted.add(key)
    }

    /**
     * A rodada curta sem resultado só encerra o estado de carregando. Não grava
     * missAt/missTtl, então a busca completa seguinte tenta de novo na hora.
     * Nunca sobrescreve uma lista completa já publicada.
     */
    private fun hasActiveTrailerJob(key: String): Boolean =
        synchronized(trailerJobLock) { trailerJobs.containsKey(key) }

    private fun markFastMiss(key: String) {
        if (trailerListCache[key]?.isNotEmpty() == true) return
        // Uma busca mais nova (retry/detalhes) está em andamento: não grava o
        // sentinela de "sem trailer" por cima do carregamento atual.
        if (hasActiveTrailerJob(key)) return
        val cur = trailerSlot(key)
        if (cur.id.isNullOrEmpty() && cur.list.isNullOrEmpty()) {
            updateTrailerSlot(key) { it.copy(id = "", list = emptyList()) }
        }
    }

    /** Já resolve o clipe atual e os dois seguintes (em paralelo) para abrir rápido. */
    private fun prefetchTrailerStreams(list: List<TrailerClip>) {
        list.take(3).forEach { clip -> warmTrailerStream(clip) }
    }

    /**
     * Garante o endereço tocável de um clipe; se o endereço guardado está perto
     * de expirar (ou não existe), resolve/renova em segundo plano sem travar a tela.
     * [prefetchMedia] baixa também os primeiros segundos para o cache do player,
     * usado apenas nos clipes perto da tela (abertura da aba e rolagem), nunca
     * para todos os títulos do feed.
     */
    private fun warmTrailerStream(clip: TrailerClip, prefetchMedia: Boolean = false) {
        viewModelScope.launch(safeHandler) {
            // Ler SharedPreferences (endereços/expiração) é I/O: sai da thread principal.
            val cachedState = withContext(Dispatchers.IO) {
                val c = TrailerSources.cached(clip.id)
                c to (c != null && TrailerSources.needsRefresh(clip.id))
            }
            val cached = cachedState.first
            if (cached != null && !cachedState.second) {
                if (prefetchMedia) launchClipPrefetch(cached)
                return@launch
            }
            // Não fica esperando o player principal para sempre; se ele ainda
            // estiver aberto depois do limite, tenta de novo na próxima abertura.
            if (!awaitPlaybackIdle(SpeedTuning.BACKGROUND_IDLE_WAIT_MS)) return@launch
            val resolved = runCatching { TrailerSources.resolve(clip, refresh = cachedState.second) }.getOrNull()
            if (resolved != null && prefetchMedia) launchClipPrefetch(resolved)
        }
    }

    private fun launchClipPrefetch(stream: TrailerStream) {
        viewModelScope.launch(safeHandler) {
            if (!awaitPlaybackIdle(SpeedTuning.BACKGROUND_IDLE_WAIT_MS)) return@launch
            runCatching { TrailerMediaCache.prefetch(stream) }
        }
    }

    private val trailerListRefreshing = ConcurrentHashMap.newKeySet<String>()

    /** Revalida em segundo plano uma lista de trailers guardada há alguns dias. */
    private fun refreshTrailerListInBackground(m: Meta) {
        val key = trailerKey(m)
        if (!trailerListRefreshing.add(key)) return
        viewModelScope.launch(safeHandler) {
            try {
                val out = buildTrailerList(m)
                if (out.isNotEmpty()) {
                    trailerListCache[key] = bestLanguageClips(dedupeClips(out))
                    publishTrailerList(key, out)
                    prefetchTrailerStreams(out)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Mantém a lista antiga; tenta de novo na próxima abertura.
            } finally {
                trailerListRefreshing.remove(key)
            }
        }
    }

    private val warmedTrailers = ConcurrentHashMap.newKeySet<String>()

    /** Deixa os primeiros clipes prontos (trailer + endereço + primeiros segundos) antes de abrir a aba. */
    private fun warmClips(limit: Int = 3) {
        val base = clipFeed.ifEmpty { recs }
        val picks = base.filter { it.poster != null || it.background != null }.take(limit)
        // Ao abrir Clipes, se o topo veio com fallback original do feed, sobe para
        // dublado em segundo plano sem atrasar o primeiro clipe.
        picks.forEach { m -> warmTrailer(m, fast = true, upgrade = true, prefetchMedia = true) }
    }

    /**
     * Aquece os primeiros clipes do feed assim que eles são confirmados, sem
     * esperar a pessoa tocar na aba Clipes. Só uma vez por clipe/ciclo de feed.
     */
    private fun prewarmFirstClips(limit: Int = 2) {
        val picks = clipFeed.filter { it.poster != null || it.background != null }.take(limit)
        for (m in picks) {
            if (!clipPrewarmed.add(trailerKey(m))) continue
            // Só a rodada curta + primeiros segundos no cache: a busca completa
            // (dublado) fica para quando a aba Clipes abrir, sem rajada de buscas
            // enquanto o feed ainda está sendo confirmado em segundo plano.
            warmTrailer(m, fast = true, upgrade = false, prefetchMedia = true)
        }
    }

    /** Aquece os trailers dos primeiros títulos do Início, que são os mais abertos. */
    private fun warmHomeTrailers() {
        val picks = homeRows.take(2).flatMap { it.items }
            .filter { !Artwork.isChannel(it) && !ContentFilter.isGame(it.id, it.name) && it.name.isNotBlank() }
            .distinctBy { metaStateKey(it) }
            .take(4)
        picks.forEach { m -> warmTrailer(m) }
    }

    /**
     * Pré-carrega em segundo plano os clipes que estão chegando na rolagem
     * (capa atual + os dois seguintes). Usa a rodada curta: a busca completa
     * continua acontecendo só nos detalhes, sem inundar a rede durante o swipe.
     */
    fun preloadClips(items: List<Meta>) {
        // Só a rodada curta: a busca completa (dublado) fica para os detalhes e
        // para o clipe já aberto, para a rolagem não virar enxurrada de buscas.
        // A mídia dos primeiros segundos é aquecida no cache do player para os
        // clipes desta janela (atual + os três seguintes).
        items.forEach { m -> warmTrailer(m, fast = true, prefetchMedia = true) }
    }

    /** Esquenta um título no foco da TV (controle remoto) sem esperar a abertura do detalhe. */
    fun preloadClip(m: Meta) {
        warmTrailer(m, fast = true)
    }

    /** Aquece um título para o feed de clipes: procura o trailer e já resolve o stream. */
    private fun warmTrailer(
        m: Meta,
        fast: Boolean = true,
        upgrade: Boolean = false,
        prefetchMedia: Boolean = false,
    ) {
        if (Artwork.isChannel(m) || m.name.isBlank()) return
        val key = trailerKey(m)
        if (!warmedTrailers.add(key)) {
            // Já aquecido: garante só o endereço, caso o trailer já tenha chegado
            // ou o endereço guardado esteja perto de expirar. Com mídia pedida
            // (janela da aba Clipes), espera o título ficar pronto se ainda não
            // estiver e aquece os primeiros segundos no cache.
            if (!prefetchMedia) {
                trailerClip(m)?.let { c ->
                    if (upgrade && !isDubbed(c)) upgradeTrailerIfNeeded(m)
                    warmTrailerStream(c)
                }
                return
            }
            viewModelScope.launch(safeHandler) {
                runCatching { loadTrailer(m, fast = fast) }
                val c = trailerClip(m) ?: return@launch
                if (upgrade && !isDubbed(c)) upgradeTrailerIfNeeded(m)
                warmTrailerStream(c, prefetchMedia = true)
            }
            return
        }
        viewModelScope.launch(safeHandler) {
            try {
                loadTrailer(m, fast = fast)
            } catch (e: CancellationException) {
                warmedTrailers.remove(key)
                throw e
            } catch (_: Throwable) {
                warmedTrailers.remove(key)
                return@launch
            }
            val c = trailerClip(m)
            if (c == null) {
                warmedTrailers.remove(key)
            } else {
                if (upgrade && !isDubbed(c)) upgradeTrailerIfNeeded(m)
                warmTrailerStream(c, prefetchMedia = prefetchMedia)
            }
        }
    }

    /** O player recusou o clipe (fonte fora do ar ou sem permissão): passa para o próximo. */
    fun trailerFailed(m: Meta, clip: TrailerClip) {
        TrailerSources.forget(clip.id)
        val key = trailerKey(m)
        val failed = trailerFailedIds.getOrPut(key) { ConcurrentHashMap.newKeySet<String>() }
        if (failed.size < 10) failed += clip.id
        val all = trailerSlot(key).list.orEmpty()
        val rest = all.filter { it.id != clip.id && it.id !in failed }
        trailerListCache.remove(key)
        if (rest.isNotEmpty()) {
            updateTrailerSlot(key) { it.copy(id = rest.first().id, list = rest) }
            // O clipe com problema sai da vez, mas continua guardado no fim da
            // lista: uma oscilação de rede não apaga um trailer válido para sempre.
            val keep = all.filter { it.id == clip.id || it.id in failed }
            val parked = if (keep.any { it.id == clip.id }) keep else listOf(clip) + keep
            TrailerSources.saveList(key, (rest + parked).distinctBy { it.id })
        } else {
            updateTrailerSlot(key) { it.copy(id = "", list = emptyList()) }
            // Também não apaga a lista guardada: na próxima vez o clipe pode voltar.
            if (failed.size < 10) {
                viewModelScope.launch(safeHandler) { loadTrailer(m) }
            }
        }
    }

    /** Tenta buscar o trailer de novo, usado pelo botão "Tentar de novo" dos clipes. */
    fun retryTrailer(m: Meta) {
        val key = trailerKey(m)
        warmedTrailers.remove(key)
        trailerMissAt.remove(key)
        trailerMissTtl.remove(key)
        trailerFailedIds.remove(key)?.forEach { TrailerSources.reset(it) }
        trailerFullAttempted.remove(key)
        trailerUpgrading.remove(key)
        synchronized(trailerJobLock) {
            trailerJobs.remove(key)?.job?.cancel()
        }
        updateTrailerSlot(key) { TrailerSlot() }
        trailerListCache.remove(key)
        TrailerSources.removeList(key)
        viewModelScope.launch(safeHandler) { loadTrailer(m) }
    }

    // ---------------------------------------------------------------- login, perfis e persistência local

    /** Salva tudo o que mudou, localmente na hora (em fila de I/O). */
    private fun update(block: (UserData) -> UserData) {
        val u = user ?: return
        val n = block(u).copy(ts = System.currentTimeMillis())
        user = n
        persist(n)
    }

    // Gravar o perfil (histórico, lista, notas) em JSON na thread principal travava a tela
    // a cada progresso salvo. A gravação roda em segundo plano, em fila por UUID do perfil,
    // com geração para que uma gravação antiga não atropele uma mais nova, uma renomeação
    // ou a exclusão do perfil. Cada gravação é um commit atômico no arquivo de prefs.
    private val saveLock = Any()
    private val diskLock = Any()
    private val saveQueued = HashMap<String, UserData>()
    private val saveGen = HashMap<String, Long>()
    /** Última geração efetivamente gravada em disco por perfil (detecta edição ainda na fila). */
    private val persistedGen = HashMap<String, Long>()
    /** Estado local lido pelo sync ao drenar a fila; base do merge de reconciliação. */
    private val syncBaseByProfile = HashMap<String, UserData?>()
    /** Estado efetivamente gravado pelo apply do sync (delta remoto para a reconciliação). */
    private val syncAppliedByProfile = HashMap<String, UserData?>()
    private var saveRunning = false
    private val saveScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** Chave da fila de gravação: UUID estável (nunca o nome exibido). */
    private fun profileKey(name: String): String =
        users.idFor(name) ?: ("nome:" + ProfilePrefs.normalizeName(name).lowercase())

    private fun profileKey(u: UserData): String =
        u.profileId.takeIf { ProfileIdentity.isValidId(it) } ?: profileKey(u.name)

    /** Tira da fila o que estava pendente do perfil. A gravação em disco fica fora do lock. */
    private fun flushLocked(key: String, write: Boolean): UserData? {
        val pending = saveQueued.remove(key)
        saveGen[key] = (saveGen[key] ?: 0L) + 1L
        return if (write) pending else null
    }

    /** Grava já o que estava pendente do perfil antes de trocar/renomear/sair. */
    private fun flushProfile(name: String?) {
        if (name.isNullOrBlank()) return
        val key = profileKey(name)
        synchronized(diskLock) { flushKeyLocked(key) }
    }

    /** Deve ser chamado com [diskLock] adquirido. Drena a fila e grava no disco. */
    private fun flushKeyLocked(key: String) {
        val pending = synchronized(saveLock) { flushLocked(key, write = true) }
        if (pending != null && runCatching { users.save(pending) }.getOrDefault(false)) {
            synchronized(saveLock) { persistedGen[key] = saveGen[key] ?: 0L }
        }
    }

    /**
     * Drena a fila do perfil e executa [block] sob [diskLock]: o sync lê e aplica mudanças
     * sem cruzar com gravações pendentes/em andamento do app.
     */
    private fun <T> withCloudProfileWrite(profileId: String, block: () -> T): T {
        synchronized(diskLock) {
            flushKeyLocked(profileId)
            val base = runCatching { users.loadById(profileId) }.getOrNull()
            synchronized(saveLock) { syncBaseByProfile[profileId] = base }
            return try {
                block()
            } finally {
                val applied = runCatching { users.loadById(profileId) }.getOrNull()
                synchronized(saveLock) { syncAppliedByProfile[profileId] = applied }
            }
        }
    }

    /** Descarta gravações pendentes do perfil (usado ao excluir). */
    private fun cancelProfileSaves(name: String) {
        val key = profileKey(name)
        synchronized(saveLock) {
            flushLocked(key, write = false)
            persistedGen[key] = saveGen[key] ?: 0L
            syncBaseByProfile.remove(key)
            syncAppliedByProfile.remove(key)
        }
    }

    private fun persist(n: UserData) {
        val key = profileKey(n)
        // Agenda o sync incremental do perfil (debounce de 4 s no CloudManager; nada por segundo).
        cloudManager?.onLocalDataChanged(key)
        synchronized(saveLock) {
            saveQueued[key] = n
            if (saveRunning) return
            saveRunning = true
        }
        saveScope.launch {
            while (true) {
                // Retira da fila já com diskLock: não existe janela em que uma gravação
                // "em voo" fique invisível para o gate do sync (que também usa diskLock).
                synchronized(diskLock) {
                    val picked = synchronized(saveLock) {
                        val it = saveQueued.entries.iterator()
                        if (!it.hasNext()) {
                            saveRunning = false
                            return@launch
                        }
                        val e = it.next()
                        it.remove()
                        (e.key to e.value) to (saveGen[e.key] ?: 0L)
                    }
                    val next = picked.first
                    val gen = picked.second
                    // Revalida a geração para não sobrescrever algo mais novo nem um perfil excluído.
                    val current = synchronized(saveLock) { (saveGen[next.first] ?: 0L) == gen }
                    if (current && runCatching { users.save(next.second) }.getOrDefault(false)) {
                        synchronized(saveLock) { persistedGen[next.first] = gen }
                    }
                }
            }
        }
    }

    /**
     * Grava agora tudo o que está pendente (chamado ao sair para segundo plano/fechar).
     * Roda em thread própria para não segurar a thread principal; espera no máximo um
     * tempo curto para o commit terminar. Cada perfil pendente é gravado uma única vez.
     */
    fun flushPush(waitForDisk: Boolean = true) {
        val worker = Thread({
            synchronized(diskLock) {
                val pending = synchronized(saveLock) {
                    val entries = saveQueued.map { it.key to it.value }
                    saveQueued.clear()
                    entries.forEach { (k, _) -> saveGen[k] = (saveGen[k] ?: 0L) + 1L }
                    entries
                }
                for ((k, u) in pending) {
                    if (runCatching { users.save(u) }.getOrDefault(false)) {
                        synchronized(saveLock) { persistedGen[k] = saveGen[k] ?: 0L }
                    }
                }
            }
        }, "netcine-flush")
        worker.isDaemon = true
        worker.start()
        // onStop (thread principal) não pode ficar esperando E/S de disco; onCleared
        // ainda pede a espera curta para não perder a última gravação ao fechar de vez.
        if (!waitForDisk) return
        runCatching { worker.join(1500L) }
    }

    override fun onCleared() {
        runCatching { cloudManager?.release() }
        cloudManager = null
        ProfilePrefs.setSyncableChangedListener(null)
        flushPush()
        saveScope.cancel()
        runCatching { torrentDispatcher.close() }
        super.onCleared()
    }

    // ---------------------------------------------------------------- perfis (identidade por UUID)

    /** PIN necessário para entrar/editar/excluir este perfil? */
    fun profileNeedsPin(name: String): Boolean = ProfilePrefs.hasPin(name)

    /**
     * Autorização central de PIN (bloqueio de perfil, não é conta). Aplica o bloqueio
     * progressivo persistente por UUID e devolve o resultado tipado.
     */
    fun verifyProfilePin(name: String, pin: String?): PinResult {
        if (!ProfilePrefs.hasPin(name)) return PinResult.Ok
        if (pin == null) return PinResult.Wrong
        return ProfilePrefs.checkPinResult(name, pin)
    }

    fun profileUnlocked(name: String, pin: String?): Boolean = verifyProfilePin(name, pin) == PinResult.Ok

    /** Milissegundos restantes de bloqueio do PIN (0 = pode tentar). */
    fun pinLockedMs(name: String): Long = ProfilePrefs.pinLockedRemainingMs(name)

    /**
     * Autorização central da digital: só vale para perfil existente, com PIN cadastrado,
     * digital ligada e sem bloqueio progressivo pendente. O PIN continua sendo o fallback.
     */
    fun profileCanUseBiometric(name: String): Boolean {
        if (!profilesLoaded) return false
        val n = ProfilePrefs.normalizeName(name)
        if (ProfilePrefs.idFor(n) == null) return false
        if (!ProfilePrefs.hasPin(n)) return false
        if (!ProfilePrefs.biometricEnabled(n)) return false
        return ProfilePrefs.pinLockedRemainingMs(n) <= 0L
    }

    private fun pinLockedMessage(ms: Long): String {
        val sec = ((ms + 999L) / 1000L).coerceAtLeast(1L)
        return if (sec >= 60L) "Muitas tentativas. Tente novamente em ${(sec + 59L) / 60L} min."
        else "Muitas tentativas. Tente novamente em $sec s."
    }

    /** Mensagem amigável de bloqueio de PIN (para os diálogos de PIN). */
    fun pinLockedText(ms: Long): String = pinLockedMessage(ms)

    /**
     * Dados do perfil ativo (usado pelos seletores de ícone). Não expõe dados de
     * outros perfis bloqueados/não autenticados; quem chama trata null como "sem sugestões".
     */
    suspend fun userDataOf(name: String): UserData? {
        val current = user ?: return null
        if (!current.name.equals(ProfilePrefs.normalizeName(name), ignoreCase = true)) return null
        return current
    }

    /** Mais títulos de séries dos catálogos dos add-ons, para o seletor de ícones continuar rolando. */
    suspend fun moreIconTitles(skip: Int): List<Meta> {
        val list = addons
        return withContext(Dispatchers.IO) {
            val refs = runCatching { repo.homeCatalogs(list) }.getOrDefault(emptyList())
                .filter { it.catalog.type == "series" }
                .take(4)
            if (refs.isEmpty()) return@withContext emptyList()
            val parts = coroutineScope {
                refs.map { ref ->
                    async { runCatching { repo.fetchCatalog(ref, skip = skip) }.getOrDefault(emptyList()) }
                }.awaitAll()
            }
            dedupeMetas(parts.flatten())
        }
    }

    private fun requirePin(name: String, pin: String?): Boolean {
        return when (val r = verifyProfilePin(name, pin)) {
            is PinResult.Ok -> true
            is PinResult.Locked -> { toast(pinLockedMessage(r.remainingMs)); false }
            is PinResult.Wrong -> { toast("PIN incorreto."); false }
        }
    }

    // ---------------------------------------------------------------- proteção de criação de perfil

    /** O que é exigido para criar um perfil conforme PIN/controle parental dos perfis atuais. */
    fun createGuard(): ParentalPolicy.CreateGuard = ParentalPolicy.creationGuard(
        profiles.map { ProfilePrefs.hasPin(it) },
        profiles.map { ProfilePrefs.parental(it) },
    )

    /**
     * Autorização de responsável para criar perfil: aceita o PIN de qualquer perfil
     * com PIN (com bloqueio progressivo). Sem PIN configurado e com parental ativo,
     * a criação fica bloqueada até configurar um responsável.
     */
    fun verifyGuardianPin(pin: String?): PinResult = when (createGuard()) {
        ParentalPolicy.CreateGuard.Open -> PinResult.Ok
        ParentalPolicy.CreateGuard.BlockedNoGuardian -> PinResult.Wrong
        ParentalPolicy.CreateGuard.RequireGuardianPin -> {
            if (pin == null) PinResult.Wrong else ProfilePrefs.checkGuardianPin(profiles, pin)
        }
    }

    private fun requireCreateGuard(guardianPin: String?): Boolean {
        return when (createGuard()) {
            ParentalPolicy.CreateGuard.Open -> true
            ParentalPolicy.CreateGuard.BlockedNoGuardian -> {
                toast("Configure um PIN em um perfil responsável antes de adicionar perfis.")
                false
            }
            ParentalPolicy.CreateGuard.RequireGuardianPin -> when (val r = verifyGuardianPin(guardianPin)) {
                is PinResult.Ok -> true
                is PinResult.Locked -> { toast(pinLockedMessage(r.remainingMs)); false }
                is PinResult.Wrong -> { toast("PIN do responsável incorreto."); false }
            }
        }
    }

    /** Limpa caches em memória que pertenciam ao perfil anterior (troca/saída). */
    private fun clearProfileScopedCaches() {
        savedSources.clear()
    }

    /** Apaga dados locais ligados ao UUID de um perfil excluído (última fonte, quotas Smart, downloads). */
    private fun clearProfileScopedData(name: String) {
        val id = users.idFor(name) ?: return
        val prefix = ProfileIdentity.namespacedKey("lastsrc", id, "")
        val e = prefs.edit()
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach { e.remove(it) }
        e.apply()
        val legacySmart = "gb|" + ProfilePrefs.normalizeName(name).lowercase()
        smartP.edit().remove("gb|$id").remove(legacySmart).apply()
        smartGbMap.remove(id)
        smartGbMap.remove(ProfilePrefs.normalizeName(name).lowercase())
        runCatching { downloads.deleteOwnedBy(id) }
        // Escolhas manuais de áudio do perfil excluído não podem vazar para outro.
        runCatching {
            val mk = manualAudioPrefs.all.keys
            val ed = manualAudioPrefs.edit()
            mk.filter { it.startsWith("$id|") }.forEach { ed.remove(it) }
            ed.apply()
            manualAudioByTitle.keys.filter { it.startsWith("$id|") }.forEach { manualAudioByTitle.remove(it) }
        }
    }

    private fun resetProfilePlayback() {
        profileSession++
        playToken++
        playJob?.cancel()
        playJob = null
        preparing = false
        playerOpening = false
        playing = null
        curMeta = null
        curVideo = null
        cand = emptyList()
        candIdx = 0
        candPending = false
        failedStreamUrls.clear()
        playInfos.clear()
        audioState = null
        manualAudioLive = null
    }

    private fun resetProfileSearch() {
        searchJob?.cancel()
        searchJob = null
        searchSeq++
        query = ""
        results = emptyList()
        searching = false
        searched = false
        searchOpenedOnce = false
        searchLeftByBack = false
        searchFocusPending = false
    }

    private fun resetProfileContent() {
        signedOut = false
        showProfileSheet = false
        profileSheetInstant = false
        tab = 0
        page = null
        detail = null
        tabStack.clear()
        pageStack.clear()
        detailStack.clear()
        clearStreamCaches()
        clearProfileScopedCaches()
        recsJob?.cancel()
        homeFeedJob?.cancel()
        homeFeedJob = null
        clipsJob?.cancel()
        clipsDeferred = false
        clipsWanted = false
        clipsLoading = false
        recs = emptyList()
        clipFeed = emptyList()
        clipPrewarmed.clear()
        homeFeed = emptyList()
        homePicks = emptyList()
        homeFeedReady = false
        homeRows = emptyList()
        homeLoading = true
        homeHero = null
        homeLikeLoved = emptyList()
        homeSimilar = emptyList()
        recsBuiltFor = null
        recSearchSeed = emptyList()
        recsAfterPlay = false
        metaMergeJob?.cancel()
        metaMergeJob = null
        synchronized(pendingTr) { pendingTr.clear() }
        smartSkip.clear()
        smartKick?.cancel()
        downloadsOpen = false
    }

    /** Entra em um perfil já existente (usado na tela "Quem está assistindo?"). */
    fun enterProfile(name: String, pin: String? = null): Boolean {
        if (!profilesLoaded) {
            toast("Carregando perfis...")
            return false
        }
        val n = ProfilePrefs.normalizeName(name)
        val u = users.load(n) ?: run {
            toast("Não encontrei esse perfil.")
            return false
        }
        if (!requirePin(u.name, pin)) return false
        return enterProfileAuthorized(u)
    }

    /**
     * Entrada autorizada pelo prompt de digital. Revalida a política no ViewModel
     * (flag, PIN e bloqueio progressivo) em vez de confiar só na UI.
     */
    fun enterProfileWithBiometric(name: String): Boolean {
        if (!profilesLoaded) {
            toast("Carregando perfis...")
            return false
        }
        val n = ProfilePrefs.normalizeName(name)
        val u = users.load(n) ?: run {
            toast("Não encontrei esse perfil.")
            return false
        }
        if (!ProfilePrefs.hasPin(u.name) || !ProfilePrefs.biometricEnabled(u.name)) {
            toast("Digital não ativada neste perfil.")
            return false
        }
        val locked = ProfilePrefs.pinLockedRemainingMs(u.name)
        if (locked > 0L) {
            toast(pinLockedMessage(locked))
            return false
        }
        return enterProfileAuthorized(u)
    }

    private fun enterProfileAuthorized(u: UserData): Boolean {
        val changedProfile = !user?.name.equals(u.name, true)
        flushProfile(user?.name)
        resetProfilePlayback()
        resetProfileSearch()
        resetProfileContent()
        if (changedProfile) {
            // Só a memória é limpa: apagar o cache em disco de centenas de MB a cada
            // troca de perfil forçava baixar tudo de novo e travava o armazenamento.
            (getApplication<Application>() as? NetcineApp)?.clearImageMemory()
            Preload.reset()
            // PIN autorizado para migração em outro perfil não vale neste.
            cloudManager?.onActiveProfileChanged()
        }
        users.signedOut = false
        users.lastUser = u.name
        user = u
        refreshAutoPreview()
        ensureBackgroundWork()
        reload()
        consumePendingStremio()
        consumePendingClip()
        consumePendingOpenDownloads()
        refreshBackground()
        kickSmart()
        // Entrar no perfil não mexe na conta; só agenda um sync se houver conta conectada.
        cloudManager?.onForeground()
        return true
    }

    /** Troca de perfil mantendo tudo salvo no aparelho. */
    fun switchProfile(name: String, pin: String? = null): Boolean {
        val n = ProfilePrefs.normalizeName(name)
        if (user?.name.equals(n, true)) {
            if (!requirePin(n, pin)) return false
            showProfileSheet = false
            return true
        }
        return enterProfile(n, pin)
    }

    /** Troca de perfil autorizada pelo prompt de digital (mesma política de [enterProfileWithBiometric]). */
    fun switchProfileWithBiometric(name: String): Boolean {
        val n = ProfilePrefs.normalizeName(name)
        if (user?.name.equals(n, true)) {
            if (!profileCanUseBiometric(n)) {
                val locked = ProfilePrefs.pinLockedRemainingMs(n)
                if (locked > 0L) toast(pinLockedMessage(locked))
                return false
            }
            showProfileSheet = false
            return true
        }
        return enterProfileWithBiometric(n)
    }

    /**
     * Cria um perfil novo (até 5) com UUID estável. Exige autorização de responsável
     * (PIN) quando há proteção; devolve false quando inválido/repetido/sem autorização.
     */
    fun createProfile(name: String, guardianPin: String? = null): Boolean {
        if (!profilesLoaded) {
            toast("Carregando perfis...")
            return false
        }
        val n = ProfilePrefs.normalizeName(name)
        when {
            n.isEmpty() -> { toast("Digite um nome para o perfil."); return false }
            n.length > 20 -> { toast("Use um nome com até 20 letras."); return false }
            profiles.size >= 5 -> { toast("O limite é de 5 perfis neste aparelho."); return false }
            profiles.any { it.equals(n, true) } -> { toast("Já existe um perfil com esse nome."); return false }
        }
        if (!requireCreateGuard(guardianPin)) return false
        val created = users.create(n) ?: run {
            toast("Não consegui criar o perfil.")
            return false
        }
        profiles = users.knownUsers()
        cloudManager?.refreshMigrationOffer()
        return true
    }

    fun renameProfile(old: String, newName: String, pin: String? = null): Boolean {
        val from = ProfilePrefs.normalizeName(old)
        if (!requirePin(from, pin)) return false
        val n = ProfilePrefs.normalizeName(newName)
        when {
            n.isEmpty() -> { toast("Digite um nome para o perfil."); return false }
            n.length > 20 -> { toast("Use um nome com até 20 letras."); return false }
            !n.equals(from, true) && profiles.any { it.equals(n, true) } -> {
                toast("Já existe um perfil com esse nome."); return false
            }
        }
        if (n == from) return true
        val active = user?.name.equals(from, true)
        val profileId = users.idFor(from)
        flushProfile(from)
        if (!users.rename(from, n)) {
            toast("Não consegui renomear o perfil.")
            return false
        }
        profiles = users.knownUsers()
        if (active) {
            user = users.load(n)
            users.lastUser = n
            refreshAutoPreview()
        }
        if (profileId != null) cloudManager?.onLocalDataChanged(profileId)
        cloudManager?.refreshMigrationOffer()
        return true
    }

    fun deleteProfile(name: String, pin: String? = null): Boolean {
        if (profiles.size <= 1) {
            toast("É preciso ter pelo menos um perfil.")
            return false
        }
        val n = ProfilePrefs.normalizeName(name)
        if (!requirePin(n, pin)) return false
        val wasActive = user?.name.equals(n, true)
        val profileId = users.idFor(n)
        cancelProfileSaves(n)
        // Se o perfil estava vinculado a uma conta, agenda o tombstone remoto (perfil inteiro).
        if (profileId != null) cloudManager?.onLocalProfileDeleted(profileId)
        // Limpa preferências/foto/última fonte/quotas ainda com o nome→UUID válido.
        ProfilePrefs.clear(n)
        clearProfileScopedData(n)
        users.delete(n)
        profiles = users.knownUsers()
        cloudManager?.refreshMigrationOffer()
        if (wasActive) {
            val next = profiles.firstOrNull()
            if (next != null && !ProfilePrefs.hasPin(next)) {
                enterProfile(next)
            } else {
                signOut()
            }
        }
        return true
    }

    private var pendingOpenDownloads = false

    /**
     * Pedido vindo de aviso/link para abrir Downloads. Sem perfil autenticado fica
     * pendente até a escolha (e o PIN, se houver); nunca abre atrás do seletor.
     */
    fun requestOpenDownloads() {
        if (user == null) { pendingOpenDownloads = true; return }
        pendingOpenDownloads = false
        if (playing == null && !preparing && !playerOpening) openDownloads()
        else toast("Download concluído. Abra Downloads quando quiser assistir.")
    }

    private fun consumePendingOpenDownloads() {
        if (!pendingOpenDownloads) return
        if (user == null) return
        pendingOpenDownloads = false
        if (playing == null && !preparing && !playerOpening) openDownloads()
    }

    /** Sai do perfil atual e volta para a escolha de perfis (não sai da conta na nuvem). */
    fun signOut() {
        flushProfile(user?.name)
        resetProfilePlayback()
        resetProfileSearch()
        resetProfileContent()
        users.signedOut = true
        users.lastUser = null
        (getApplication<Application>() as? NetcineApp)?.clearImageMemory()
        Preload.reset()
        user = null
        autoPreview = true
        signedOut = true
        cloudManager?.onActiveProfileChanged()
        refreshBackground()
        cloudManager?.onForeground()
    }

    fun openPrefs() = openProfileSection("prefs")
    fun openAccount() = openProfileSection("conta")
    fun openHelp() = openProfileSection("ajuda")

    /**
     * Abre Configurações, Conta ou Ajuda lembrando de onde a pessoa veio:
     * do painel do perfil (voltar reabre o painel), da Minha Netcine (voltar volta
     * para a Minha Netcine) ou de outra aba (voltar volta para aquela aba).
     */
    private fun openProfileSection(p: String) {
        val fromSheet = showProfileSheet
        val fromOtherTab = tab != 3
        showProfileSheet = false
        if (fromOtherTab) tabStack.add(tab)
        tab = 3
        pageStack.clear()
        pageReturnToTab = !fromSheet && fromOtherTab
        if (!fromSheet) pageStack.add(null)
        page = p
        pageForward = true
        detail = null
    }

    /** Abre o painel do perfil já pronto, saindo de uma subpágina (ex.: "Perfis"). */
    fun showProfileMenu() {
        page = null
        pageStack.clear()
        pageReturnToTab = false
        pageForward = false
        profileSheetInstant = true
        showProfileSheet = true
    }

    /**
     * Volta uma tela dentro de Minha Netcine pelo caminho real: desfaz a última
     * subpágina aberta; quando o caminho começou no menu do perfil (Configurações,
     * Conta ou Ajuda), reabre o painel do perfil já pronto.
     */
    fun backPage() {
        pageForward = false
        if (pageStack.isNotEmpty()) {
            page = pageStack.removeAt(pageStack.size - 1)
            if (page == null && pageReturnToTab) {
                pageReturnToTab = false
                goBackTab()
            }
            return
        }
        pageReturnToTab = false
        page = when (page) {
            "prefs", "conta", "ajuda" -> {
                profileSheetInstant = true
                showProfileSheet = true
                null
            }
            else -> null
        }
    }

    // ---------------------------------------------------------------- Minha lista e histórico

    /** Título está em "Minha lista"? Compara pela identidade canônica, não pelo id cru. */
    fun inList(m: Meta): Boolean {
        val key = metaStateKey(m)
        return user?.list?.any { metaStateKey(it.toMeta()) == key || sameTitle(it.toMeta(), m) } == true
    }

    fun inList(id: String): Boolean {
        val norm = normalizeStateKey(id)
        return user?.list?.any { s ->
            s.id == id || normalizeStateKey(s.id) == norm || metaStateKey(s.toMeta()) == norm
        } == true
    }

    /** Registra que o trailer deste título foi assistido (aparece em "Trailers assistidos"). */
    fun trailerSeen(m: Meta) {
        val u = user ?: return
        val key = metaStateKey(m)
        if (u.trailers.firstOrNull()?.let { metaStateKey(it.toMeta()) == key || sameTitle(it.toMeta(), m) } == true) return
        update { x ->
            x.copy(
                trailers = (listOf(SavedTitle(m.id, m.type, m.name, m.poster, m.background, m.genres, m.releaseInfo, m.ageRating)) +
                    x.trailers.filterNot { metaStateKey(it.toMeta()) == key || sameTitle(it.toMeta(), m) }).take(20),
            )
        }
        // "Trailers vistos" também é sinal do gosto: atualiza a Home híbrida sem
        // refazer o feed de clipes nem a busca completa.
        refreshHomePersonalization(800)
    }

    fun toggleList(m: Meta) {
        val had = inList(m)
        val key = metaStateKey(m)
        update { u ->
            if (had) {
                u.copy(list = u.list.filterNot { metaStateKey(it.toMeta()) == key || sameTitle(it.toMeta(), m) })
            } else {
                u.copy(
                    list = u.list.filterNot { metaStateKey(it.toMeta()) == key || sameTitle(it.toMeta(), m) } +
                        SavedTitle(m.id, m.type, m.name, m.poster, m.background, m.genres, m.releaseInfo, m.ageRating),
                )
            }
        }
        toast(if (had) "Removido da sua lista" else "Adicionado à sua lista")
        refreshRecs(450, force = true)
    }

    fun ratingOf(m: Meta): Int = user?.ratingFor(m) ?: 0

    fun ratingOf(id: String): Int {
        val u = user ?: return 0
        val norm = normalizeStateKey(id)
        u.ratings[norm]?.let { return it }
        u.ratings[id]?.let { return it }
        val saved = (u.ratedTitles + u.list + u.trailers).firstOrNull {
            it.id == id || normalizeStateKey(it.id) == norm || metaStateKey(it.toMeta()) == norm
        }
        val meta = when (saved) {
            is SavedTitle -> saved.toMeta()
            null -> u.history.values.firstOrNull {
                it.id == id || normalizeStateKey(it.id) == norm || metaStateKey(it.toMeta()) == norm || normalizeStateKey(it.key) == norm
            }?.toMeta()
            else -> null
        } ?: return 0
        return u.ratings[metaStateKey(meta)] ?: u.ratings[normalizeStateKey(meta.id)] ?: u.ratings[id] ?: u.ratings[norm] ?: 0
    }

    /** Avalia o título: -1 não gostei, 1 gostei, 2 amei. Tocar de novo na mesma nota remove. */
    fun rate(m: Meta, value: Int) {
        val cur = ratingOf(m)
        update { u ->
            val key = metaStateKey(m)
            val related = u.ratedTitles.filter { metaStateKey(it.toMeta()) == key || sameTitle(it.toMeta(), m) }
            val oldKeys = buildSet {
                add(key)
                add(normalizeStateKey(m.id))
                related.forEach {
                    add(normalizeStateKey(it.id))
                    add(metaStateKey(it.toMeta()))
                }
                u.ratings.keys.filter { k ->
                    val saved = related.firstOrNull { it.id == k }
                    saved != null && normalizeStateKey(saved.id) == normalizeStateKey(k)
                }.forEach { add(it) }
            }
            val map = u.ratings.filterKeys { it !in oldKeys }.toMutableMap()
            if (cur != value) map[key] = value
            val saved = SavedTitle(m.id, m.type, m.name, m.poster, m.background, m.genres, m.releaseInfo, m.ageRating)
            val titles = if (cur == value) {
                u.ratedTitles.filterNot { metaStateKey(it.toMeta()) == key || sameTitle(it.toMeta(), m) }
            } else {
                u.ratedTitles.filterNot { metaStateKey(it.toMeta()) == key || sameTitle(it.toMeta(), m) } + saved
            }
            u.copy(ratings = map, ratedTitles = titles)
        }
        toast(
            when {
                cur == value -> "Avaliação removida"
                value == 2 -> "Você amou. Vamos sugerir mais títulos assim."
                value == 1 -> "Você gostou. Anotado."
                else -> "Ok, vamos sugerir menos títulos assim."
            },
        )
        refreshRecs(450, force = true)
    }

    fun entryFor(key: String): WatchEntry? {
        val u = user ?: return null
        return u.watchEntry(key) ?: u.history.values.firstOrNull { it.id == key }
    }

    /**
     * Temporada/episódio de um vídeo. Se o add-on entregar season/episode zerados numa
     * série, deriva do id do vídeo (ex.: "tt123:1:2", "tmdb:10:1:2", "...|s1|e2").
     * Devolve null quando não dá para identificar o episódio (nunca colapsa na chave do título).
     */
    private fun episodeOf(type: String, season: Int, episode: Int, videoId: String): Pair<Int, Int>? {
        if (season > 0 && episode > 0) return season to episode
        if (type != "series") return 0 to 0
        val match = Regex("""(?:^|[|:])(?:s)?(\d+)[|:](?:e)?(\d+)$""").find(videoId) ?: return null
        val s = match.groupValues[1].toIntOrNull() ?: return null
        val e = match.groupValues[2].toIntOrNull() ?: return null
        return if (s > 0 && e > 0) s to e else null
    }

    /** Registro do episódio mesmo se o título foi aberto por outro add-on (id diferente). */
    fun entryFor(v: Video, m: Meta): WatchEntry? {
        val u = user ?: return null
        u.history[v.id]?.let { return it }
        u.history.values.firstOrNull { it.videoId == v.id }?.let { return it }
        val ep = episodeOf(m.type, v.season, v.episode, v.id) ?: return null
        val key = metaStateKey(m)
        return u.history.values.filter { e ->
            (metaStateKey(e.toMeta()) == key || sameTitle(e.toMeta(), m)) &&
                e.season == ep.first && e.episode == ep.second
        }.maxByOrNull { it.t }
    }

    /** Registro de um episódio pelo id do vídeo (usado pelo painel do player). */
    fun episodeEntry(videoId: String): WatchEntry? {
        val m = curMeta
        val v = m?.videos?.firstOrNull { it.id == videoId } ?: curVideo?.takeIf { it.id == videoId }
        if (m != null && v != null) return entryFor(v, m)
        return entryFor(videoId)
    }

    /** Último registro de qualquer episódio (ou do filme) desse título, por identidade canônica. */
    fun latestFor(m: Meta): WatchEntry? {
        val u = user ?: return null
        val key = metaStateKey(m)
        return u.history.values.filter {
            it.id == m.id || metaStateKey(it.toMeta()) == key || sameTitle(it.toMeta(), m)
        }.maxByOrNull { it.t }
    }

    fun latestFor(id: String): WatchEntry? {
        val u = user ?: return null
        return u.watchEntry(id) ?: u.history.values.filter { it.id == id }.maxByOrNull { it.t }
    }

    private fun historyFor(m: Meta, video: Video?): WatchEntry? {
        val u = user ?: return null
        if (video == null) {
            return u.history[m.id]
                ?: u.history.values.filter { metaStateKey(it.toMeta()) == metaStateKey(m) || sameTitle(it.toMeta(), m) }
                    .maxByOrNull { it.t }
        }
        // Episódio: primeiro pelo id exato do vídeo; nunca casa um episódio qualquer pelo título.
        u.history[video.id]?.let { return it }
        u.history.values.firstOrNull { it.videoId == video.id }?.let { return it }
        val ep = episodeOf(m.type, video.season, video.episode, video.id) ?: return null
        val key = metaStateKey(m)
        return u.history.values.filter { e ->
            (metaStateKey(e.toMeta()) == key || sameTitle(e.toMeta(), m)) &&
                e.season == ep.first && e.episode == ep.second
        }.maxByOrNull { it.t }
    }

    private fun canonicalWatchKey(e: WatchEntry): String = metaStateKey(e.toMeta())

    fun continueList(): List<WatchEntry> {
        val u = user ?: return emptyList()
        // Agrupa pela série/título e escolhe o episódio em andamento mais recente:
        // um episódio concluído não esconde outro ainda pela metade na fileira.
        return distinctWatches(
            ContinueWatchingPolicy.select(
                entries = u.history.values,
                allows = ::allowsMeta,
                groupKey = ::canonicalWatchKey,
            ),
        )
    }

    fun historyList(): List<WatchEntry> {
        val u = user ?: return emptyList()
        return distinctWatches(
            u.history.values.groupBy { canonicalWatchKey(it) }
                .map { (_, v) -> v.maxByOrNull { it.t }!! }
                .filter { !Artwork.isLive(it.id, it.type) && allowsMeta(it.toMeta()) }
                .sortedByDescending { it.t },
        )
    }

    /** Junta títulos repetidos do histórico que entraram com ids diferentes (mais recente fica). */
    private fun distinctWatches(sorted: List<WatchEntry>): List<WatchEntry> {
        if (sorted.size <= 1) return sorted
        val out = ArrayList<WatchEntry>(sorted.size)
        for (e in sorted) {
            val m = Titles.localizeMeta(e.toMeta())
            if (out.none { sameTitle(Titles.localizeMeta(it.toMeta()), m) }) out += e
        }
        return out
    }

    /** O download pertence ao perfil atual (itens legados sem dono aparecem para o perfil autenticado)? */
    private fun ownDownload(d: DlItem): Boolean {
        val id = user?.profileId ?: return false
        return d.profileId.isBlank() || d.profileId == id
    }

    /** Títulos já baixados neste aparelho, para a página Downloads. */
    fun downloadsList(): List<DlItem> = downloads.completed().filter { ownDownload(it) && allowsMeta(it.toMeta()) }
    fun visibleDownloadItems(): List<DlItem> = downloads.items().filter { ownDownload(it) && allowsMeta(it.toMeta()) }

    /** Itens de download observáveis pela tela: baixando, baixados e falhos do perfil atual. */
    fun downloadItems(): List<DlItem> = downloads.items().filter { ownDownload(it) }

    /** Downloads em andamento de qualquer perfil: o serviço não pode parar ao trocar/sair de perfil. */
    fun activeDownloads(): List<DlItem> = downloads.items().filter { it.status == "downloading" }

    /** Texto da notificação de download sem expor o título de outro perfil. */
    fun downloadNotificationText(active: List<DlItem>): String = when {
        active.isEmpty() -> "Baixando…"
        active.size == 1 && ownDownload(active[0]) -> "Baixando ${title(active[0].name, active[0].id)}"
        active.size == 1 -> "Baixando 1 título"
        else -> "Baixando ${active.size} títulos"
    }

    /** Bytes já no aparelho para um download (pronto ou parcial). */
    fun dlBytes(key: String): Long = downloads.sizeBytes(key)

    fun deleteDownloads(keys: List<String>) {
        val allowed = keys.filter { k -> downloads.items().any { it.key == k && ownDownload(it) } }
        allowed.forEach { downloads.delete(it) }
        if (allowed.isNotEmpty()) toast(if (allowed.size > 1) "Downloads removidos" else "Download removido")
    }

    fun deleteDownload(key: String) {
        if (downloads.items().none { it.key == key && ownDownload(it) }) return
        downloads.delete(key)
        toast("Download removido")
    }

    /** Toca na hora o arquivo guardado no armazenamento interno, sem precisar de internet. */
    fun playDownloaded(item: DlItem) {
        val base = item.toMeta()
        if (!ownDownload(item) || !allowsMeta(base)) { toast(parentalBlockedMessage()); return }
        if (item.isEpisode) {
            val v = Video(
                id = item.key,
                title = item.epTitle.ifBlank { "Episódio" },
                season = item.season,
                episode = item.episode,
                released = null,
                thumbnail = item.background ?: item.poster,
            )
            playVideo(base.copy(videos = listOf(v)), v)
        } else {
            playVideo(base, null)
        }
    }

    fun removeFromHistory(m: Meta) {
        val key = metaStateKey(m)
        update { u ->
            u.copy(
                history = u.history.filterValues { e ->
                    e.id != m.id && metaStateKey(e.toMeta()) != key && !sameTitle(e.toMeta(), m)
                },
            )
        }
    }

    fun removeFromHistory(id: String) {
        val target = user?.history?.values?.firstOrNull { it.id == id }?.toMeta()
        if (target != null) {
            removeFromHistory(target)
        } else {
            update { u -> u.copy(history = u.history.filterValues { it.id != id }) }
        }
    }

    /** Episódios de temporadas de verdade. Extras/especiais (temporada 0) ficam de fora. */
    fun sortedVideos(m: Meta): List<Video> {
        val good = m.videos.filter { it.season > 0 && it.episode > 0 }
        val base = good.ifEmpty { m.videos.filter { it.season > 0 } }
        return base.sortedWith(compareBy<Video>({ it.season }, { it.episode }))
    }

    /** Nome da temporada: o que o add-on informar (ex.: "Parte 1"), ou "Temporada N". */
    fun seasonLabel(m: Meta, season: Int): String {
        if (season <= 0) return ""
        val named = sortedVideos(m).firstOrNull { it.season == season && !it.seasonName.isNullOrBlank() }?.seasonName
        return named ?: "Temporada $season"
    }

    fun seasonsOf(m: Meta): List<Int> =
        sortedVideos(m).map { it.season }.distinct()

    fun target(m: Meta): ResumeTarget {
        if (m.type != "series" || m.videos.isEmpty()) {
            val e = historyFor(m, null)
            return ResumeTarget(null, e, e != null && !e.done && e.pos > 15_000, false)
        }
        val vids = sortedVideos(m)
        val last = latestFor(m) ?: return ResumeTarget(vids.firstOrNull(), null, false, false)
        val cur = vids.firstOrNull { it.id == last.key }
            ?: vids.firstOrNull { last.season > 0 && it.season == last.season && it.episode == last.episode }
            ?: return ResumeTarget(vids.firstOrNull(), null, false, false)
        if (!last.done) return ResumeTarget(cur, last, last.pos > 15_000, false)
        val idx = vids.indexOf(cur)
        val nxt = vids.getOrNull(idx + 1)
        return if (nxt != null) ResumeTarget(nxt, null, true, true) else ResumeTarget(vids.firstOrNull(), null, false, false)
    }

    // ---------------------------------------------------------------- início

    /**
     * Monta em segundo plano as fileiras exibidas na Home a partir do catálogo
     * já carregado: "Em alta" real intacto + editoriais personalizadas +
     * escolhas híbridas. Só roda quando catálogo/editorial ou gosto mudam.
     */
    private fun refreshHomePersonalization(debounceMs: Long = 0L) {
        val u = user ?: return
        homeFeedJob?.cancel()
        val editorial = canonicalRows
        val rows = homeRows
        val ranked = recs
        homeFeedJob = viewModelScope.launch(safeHandler) {
            if (debounceMs > 0) delay(debounceMs)
            val (feed, picks) = withContext(Dispatchers.Default) {
                HomeCurator.feed(editorial, rows, u) to
                    HomeCurator.picks(ranked.drop(1), editorial, u, limit = 24)
            }
            if (user?.name == u.name) {
                homeFeed = feed
                homePicks = picks
                homeFeedReady = true
            }
        }
    }

    /**
     * Monta a lista estável de recomendações a partir dos catálogos já carregados.
     * Com [force] = false só faz na primeira vez do perfil; as abas leem [recs].
     */
    private fun refreshRecs(debounceMs: Long = 0L, force: Boolean = true) {
        val u = user ?: return
        // Nada de montar recomendações/clipes enquanto o player prepara ou toca: isso
        // disputava CPU e rede com o início do vídeo. Fica para quando ele fechar.
        if (preparing || playing != null) {
            recsAfterPlay = true
            return
        }
        if (!force && recs.isNotEmpty() && recsBuiltFor == u.name) return
        recsJob?.cancel()
        recsJob = viewModelScope.launch(safeHandler) {
            if (debounceMs > 0) delay(debounceMs)
            if (preparing || playing != null) {
                recsAfterPlay = true
                return@launch
            }
            val cur = user ?: return@launch
            val seed = recSearchSeed
            val rowsNow = homeRows
            // Juntar, filtrar e remover repetidos de centenas de títulos também sai da thread principal.
            val ranked = withContext(Dispatchers.Default) {
                val pool = dedupeMetas(
                    rowsNow.flatMap { it.items }.filter { !Artwork.isChannel(it) && !ContentFilter.isGame(it.id, it.name) },
                )
                if (pool.isEmpty()) null else Recs.rank(pool, cur, extra = seed, alreadyUnique = true)
            } ?: return@launch
            recs = ranked.take(80)
            recsBuiltFor = cur.name
            warmCatalogTranslations(recs)
            refreshHomePersonalization()
            // O feed de clipes (dezenas de buscas de trailers) só é montado quando a aba
            // Clipes abre; fazê-lo a cada entrada no perfil atrasava a rede da Home.
            if (clipsWanted) refreshClipFeed(ranked, cur)
        }
    }

    /**
     * Confere o trailer principal do título para o feed: 2 = dublado pt-BR,
     * 1 = pt-BR/legendado ou original não espanhol, 0 = sem trailer válido.
     * Usa a mesma busca single-flight do feed/detalhes, sem timeout que desiste.
     */
    private suspend fun probeClip(m: Meta): Int {
        try {
            loadTrailer(m, fast = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        }
        val c = trailerClip(m) ?: return 0
        if (isPromoOrAnnouncement(c) || !TrailerPolicy.isOfficialTrailerSource(c)) return 0
        return when {
            isDubbed(c) -> 2
            languageTier(c) > 0 -> 1
            else -> 0
        }
    }

    /**
     * Curadoria do feed de clipes: famosos/lançamentos e parecidos com o que a
     * pessoa está assistindo agora. Dublado em pt-BR tem prioridade; sem dublado,
     * entra o trailer pt-BR/legendado ou original não espanhol do título certo.
     * Os trailers já guardados no aparelho entram na hora; os demais são
     * confirmados em paralelo e publicados conforme ficam prontos, para o primeiro
     * clipe começar a tocar sem esperar a fila inteira. Sem teto de 30: o feed
     * cresce conforme os candidatos são confirmados.
     */
    /** A aba Clipes abriu: monta o feed curado agora (não durante a abertura do perfil). */
    fun ensureClipFeed() {
        clipsWanted = true
        val u = user ?: return
        if (clipFeed.isNotEmpty() || clipsLoading) return
        if (recs.isNotEmpty()) {
            refreshClipFeed(recs, u)
        } else if (homeRows.isNotEmpty()) {
            refreshRecs(0, force = true)
        } else {
            reload()
        }
    }

    fun refreshClipFeed(ranked: List<Meta>, u: UserData) {
        clipsWanted = true
        clipsJob?.cancel()
        clipsDeferred = false
        val seq = ++clipSeq
        clipsLoading = true
        clipsJob = viewModelScope.launch(safeHandler) {
            try {
                val candidates = withContext(Dispatchers.Default) {
                    ClipCurator.pick(ranked, u, limit = 96)
                }
                if (candidates.isEmpty()) {
                    clipFeed = emptyList()
                    clipPrewarmed.clear()
                    return@launch
                }
            // Chaves canônicas calculadas uma vez: antes elas eram refeitas a cada
            // lote publicado, na thread principal.
            val candidateKeys = withContext(Dispatchers.Default) {
                candidates.map { metaStateKey(it) }
            }
            // Já tem trailer guardado no aparelho: confere na hora. Sem cache, testa
            // os candidatos em paralelo (mais bem colocados primeiro), publicando
            // cada clipe válido (dublado ou fallback não espanhol) em lotes, para
            // o feed crescer sem recompuser a tela a cada confirmação.
            val memFast = candidates.indices.mapNotNull { i ->
                val k = candidateKeys[i]
                val slot = trailerSlot(k)
                if (slot.id != null || slot.list?.isNotEmpty() == true) k else null
            }.toSet()
            // A leitura da preferência guardada é JSON: sai da thread principal.
            val diskFast = withContext(Dispatchers.IO) {
                candidates.indices.mapNotNull { i ->
                    val k = candidateKeys[i]
                    if (k !in memFast && TrailerSources.cachedList(k) != null) k else null
                }.toSet()
            }
            val fastKeys = memFast + diskFast
            val ordered = candidates.indices.filter { candidateKeys[it] in fastKeys } +
                candidates.indices.filter { candidateKeys[it] !in fastKeys }
            val toProbe = ordered.distinctBy { candidateKeys[it] }
            val confirmed = ConcurrentHashMap<String, Boolean>()

            val known = HashSet<String>()
            val usedNames = HashSet<String>()
            val usedIds = HashSet<String>()
            val usedSigs = HashSet<String>()
            val usedTitleKeys = HashSet<String>()
            fun rememberMeta(m: Meta) {
                known += metaStateKey(m)
                usedNames += SearchRank.norm(m.name)
                Titles.titleSearchNames(m.name).forEach { usedNames += SearchRank.norm(it) }
                trailerClip(m)?.let { c ->
                    usedIds += c.id
                    usedSigs += clipSignature(c)
                    usedTitleKeys += clipTitleKey(c)
                }
            }
            clipFeed.forEach { rememberMeta(it) }

            var lastPublishAt = 0L
            var flushJob: kotlinx.coroutines.Job? = null
            fun publish(force: Boolean = false) {
                if (seq != clipSeq) return
                val now = System.currentTimeMillis()
                // Primeiros itens entram rápido; depois agrupa para não engasgar a rolagem.
                val interval = if (clipFeed.size < 8) 150L else 400L
                if (!force && clipFeed.isNotEmpty() && now - lastPublishAt < interval) {
                    // Confirmação chegou logo depois de uma publicação: agenda o
                    // fechamento do lote em vez de esperar a fila inteira de sondagens.
                    if (flushJob?.isActive != true) {
                        val wait = (interval - (now - lastPublishAt)).coerceAtLeast(16L)
                        flushJob = launch {
                            delay(wait)
                            publish(force = true)
                        }
                    }
                    return
                }
                lastPublishAt = now
                val out = clipFeed.toMutableList()
                var added = false
                for (i in candidates.indices) {
                    val mKey = candidateKeys[i]
                    if (confirmed[mKey] != true || mKey in known) continue
                    val m = candidates[i]
                    val nameKey = SearchRank.norm(m.name)
                    if (nameKey in usedNames) continue
                    val clip = trailerClip(m) ?: continue
                    val id = clip.id
                    val sig = clipSignature(clip)
                    val titleKey = clipTitleKey(clip)
                    if (id in usedIds || sig in usedSigs || titleKey in usedTitleKeys) continue
                    known += mKey
                    usedNames += nameKey
                    Titles.titleSearchNames(m.name).forEach { usedNames += SearchRank.norm(it) }
                    usedIds += id
                    usedSigs += sig
                    usedTitleKeys += titleKey
                    out += m
                    added = true
                }
                if (added) {
                    // Só acrescenta ao fim: a página que a pessoa já está vendo nunca muda de lugar.
                    clipFeed = out
                    // Assim que os primeiros clipes existem, já deixa trailer, endereço e
                    // primeiros segundos prontos — a aba abre rápida sem esperar o toque.
                    prewarmFirstClips(2)
                }
            }
            coroutineScope {
                // Sondagem inicial mais enxuta: três títulos por vez deixam o
                // primeiro clipe (e os seguintes) prontos sem saturar a rede com
                // dezenas de buscas simultâneas; o feed continua crescendo depois.
                val sem = Semaphore(3)
                toProbe.map { idx ->
                    val m = candidates[idx]
                    val mKey = candidateKeys[idx]
                    async {
                        sem.withPermit {
                            val cls = probeClip(m)
                            if (cls > 0) {
                                confirmed[mKey] = true
                                publish()
                            }
                        }
                    }
                }.awaitAll()
            }
            publish(force = true)
            if (clipFeed.isNotEmpty()) warmCatalogTranslations(clipFeed)
            } finally {
                if (seq == clipSeq) clipsLoading = false
            }
        }
    }

    /** Botão "Tentar de novo" dos clipes: recalcula a curadoria sem recarregar os add-ons. */
    fun retryClips() {
        val u = user
        if (u == null || homeRows.isEmpty()) { reload(); return }
        clipsWanted = true
        refreshRecs(0, force = true)
    }

    fun reload() {
        homeJob?.cancel()
        if (user == null) return
        homeJob = viewModelScope.launch(safeHandler) {
            val began = System.currentTimeMillis()
            if (homeRows.isEmpty()) homeLoading = true
            // Add-ons/manifestos já guardados no aparelho valem na hora, mas a leitura
            // e o parse do JSON ficam fora da thread principal.
            val cachedAddons = withContext(Dispatchers.IO) {
                runCatching { repo.cachedAddons() }.getOrDefault(addons)
            }
            if (cachedAddons.size > 1 || addons.size <= 1) addons = cachedAddons
            // Primeiro as linhas guardadas: a tela acende preenchida, sem esqueleto cinza.
            // A junção canônica varre centenas de títulos e fica fora da thread principal.
            val cachedRaw = runCatching { repo.cachedHomeRows(addons) }.getOrDefault(emptyList())
            val editorial = if (editorialEnabled()) {
                runCatching { repo.canonicalRows() }.getOrDefault(emptyList())
            } else emptyList()
            val cachedRows = withContext(Dispatchers.Default) {
                CanonicalCatalog.mergeInto(editorial, dedupeHomeRows(cachedRaw))
            }
            if (cachedRows.isNotEmpty() && homeRows.isEmpty()) {
                homeRows = cachedRows
                homeLoading = false
                val now = System.currentTimeMillis() - began
                PerfMetrics.record("home.cache_ms", now)
                PerfMetrics.record("home.first_rows_ms", now)
                refreshHomePersonalization(0)
                refreshRecs(250, force = false)
            }
            // Confere os manifests sem segurar os catálogos: a tela já usa o que
            // está guardado no aparelho e as linhas frescas começam em paralelo.
            val manifests = async { runCatching { repo.loadAddons() }.getOrDefault(addons) }
            val cachedRefs = repo.homeCatalogs(addons)
            val earlyHome = if (cachedRefs.isNotEmpty()) launch { loadHome() } else null
            val fresh = manifests.await()
            val beforeRefs = repo.homeCatalogs(addons).map { it.addon.transportUrl to it.catalog }
            addons = fresh
            val refsChanged = repo.homeCatalogs(fresh).map { it.addon.transportUrl to it.catalog } != beforeRefs
            if (query.isNotBlank()) onQuery(query)
            if (earlyHome == null) {
                loadHome()
            } else if (refsChanged) {
                // Os catálogos que estavam tocando eram dos add-ons antigos: reinicia com os novos.
                earlyHome.cancel()
                earlyHome.join()
                loadHome()
            } else {
                earlyHome.join()
            }
        }
    }

    /** Atualiza o catálogo editorial em segundo plano sem segurar a Home. */
    private fun refreshCanonicalInBackground() {
        if (!editorialEnabled()) return
        if (canonicalRefreshJob?.isActive == true) return
        val job = viewModelScope.launch(safeHandler) {
            val started = System.currentTimeMillis()
            val refreshed = runCatching { repo.refreshCanonicalCatalog() }.getOrNull()
            if (!refreshed.isNullOrEmpty()) {
                val oldTitles = canonicalRows.map { it.title }.toSet()
                val addonPart = homeRows.filter { it.title !in oldTitles }
                canonicalRows = refreshed
                val merged = withContext(Dispatchers.Default) {
                    CanonicalCatalog.mergeInto(canonicalRows, addonPart)
                }
                homeRows = merged
                refreshHomePersonalization(0)
                PerfMetrics.record("home.canonical_refresh_ms", System.currentTimeMillis() - started)
            }
        }
        canonicalRefreshJob = job
        job.invokeOnCompletion { if (canonicalRefreshJob === job) canonicalRefreshJob = null }
    }

    private fun reloadHomeOnly() {
        homeJob?.cancel()
        homeJob = viewModelScope.launch(safeHandler) { loadHome() }
    }

    private suspend fun loadHome() {
        val began = System.currentTimeMillis()
        if (homeRows.isEmpty()) homeLoading = true
        val refs = repo.homeCatalogs(addons)
        val done = ConcurrentHashMap<Int, HomeRow>()
        // Mantém as linhas atuais até cada catálogo novo chegar.
        homeRows.forEach { row ->
            val i = refs.indexOfFirst { repo.rowTitle(it) == row.title }
            if (i >= 0) done[i] = row
        }
        // Catálogo editorial canônico: disponível na hora (arquivo em disco ou
        // embutido no APK) e mesclado no topo das fileiras dos add-ons.
        if (editorialEnabled()) {
            canonicalRows = runCatching { repo.canonicalRows() }.getOrDefault(emptyList()).ifEmpty { canonicalRows }
        } else {
            canonicalRows = emptyList()
        }
        var firstRowsRecorded = false
        val cachedState = if (homeRows.isEmpty()) {
            runCatching { repo.cachedHomeState(addons) }.getOrNull()
        } else null
        if (cachedState != null) {
            val cachedRaw = cachedState.rows
            val cachedRows = withContext(Dispatchers.Default) {
                CanonicalCatalog.mergeInto(canonicalRows, dedupeHomeRows(cachedRaw))
            }
            if (cachedRows.isNotEmpty()) {
                homeRows = cachedRows
                homeLoading = false
                PerfMetrics.record("home.cache_ms", System.currentTimeMillis() - began)
                PerfMetrics.record("home.first_rows_ms", System.currentTimeMillis() - began)
                firstRowsRecorded = true
                refreshHomePersonalization(0)
                refreshRecs(250, force = false)
                // As linhas guardadas já aparecem na hora; as antigas continuam na
                // fila de busca para serem revalidadas em segundo plano.
                cachedRaw.forEach { row ->
                    val i = refs.indexOfFirst { repo.rowTitle(it) == row.title }
                    if (i >= 0) done[i] = row
                }
            }
        }
        // Catálogo guardado há poucos minutos não precisa ser buscado de novo agora
        // (stale-while-revalidate: até 5 min fica só no cache; depois aparece na
        // hora e é renovado em segundo plano).
        val ages = cachedState?.ages
            ?: runCatching { repo.cachedCatalogAges(addons) }.getOrDefault(emptyMap())
        val skip = HashSet<Int>()
        refs.forEachIndexed { i, ref ->
            val age = ages[repo.rowTitle(ref)] ?: Long.MAX_VALUE
            if (done.containsKey(i) && age <= SpeedTuning.catalogCache.softTtlMs) skip.add(i)
        }
        var lastEmit = 0L
        val toFetch = refs.withIndex().filter { (i, _) -> i !in skip }
        // A revalidação do JSON estático roda fora do caminho crítico: a Home
        // já abriu com o cache/asset e é atualizada quando o arquivo novo chegar.
        refreshCanonicalInBackground()
        coroutineScope {
            // A Home disparava todos os catálogos de uma vez e ocupava a fila
            // compartilhada (gate(8)), atrasando detalhes e legendas pedidos pela
            // pessoa. Em lotes pequenos sobram vagas para as ações interativas.
            val homeGate = Semaphore(SpeedTuning.HOME_CATALOG_CONCURRENCY)
            toFetch.forEach { (i, ref) ->
                launch {
                    homeGate.withPermit {
                        val raw = runCatching { repo.fetchCatalog(ref) }.getOrDefault(emptyList())
                        val items = withContext(Dispatchers.Default) { dedupeMetas(raw) }
                        if (items.isNotEmpty()) {
                            warmCatalogTranslations(items)
                            done[i] = HomeRow(repo.rowTitle(ref), items)
                            // Várias linhas chegando juntas recompunham o Início a cada uma e
                            // engasgavam a rolagem: agrupa as atualizações (no máx. ~6 por segundo).
                            val now = System.currentTimeMillis()
                            if (homeRows.isEmpty() || now - lastEmit > 160) {
                                lastEmit = now
                                val snap = done.toSortedMap().values.toList()
                                homeRows = withContext(Dispatchers.Default) {
                                    CanonicalCatalog.mergeInto(canonicalRows, dedupeHomeRows(snap))
                                }
                                refreshHomePersonalization(250)
                                if (!firstRowsRecorded) {
                                    firstRowsRecorded = true
                                    PerfMetrics.record("home.first_rows_ms", System.currentTimeMillis() - began)
                                    PerfMetrics.record("home.network_first_ms", System.currentTimeMillis() - began)
                                }
                            }
                            // Assim que a primeira linha chega a tela já sai do esqueleto.
                            homeLoading = false
                        }
                    }
                }
            }
        }
        val finalSnap = done.toSortedMap().values.toList()
        val finalRows = withContext(Dispatchers.Default) {
            CanonicalCatalog.mergeInto(canonicalRows, dedupeHomeRows(finalSnap))
        }
        homeRows = finalRows.ifEmpty { homeRows }
        refreshHomePersonalization(0)
        homeLoading = false
        if (!firstRowsRecorded) PerfMetrics.record("home.first_rows_ms", System.currentTimeMillis() - began)
        PerfMetrics.record("home.ready_ms", System.currentTimeMillis() - began)
        // Mantém as capas da próxima abertura atualizadas fora da thread principal
        // (o seletor de perfis pode já ter saído de cena quando os catálogos chegam).
        if (!BuildConfig.TV && finalRows.isNotEmpty()) {
            val appCtx = getApplication<Application>()
            viewModelScope.launch(Dispatchers.IO) { updateBannerStore(appCtx, finalRows) }
        }
        // Deixa os trailers dos primeiros títulos prontos em segundo plano, para
        // abrir os detalhes já tocando em vez de esperar a busca na internet.
        viewModelScope.launch(safeHandler) {
            delay(700)
            warmHomeTrailers()
        }
        // Monta as recomendações uma vez, já com o conjunto completo de catálogos:
        // durante o uso elas só mudam por ações do usuário (consumo, busca, lista/nota).
        refreshRecs(0, force = false)
    }

    // ---------------------------------------------------------------- busca

    /** Buscas recentes ficam na memória (não são salvas): repetir uma busca responde na hora. */
    private val searchCache = object : LinkedHashMap<String, List<Meta>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Meta>>?) = size > 40
    }
    private val vocab = HashSet<String>()
    private var searchSeq = 0

    private fun learnVocab(list: List<Meta>) {
        list.forEach { m -> SearchRank.tokens(m.name).filter { it.length >= 3 }.forEach { vocab.add(it) } }
    }

    private var localPoolRows: List<HomeRow>? = null
    private var localPoolUser: UserData? = null
    private var localPoolCache: List<Meta> = emptyList()

    private fun localPool(): List<Meta> {
        val u = user
        if (localPoolCache.isNotEmpty() && localPoolRows === homeRows && localPoolUser === u) return localPoolCache
        val out = dedupeMetas(
            homeRows.flatMap { it.items } + (u?.list?.map { it.toMeta() } ?: emptyList()) +
                (u?.history?.values?.map { it.toMeta() } ?: emptyList()) + (u?.ratedTitles?.map { it.toMeta() } ?: emptyList()),
        )
        localPoolRows = homeRows
        localPoolUser = u
        localPoolCache = out
        return out
    }

    /** Guarda no perfil as buscas que deram certo: elas viram sinal de gosto nas recomendações. */
    private fun recordSearch(q: String) {
        val term = q.trim().replace(SEARCH_SPACES, " ").take(60)
        if (term.length < 2) return
        val u = user ?: return
        val seeds = results.filter { !ContentFilter.isGame(it.id, it.name) }.take(6)
        val seedChanged = seeds.map { it.id } != recSearchSeed.map { it.id }
        if (seedChanged) recSearchSeed = seeds
        val isNew = u.searches.firstOrNull()?.equals(term, ignoreCase = true) != true
        if (isNew) {
            update { x ->
                x.copy(searches = (listOf(term) + x.searches.filter { !it.equals(term, ignoreCase = true) }).take(12))
            }
        }
        if (isNew || seedChanged) refreshRecs(500, force = true)
    }

    fun onQuery(q: String) {
        query = q
        searchJob?.cancel()
        val seq = ++searchSeq
        val text = q.trim()
        if (text.isBlank()) {
            results = emptyList()
            searching = false
            searched = false
            return
        }
        val key = SearchRank.norm(text)
        // Resultado já conhecido aparece na hora, mas a busca continua em segundo plano
        // para completar o que faltou da outra vez (add-on lento não some mais da lista).
        val cached = searchCache[key].orEmpty()
        // Nenhuma etapa local pode impedir a busca nos add-ons: se algo falhar
        // aqui, a lista da rede ainda começa logo abaixo.
        val pool = runCatching { localPool() }.getOrDefault(emptyList())
        runCatching { learnVocab(pool) }
        val local = runCatching { SearchRank.local(pool, text, alreadyUnique = true) }.getOrDefault(emptyList())
        val initial = runCatching { mergeMetas(local, cached) }.getOrDefault(local + cached)
        val u = user
        results = runCatching { SearchRank.rank(initial, text, u, alreadyUnique = true) }.getOrDefault(initial)
        runCatching { warmCatalogTranslations(initial) }
        searched = initial.isNotEmpty()
        searching = true
        val sources = addons

        // 2) Os add-ons respondem aos poucos: a lista aparece e melhora a cada resposta.
        searchJob = viewModelScope.launch(safeHandler) {
            try {
                delay(170)
                // Se a pessoa parou de digitar e já há resultados, guarda a busca no perfil.
                launch {
                    delay(650)
                    if (seq == searchSeq && results.isNotEmpty()) recordSearch(text)
                }
                var acc = initial
                var received = false
                suspend fun run(t: String) {
                    try {
                        repo.searchStream(sources, t).collect { got ->
                            if (got.isNotEmpty()) received = true
                            // Juntar duplicatas e reordenar a cada resposta de add-on
                            // é custoso: sai da thread principal para a digitação e a
                            // rolagem continuarem lisas enquanto a busca se completa.
                            val active = seq == searchSeq
                            val (nextAcc, ranked) = withContext(Dispatchers.Default) {
                                val merged = mergeMetas(acc, got)
                                merged to if (active) SearchRank.rank(merged, text, u, alreadyUnique = true) else emptyList()
                            }
                            acc = nextAcc
                            learnVocab(got)
                            warmCatalogTranslations(got)
                            if (active && seq == searchSeq) {
                                results = ranked
                                searched = true
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // Um add-on problemático não pode derrubar a busca inteira.
                    }
                }
                run(text)
                if (seq != searchSeq) return@launch
                // 3) Nada bom? Tenta corrigir erro de digitação ou buscar pelas palavras principais.
                if (acc.none { SearchRank.score(it, text) >= 40.0 }) {
                    // Título em pt-BR pode estar só pelo nome original no add-on ("Duna" → "Dune").
                    Titles.titleSearchNames(text).drop(1).take(2).forEach { alias -> run(alias) }
                    if (seq != searchSeq) return@launch
                }
                if (acc.none { SearchRank.score(it, text) >= 40.0 }) {
                    val fixed = SearchRank.correct(text, vocab)
                    if (fixed != null) run(fixed)
                    else SearchRank.tokens(text).filter { it.length >= 4 }.sortedByDescending { it.length }.take(2).forEach { run(it) }
                }
                if (seq != searchSeq) return@launch
                // 4) Se nada chegou (ou só veio resultado fraco), tenta uma vez sem acento.
                val plain = key
                if ((!received || acc.none { SearchRank.score(it, text) >= 40.0 }) && plain.isNotEmpty() && plain != text.lowercase()) {
                    run(plain)
                }
                if (seq != searchSeq) return@launch
                val final = withContext(Dispatchers.Default) {
                    SearchRank.rank(acc, text, u, alreadyUnique = true)
                }
                if (seq != searchSeq) return@launch
                results = final
                searched = true
                if (final.isNotEmpty()) {
                    searchCache[key] = final
                    recordSearch(text)
                }
            } finally {
                if (seq == searchSeq) searching = false
            }
        }
    }

    // ---------------------------------------------------------------- add-ons

    private var pendingStremioLink: String? = null

    /** Link stremio:// vindo de fora: mostra a confirmação só depois que a pessoa escolhe um perfil. */
    fun openStremioLink(url: String) {
        if (url.isBlank()) return
        if (user == null) { pendingStremioLink = url; return }
        pendingStremioLink = null
        selectTab(3)
        openPage("addons")
        requestAddonInstall(url, external = true)
    }

    /**
     * Pede confirmação antes de instalar. Links externos (`stremio://`, página
     * aberta no navegador) e URLs coladas passam por aqui: o usuário vê o host
     * de origem e decide, em vez de o add-on entrar sozinho.
     */
    fun requestAddonInstall(url: String, external: Boolean = false) {
        if (installBusy) return
        val normalized = try {
            val n = AddonApi.normalizeUrl(url)
            AddonUrlPolicy.validateHttpUrl(n)
            n
        } catch (e: Exception) {
            toast(e.message?.takeIf { it.isNotBlank() } ?: "Endereço de add-on inválido.")
            return
        }
        val host = AddonUrlPolicy.hostOf(normalized) ?: run {
            toast("Endereço de add-on inválido.")
            return
        }
        pendingInstall = PendingAddonInstall(normalized, host, external)
        installMessage = null
    }

    fun confirmPendingInstall() {
        val pending = pendingInstall ?: return
        pendingInstall = null
        installAddon(pending.url)
    }

    fun cancelPendingInstall() {
        pendingInstall = null
    }

    fun confirmPendingImport() {
        val urls = pendingImport ?: return
        if (installBusy) return
        pendingImport = null
        installBusy = true
        viewModelScope.launch(safeHandler) { doImport(urls) }
    }

    fun cancelPendingImport() {
        pendingImport = null
    }

    private fun consumePendingStremio() {
        val link = pendingStremioLink ?: return
        if (user == null) return
        pendingStremioLink = null
        openStremioLink(link)
    }

    // ------------------------------------------------- links de momento (recorte)

    private var pendingClipLink: ClipLink? = null

    /** Faixa do recorte em reprodução; sobrevive à troca de fonte e é limpa ao sair. */
    private var activeClip: Pair<Long, Long>? = null

    /**
     * Link de momento veio de fora: abre o título na faixa compartilhada.
     * Sem perfil escolhido, espera a escolha (como o link stremio://).
     */
    fun openClipLink(url: String) {
        val link = ClipLink.parse(url) ?: return
        if (user == null) { pendingClipLink = link; return }
        pendingClipLink = null
        playClipLink(link)
    }

    private fun consumePendingClip() {
        val link = pendingClipLink ?: return
        if (user == null) return
        pendingClipLink = null
        playClipLink(link)
    }

    /**
     * Resolve o título com os add-ons instalados, encontra o episódio pelo id (ou
     * temporada/episódio do link) e toca só o trecho salvo. Se o add-on não tiver
     * o vídeo exato, usa o id do link para ainda procurar as fontes.
     */
    private fun playClipLink(link: ClipLink) {
        deferClipsForPlayback()
        playJob?.cancel()
        playToken++
        playJob = viewModelScope.launch(safeHandler) {
            preparing = true
            try {
                val base = runCatching { repo.meta(addons, link.type, link.id) }.getOrNull()
                val fetched = base ?: runCatching { repo.fallbackMeta(addons, link.type, link.id, link.title) }.getOrNull()
                val m = fetched ?: Meta(
                    id = link.id, type = link.type,
                    name = link.title.ifBlank { link.id },
                )
                val video = if (m.type != "series") null else {
                    val vids = sortedVideos(m)
                    vids.firstOrNull { it.id == link.videoId }
                        ?: vids.firstOrNull { link.season > 0 && it.season == link.season && it.episode == link.episode }
                        ?: Video(
                            id = link.videoId.ifBlank { link.id },
                            title = link.title,
                            season = link.season,
                            episode = link.episode,
                            released = null,
                            thumbnail = null,
                        )
                }
                if (detail?.seed?.id != m.id) openDetail(m)
                val start = link.startMs.coerceAtLeast(0L)
                val end = link.endMs.coerceAtLeast(start + 1L)
                activeClip = start to end
                startPlayback(m, video, 0, clipStartMs = start, clipEndMs = end)
            } catch (e: CancellationException) {
                activeClip = null
                throw e
            } catch (e: Exception) {
                activeClip = null
                preparing = false
                toast("Não consegui abrir este momento. ${e.message ?: "Tente novamente."}")
                onPlaybackIdle()
            }
        }
    }

    fun installAddon(url: String) {
        if (installBusy) return
        installBusy = true
        viewModelScope.launch(safeHandler) { doInstall(url) }
    }

    private suspend fun doInstall(url: String): Addon? {
        installBusy = true
        installMessage = null
        return try {
            val a = repo.install(url)
            addons = addons.filter { it.transportUrl != a.transportUrl } + a
            installMessage = "“${a.name}” instalado."
            clearStreamCaches()
            reloadHomeOnly()
            a
        } catch (e: Exception) {
            installMessage = "Não consegui instalar: ${friendlyError(e)}"
            null
        } finally {
            installBusy = false
        }
    }

    /** Importa um arquivo baixado no navegador (.json, .txt ou página salva do add-on). */
    fun importAddonFile(uri: Uri) {
        if (installBusy) return
        installBusy = true
        viewModelScope.launch(safeHandler) {
            installMessage = "Lendo o arquivo…"
            val text = withContext(Dispatchers.IO) { readImportFile(uri) }
            if (text.isNullOrBlank()) {
                installBusy = false
                installMessage = "Não consegui ler o arquivo. Escolha um .json, .txt ou a página do add-on salva no navegador."
                return@launch
            }
            prepareImport(text)
        }
    }

    private fun readImportFile(uri: Uri): String? = try {
        getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
            val sb = StringBuilder()
            val buf = CharArray(8192)
            var total = 0
            input.bufferedReader().use { reader ->
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > 2_000_000) break
                    sb.append(buf, 0, n)
                }
            }
            sb.toString().trimStart('\uFEFF')
        }
    } catch (e: Exception) {
        null
    }

    private fun prepareImport(text: String) {
        val urls = AddonImporter.extract(text)
        if (urls.isEmpty()) {
            installBusy = false
            installMessage = "Não achei um link de add-on nesse arquivo. Baixe o arquivo de instalação no site do add-on ou cole a URL do manifest.json."
            return
        }
        // Nada é instalado sem confirmação: o arquivo pode conter vários links.
        installBusy = false
        installMessage = null
        pendingImport = urls
    }

    private suspend fun doImport(urls: List<String>) {
        installMessage = "Importando ${urls.size} link(s)…"
        var ok = 0
        var fail = 0
        var firstError = ""
        for (url in urls) {
            try {
                val a = repo.install(url)
                addons = addons.filter { it.transportUrl != a.transportUrl } + a
                ok++
            } catch (e: Exception) {
                fail++
                if (firstError.isEmpty()) firstError = friendlyError(e)
            }
        }
        clearStreamCaches()
        addons = repo.loadAddons()
        reloadHomeOnly()
        installBusy = false
        installMessage = when {
            ok > 0 && fail == 0 -> "$ok add-on(s) importado(s)."
            ok > 0 -> "$ok importado(s); $fail com problema. Primeiro: $firstError"
            urls.size == 1 -> "Não consegui instalar: $firstError"
            else -> "Nenhum dos ${urls.size} links funcionou. Primeiro: $firstError"
        }
    }

    private fun friendlyError(e: Exception): String {
        val m = e.message?.trim().orEmpty()
        return when {
            m.startsWith("HTTP 401") -> "o add-on pede login ou configuração (HTTP 401)."
            m.startsWith("HTTP 403") -> "o add-on bloqueou o acesso (HTTP 403)."
            m.startsWith("HTTP 404") -> "o endereço não existe (HTTP 404). Confira se é o manifest.json."
            m.contains("timeout", true) || m.contains("timed out", true) -> "o add-on demorou demais para responder."
            m.contains("Unable to resolve host", true) || m.contains("Failed to connect", true) -> "sem conexão com o add-on."
            m.isBlank() -> "erro desconhecido"
            else -> m
        }
    }

    fun retryAddon(a: Addon) = requestAddonInstall(a.transportUrl)

    /** Abre o site do add-on para configurar (quando ele exige configuração antes de fornecer vídeo). */
    fun openAddonSite(a: Addon) {
        val site = runCatching {
            val u = java.net.URI(a.baseUrl)
            val port = if (u.port > 0) ":${u.port}" else ""
            "${u.scheme}://${u.host}$port"
        }.getOrDefault(a.baseUrl)
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(site)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { getApplication<Application>().startActivity(open) }
            .onFailure { toast("Não encontrei um navegador para abrir o site do add-on.") }
    }

    fun loadDirectory(force: Boolean = false) {
        if (directoryLoading || directoryJob?.isActive == true || (directory.isNotEmpty() && !force)) return
        directoryLoading = true
        directoryJob = viewModelScope.launch(safeHandler) {
            directoryError = null
            try {
                directory = repo.directory()
            } catch (e: Exception) {
                directoryError = "Não consegui carregar o catálogo de add-ons (${e.message ?: "sem conexão"})."
            } finally {
                directoryLoading = false
            }
        }
    }

    fun removeAddon(a: Addon) {
        if (a.builtin) return
        repo.remove(a.transportUrl)
        addons = addons.filter { it.transportUrl != a.transportUrl }
        installMessage = "“${a.name}” removido."
        clearStreamCaches()
        reloadHomeOnly()
    }

    // ---------------------------------------------------------------- detalhes

    /** Resultado de um deferred já concluído (ou cancelado) sem derrubar quem chamou. */
    private suspend fun <T> Deferred<T>.awaitOrNull(): T? =
        try {
            await()
        } catch (e: CancellationException) {
            if (!isCancelled) throw e
            null
        } catch (_: Throwable) {
            null
        }

    /** Completa os dados básicos de [got] com a capa/sinopse que já tínhamos em [seed]. */
    private fun withSeedMeta(seed: Meta, got: Meta): Meta = got.copy(
        poster = got.poster ?: seed.poster,
        background = got.background ?: seed.background,
        logo = got.logo ?: seed.logo,
        description = got.description ?: seed.description,
        releaseInfo = got.releaseInfo ?: seed.releaseInfo,
        rating = got.rating ?: seed.rating,
        runtime = got.runtime ?: seed.runtime,
        genres = got.genres.ifEmpty { seed.genres },
        videos = got.videos.ifEmpty { seed.videos },
        cast = got.cast.ifEmpty { seed.cast },
        creators = got.creators.ifEmpty { seed.creators },
        director = got.director ?: seed.director,
        ageRating = got.ageRating ?: seed.ageRating,
        posterShape = got.posterShape ?: seed.posterShape,
        originalLanguage = got.originalLanguage ?: seed.originalLanguage,
    )

    /** Aplica metadados completos que chegaram depois do início, se o título ainda é o mesmo. */
    private fun applyMetaUpdate(seed: Meta, incoming: Meta) {
        val mergedSeed = withSeedMeta(seed, incoming)
        detail?.takeIf { it.seed.id == seed.id }?.let { d ->
            val upd = combineMeta(d.meta ?: seed, mergedSeed)
            d.meta = upd
            d.loading = false
            enrichEpisodeRuntimes(d, upd)
            warmTranslations(upd)
            enrichCredits(d, upd)
        }
        curMeta?.takeIf { it.id == seed.id }?.let { cur ->
            curMeta = combineMeta(cur, mergedSeed)
        }
    }

    /** Caminho rápido do Cinemeta pelo id IMDb: episódios aparecem antes do meta completo. */
    private suspend fun quickCinemetaMeta(m: Meta): Meta? {
        val tt = Artwork.imdbId(m.id) ?: return null
        val q = runCatching { withTimeoutOrNull(3_000) { AddonApi.cinemetaMeta(m.type, tt) } }.getOrNull() ?: return null
        return q.copy(
            poster = q.poster ?: m.poster,
            background = q.background ?: m.background,
            logo = q.logo ?: m.logo,
            description = q.description ?: m.description,
            releaseInfo = q.releaseInfo ?: m.releaseInfo,
            genres = q.genres.ifEmpty { m.genres },
            posterShape = q.posterShape ?: m.posterShape,
        )
    }

    /**
     * Aplica a duração real já baixada (em memória) a todos os episódios do
     * título aberto, sem apagar nada que o add-on tenha mandado.
     */
    private fun applyEpisodeRuntimes(d: DetailState, rts: Map<Int, Int>) {
        if (rts.isEmpty()) return
        val cur = d.meta ?: d.seed
        if (cur.type != "series" || cur.videos.isEmpty()) return
        var changed = false
        val vids = cur.videos.map { v ->
            val label = EpisodeRuntime.format(rts[EpisodeRuntime.key(v.season, v.episode)])
            if (label != null && v.runtime != label) {
                changed = true
                v.copy(runtime = label)
            } else v
        }
        if (changed) d.meta = cur.copy(videos = vids)
    }

    /** Busca uma única vez por série a duração de cada episódio e atualiza a tela quando chega. */
    private fun enrichEpisodeRuntimes(d: DetailState, m: Meta) {
        if (m.type != "series") return
        val imdb = Artwork.imdbId(m.id) ?: return
        EpisodeRuntime.memory(imdb)?.let { rts ->
            applyEpisodeRuntimes(d, rts)
            return
        }
        if (!runtimeLoading.add(imdb)) return
        viewModelScope.launch(safeHandler) {
            val rts = withTimeoutOrNull(15_000) {
                runCatching { EpisodeRuntime.load(getApplication(), imdb) }.getOrDefault(emptyMap())
            } ?: emptyMap()
            runtimeLoading.remove(imdb)
            if (rts.isNotEmpty() && detail?.seed?.id == m.id) applyEpisodeRuntimes(d, rts)
        }
    }

    /**
     * Completa elenco, direção e criadores com fontes verificadas, em segundo
     * plano, sem atrasar a abertura. Elenco/direção vêm do Cinemeta (IMDb); os
     * criadores de séries vêm da TVmaze (apenas função "Creator"), nunca de
     * writer/director improvisado. Se o add-on já trouxe tudo, não faz chamada.
     */
    private fun enrichCredits(d: DetailState, m: Meta) {
        val imdb = Artwork.imdbId(m.id) ?: return
        val needCast = m.cast.isEmpty()
        val needCreators = m.type == "series" && m.creators.isEmpty()
        val needDirector = m.type == "movie" && m.director.isNullOrBlank()
        if (!needCast && !needCreators && !needDirector) return
        val loadKey = "${m.type}:${m.id}"
        if (!creditsLoading.add(loadKey)) return
        viewModelScope.launch(safeHandler) {
            try {
                coroutineScope {
                    val seriesD = if (m.type == "series" && (needCreators || needCast)) async {
                        withTimeoutOrNull(5_000) { SeriesCredits.fetch(imdb) }
                    } else null
                    val cmD = if (needCast || needDirector) async {
                        withTimeoutOrNull(4_500) { AddonApi.cinemetaMeta(m.type, imdb) }
                    } else null
                    val series = seriesD?.await()
                    val cm = cmD?.await()
                    detail?.takeIf { it.seed.id == m.id }?.let { cur ->
                        val base = cur.meta ?: return@let
                        val cast = if (base.type == "series") {
                            (base.cast + cm?.cast.orEmpty() + series?.cast.orEmpty()).distinct()
                        } else {
                            base.cast.ifEmpty { cm?.cast.orEmpty() }
                        }
                        val creators = if (base.type == "series") {
                            base.creators.ifEmpty { series?.creators.orEmpty() }
                        } else base.creators
                        val director = if (base.type == "movie") {
                            cm?.director?.takeIf { it.isNotBlank() } ?: base.director
                        } else base.director
                        val upd = base.copy(cast = cast, creators = creators, director = director)
                        if (upd != base) cur.meta = upd
                    }
                }
            } finally {
                creditsLoading.remove(loadKey)
            }
        }
    }

    fun openDetail(m: Meta) {
        if (!allowsMeta(m)) {
            toast(parentalBlockedMessage())
            return
        }
        // Guarda exatamente a tela atual (inclusive a aba/coleção do título anterior
        // e a aba de origem) para o voltar refazer o caminho passo a passo.
        detailStack.add(DetailSnap(tab, page, detail, homeFilter, downloadsOpen))
        if (detailStack.size > 40) detailStack.removeAt(0)
        val d = DetailState(m)
        d.meta = m
        detail = d
        // Procura o trailer já no toque do cartão, em paralelo aos metadados e com a
        // rodada curta (dublado/principal): o clipe aparece sem esperar a busca completa.
        // Com a prévia automática ligada, já baixa os primeiros segundos para o cache.
        warmTrailer(m, fast = true, upgrade = true, prefetchMedia = autoPreview)
        com.lumen.app.ui.Preload.warmBackdrop(getApplication<Application>().applicationContext, m)
        warmTranslations(m)
        // Já busca elenco/direção/criadores que faltarem, em paralelo aos metadados.
        enrichCredits(d, m)
        // Guarda o título/ano para os provedores nativos (MovieBox) antes de
        // qualquer aquecimento de fontes — inclusive do episódio que vai tocar.
        repo.rememberTitle(m.type, m.id, m.name, m.releaseInfo)
        // Já começa a preparar as fontes do título (e legendas) antes mesmo de o
        // restante da tela carregar, para o "Assistir" abrir sem espera.
        if (Artwork.isLive(m.id, m.type) || m.type == "movie") {
            warmPlayback(m.type, m.id, isAdTitle(m))
        } else if (m.videos.isNotEmpty()) {
            target(m).video?.let {
                repo.rememberTitle(m.type, it.id, m.name, m.releaseInfo)
                warmPlayback(m.type, it.id, isAdTitle(m))
            }
        }
        // A tela de detalhes procura o trailer principal assim que aparece e só
        // depois carrega a lista completa em segundo plano, sem competir com o
        // início da reprodução.
        if (m.type == "series" && m.videos.isEmpty()) {
            viewModelScope.launch(safeHandler) {
                try {
                    val quick = quickCinemetaMeta(m) ?: return@launch
                    if (detail?.seed?.id != m.id) return@launch
                    val merged = combineMeta(d.meta ?: m, quick)
                    d.meta = merged
                    d.loading = false
                    warmTrailer(merged, fast = true, upgrade = true)
                    enrichEpisodeRuntimes(d, merged)
                    warmTranslations(merged)
                    enrichCredits(d, merged)
                    // Já prepara fontes e legendas do episódio que vai continuar.
                    repo.rememberTitle(merged.type, merged.id, merged.name, merged.releaseInfo)
                    target(merged).video?.let { v ->
                        repo.rememberTitle(merged.type, v.id, merged.name, merged.releaseInfo)
                        warmPlayback(merged.type, v.id, isAdTitle(merged))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // O caminho principal abaixo ainda completa os dados.
                }
            }
        }
        viewModelScope.launch(safeHandler) {
            try {
                // Aquece as fontes já ao abrir: canal ao vivo e filme usam o próprio id;
                // séries que já vieram com episódios aquecem o que vai continuar.
                val seeded = if (Artwork.isLive(m.id, m.type) || m.type == "movie") m.id else null
                if (seeded == null && m.videos.isNotEmpty()) {
                    target(m).video?.let {
                        repo.rememberTitle(m.type, it.id, m.name, m.releaseInfo)
                        warmPlayback(m.type, it.id, isAdTitle(m))
                    }
                }
                // Um add-on lento ou fora do ar não pode deixar o esqueleto preso para sempre.
                val full = withTimeoutOrNull(12_000) {
                    runCatching { repo.meta(addons, m.type, m.id) }.getOrNull()
                }
                if (detail?.seed?.id != m.id) return@launch
                val shown = if (full != null) withSeedMeta(m, full) else m
                val prev = d.meta
                val mergedShown = if (prev != null && prev !== m && prev !== shown) combineMeta(prev, shown) else shown
                d.meta = mergedShown
                d.loading = false
                warmTrailer(mergedShown, fast = true, upgrade = true)
                enrichEpisodeRuntimes(d, mergedShown)
                if (mergedShown !== m) warmTranslations(mergedShown)
                enrichCredits(d, mergedShown)
                // Algumas fontes abrem sem sinopse ou com episódios sem resumo. Nesse caso
                // procura o mesmo título em outra fonte (pelo nome) e completa os dados.
                val needsFill = full != null && (
                    mergedShown.description.isNullOrBlank() ||
                        (mergedShown.type == "series" && mergedShown.videos.any { it.overview.isNullOrBlank() }) ||
                        mergedShown.cast.isEmpty() ||
                        (mergedShown.type == "movie" && mergedShown.director.isNullOrBlank())
                    )
                if (needsFill) {
                    launch {
                        try {
                            val extra = withTimeoutOrNull(9_000) {
                                runCatching { repo.fallbackMeta(addons, mergedShown.type, mergedShown.id, mergedShown.name, mergedShown) }.getOrNull()
                            }
                            val cur = d.meta
                            if (extra != null && cur != null && detail?.seed?.id == m.id) {
                                val filled = combineMeta(cur, extra)
                                d.meta = filled
                                enrichEpisodeRuntimes(d, filled)
                                warmTranslations(filled)
                                enrichCredits(d, filled)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                        }
                    }
                }
                // Já aquece a lista de fontes em segundo plano para o "Assistir"
                // responder rápido — inclusive no episódio que vai continuar.
                val warmId = when {
                    Artwork.isLive(mergedShown.id, mergedShown.type) -> mergedShown.id
                    mergedShown.type == "movie" -> mergedShown.id
                    else -> target(mergedShown).video?.id
                }
                if (warmId != null) {
                    repo.rememberTitle(mergedShown.type, mergedShown.id, mergedShown.name, mergedShown.releaseInfo)
                    repo.rememberTitle(mergedShown.type, warmId, mergedShown.name, mergedShown.releaseInfo)
                    warmPlayback(mergedShown.type, warmId, isAdTitle(mergedShown))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Mantém os dados já visíveis (seed/quick) e libera o carregamento.
            } finally {
                if (detail?.seed?.id == m.id) d.loading = false
            }
        }
    }

    fun closeDetail() {
        if (detail == null) return
        // Fechar os detalhes nunca deixa um carregamento pendente abrir o player depois.
        if (preparing) cancelPreparing()
        val snap = if (detailStack.isNotEmpty()) detailStack.removeAt(detailStack.size - 1) else null
        if (snap != null) {
            tab = snap.tab
            page = snap.page
            homeFilter = snap.homeFilter
            downloadsOpen = snap.downloadsOpen
            detail = snap.detail
        } else {
            detail = null
        }
    }

    private fun streamsKey(type: String, id: String) = "$type|$id"

    private fun hasSubtitleAddons(): Boolean =
        addons.any { a -> a.resources.any { it.name.equals("subtitles", ignoreCase = true) } }

    /** Existe um link direto em 4K (no idioma preferido) já pronto na lista? */
    private fun hasDirect4K(items: List<StreamItem>, wantsPt: Boolean): Boolean =
        items.any {
            autoPlayableSource(it) && !it.torrent && QualityPolicy.resolutionOf(it) >= 2160 &&
                (!wantsPt || StreamAudioPolicy.hasAudioLanguage(it, "pt"))
        }

    /**
     * Inicia (ou reaproveita) a busca das fontes em segundo plano. O primeiro lote
     * já libera o player; os add-ons mais lentos continuam chegando e ampliando a
     * lista para uma troca automática, sem repetir requisições já feitas.
     */
    private fun warmStreams(
        type: String,
        id: String,
        wantsAd: Boolean = false,
    ): CompletableDeferred<List<StreamItem>> {
        val key = streamsKey(type, id)
        // Se já existe uma busca em andamento, entra nela (mesmo que um lote parcial
        // já esteja no cache): o resultado pode melhorar quando outra fonte responder.
        val active = streamWaiters[key]
        if (active != null && !active.isCompleted) return active
        if (active != null && streamJobs[key]?.isActive == true) return active
        val wantsPt = prefersPtAudio()
        cachedStreamList(key)?.let { cached ->
            // Com áudio preferido em português, um cache sem dublagem só é
            // reaproveitado se a busca já terminou. Lote só com torrents espera:
            // o link direto tem prioridade quando existir. Um cache parcial sem
            // 4K não fecha a busca: o 4K ainda pode chegar.
            val playable = cached.filter(::autoPlayableSource)
            val adOk = wantsAd && playable.any { it.audioDescription && (!wantsPt || it.adPortuguese) }
            val fourKOk = hasDirect4K(cached, wantsPt)
            if (fourKOk || adOk || streamInfo[key]?.final == true) {
                // Stale-while-revalidate: devolve o cache na hora e renova em segundo plano.
                if (streamCacheNeedsRefresh(key)) refreshStreamsInBackground(key, type, id)
                PerfMetrics.record("stream.cache_ms", 0)
                return CompletableDeferred(cached)
            }
        }
        val began = System.currentTimeMillis()
        val deferred = CompletableDeferred<List<StreamItem>>()
        streamWaiters[key] = deferred
        var graceJob: Job? = null
        val job = viewModelScope.launch(safeHandler) {
            try {
                withTimeoutOrNull(SpeedTuning.WARM_STREAMS_TIMEOUT_MS) {
                    repo.streamsFlow(addons, type, id).collect { r ->
                        streamInfo[key] = r
                        if (r.items.isNotEmpty()) {
                            putStreamCache(key, r.items)
                            if (!deferred.isCompleted) {
                                val playable = r.items.filter(::autoPlayableSource)
                                val directAny = playable.any { !it.torrent && (!wantsPt || StreamAudioPolicy.hasAudioLanguage(it, "pt")) }
                                val directOk = playable.any {
                                    !it.torrent && (!wantsPt || StreamAudioPolicy.hasAudioLanguage(it, "pt")) && QualityPolicy.meetsPreferredFloor(it)
                                }
                                val adOk = wantsAd && playable.any { it.audioDescription && (!wantsPt || it.adPortuguese) }
                                val fourKOk = hasDirect4K(r.items, wantsPt)
                                val waitMs = StreamWaitPolicy.waitMs(
                                    playableCount = playable.size,
                                    directAny = directAny,
                                    directMeetsFloor = directOk,
                                    onlyTorrents = playable.isNotEmpty() && playable.none { !it.torrent },
                                )
                                if (fourKOk || adOk || r.final || waitMs <= 0L) {
                                    // Já existe link direto na qualidade/idioma preferidos:
                                    // não segura o player por uma fonte que talvez nem venha.
                                    graceJob?.cancel()
                                    graceJob = null
                                    PerfMetrics.record("stream.first_ms", System.currentTimeMillis() - began)
                                    deferred.complete(r.items)
                                } else if (graceJob == null) {
                                    // Sem 4K ainda (ou só torrent/qualidade baixa): espera um
                                    // instante curto por uma fonte melhor; o que já chegou
                                    // libera o player se ela não aparecer nesse intervalo.
                                    graceJob = viewModelScope.launch(safeHandler) {
                                        delay(waitMs)
                                        if (!deferred.isCompleted) {
                                            PerfMetrics.record("stream.grace_ms", System.currentTimeMillis() - began)
                                            deferred.complete(cachedStreamList(key) ?: r.items)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Um add-on com problema não impede os outros de responder.
            } finally {
                graceJob?.cancel()
                if (!deferred.isCompleted) {
                    PerfMetrics.record("stream.fallback_ms", System.currentTimeMillis() - began)
                    deferred.complete(cachedStreamList(key) ?: emptyList())
                }
            }
        }
        streamJobs[key] = job
        job.invokeOnCompletion {
            streamWaiters.remove(key, deferred)
            streamJobs.remove(key, job)
        }
        return deferred
    }

    /** Legendas também ficam em cache: evita esperar de novo na troca ou reabertura. */
    private fun warmSubs(type: String, id: String): Deferred<List<SubtitleItem>>? {
        if (!hasSubtitleAddons()) return null
        val key = streamsKey(type, id)
        cachedSubtitles(key)?.let { return CompletableDeferred(it) }
        subJobs[key]?.let { if (it.isActive) return it }
        val job = viewModelScope.async {
            val list = try {
                withTimeoutOrNull(8_000) { repo.subtitles(addons, type, id) } ?: emptyList()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            val now = System.currentTimeMillis()
            val fresh = list.filterNot { SignedUrlExpiryPolicy.isExpired(it.url, now) }
            if (fresh.isNotEmpty()) putSubCache(key, fresh)
            fresh
        }
        subJobs[key] = job
        job.invokeOnCompletion { subJobs.remove(key, job) }
        return job
    }

    /** Aquece fontes e legendas de algo que está prestes a tocar. */
    private fun warmPlayback(type: String, id: String, wantsAd: Boolean = false) {
        warmStreams(type, id, wantsAd)
        warmSubs(type, id)
    }

    private fun clearStreamCaches() {
        streamCache.clear()
        streamCacheAt.clear()
        streamInfo.clear()
        subCache.clear()
        subCacheAt.clear()
        streamWaiters.clear()
        subJobs.values.forEach { it.cancel() }
        subJobs.clear()
        streamJobs.values.forEach { it.cancel() }
        streamJobs.clear()
        streamRefreshJobs.values.forEach { it.cancel() }
        streamRefreshJobs.clear()
        // Só mantém as falhas recentes: as antigas já expiraram.
        val now = System.currentTimeMillis()
        badProviders.forEach { (k, t) -> if (now - t > badProviderTtl) badProviders.remove(k, t) }
    }

    private suspend fun cachedStreams(type: String, id: String): List<StreamItem> {
        val key = streamsKey(type, id)
        cachedStreamList(key)?.let { return it }
        val r = repo.streams(addons, type, id)
        streamInfo[key] = r
        if (r.items.isNotEmpty()) putStreamCache(key, r.items)
        return r.items
    }

    // Guarda a fonte que realmente tocou neste aparelho. Na próxima vez o vídeo
    // abre na hora, sem esperar add-on nenhum; as fontes novas chegam depois,
    // prontas para a troca automática se essa falhar.
    private val prefs = AppPrefs.open(app, "netcine")
    private val savedSources = HashSet<String>()

    /** Chave da última fonte namespaced pelo UUID do perfil autenticado (nunca global). */
    private fun lastSrcKey(key: String): String? {
        val id = user?.profileId?.takeIf { ProfileIdentity.isValidId(it) } ?: return null
        return ProfileIdentity.namespacedKey("lastsrc", id, key)
    }

    private fun lastSource(key: String): StreamItem? {
        val storeKey = lastSrcKey(key) ?: return null
        val raw = prefs.getString(storeKey, null) ?: return null
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        // Links diretos (como os do FenixFlix) expiram rápido; o ímã de torrent
        // continua válido por mais tempo. Cada tipo tem sua própria validade.
        val torrent = o.optBoolean("torrent")
        if (!RememberedSourcePolicy.isFresh(System.currentTimeMillis() - o.optLong("t"), torrent)) return null
        val url = o.optString("url")
        if (!playableUrl(url)) return null
        if (SignedUrlExpiryPolicy.isExpired(url)) return null
        val headers = HashMap<String, String>()
        o.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> headers[k] = h.optString(k) } }
        val langs = o.optJSONArray("audioLanguages")?.let { a ->
            (0 until a.length()).mapNotNull { i -> normalizeLangTag(a.optString(i)) }.distinct()
        } ?: emptyList()
        return StreamItem(
            source = o.optString("source"),
            name = o.optString("name"),
            title = o.optString("title"),
            url = url,
            quality = o.optString("quality"),
            dubbed = o.optBoolean("dubbed"),
            headers = headers,
            audioDescription = o.optBoolean("ad"),
            provider = o.optString("provider"),
            hls = o.optBoolean("hls"),
            dash = o.optBoolean("dash"),
            torrent = torrent,
            adPortuguese = o.optBoolean("adPortuguese"),
            infoHash = o.optString("infoHash"),
            torrentFileIdx = o.optInt("torrentFileIdx", -1),
            torrentFileName = o.optString("torrentFileName"),
            seeders = o.optInt("seeders", -1),
            audioLanguages = langs,
        )
    }

    private fun forgetRemembered(key: String) {
        val storeKey = lastSrcKey(key) ?: return
        if (prefs.contains(storeKey)) prefs.edit().remove(storeKey).apply()
    }

    private fun rememberSource(key: String, s: StreamItem) {
        if (s.source == "local") return
        // Torrent com poucos sementes pode ter tocado uma vez, mas reabrir nele
        // depois costuma baixar tudo de novo e travar; a próxima escolha
        // automática prefere link direto/torrent saudável.
        if (isSlowTorrent(s)) return
        val id = user?.profileId?.takeIf { ProfileIdentity.isValidId(it) } ?: return
        val storeKey = ProfileIdentity.namespacedKey("lastsrc", id, key)
        val mark = "$id|$key|${s.url}"
        if (!savedSources.add(mark)) return
        val o = JSONObject()
            .put("url", s.url)
            .put("source", s.source)
            .put("name", s.name)
            .put("title", s.title)
            .put("quality", s.quality)
            .put("dubbed", s.dubbed)
            .put("ad", s.audioDescription)
            .put("provider", s.provider)
            .put("hls", s.hls)
            .put("dash", s.dash)
            .put("torrent", s.torrent)
            .put("adPortuguese", s.adPortuguese)
            .put("infoHash", s.infoHash)
            .put("torrentFileIdx", s.torrentFileIdx)
            .put("torrentFileName", s.torrentFileName)
            .put("seeders", s.seeders)
            .put("audioLanguages", JSONArray(s.audioLanguages))
            .put("t", System.currentTimeMillis())
            .put("headers", JSONObject(s.headers as Map<*, *>))
        prefs.edit().putString(storeKey, o.toString()).apply()
    }

    /**
     * Primeiro lote de fontes: volta assim que um add-on responde e deixa os
     * demais chegando em segundo plano. É o que faz o "Assistir" abrir rápido.
     */
    private suspend fun firstStreams(m: Meta, id: String): List<StreamItem> {
        val key = streamsKey(m.type, id)
        val wantsAd = isAdTitle(m)
        val wantsPt = prefersPtAudio()
        val began = System.currentTimeMillis()
        repo.rememberTitle(m.type, id, m.name, m.releaseInfo)
        fun adReady(items: List<StreamItem>): Boolean =
            items.any { autoPlayableSource(it) && it.audioDescription }
        cachedStreamList(key)?.let { cached ->
            // A busca já terminou: o cache é a lista completa. Se passou da
            // janela curta (links de alguns add-ons expiram), devolve a lista
            // conhecida e renova em segundo plano, como no warmStreams.
            if (streamInfo[key]?.final == true) {
                if (streamCacheNeedsRefresh(key)) refreshStreamsInBackground(key, m.type, id)
                return cached
            }
            if (wantsAd) {
                if (adReady(cached)) return cached
            } else if (hasDirect4K(cached, wantsPt)) {
                // Só um cache parcial com 4K evita a nova busca: sem 4K ele pode estar
                // para chegar de outro add-on, e o 4K tem prioridade.
                return cached
            }
        }
        val pending = warmStreams(m.type, id, wantsAd)
        // Espera o primeiro add-on com link direto (o FenixFlix costuma responder
        // em ~1 s). O teto cobre o tempo limite de um add-on lento sem desistir
        // cedo demais e deixar a pessoa sem nada para assistir.
        var list = withTimeoutOrNull(SpeedTuning.FIRST_STREAMS_TIMEOUT_MS) { pending.await() } ?: cachedStreamList(key) ?: emptyList()
        if (!wantsAd) {
            // O prefetch pode ter fechado um lote parcial só com torrent enquanto
            // outros add-ons ainda respondem. Se um link direto ainda pode chegar,
            // espera um instante curto (ou até o teto quando nada tocável veio).
            val budget = StartSourcePolicy.waitBudgetMs(
                items = list,
                active = streamJobs[key]?.isActive == true,
                final = streamInfo[key]?.final == true,
                wantsAd = false,
                wantsPt = wantsPt,
            ).coerceAtMost((began + SpeedTuning.FIRST_STREAMS_TIMEOUT_MS - System.currentTimeMillis()).coerceAtLeast(0L))
            list = awaitBetterSources(key, list, wantsAd = false, wantsPt = wantsPt, budgetMs = budget)
            PerfMetrics.record("stream.play_ready_ms", System.currentTimeMillis() - began)
            return list
        }
        // Com AD ligada, sai da espera extra assim que ela chega; se os add-ons
        // de AD já responderam sem AD, só sai se houver uma fonte boa na mão
        // (nunca vazio, e esperando dublagem quando o perfil prefere português).
        fun ready(items: List<StreamItem>, info: Repository.StreamsResult?): Boolean =
            adReady(items) ||
                info?.final == true ||
                (info?.pendingAd == 0 && items.any { autoPlayableSource(it) } &&
                    (!wantsPt || items.any { autoPlayableSource(it) && it.dubbed }))
        if (ready(list, streamInfo[key])) return list
        // Com AD ligada, dá um instante para os add-ons de audiodescrição
        // (Torrentio/Magnetar) antes de cair para uma fonte sem AD. Se a espera
        // inicial consumiu o teto, ainda dá 5 s extras (até 13,5 s no total).
        val until = maxOf(began + SpeedTuning.FIRST_STREAMS_TIMEOUT_MS + 900L, System.currentTimeMillis() + 3_500L)
        while (System.currentTimeMillis() < until) {
            if (streamJobs[key]?.isActive != true) break
            delay(150)
            cachedStreamList(key)?.let { list = it }
            if (ready(list, streamInfo[key])) break
        }
        PerfMetrics.record("stream.play_ready_ms", System.currentTimeMillis() - began)
        return cachedStreamList(key) ?: list
    }

    /**
     * Continua acompanhando o cache enquanto a busca em segundo plano ainda está
     * ativa, até chegar link direto compatível, a busca terminar ou o prazo acabar.
     */
    private suspend fun awaitBetterSources(
        key: String,
        initial: List<StreamItem>,
        wantsAd: Boolean,
        wantsPt: Boolean,
        budgetMs: Long,
    ): List<StreamItem> {
        var list = initial
        if (budgetMs <= 0L) return cachedStreamList(key) ?: list
        var deadline = System.currentTimeMillis() + budgetMs
        var fullBudget = budgetMs >= SpeedTuning.FIRST_STREAMS_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline && streamJobs[key]?.isActive == true) {
            if (streamInfo[key]?.final == true) break
            if (StartSourcePolicy.hasDirectReady(list, wantsAd, wantsPt)) break
            delay(100)
            cachedStreamList(key)?.let { list = it }
            // Assim que algo tocável aparece, espera no máximo o instante curto
            // por um link direto em vez de consumir o teto inteiro.
            if (fullBudget && StartSourcePolicy.hasPlayable(list)) {
                deadline = minOf(deadline, System.currentTimeMillis() + SpeedTuning.DIRECT_SOURCE_WAIT_MS)
                fullBudget = false
            }
        }
        return cachedStreamList(key) ?: list
    }

    /** Explica com clareza por que não há vídeo, em vez de uma mensagem genérica. */
    private fun noSourceMessage(type: String, id: String, failed: StreamItem? = null): String {
        val info = streamInfo["$type|$id"]
        val wantsAd = curMeta?.let { isAdTitle(it) } == true
        val hasAdSource = info?.items?.any { autoPlayableSource(it) && it.audioDescription } == true
        // A mensagem de bloqueio por idioma só vale quando a fonte que falhou
        // tinha o idioma protegido (escolha manual > perfil) e não sobrou nenhuma
        // outra fonte com esse áudio (descontando URLs já tentadas sem sucesso).
        val protectedLang = curMeta?.let { protectedAudioLang(it) } ?: audioProfileLang()
        val protectedTag = normalizeLangTag(protectedLang) ?: protectedLang
        val protectedPrimary = primaryLangCode(protectedTag) ?: "pt"
        val remaining = info?.items.orEmpty().filter {
            autoPlayableSource(it) && playableUrl(it.url) && it.url !in failedStreamUrls
        }
        val onlyForeignRemain = failed != null &&
            StreamAudioPolicy.evidence(failed, protectedPrimary) == AudioEvidence.HAS &&
            remaining.isNotEmpty() &&
            remaining.none { StreamAudioPolicy.hasAudioLanguage(it, protectedPrimary) }
        return when {
            info == null || info.askedAddons == 0 ->
                "Nenhum add-on instalado entrega vídeo para este título. Em Minha Netcine > Add-ons, instale um que entregue links diretos."
            wantsAd && !hasAdSource && info.items.any { it.audioDescription || it.torrent } ->
                "Não encontrei nenhuma fonte com audiodescrição para este título agora. Tente de novo em instantes ou desligue a audiodescrição em Perfil › Acessibilidade para assistir na versão normal."
            onlyForeignRemain -> {
                val display = languageTagDisplay(protectedTag) ?: protectedTag
                "A fonte em $display falhou e não encontrei outra fonte com áudio em $display agora. Se quiser ouvir em outro idioma, escolha outra fonte manualmente."
            }
            info.torrents > 0 || info.items.any { !autoPlayableSource(it) } ->
                "As fontes encontradas para este título estão sem sinal suficiente agora. Tente de novo em instantes."
            info.failedAddons >= info.askedAddons ->
                "Os add-ons de vídeo não responderam agora. O servidor deles pode estar fora do ar — tente de novo em instantes ou instale outro add-on em Minha Netcine > Configurações do aplicativo > Add-ons."
            info.others > 0 ->
                "Os add-ons só devolveram avisos ou páginas externas (login, configuração ou anúncio). Instale um add-on que entregue links diretos de vídeo."
            else -> "Os add-ons instalados não têm este título. Tente instalar outro add-on de vídeo em Minha Netcine > Configurações do aplicativo > Add-ons."
        }
    }

    fun share(m: Meta) {
        val link = if (m.id.startsWith("tt")) "https://www.imdb.com/title/${m.id}/" else ""
        val text = "Estou assistindo ${m.name} no Netcine." + if (link.isNotEmpty()) "\n$link" else ""
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(send, "Compartilhar").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        getApplication<Application>().startActivity(chooser)
    }

    fun changeDlWifiOnly(value: Boolean) {
        dlWifiOnly = value
        wifiOnlyDownload = value
        appSettings.wifiOnlyDownload = value
        downloads.wifiOnly = value
        if (!value) viewModelScope.launch(safeHandler) { resumeWaiting() }
    }

    fun changeDlSaver(value: Boolean) {
        dlSaver = value
        downloads.saver = value
    }

    private fun onWifiNow(): Boolean = isOnWifi(getApplication<Application>())

    /** Downloads pedidos que ainda não começaram (buscando a fonte): mostram o anel tracejado. */
    private val dlPending = mutableStateMapOf<String, Boolean>()

    fun dlLookKey(key: String): DlLook = dlLook(downloads.stateItem(key), dlPending[key] == true)

    fun dlSeasonLook(m: Meta, season: Int): DlLook =
        dlLookOf(sortedVideos(m).filter { it.season == season }.map { dlLookKey(it.id) })

    // ---------------------------------------------------------------- Aguardando Wi-Fi

    /** Pedido feito no 4G com "somente Wi-Fi" ligado: a tela pergunta "Baixar agora" ou "OK". */
    var wifiPrompt by mutableStateOf<WifiPrompt?>(null); private set

    /** "Baixar agora": baixa mesmo com os dados móveis. */
    fun wifiPromptNow() {
        val p = wifiPrompt ?: return
        wifiPrompt = null
        if (p.season > 0) downloadSeason(p.m, p.season, force = true)
        else download(p.m, p.video, force = true)
    }

    /** "OK": fica na fila como "Aguardando" e começa sozinho quando o Wi-Fi conectar. */
    fun wifiPromptWait() {
        val p = wifiPrompt ?: return
        wifiPrompt = null
        viewModelScope.launch(safeHandler) {
            if (p.season > 0) {
                val eps = withContext(Dispatchers.IO) {
                    sortedVideos(p.m).filter { it.season == p.season }
                        .filter { downloads.localUri(it.id) == null && !downloads.isStarted(it.id) }
                }
                eps.forEach { downloads.markWaiting(it.id, p.m, it, user?.profileId.orEmpty()) }
            } else {
                downloads.markWaiting(p.video?.id ?: p.m.id, p.m, p.video, user?.profileId.orEmpty())
            }
            refreshBackground()
        }
    }

    private var networkWatching = false

    /** Observa a rede: quando o Wi-Fi volta, retoma o que estava aguardando e roda o Smart Downloads. */
    private fun watchNetwork() {
        if (networkWatching) return
        val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        networkWatching = true
        var lastWifi = false
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    viewModelScope.launch(safeHandler) { delay(1_500); onWifiBack() }
                }
                override fun onCapabilitiesChanged(network: android.net.Network, caps: NetworkCapabilities) {
                    val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    if (wifi && !lastWifi) viewModelScope.launch(safeHandler) { delay(1_500); onWifiBack() }
                    lastWifi = wifi
                }
                override fun onLost(network: android.net.Network) { lastWifi = false }
            })
        }
    }

    private suspend fun onWifiBack() {
        retryTitles()
        resumeWaiting()
        smartTick()
    }

    /** Pode retomar os itens em espera: no Wi-Fi, com "somente Wi-Fi" desligado ou por escolha "Baixar agora". */
    private fun canResumeWaiting(force: Boolean = false): Boolean =
        force || !dlWifiOnly || onWifiNow()

    /** O player está abrindo ou tocando? Downloads automáticos esperam ele terminar. */
    private fun playbackBusy(): Boolean = preparing || playing != null

    /**
     * Só continua depois que o player principal sai da frente (rede livre para o
     * vídeo). Enquanto um filme/episódio abre ou toca, nada de busca de trailer
     * em segundo plano disputando rede e processamento com ele.
     */
    private suspend fun awaitPlaybackIdle(maxWaitMs: Long = Long.MAX_VALUE): Boolean {
        if (maxWaitMs == Long.MAX_VALUE) {
            while (playbackBusy()) delay(200)
            return true
        }
        return withTimeoutOrNull(maxWaitMs.coerceAtLeast(1L)) {
            while (playbackBusy()) delay(200)
            true
        } ?: false
    }

    private suspend fun resumeWaiting(force: Boolean = false) {
        if (!canResumeWaiting(force)) return
        val owner = user?.profileId?.takeIf { it.isNotBlank() } ?: return
        val busy = playbackBusy()
        for (d in downloads.waiting()) {
            // Só retoma downloads do perfil autenticado (ou legados sem dono, que passam a ser dele).
            if (d.profileId.isNotBlank() && d.profileId != owner) continue
            if (!allowsMeta(d.toMeta())) {
                withContext(Dispatchers.IO) { downloads.fail(d.key, parentalBlockedMessage()) }
                continue
            }
            // Download pedido pelo Smart fica para depois do player; um pedido manual continua.
            if (d.smart && busy) continue
            val v = if (d.isEpisode) Video(
                id = d.key, title = d.epTitle.ifBlank { "Episódio" }, season = d.season,
                episode = d.episode, released = null, thumbnail = null,
            ) else null
            val list = runCatching { firstStreams(d.toMeta(), d.key) }.getOrDefault(emptyList())
            val ordered = downloadOrdered(d.id, list)
            val started = withContext(Dispatchers.IO) {
                downloads.start(d.key, d.toMeta(), v, ordered, force = force, smart = d.smart, profileId = owner, audioLang = downloadAudioLangFor(d.id))
            }
            if (started) keepAlive()
            else withContext(Dispatchers.IO) { downloads.fail(d.key, "Sem fonte de download agora. Baixe de novo pelo título.") }
        }
    }

    fun download(m: Meta, video: Video?, force: Boolean = false) {
        if (!allowsMeta(m)) { toast(parentalBlockedMessage()); return }
        val key = video?.id ?: m.id
        if (downloads.stateItem(key)?.status == "waiting" && !canResumeWaiting(force)) {
            toast("Este download começa quando você estiver no Wi-Fi.")
            return
        }
        viewModelScope.launch(safeHandler) {
            val busy = withContext(Dispatchers.IO) {
                downloads.localUri(key) != null || downloads.isStarted(key)
            }
            if (!force && !busy && dlWifiOnly && !onWifiNow()) {
                wifiPrompt = WifiPrompt(m, video, 0)
                return@launch
            }
            dlPending[key] = true
            try { downloadInner(m, video, key, force) } finally { dlPending.remove(key) }
        }
    }

    private suspend fun downloadInner(m: Meta, video: Video?, key: String, force: Boolean) {
        run {
            val (local, started) = withContext(Dispatchers.IO) {
                (downloads.localUri(key) != null) to downloads.isStarted(key)
            }
            if (local && !force) { toast("Já está baixado. Veja em Downloads."); return@run }
            if (started) { toast("O download já foi iniciado. Acompanhe em Downloads."); return@run }
            toast("Preparando o download…")
            val list = runCatching { firstStreams(m, key) }.getOrDefault(emptyList())
            // Com "Economizar espaço" ligado, começa pela versão mais leve da fonte.
            val ordered = downloadOrdered(m.id, list)
            val dlLang = downloadAudioLangFor(m.id)
            val dlPrimary = primaryLangCode(dlLang) ?: "pt"
            val declaredWithoutLang = ordered.isNotEmpty() &&
                ordered.all { StreamAudioPolicy.evidence(it, dlPrimary) == AudioEvidence.LACKS }
            val ok = withContext(Dispatchers.IO) { downloads.start(key, m, video, ordered, force = force, profileId = user?.profileId.orEmpty(), audioLang = dlLang) }
            if (ok) keepAlive()
            val dlDisplay = languageTagDisplay(normalizeLangTag(dlLang) ?: dlLang) ?: dlLang
            toast(
                when {
                    ok && declaredWithoutLang ->
                        "Download iniciado, mas as fontes não declaram áudio em $dlDisplay. Confira a faixa em Downloads."
                    ok -> "Download iniciado. Acompanhe em Downloads."
                    list.isEmpty() -> noSourceMessage(m.type, key)
                    else -> "Não consegui baixar este título. Esta fonte não permite download."
                },
            )
        }
    }

    /** Baixa todos os episódios da temporada, um depois do outro, e avisa o resultado no fim. */
    fun downloadSeason(m: Meta, season: Int, force: Boolean = false) {
        if (!allowsMeta(m)) { toast(parentalBlockedMessage()); return }
        val eps = if (season <= 0) emptyList() else sortedVideos(m).filter { it.season == season }
        if (eps.isEmpty()) { toast("Não achei episódios desta temporada."); return }
        if (!force && dlWifiOnly && !onWifiNow()) {
            if (eps.any { downloads.stateItem(it.id)?.status != "waiting" && !downloads.isStarted(it.id) }) {
                wifiPrompt = WifiPrompt(m, null, season)
            } else toast("Esta temporada começa quando você estiver no Wi-Fi.")
            return
        }
        viewModelScope.launch(safeHandler) {
            toast("Preparando ${eps.size} episódios…")
            val pending = withContext(Dispatchers.IO) {
                eps.filter { downloads.localUri(it.id) == null && !downloads.isStarted(it.id) }
            }
            if (pending.isEmpty()) { toast("Esta temporada já foi baixada."); return@launch }
            pending.forEach { dlPending[it.id] = true }
            try {
            // Busca as fontes de todos os episódios com um teto de consultas
            // simultâneas; cada um começa no primeiro lote de fontes, sem esperar
            // add-ons lentos, e sem sobrecarregar os servidores com dezenas de
            // pedidos ao mesmo tempo (o que fazia alguns recusarem a conexão).
            val ready = coroutineScope {
                val gate = Semaphore(4)
                pending.map { v ->
                    async {
                        v to runCatching { gate.withPermit { firstStreams(m, v.id) } }.getOrDefault(emptyList())
                    }
                }.awaitAll()
            }
            var started = 0
            var failed = 0
            val ownerId = user?.profileId.orEmpty()
            for ((v, list) in ready) {
                val ordered = downloadOrdered(m.id, list)
                val ok = withContext(Dispatchers.IO) { downloads.start(v.id, m, v, ordered, force = force, profileId = ownerId, audioLang = downloadAudioLangFor(m.id)) }
                if (ok) { started++; keepAlive() } else failed++
            }
            toast(
                when {
                    started > 0 && failed == 0 -> "Baixando $started episódios. Acompanhe em Downloads."
                    started > 0 -> "Baixando $started episódios; $failed sem fonte de download."
                    else -> noSourceMessage(m.type, eps.first().id)
                },
            )
            } finally {
                pending.forEach { dlPending.remove(it.id) }
            }
        }
    }

    // ---------------------------------------------------------------- Smart Downloads

    private val smartP = AppPrefs.open(app, "netcine_smart")

    /** "Baixe o próximo episódio": ao terminar um episódio baixado, baixa o seguinte e apaga o visto. */
    var smartNext by mutableStateOf(smartP.getBoolean("next", false)); private set

    /** "Downloads para você": baixa títulos sozinho, dentro do espaço reservado. */
    var smartForYou by mutableStateOf(smartP.getBoolean("foryou", false)); private set
    var smartUpdatedAt by mutableLongStateOf(smartP.getLong("updated", 0L)); private set
    private val smartGbMap = mutableStateMapOf<String, Float>()
    private var smartBusy = false

    /** Chave estável da quota Smart: UUID do perfil (nunca o nome exibido). */
    private fun smartQuotaKey(name: String): String? = users.idFor(name)

    /** Um perfil só tem quota Smart associada ao próprio UUID; legado por nome é migrado. */
    private fun migrateSmartQuotas() {
        val all: Map<String, Any?> = smartP.all
        val e = smartP.edit()
        var changed = false
        for (ref in users.directory.snapshot()) {
            val legacyKey = "gb|" + ProfileIdentity.nameKey(ref.name)
            val legacy = all[legacyKey] as? Float ?: continue
            val target = "gb|${ref.id}"
            if (!all.containsKey(target)) {
                e.putFloat(target, legacy)
                changed = true
            }
            e.remove(legacyKey)
            changed = true
        }
        // Quotas antigas de perfis que não existem mais (ou já excluídos) não valem para ninguém.
        for (k in all.keys) {
            if (k.startsWith("gb|") && !ProfileIdentity.isValidId(k.removePrefix("gb|"))) {
                e.remove(k)
                changed = true
            }
        }
        if (changed) e.commit()
        smartGbMap.clear()
    }

    /** Espaço (GB) reservado a um perfil. */
    fun smartGb(name: String): Float {
        val id = smartQuotaKey(name) ?: return 0f
        return smartGbMap[id] ?: smartP.getFloat("gb|$id", 0f)
    }

    /** Soma reservada por todos os perfis, em GB (0 quando o recurso está desligado). */
    fun smartAllocatedGb(): Float {
        if (!smartForYou) return 0f
        val names = (profiles + listOfNotNull(user?.name)).distinctBy { it.trim().lowercase() }
        return names.sumOf { smartGb(it).toDouble() }.toFloat()
    }

    fun smartSetGb(name: String, gb: Float) {
        val id = smartQuotaKey(name) ?: return
        val v = gb.coerceAtLeast(0f)
        smartGbMap[id] = v
        smartP.edit().putFloat("gb|$id", v).apply()
        kickSmart()
    }

    /** Quanto os outros perfis já reservaram, em GB. Lido na thread principal. */
    fun smartOthersGb(name: String): Float =
        profiles.filter { !it.equals(name, true) }.sumOf { smartGb(it).toDouble() }.toFloat()

    /** Máximo que ainda cabe descontando [othersGb] já reservado aos outros perfis. */
    fun smartMaxGbFor(othersGb: Float): Float {
        val free = freeBytes() / GB
        return (free - othersGb).coerceAtLeast(0f).let { (it * 2).toInt() / 2f }
    }

    /** Máximo que ainda cabe: espaço livre do aparelho menos o reservado aos outros perfis. */
    fun smartMaxGb(name: String): Float = smartMaxGbFor(smartOthersGb(name))

    fun freeBytes(): Long = runCatching {
        val sf = android.os.StatFs(getApplication<Application>().filesDir.absolutePath)
        sf.availableBytes + downloads.smartBytes()
    }.getOrDefault(0L)

    fun totalBytes(): Long = runCatching {
        android.os.StatFs(getApplication<Application>().filesDir.absolutePath).totalBytes
    }.getOrDefault(1L)

    fun smartSetNext(v: Boolean) {
        smartNext = v
        smartP.edit().putBoolean("next", v).apply()
        refreshBackground()
        kickSmart()
    }

    fun smartSetForYou(v: Boolean) {
        val name = user?.name
        smartForYou = v
        smartP.edit().putBoolean("foryou", v).apply()
        if (v) {
            smartSkip.clear()
            if (name != null && smartGb(name) <= 0f) {
                val othersGb = smartOthersGb(name)
                viewModelScope.launch(safeHandler) {
                    val max = withContext(Dispatchers.IO) { smartMaxGbFor(othersGb) }
                    if (smartForYou && smartGb(name) <= 0f) smartSetGb(name, minOf(3f, max))
                }
            }
        }
        refreshBackground()
        kickSmart()
    }

    /** Primeira configuração ("Vamos começar"): reserva o espaço e liga. */
    fun smartActivate(gb: Float) {
        val name = user?.name ?: return
        smartMarkConfigured()
        smartSetGb(name, gb)
        smartForYou = true
        smartP.edit().putBoolean("foryou", true).apply()
        smartSkip.clear()
        refreshBackground()
        kickSmart()
    }

    /** True quando a pessoa já configurou o "Downloads para você" alguma vez. */
    fun smartConfigured(): Boolean = smartP.getBoolean("configured", false)

    fun smartMarkConfigured() { smartP.edit().putBoolean("configured", true).apply() }

    /** Itens baixados pelo "Downloads para você" pertencentes ao perfil atual. */
    fun smartItems(): List<DlItem> = visibleDownloadItems().filter { it.smart }

    /** Espaço ocupado pelos downloads automáticos, em bytes. */
    fun smartBytes(): Long = downloads.smartBytes()

    var dlSub by mutableStateOf<String?>(null)   // null, "smart", "start" ou "title:<id>"

    private val smartSkip = HashSet<String>()
    private var smartKick: Job? = null

    private fun smartActive(): Boolean = smartConfigured() && (smartNext || smartForYou)

    private fun kickSmart() {
        smartKick?.cancel()
        // Com o player abrindo/tocando, Downloads automáticos esperam ele fechar.
        if (playbackBusy() || !smartActive()) return
        smartKick = viewModelScope.launch(safeHandler) { delay(600); smartTick() }
    }

    private fun smartTouch() {
        smartUpdatedAt = System.currentTimeMillis()
        smartP.edit().putLong("updated", smartUpdatedAt).apply()
    }

    /** Se a tela de "carregando" ficar presa (erro inesperado), solta o app depois de 45 s. */
    private fun startWatchdog() {
        viewModelScope.launch(safeHandler) {
            var since = 0L
            while (true) {
                delay(2_000)
                if (preparing) {
                    val now = System.currentTimeMillis()
                    if (since == 0L) since = now
                    else if (now - since > 45_000L) {
                        preparing = false
                        playerOpening = false
                        since = 0L
                        toast("Demorou demais para carregar. Tente de novo.")
                    }
                } else since = 0L
            }
        }
    }

    private var backgroundWorkStarted = false

    /** Liga observação de rede e loops de segundo plano só depois que há um perfil escolhido. */
    private fun ensureBackgroundWork() {
        watchNetwork()
        if (backgroundWorkStarted) return
        backgroundWorkStarted = true
        startSmartLoop()
    }

    private fun startSmartLoop() {
        startWatchdog()
        viewModelScope.launch(safeHandler) {
            delay(4_000)
            if (user == null) return@launch
            refreshBackground()
            onWifiBack()
            while (true) {
                delay(30_000)
                if (user != null) {
                    resumeWaiting()
                    smartTick()
                }
            }
        }
    }

    /** Baixa um item pedido pelo Smart Downloads (só no Wi-Fi). Devolve true se começou. */
    private suspend fun smartFetch(m: Meta, v: Video?, smart: Boolean): Boolean {
        if (user == null || !allowsMeta(m)) return false
        val key = v?.id ?: m.id
        if (downloads.isStarted(key) || downloads.stateItem(key)?.status == "waiting") return false
        val list = runCatching { firstStreams(m, key) }.getOrDefault(emptyList())
        if (list.isEmpty()) return false
        val ordered = downloadOrdered(m.id, list)
        return withContext(Dispatchers.IO) {
            downloads.start(key, m, v, ordered, smart = smart, profileId = user?.profileId.orEmpty(), audioLang = downloadAudioLangFor(m.id))
        }.also { if (it) keepAlive() }
    }

    /** Serviço em primeiro plano: o sistema não encerra o app no meio de um download. */
    private fun keepAlive() {
        runCatching {
            androidx.core.content.ContextCompat.startForegroundService(
                getApplication<Application>(), Intent(getApplication<Application>(), DownloadService::class.java),
            )
        }
    }

    /** Liga/desliga as verificações em segundo plano conforme o que está ativo. */
    private fun refreshBackground() {
        val ctx = getApplication<Application>()
        val owner = user?.profileId?.takeIf { it.isNotBlank() }
        // Sem perfil autenticado o trabalho automático fica pausado (fail-closed).
        if (owner != null && smartActive()) SmartBackground.schedulePeriodic(ctx) else SmartBackground.cancelPeriodic(ctx)
        val mineWaiting = owner != null && downloads.waiting().any { it.profileId.isBlank() || it.profileId == owner }
        if (mineWaiting) SmartBackground.scheduleSoon(ctx)
    }

    /** Chamado pelo agendador do sistema com o app fechado: retoma esperas, roda o Smart e aguarda terminar. */
    suspend fun smartBackgroundRun() {
        if (user == null || playbackBusy()) return
        val end = System.currentTimeMillis() + 8 * 60_000L
        while (System.currentTimeMillis() < end && canResumeWaiting()) {
            if (!playbackBusy()) {
                resumeWaiting()
                smartTick()
            }
            if (downloads.items().none { it.status == "downloading" }) break
            while (System.currentTimeMillis() < end && downloads.items().any { it.status == "downloading" }) delay(3_000)
        }
    }

    private suspend fun metaWithVideos(type: String, id: String, fallback: Meta): Meta =
        if (type != "series") fallback
        else runCatching { repo.meta(addons, type, id) }.getOrNull()?.let { r ->
            r.copy(poster = r.poster ?: fallback.poster, background = r.background ?: fallback.background)
        } ?: fallback

    /** Um passo do Smart Downloads. Só roda no Wi-Fi, depois de configurado, e uma vez por vez. */
    private suspend fun smartTick() {
        if (smartBusy || playbackBusy() || !smartActive()) return
        val u = user ?: return
        smartBusy = true
        try {
            if (!onWifiNow()) return
            if (smartNext) smartNextEpisode(u)
            if (smartForYou) smartForYouStep(u)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        } finally {
            smartBusy = false
        }
    }

    /** Regra "Baixe o próximo episódio": episódio baixado já visto → baixa o seguinte e apaga o visto. */
    private suspend fun smartNextEpisode(u: UserData) {
        if (u.profileId.isBlank()) return
        // Só mexe em downloads do próprio perfil; nunca apaga itens de outro dono.
        val mine = { d: DlItem -> d.profileId == u.profileId }
        val seen = downloads.completed().filter { d ->
            mine(d) && d.isEpisode && d.type == "series" && u.watchFor(d.key, d.toMeta(), d.season, d.episode)?.done == true
        }
        for (d in seen) {
            val meta = metaWithVideos(d.type, d.id, d.toMeta())
            val vids = sortedVideos(meta)
            val idx = vids.indexOfFirst { it.id == d.key }
            if (idx < 0) continue
            val next = vids.getOrNull(idx + 1)
            if (next == null) {
                // Último episódio da série já visto: libera o espaço.
                withContext(Dispatchers.IO) { downloads.delete(d.key) }
                smartTouch()
                continue
            }
            val rawNext = downloads.stateItem(next.id)
            // Se o próximo episódio já pertence a outro perfil, não mexe nele.
            if (rawNext != null && rawNext.profileId != u.profileId) continue
            val nextState = rawNext
            when {
                nextState?.status == "done" -> { withContext(Dispatchers.IO) { downloads.delete(d.key) }; smartTouch() }
                nextState?.status == "downloading" || nextState?.status == "waiting" -> {
                    if (nextState.profileId == u.profileId) withContext(Dispatchers.IO) { downloads.delete(d.key) }
                    smartTouch()
                }
                nextState?.status == "failed" || next.id in smartSkip -> smartSkip.add(next.id)
                else -> {
                    if (smartFetch(meta, next, smart = false)) {
                        withContext(Dispatchers.IO) { downloads.delete(d.key) }
                        smartTouch()
                    } else smartSkip.add(next.id)
                }
            }
        }
    }

    /** Regra "Downloads para você": mantém, dentro do espaço reservado, o que a pessoa vai querer ver. */
    private suspend fun smartForYouStep(u: UserData) {
        if (u.profileId.isBlank()) return
        // O orçamento é o reservado para ESTE perfil (nunca a soma dos outros).
        val budget = (smartGb(u.name) * GB).toLong()
        if (budget <= 0L) return
        val mine = { d: DlItem -> d.smart && d.profileId == u.profileId }
        // 0) Tentativas que falharam saem da lista e não são repetidas nesta sessão.
        for (d in downloads.items().filter { mine(it) && it.status == "failed" }) {
            smartSkip.add(d.key); withContext(Dispatchers.IO) { downloads.delete(d.key) }
        }
        // 1) Episódios/filmes já vistos até o fim saem para dar lugar a novos.
        for (d in downloads.completed().filter { mine(it) && u.watchFor(it.key, it.toMeta(), it.season, it.episode)?.done == true }) {
            withContext(Dispatchers.IO) { downloads.delete(d.key) }; smartTouch()
        }
        // 2) Se passou do espaço reservado, tira os mais antigos do próprio perfil.
        var used = withContext(Dispatchers.IO) { downloads.smartBytesFor(u.profileId) }
        if (used > budget) {
            val order = downloads.items().filter { mine(it) }.sortedBy { it.updatedAt }
            for (d in order) {
                if (used <= budget) break
                if (d.status == "downloading") smartSkip.add(d.key)
                used -= withContext(Dispatchers.IO) { downloads.sizeBytes(d.key) }
                withContext(Dispatchers.IO) { downloads.delete(d.key) }
                smartTouch()
            }
        }
        // 3) Um download por vez, e só se ainda sobra espaço.
        if (downloads.items().any { mine(it) && it.status == "downloading" }) return
        if (withContext(Dispatchers.IO) { downloads.smartBytesFor(u.profileId) } >= budget - 20L * 1024 * 1024) return

        for ((m, v) in smartCandidates(u)) {
            val key = v?.id ?: m.id
            if (key in smartSkip) continue
            // Já existe (baixado à mão, baixando, esperando ou com falha): não mexe.
            if (downloads.stateItem(key) != null) continue
            if (smartFetch(m, v, smart = true)) { smartTouch(); return }
            smartSkip.add(key)
        }
    }

    /**
     * Candidatos em ordem de prioridade: o que está sendo assistido (o episódio atual e o
     * seguinte), o episódio depois do último visto, a Minha lista e, por fim, as recomendações.
     */
    private suspend fun smartCandidates(u: UserData): List<Pair<Meta, Video?>> {
        val out = ArrayList<Pair<Meta, Video?>>()
        val seenIds = HashSet<String>()
        suspend fun addSeries(m: Meta, season: Int?, episode: Int?, includeCurrent: Boolean) {
            val meta = metaWithVideos(m.type, m.id, m)
            val vids = sortedVideos(meta)
            if (vids.isEmpty()) return
            val idx = if (season != null && episode != null) {
                vids.indexOfFirst { it.season == season && it.episode == episode }
            } else -1
            if (includeCurrent && idx >= 0) out += meta to vids[idx]
            vids.getOrNull(idx + 1)?.let { out += meta to it }
        }
        // Em andamento
        for (e in continueList().take(6)) {
            if (!seenIds.add(e.canonicalStateKey())) continue
            if (e.type == "series") addSeries(e.toMeta(), e.season, e.episode, true) else out += e.toMeta() to null
        }
        // Próximo depois do último visto
        for (e in historyList().take(8)) {
            if (!seenIds.add(e.canonicalStateKey())) continue
            if (e.type == "series" && e.done) addSeries(e.toMeta(), e.season, e.episode, false)
        }
        // Minha lista
        for (s in u.list.take(8)) {
            if (!seenIds.add(s.canonicalStateKey())) continue
            if (s.type == "series") addSeries(s.toMeta(), null, null, false) else out += s.toMeta() to null
        }
        // Recomendações
        for (m in recs.take(12)) {
            if (!seenIds.add(metaStateKey(m)) || Artwork.isChannel(m)) continue
            if (m.type == "series") addSeries(m, null, null, false) else out += m to null
        }
        // Mantém episódio atual e o seguinte da mesma série, mas nunca a mesma obra
        // repetida por ter vindo de add-ons diferentes.
        return out.distinctBy { metaStateKey(it.first) + "|" + (it.second?.id ?: "") }
    }

    // ---------------------------------------------------------------- Notificações

    var notifOpen by mutableStateOf(false)

    fun openNotifications() { notifOpen = true }

    /** Existe alguma novidade para mostrar no sino? Sem ordenar listas inteiras a cada recomposição. */
    fun hasNotifications(): Boolean {
        if (downloads.completed().any { ownDownload(it) }) return true
        val u = user ?: return false
        return u.history.values.any { !it.done && it.dur > 0 && it.pos > 15_000 && !Artwork.isLive(it.id, it.type) }
    }

    /** Avisos reais, montados do que aconteceu no aplicativo (downloads prontos, o que assistir...). */
    fun notificationList(): List<NotifItem> {
        val u = user ?: return emptyList()
        val out = ArrayList<NotifItem>()
        downloads.completed().filter { ownDownload(it) }.forEach { d ->
            out += NotifItem(
                title = "Download concluído",
                text = if (d.isEpisode) "${title(d.name)} · T${d.season}:E${d.episode}" else title(d.name),
                whenMs = d.updatedAt, thumb = d.background ?: d.poster, id = d.id, meta = d.toMeta(), stacked = false,
            )
        }
        continueList().take(6).forEach { e ->
            out += NotifItem(
                title = title(e.name), text = "Continue de onde parou",
                whenMs = e.t, thumb = e.background ?: e.poster, id = e.id, meta = e.toMeta(), stacked = true,
            )
        }
        u.history.values.filter { it.done }.groupBy { it.canonicalStateKey() }.map { (_, v) -> v.maxByOrNull { it.t }!! }
            .sortedByDescending { it.t }.take(6).forEach { e ->
                out += NotifItem(
                    title = title(e.name), text = "O que você achou?",
                    whenMs = e.t, thumb = e.background ?: e.poster, id = e.id, meta = e.toMeta(), stacked = true,
                )
            }
        val smart = if (smartForYou && smartUpdatedAt > 0L) smartItems() else emptyList()
        if (smart.isNotEmpty()) {
            val s = smart.first()
            out += NotifItem(
                title = "Downloads para você", text = "Baixamos títulos para você assistir sem internet.",
                whenMs = smartUpdatedAt, thumb = s.background ?: s.poster, id = s.id, meta = s.toMeta(), stacked = true,
            )
        }
        return out.sortedByDescending { it.whenMs }.distinctBy { it.title + it.text }
    }

    // ---------------------------------------------------------------- reprodução

    /**
     * Dados daquilo que está/estava tocando, identificados pela chave do pedido.
     * O player avisa o progresso já na saída: nessa hora outro episódio pode ter
     * começado ou o pedido atual já pode estar fechado, então guardar esta cópia
     * evita gravar a posição no título errado ou perder o último ponto assistido.
     */
    private data class PlayInfo(
        val id: String,
        val type: String,
        val name: String,
        val poster: String?,
        val background: String?,
        val genres: List<String>,
        val season: Int,
        val episode: Int,
        val epTitle: String,
        val live: Boolean,
        val source: StreamItem,
        val releaseInfo: String? = null,
        val ageRating: String? = null,
        /** UUID do perfil que iniciou a reprodução (progresso nunca vai para outro perfil). */
        val profileId: String = "",
        /** Id do vídeo/episódio no add-on (estável para sincronização futura). */
        val videoId: String = "",
        /** true quando é um recorte (link de momento): não grava progresso no histórico real. */
        val clip: Boolean = false,
    )
    private val playInfos = HashMap<String, PlayInfo>()

    private fun providerKey(s: StreamItem): String = s.provider.ifBlank { s.source }

    private fun providerIsBad(s: StreamItem): Boolean {
        val k = providerKey(s)
        val t = badProviders[k] ?: return false
        if (System.currentTimeMillis() - t > badProviderTtl) {
            badProviders.remove(k, t)
            return false
        }
        return true
    }

    private fun markProviderBad(s: StreamItem) {
        badProviders[providerKey(s)] = System.currentTimeMillis()
    }

    private fun markProviderGood(s: StreamItem) {
        badProviders.remove(providerKey(s))
    }

    /** Mantém a ordem do ranking, mas joga para o fim os servidores que acabaram de falhar. */
    private fun orderByHealth(streams: List<StreamItem>): List<StreamItem> {
        if (streams.size < 2 || badProviders.isEmpty()) return streams
        val (ok, bad) = streams.partition { !providerIsBad(it) }
        return if (bad.isEmpty()) streams else ok + bad
    }

    /** Cópia CAM/TS ou torrent sem sementes conhecidas: fica na lista, mas não é escolha automática. */
    private fun autoPlayableSource(s: StreamItem): Boolean = StartSourcePolicy.isAutoPlayable(s)

    /** Downloads usam só links diretos: torrent não é baixado pelo gerenciador de downloads. */
    private fun pick(streams: List<StreamItem>): List<StreamItem> =
        orderByHealth(streams).filter { !it.torrent }

    /**
     * Ordem dos downloads: mantém o idioma preferido na frente mesmo com
     * "Economizar espaço" ligado (o modo econômico só escolhe a resolução
     * menor dentro do mesmo idioma, nunca troca dublado por original).
     */
    private fun downloadOrder(list: List<StreamItem>): List<StreamItem> =
        QualityPolicy.downloadOrder(list, saver = dlSaver, prefersPt = prefersPtAudio())

    /**
     * Ordem automática da reprodução: link direto primeiro, torrent como
     * complemento/reserva; dublado em pt-BR na frente em cada grupo. Com
     * audiodescrição ligada, fontes com AD vêm antes (e a versão normal fica
     * de reserva). CAM/TS e torrent sem sementes não são escolhidos sozinhos.
     */
    // Torrent com menos de 3 sementes conhecidas demora a obter metadados e
    // baixar a primeira peça (1 semente chegou a levar mais de 12 s até o
    // primeiro quadro); continua jogável, mas vira reserva atrás de links diretos
    // e de torrents saudáveis. Quantidade desconhecida (-1) não é penalizada.
    private fun isSlowTorrent(s: StreamItem): Boolean = StartSourcePolicy.isSlowTorrent(s)

    private fun pickStreams(m: Meta, streams: List<StreamItem>): List<StreamItem> {
        val playable = streams.filter(::autoPlayableSource)
        // Preferência protegida: escolha manual do título > idioma do perfil.
        val manual = manualAudioFor(m.id)
        val manualTag = manual?.let {
            normalizeLangTag(it.langTag) ?: AudioLanguagePolicy.inferTagFromLabel(it.label)
        }
        val manualPrimary = manualTag?.let { primaryLangCode(it) }
        val profileTag = audioProfileLang()
        val profilePrimary = primaryLangCode(normalizeLangTag(profileTag) ?: "pt") ?: "pt"
        val protectedPrimary = manualPrimary ?: profilePrimary
        val wantsPt = protectedPrimary == "pt"
        // Início automático: dublado pt-BR e AD primeiro; link direto ≥720p na
        // frente de torrents; qualidade e torrents saudáveis como reserva.
        var ranked = QualityPolicy.autoplayOrder(playable, wantsAd = isAdTitle(m), prefersPt = wantsPt)
        // Idioma protegido (manual ou do perfil) com evidência vem na frente,
        // preservando a ordem relativa de qualidade dentro de cada grupo.
        if (protectedPrimary != "pt" || manualPrimary != null) {
            ranked = StreamAudioPolicy.orderByEvidence(ranked, protectedPrimary)
        }
        // Torrents lentos (poucos sementes) vão para o fim: um link direto 480p
        // abre em segundos, enquanto um torrent 720p com 1 semente pode levar
        // mais de 10 s só para o primeiro quadro (ou nem completar).
        val (healthy, slow) = ranked.partition { !isSlowTorrent(it) }
        return orderByHealth(healthy) + orderByHealth(slow)
    }

    /** Resumo da saúde de um add-on para a tela de Add-ons. */
    fun addonHealthSummary(a: Addon): String? = repo.addonHealthSummary(a.transportUrl)

    /** Toca direto: continua de onde parou, ou começa do primeiro episódio. */
    fun quickPlay(m: Meta) {
        playTapAt = System.currentTimeMillis()
        deferClipsForPlayback()
        playJob?.cancel()
        metaMergeJob?.cancel()
        metaMergeJob = null
        playToken++
        // A tela do player abre na hora (preta com spinner, já deitada) enquanto
        // a fonte é resolvida em segundo plano. Em troca de episódio/failover o
        // player já está na tela e não passa por aqui.
        if (playing == null) playerOpening = true
        playJob = viewModelScope.launch(safeHandler) {
            preparing = true
            try {
                repo.rememberTitle(m.type, m.id, m.name, m.releaseInfo)
                // Antes mesmo de buscar episódios, já aquece a fonte que vai tocar.
                if (Artwork.isLive(m.id, m.type) || m.type == "movie") {
                    warmPlayback(m.type, m.id, isAdTitle(m))
                } else if (m.videos.isNotEmpty()) {
                    target(m).video?.let {
                        repo.rememberTitle(m.type, it.id, m.name, m.releaseInfo)
                        warmPlayback(m.type, it.id, isAdTitle(m))
                    }
                }
                var full = m
                if (m.type == "series" && m.videos.isEmpty()) {
                    // A fileira do Início traz só a capa: busca os episódios por dois
                    // caminhos ao mesmo tempo (metadados dos add-ons e o Cinemeta direto).
                    // Usa o primeiro que trouxer episódios e não espera o outro para
                    // começar o vídeo; o restante é juntado em segundo plano.
                    val quickDeferred = viewModelScope.async(safeHandler) {
                        runCatching { quickCinemetaMeta(m) }.getOrNull()
                    }
                    val metaDeferred = viewModelScope.async(safeHandler) {
                        runCatching { repo.meta(addons, m.type, m.id) }.getOrNull()
                    }
                    var q: Meta? = null
                    var f: Meta? = null
                    var qDone = false
                    var fDone = false
                    val deadline = System.currentTimeMillis() + 4_500L
                    while (true) {
                        if (!qDone && quickDeferred.isCompleted) { q = quickDeferred.awaitOrNull(); qDone = true }
                        if (!fDone && metaDeferred.isCompleted) { f = metaDeferred.awaitOrNull(); fDone = true }
                        if (q?.videos?.isNotEmpty() == true || f?.videos?.isNotEmpty() == true) break
                        if (qDone && fDone) break
                        if (System.currentTimeMillis() >= deadline) break
                        delay(60)
                    }
                    val first = when {
                        q != null && f != null -> combineMeta(f, q)
                        q != null -> q
                        f != null -> f
                        else -> null
                    }
                    if (first != null) full = withSeedMeta(m, first)
                    val qRes = q
                    val fRes = f
                    val qReady = qDone
                    val fReady = fDone
                    metaMergeJob = viewModelScope.launch(safeHandler) {
                        val qAll = if (qReady) qRes else quickDeferred.awaitOrNull()
                        val fAll = if (fReady) fRes else metaDeferred.awaitOrNull()
                        val best = when {
                            qAll != null && fAll != null -> combineMeta(fAll, qAll)
                            qAll != null -> qAll
                            fAll != null -> fAll
                            else -> null
                        } ?: return@launch
                        applyMetaUpdate(m, withSeedMeta(m, best))
                    }
                    if (full.videos.isEmpty()) {
                        full = runCatching { repo.fallbackMeta(addons, m.type, full.id, full.name, full) }.getOrNull() ?: full
                    }
                }
                val merged = withSeedMeta(m, full)
                val t = target(merged)
                repo.rememberTitle(merged.type, merged.id, merged.name, merged.releaseInfo)
                t.video?.let { repo.rememberTitle(merged.type, it.id, merged.name, merged.releaseInfo) }
                if (merged.type == "series" && merged.videos.isEmpty()) {
                    preparing = false
                    playerOpening = false
                    toast("Não consegui carregar os episódios desta série agora. Verifique a conexão e tente de novo em instantes.")
                    onPlaybackIdle()
                    return@launch
                }
                // O episódio escolhido pode ter mudado ao completar os dados: aquece a fonte dele.
                if (merged.type != "movie" && !Artwork.isLive(merged.id, merged.type)) {
                    t.video?.id?.let { warmPlayback(merged.type, it, isAdTitle(merged)) }
                }
                startPlayback(merged, t.video, 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                preparing = false
                playerOpening = false
                toast("Não consegui abrir este título. ${e.message ?: "Tente novamente."}")
                onPlaybackIdle()
            }
        }
    }

    fun playVideo(m: Meta, video: Video?) {
        playTapAt = System.currentTimeMillis()
        deferClipsForPlayback()
        activeClip = null
        playJob?.cancel()
        playToken++
        if (playing == null) playerOpening = true
        playJob = viewModelScope.launch(safeHandler) {
            preparing = true
            try {
                startPlayback(m, video, 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                preparing = false
                playerOpening = false
                toast("Não consegui abrir este título. ${e.message ?: "Tente novamente."}")
                onPlaybackIdle()
            }
        }
    }

    fun playEpisode(videoId: String) {
        val m = curMeta ?: return
        val v = m.videos.firstOrNull { it.id == videoId } ?: return
        playVideo(m, v)
    }

    /**
     * Enquanto o player principal prepara ou toca, a curadoria dos Clipes para:
     * ela dispara várias buscas de trailers ao mesmo tempo e disputava rede e
     * CPU com a abertura do vídeo. Volta sozinha quando o player fecha.
     */
    private fun deferClipsForPlayback() {
        val job = clipsJob
        if (job != null && job.isActive) {
            clipsDeferred = true
            job.cancel()
            clipsJob = null
            clipsLoading = false
        }
    }

    /** Aquece fontes e legendas de um episódio que a pessoa está olhando no painel. */
    fun warmEpisode(videoId: String) {
        val m = curMeta ?: return
        if (m.type != "series" || Artwork.isLive(m.id, m.type)) return
        val v = m.videos.firstOrNull { it.id == videoId } ?: return
        viewModelScope.launch(safeHandler) {
            if (withContext(Dispatchers.IO) { downloads.localUri(v.id) != null }) return@launch
            repo.rememberTitle(m.type, v.id, m.name, m.releaseInfo)
            warmPlayback(m.type, v.id, isAdTitle(m))
        }
    }

    /** Baixa um episódio da série que está aberta no player. */
    fun downloadEpisode(videoId: String) {
        val m = curMeta ?: return
        val v = m.videos.firstOrNull { it.id == videoId } ?: return
        download(m, v)
    }

    /** Sinopse curta do episódio já em português, com uma linha de reserva quando falta. */
    fun episodeOverview(v: Video, max: Int = 220): String {
        metaTick
        val m = curMeta ?: return ""
        ensureMeta(m)
        val official = MetaLocalizer.episode(MetaLocalizer.keyFor(m), v.season, v.episode)?.overview
        if (!official.isNullOrBlank()) {
            if (!Translator.looksEnglish(official)) return official
            pt(official)?.takeIf { it.isNotBlank() }?.let { return it }
            return ""
        }
        val raw = Synopsis.short(v.overview, max)
        val t = pt(raw)?.takeIf { it.isNotBlank() }
        if (t != null) return t
        if (!raw.isNullOrBlank()) return ""
        return Synopsis.fallbackEpisode(m, v.season, v.episode)
    }

    /** Nome legível da temporada a partir dos episódios que vieram no pedido. */
    fun seasonNameOf(episodes: List<Video>, season: Int): String {
        if (season <= 0) return ""
        val named = episodes.firstOrNull { it.season == season && !it.seasonName.isNullOrBlank() }?.seasonName
        return named ?: "Temporada $season"
    }

    fun hasNext(): Boolean = nextVideo() != null

    private fun nextVideo(): Video? {
        val m = curMeta ?: return null
        val v = curVideo ?: return null
        val vids = sortedVideos(m)
        val i = vids.indexOfFirst { it.id == v.id }
        return if (i >= 0) vids.getOrNull(i + 1) else null
    }

    /**
     * Perto do fim do episódio: busca as fontes do próximo em segundo plano, para a
     * troca abrir na hora. Não mexe em nada do que está tocando.
     */
    fun prefetchNext() {
        val m = curMeta ?: return
        val n = nextVideo() ?: return
        viewModelScope.launch(safeHandler) {
            if (withContext(Dispatchers.IO) { downloads.localUri(n.id) != null }) return@launch
            // Busca fontes e legendas do próximo episódio em segundo plano; o cache
            // evita repetir a busca quando ele começar de fato.
            repo.rememberTitle(m.type, n.id, m.name, m.releaseInfo)
            warmPlayback(m.type, n.id, isAdTitle(m))
        }
    }

    fun playNext() {
        val m = curMeta ?: return
        val n = nextVideo() ?: return
        playVideo(m, n)
    }

    /** Um espelho/rota falhou: tenta outra fonte em silêncio, sem repetir aviso na tela. */
    private fun failover(m: Meta, v: Video?, resumeAtMs: Long = 0L) {
        playJob?.cancel()
        playToken++
        playJob = viewModelScope.launch(safeHandler) {
            preparing = true
            startPlayback(m, v, 0, reuse = true, resumeAtMs = resumeAtMs)
        }
    }

    /**
     * O player não conseguiu tocar esta fonte: tenta a seguinte sem perguntar nada.
     * `resumeAtMs` é o ponto exato em que o vídeo estava (0 = ainda não começou).
     */
    fun onPlayerFailed(resumeAtMs: Long = 0L): Boolean {
        val m = curMeta ?: return false
        val v = curVideo
        val key = v?.id ?: m.id
        val cacheKey = streamsKey(m.type, key)
        val failed = cand.getOrNull(candIdx) ?: return false
        // Aprende com a falha: esta URL não volta nesta tentativa e este servidor
        // vai para o fim das próximas listas por um tempo.
        failedStreamUrls.add(failed.url)
        markProviderBad(failed)
        forgetRemembered(key)
        if (failed.torrent) {
            // onPlayerFailed é chamado pela UI (não é suspend) e release() mexe
            // em sockets/threads do torrent: executa na fila de controle do torrent.
            viewModelScope.launch(torrentDispatcher) { runCatching { TorrentEngine.release() } }
        }
        // O player ainda pode estar exibindo a fonte que falhou: não tenta de novo a mesma URL.
        val curUrl = playing?.url
        val wantsPt = prefersPtAudio()
        val protectedLang = protectedAudioLang(m)
        val currentLang = if (playing?.metaId == m.id) audioState?.activeLang else null
        val manualActive = manualAudioFor(m.id) != null
        val failedLang = currentLang ?: failed.audioLanguages.firstOrNull() ?: if (failed.dubbed) "pt" else null
        PlaybackDiagnostics.event(
            "player_failed",
            language = failedLang,
            reason = if (failed.dubbed) "dubbed" else "source",
            detail = "prefers_pt=$wantsPt manual=$manualActive",
        )
        fun usable(s: StreamItem): Boolean {
            if (!playableUrl(s.url) || s.url in failedStreamUrls || s.url == curUrl) return false
            // Se a fonte que falhou estava no idioma protegido (escolha manual ou
            // preferência do perfil), o failover automático não pode cair calado
            // numa fonte sem esse idioma.
            if (!StreamAudioPolicy.autoFailoverAllowed(
                    current = failed,
                    candidate = s,
                    prefersPt = wantsPt,
                    currentLang = currentLang,
                    protectedLang = protectedLang,
                )
            ) {
                PlaybackDiagnostics.failover(
                    fromLang = failedLang,
                    toLang = s.audioLanguages.firstOrNull() ?: if (s.dubbed) "pt" else null,
                    allowed = false,
                    reason = StreamAudioPolicy.blockReason(failed, s, wantsPt),
                    manualLang = manualAudioFor(m.id)?.let {
                        normalizeLangTag(it.langTag) ?: AudioLanguagePolicy.inferTagFromLabel(it.label)
                    },
                )
                return false
            }
            return true
        }
        // Fontes com evidência do idioma protegido vêm primeiro, mas uma fonte
        // sem metadados nunca é descartada se não houver alternativa comprovada.
        val protectedPrimary = primaryLangCode(normalizeLangTag(protectedLang) ?: "pt") ?: "pt"
        fun ordered(list: List<StreamItem>): List<StreamItem> =
            StreamAudioPolicy.orderByEvidence(list, protectedPrimary)

        // Usa a lista completa (inclusive o que chegou em segundo plano), sem as
        // fontes que já falharam e com os servidores problemáticos no fim.
        cachedStreamList(cacheKey)?.let { cached ->
            val fresh = ordered(pickStreams(m, cached).filter(::usable))
            if (fresh.isNotEmpty()) {
                cand = fresh
                candIdx = 0
                failover(m, v, resumeAtMs)
                return true
            }
        }

        // A fonte lembrada falhou e as novas ainda não chegaram: espera o primeiro lote.
        if (candPending) {
            candPending = false
            playJob?.cancel()
            playToken++
            playJob = viewModelScope.launch(safeHandler) {
                preparing = true
                val fresh = withTimeoutOrNull(SpeedTuning.FIRST_STREAMS_TIMEOUT_MS) {
                    runCatching { warmStreams(m.type, key, isAdTitle(m)).await() }.getOrNull()
                } ?: cachedStreamList(cacheKey)
                var pool = fresh.orEmpty()
                fun usableNow(): List<StreamItem> = ordered(pickStreams(m, pool).filter(::usable))
                // O lote parcial pode ter vindo de antes da fonte lembrada falhar;
                // se ainda não há nada utilizável, acompanha a busca que continua ativa.
                if (usableNow().isEmpty() && streamJobs[cacheKey]?.isActive == true) {
                    val until = System.currentTimeMillis() + SpeedTuning.FIRST_STREAMS_TIMEOUT_MS
                    while (System.currentTimeMillis() < until && streamJobs[cacheKey]?.isActive == true) {
                        if (streamInfo[cacheKey]?.final == true) break
                        delay(100)
                        cachedStreamList(cacheKey)?.let { pool = it }
                        if (usableNow().isNotEmpty()) break
                    }
                }
                val list = usableNow()
                if (list.isEmpty()) {
                    preparing = false
                    toast(noSourceMessage(m.type, key, failed = failed))
                    audioState = null
                    playing = null
                    onPlaybackIdle()
                } else {
                    cand = list
                    candIdx = 0
                    startPlayback(m, v, 0, reuse = true, resumeAtMs = resumeAtMs)
                }
            }
            return true
        }

        // Ainda pode haver fontes já carregadas na lista atual.
        val rest = ordered(pickStreams(m, cand).filter(::usable))
        if (rest.isNotEmpty()) {
            cand = rest
            candIdx = 0
            failover(m, v, resumeAtMs)
            return true
        }
        // Todas as fontes desta lista falharam (links expirados, por exemplo):
        // descarta o cache e renova a mesma fonte em segundo plano, priorizando o
        // mesmo servidor/add-on, em vez de mostrar erro na primeira falha.
        val failedProvider = providerKey(failed)
        val failedSource = failed.source
        invalidateStreamCache(cacheKey)
        streamRefreshJobs.remove(cacheKey)?.cancel()
        streamJobs.remove(cacheKey)?.cancel()
        streamWaiters.remove(cacheKey)?.let { if (!it.isCompleted) it.complete(emptyList()) }
        val renewStart = System.currentTimeMillis()
        playJob?.cancel()
        playToken++
        playJob = viewModelScope.launch(safeHandler) {
            preparing = true
            try {
                val fresh = withTimeoutOrNull(SpeedTuning.FIRST_STREAMS_TIMEOUT_MS) {
                    runCatching { warmStreams(m.type, key, isAdTitle(m)).await() }.getOrNull()
                } ?: cachedStreamList(cacheKey)
                val list = fresh
                    ?.let { pickStreams(m, it).filter(::usable) }
                    .orEmpty()
                // O mesmo add-on/servidor que já tocava costuma devolver o link novo.
                val ordered = if (list.size > 1) {
                    list.sortedByDescending {
                        (failedProvider.isNotBlank() && providerKey(it) == failedProvider) ||
                            (failedSource.isNotBlank() && it.source == failedSource)
                    }
                } else list
                if (ordered.isEmpty()) {
                    preparing = false
                    toast(noSourceMessage(m.type, key, failed = failed))
                    audioState = null
                    playing = null
                    onPlaybackIdle()
                } else {
                    PerfMetrics.record("stream.renew_ms", System.currentTimeMillis() - renewStart)
                    cand = ordered
                    candIdx = 0
                    startPlayback(m, v, 0, reuse = true, resumeAtMs = resumeAtMs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                preparing = false
                toast("Não consegui renovar a fonte agora. Tente novamente.")
                onPlaybackIdle()
            }
        }
        return true
    }

    private fun playableUrl(url: String): Boolean =
        url.startsWith("http://", true) || url.startsWith("https://", true) ||
            url.startsWith("content://", true) || url.startsWith("file://", true) ||
            url.startsWith("magnet:", true)

    private suspend fun startPlayback(
        m: Meta,
        video: Video?,
        index: Int,
        reuse: Boolean = false,
        resumeAtMs: Long = 0L,
        clipStartMs: Long = 0L,
        clipEndMs: Long = 0L,
    ) {
        val token = playToken
        if (!allowsMeta(m)) {
            preparing = false
            playerOpening = false
            toast(parentalBlockedMessage())
            onPlaybackIdle()
            return
        }
        if (clipEndMs > clipStartMs) activeClip = clipStartMs to clipEndMs
        try {
            playError = null
            val key = video?.id ?: m.id
            repo.rememberTitle(m.type, key, m.name, m.releaseInfo)
            val live = Artwork.isLive(m.id, m.type) || (video != null && Artwork.isLive(video.id, m.type))
            // A legenda é buscada junto com as fontes: assim ela não soma
            // segundos ao início do vídeo. Canal ao vivo não tem legenda, e o
            // arquivo baixado no aparelho toca na hora sem esperar rede.
            // localUri pode esperar o índice de downloads carregar e checar o
            // disco: nunca na thread principal.
            val local = withContext(Dispatchers.IO) { downloads.localUri(key) }
            val subsKey = streamsKey(m.type, key)
            val subsJob: Deferred<List<SubtitleItem>>? =
                if (!live && local == null && cachedSubtitles(subsKey) == null) warmSubs(m.type, key) else null
            if (!reuse && wifiOnlyPlay && local == null && !isOnWifi(getApplication())) {
                preparing = false
                toast("A reprodução só no Wi-Fi está ligada. Conecte-se a um Wi-Fi ou mude isso em Configurações do aplicativo.")
                return
            }
            if (!reuse) {
                curMeta = m
                curVideo = video
                failedStreamUrls.clear()
                if (local != null) {
                    candPending = false
                    val d = downloads.stateItem(key)
                    cand = listOf(StreamItem(
                        "local", "Baixado", "", local, "", d?.dubbed ?: false, emptyMap(),
                        hls = local.substringBefore('?').endsWith(".m3u8", true),
                        audioLanguages = d?.audioLanguages ?: emptyList(),
                    ))
                } else {
                    val wantsAd = isAdTitle(m)
                    val manualNow = manualAudioFor(m.id)
                    val manualTag = manualNow?.let {
                        normalizeLangTag(it.langTag) ?: AudioLanguagePolicy.inferTagFromLabel(it.label)
                    }
                    val protectedTag = manualTag ?: audioProfileLang()
                    val protectedPrimary = primaryLangCode(normalizeLangTag(protectedTag) ?: "pt") ?: "pt"
                    // A escolha manual manda até sobre o perfil pt: preferir pt
                    // nas fontes quando a pessoa escolheu inglês seria trocar o
                    // idioma na contramão do que ela pediu.
                    val wantsPt = protectedPrimary == "pt"
                    fun compatibleSource(s: StreamItem): Boolean {
                        // Se a pessoa prefere português (ou tem escolha manual), não
                        // usa uma fonte sem evidência do idioma quando outra pode existir.
                        // Com AD ligada, só reaproveita fonte AD (e pt-BR quando é a
                        // preferência); com AD desligada, só fonte sem AD.
                        val adOk = if (wantsAd) {
                            s.audioDescription && (!wantsPt || s.adPortuguese)
                        } else {
                            !s.audioDescription
                        }
                        if (!adOk) return false
                        if (wantsPt) return StreamAudioPolicy.hasAudioLanguage(s, "pt")
                        if (manualNow != null) {
                            // Escolha manual: fonte que declara idiomas sem o escolhido
                            // não pode ser reaproveitada silenciosamente.
                            return StreamAudioPolicy.evidence(s, protectedPrimary) != AudioEvidence.LACKS
                        }
                        return true
                    }
                    val rememberedRaw = if (live) null else lastSource(key)?.takeIf { r ->
                        if (!compatibleSource(r)) return@takeIf false
                        // Torrent lento lembrado (inclusive de versões antigas) não
                        // reabre na frente, e torrent lembrado não passa na frente de
                        // um link direto já pronto no cache.
                        StartSourcePolicy.canReuseRemembered(r, cachedStreamList(key), wantsAd, wantsPt)
                    }
                    // A fonte lembrada não pode passar na frente de um 4K já disponível:
                    // se o cache do título tem 4K e a lembrada é inferior, refaz a escolha.
                    val remembered = rememberedRaw?.takeIf { r ->
                        QualityPolicy.resolutionOf(r) >= 2160 ||
                            cachedStreamList(key)?.let { !hasDirect4K(it, prefersPtAudio()) } != false
                    }
                    if (remembered != null) {
                        // Fonte que já tocou neste aparelho: o vídeo abre na hora,
                        // enquanto as demais fontes continuam sendo buscadas em segundo plano.
                        cand = listOf(remembered)
                        candPending = true
                        warmStreams(m.type, key, isAdTitle(m))
                    } else {
                        candPending = false
                        val list = firstStreams(m, key)
                        val picked = pickStreams(m, list).filter { playableUrl(it.url) }
                        // Fontes com evidência (HAS) do idioma protegido primeiro,
                        // depois metadados ausentes/desconhecidos (UNKNOWN) e por
                        // último as que declaradamente não o têm (LACKS).
                        val ordered = StreamAudioPolicy.orderByEvidence(picked, protectedPrimary)
                        if (ordered.isNotEmpty() &&
                            StreamAudioPolicy.evidence(ordered.first(), protectedPrimary) == AudioEvidence.LACKS
                        ) {
                            // Todas as fontes declaram idiomas sem o protegido: não
                            // esconder a ausência nem trocar de idioma em silêncio.
                            // (Metadados ausentes = UNKNOWN: quem avisa é o player,
                            // depois de ler as faixas reais.)
                            val display = languageTagDisplay(normalizeLangTag(protectedTag) ?: protectedTag)
                                ?: protectedTag
                            PlaybackDiagnostics.audioDecision(
                                language = ordered.first().audioLanguages.firstOrNull()
                                    ?: if (ordered.first().dubbed) "pt" else null,
                                reason = "preferred_missing",
                                preferredLang = protectedTag,
                                manualLang = manualTag,
                                availability = if (manualNow != null) "manual_and_preferred_missing" else "preferred_missing",
                                event = "audio_mismatch",
                            )
                            toast(
                                if (manualNow != null) {
                                    "A faixa escolhida manualmente ($display) não aparece nesta fonte. Tocando a melhor disponível — escolha outra faixa em Idioma e legendas."
                                } else {
                                    "Nenhuma fonte com áudio em $display foi encontrada. Tocando a melhor disponível — escolha outra faixa em Idioma e legendas."
                                }
                            )
                        }
                        cand = ordered
                    }
                }
            }
            candIdx = index
            val s = cand.getOrNull(index)
            if (s == null) {
                preparing = false
                toast(noSourceMessage(m.type, key))
                return
            }
            if (!playableUrl(s.url)) {
                preparing = false
                toast("Esta fonte não tem um link de vídeo válido. Tente outro add-on.")
                return
            }
            // Legendas prontas entram no pedido; se ainda não chegaram, não
            // seguram a abertura do player (continuam em cache para a próxima).
            val subs: List<SubtitleItem> = cachedSubtitles(subsKey)
                ?: (subsJob?.let { withTimeoutOrNull(180) { it.await() } } ?: emptyList())
                .also { if (it.isNotEmpty()) putSubCache(subsKey, it) }

            val allEps = if (video != null) sortedVideos(m) else emptyList()
            val entry = historyFor(m, video) ?: entryFor(key)
            ensureTitle(m.id, m.name)
            ensureMeta(m)
            val officialEp = video?.let { v ->
                MetaLocalizer.episode(MetaLocalizer.keyFor(m), v.season, v.episode)?.title
                    ?.takeIf { it.isNotBlank() && !Translator.looksEnglish(it) }
            }
            val title = if (video != null) {
                "T${video.season}:E${video.episode} \"${officialEp ?: Titles.localizeName(video.title)}\"" 
            } else TitleLocalizer.localizeName(m.name, m.id, m.releaseInfo, m.genres)
            currentCoroutineContext().ensureActive()
            if (playInfos.size >= 24 && key !in playInfos) playInfos.clear()
            val clip = activeClip?.takeIf { !live && it.second > it.first }
            playInfos[key] = PlayInfo(
                id = m.id, type = m.type, name = m.name, poster = m.poster, background = m.background,
                genres = m.genres, season = video?.season ?: 0, episode = video?.episode ?: 0,
                epTitle = officialEp ?: (video?.title ?: ""), live = live, source = s, releaseInfo = m.releaseInfo,
                ageRating = m.ageRating, profileId = user?.profileId.orEmpty(),
                videoId = video?.id ?: "", clip = clip != null,
            )
            val localName = TitleLocalizer.localizeName(m.name, m.id, m.releaseInfo, m.genres)
            // Prepara o motor de torrent para a fonte nova: mantém só o torrent
            // que vai tocar (ou nenhum, quando a fonte é HTTP). release* pode
            // parar threads/sockets do torrent: fora da thread principal, na
            // mesma fila usada por stopPlaying/onPlayerFailed.
            withContext(torrentDispatcher) {
                runCatching {
                    if (s.torrent) TorrentEngine.releaseUnless(s.infoHash) else TorrentEngine.release()
                }
            }
            if (playTapAt > 0L) {
                PerfMetrics.record("play.tap_to_request_ms", System.currentTimeMillis() - playTapAt)
                playTapAt = 0L
            }
            // A escolha entre a versão com audiodescrição e a versão comum é
            // decisão interna do app: não interrompe a reprodução com avisos.
            PlaybackDiagnostics.audioDecision(
                language = s.audioLanguages.firstOrNull() ?: if (s.dubbed) "pt" else null,
                reason = "source_selected",
                detail = "dubbed=${s.dubbed} ad=${s.audioDescription}",
            )
            if (token != playToken) return
            audioState = null
            playing = PlayRequest(
                url = s.url,
                title = title,
                headers = s.headers,
                subtitles = subs,
                key = key,
                startMs = if (!live) {
                    if (clip != null) {
                        // Link de momento: começa no início do trecho (ou onde a
                        // fonte anterior parou, se já estiver dentro dele).
                        resumeAtMs.takeIf { it > clip.first }
                            ?.coerceAtMost((clip.second - 1_000L).coerceAtLeast(clip.first))
                            ?: clip.first
                    } else {
                        resumeAtMs.takeIf { it > 0L }
                            ?: entry?.pos?.takeIf { !entry.done && it > 15_000L }
                            ?: 0L
                    }
                } else 0L,
                durMs = if (!live && entry != null) entry.dur else 0L,
                episodes = allEps,
                currentVideoId = video?.id,
                art = m.background ?: m.poster,
                hasNext = nextVideo() != null,
                adOn = isAdTitle(m),
                subtitlesOn = subsOn,
                live = live,
                ageRating = m.ageRating,
                hls = s.hls,
                dash = s.dash,
                originalLanguage = m.originalLanguage
                    ?: MetaLocalizer.originalLanguage(MetaLocalizer.keyFor(m)),
                audioLang = audioProfileLang(),
                audioManual = manualAudioFor(m.id),
                metaId = m.id,
                metaType = m.type,
                seriesName = localName,
                season = video?.season ?: 0,
                episode = video?.episode ?: 0,
                poster = m.poster,
                torrent = s.torrent,
                torrentFileIdx = s.torrentFileIdx,
                torrentFileName = s.torrentFileName,
                clipStartMs = clip?.first ?: 0L,
                clipEndMs = clip?.second ?: 0L,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nenhuma falha de add-on pode fechar o aplicativo.
            if (token == playToken) {
                preparing = false
                toast("Não consegui preparar o vídeo. ${e.message ?: "Tente novamente."}")
            }
        } finally {
            // Uma tentativa cancelada não pode apagar o estado da tentativa mais nova.
            if (token == playToken) {
                preparing = false
                playerOpening = false
                // Falhou antes de abrir o player (ou voltou sem tocar): retoma o que ficou esperando.
                if (currentCoroutineContext().isActive) onPlaybackIdle()
            }
        }
    }

    /**
     * Guarda o ponto do vídeo que tocou (ou limpa o progresso antigo quando a
     * pessoa volta para o começo). A chave vem do próprio player: assim o aviso
     * final, que chega depois de fechar o player ou trocar de episódio, nunca
     * cai no título errado nem é descartado.
     *
     * Garantias: o progresso pertence ao UUID do perfil que iniciou a reprodução;
     * clipes (links de momento) não sujam o histórico; cada episódio tem a própria
     * chave (série sem temporada/episódio resolvível não é gravada, para não
     * colapsar todos os episódios na chave do título).
     */
    fun saveProgress(key: String, pos: Long, dur: Long, force: Boolean = true) {
        val info = playInfos[key] ?: return
        if (info.live || dur <= 0L) return
        if (info.clip) return
        val at = pos.coerceIn(0L, dur)
        // Se a fonte realmente andou, deixa de ser considerada problemática.
        if (at > 1_000L) markProviderGood(info.source)
        val done = at > dur * 0.95
        val u = user ?: return
        if (info.profileId.isNotBlank() && info.profileId != u.profileId) return
        val ep = episodeOf(info.type, info.season, info.episode, info.videoId.ifBlank { key }) ?: return
        val season = ep.first
        val episode = ep.second
        val now = System.currentTimeMillis()
        val infoMeta = Titles.localizeMeta(Meta(id = info.id, type = info.type, name = info.name, genres = info.genres, releaseInfo = info.releaseInfo))
        val infoKey = metaStateKey(infoMeta)
        val historyKey = canonicalHistoryKey(infoMeta, season, episode)
        fun sameTitleAsInfo(e: WatchEntry): Boolean {
            if (e.id == info.id) return true
            val m = e.toMeta()
            return metaStateKey(m) == infoKey || sameTitle(m, infoMeta)
        }
        fun sameEpisodeAsInfo(e: WatchEntry): Boolean =
            sameTitleAsInfo(e) && e.season == season && e.episode == episode
        val existing = u.history[historyKey] ?: u.history[key]
            ?: u.history.values.firstOrNull { sameEpisodeAsInfo(it) || (info.videoId.isNotBlank() && it.videoId == info.videoId) }
        if (at < 15_000L && !done) {
            // Voltou para o começo (ou saiu antes de andar): o progresso antigo
            // precisa sumir, senão o título continuaria "no meio" e retomaria lá.
            if (existing == null || existing.done || existing.pos == 0L) return
            update { x ->
                val changed = LinkedHashMap<String, WatchEntry>()
                x.history.forEach { (k, cur) ->
                    if ((k == key || k == historyKey || sameEpisodeAsInfo(cur) || (info.videoId.isNotBlank() && cur.videoId == info.videoId)) &&
                        !cur.done && cur.pos > 0L
                    ) {
                        changed[k] = cur.copy(
                            pos = 0L, dur = dur, t = now, done = false,
                            updatedAt = now, completedAt = null,
                        )
                    }
                }
                if (changed.isEmpty()) x else x.copy(history = x.history + changed)
            }
            return
        }
        // Só guarda a fonte depois que o vídeo realmente andou: assim a próxima
        // abertura é instantânea sem arriscar fixar um link que não funciona.
        if (at > 20_000L) rememberSource(key, info.source)
        // Os avisos automáticos (~10 s) não precisam recriar o perfil inteiro nem
        // regravar o JSON quando o ponto mal mudou. Pausa, salto, saída e troca de
        // fonte vêm com force = true e sempre gravam o ponto exato.
        if (!force && !done && existing != null && !existing.done &&
            kotlin.math.abs(at - existing.pos) < 8_000L
        ) return
        val before = u.history.values.filter { sameTitleAsInfo(it) }
        val firstSeen = before.isEmpty()
        val wasDone = before.any { it.done }
        update { x ->
            x.copy(
                history = x.history + (historyKey to WatchEntry(
                    key = historyKey, id = info.id, type = info.type, name = info.name,
                    poster = info.poster, background = info.background, genres = info.genres,
                    season = season, episode = episode, epTitle = info.epTitle,
                    pos = if (done) dur else at, dur = dur, t = now, done = done,
                    releaseInfo = info.releaseInfo, ageRating = info.ageRating,
                    videoId = info.videoId,
                    updatedAt = now,
                    completedAt = if (done) (existing?.completedAt?.takeIf { existing.done } ?: now) else null,
                )),
            )
        }
        // Consumo novo (primeiro episódio do título ou fim) atualiza as recomendações
        // com calma, sem recalcular a cada segundo de player.
        if (firstSeen || (done && !wasDone)) refreshRecs(1_200, force = true)
    }

    /** Primeiro "voltar" durante o carregamento do player: cancela sem fechar os detalhes. */
    fun cancelPreparing() {
        if (playing != null) return
        playJob?.cancel()
        playJob = null
        playToken++
        preparing = false
        playerOpening = false
        onPlaybackIdle()
    }

    fun stopPlaying() {
        playJob?.cancel()
        playJob = null
        playToken++
        preparing = false
        playerOpening = false
        playing = null
        audioState = null
        activeClip = null
        viewModelScope.launch(torrentDispatcher) { runCatching { TorrentEngine.release() } }
        onPlaybackIdle()
    }

    /** O player terminou/fechou: retoma recomendações, traduções e Smart Downloads adiados. */
    private fun onPlaybackIdle() {
        if (playbackBusy()) return
        if (recsAfterPlay) {
            recsAfterPlay = false
            clipsDeferred = false
            refreshRecs(0, force = true)
        } else if (clipsDeferred) {
            // A curadoria dos Clipes tinha parado para o player abrir rápido: retoma agora.
            clipsDeferred = false
            val cur = user
            if (cur != null && recs.isNotEmpty()) refreshClipFeed(recs, cur)
        }
        flushPendingTranslations()
        kickSmart()
    }
}

/** Erros inesperados em tarefas em segundo plano são registrados e não derrubam o app. */
internal val safeHandler = kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
    if (e !is CancellationException) android.util.Log.w("Netcine", "tarefa falhou", e)
}
