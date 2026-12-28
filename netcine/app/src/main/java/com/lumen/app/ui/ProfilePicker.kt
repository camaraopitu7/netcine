package com.lumen.app.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import coil.imageLoader
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.lumen.app.AppPrefs
import com.lumen.app.ProfilePrefs
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import com.lumen.app.AppViewModel
import com.lumen.app.Artwork
import com.lumen.app.BuildConfig
import com.lumen.app.HomeRow
import com.lumen.app.Meta
import com.lumen.app.ParentalPolicy
import com.lumen.app.R
import com.lumen.app.PinResult
import com.lumen.app.SearchRank
import com.lumen.app.genrePt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import kotlin.random.Random

private sealed class Tile {
    data class Person(val name: String) : Tile()
    object Add : Tile()
    object Edit : Tile()
}

private sealed class PickerDialog {
    object Add : PickerDialog()
    data class Pin(val name: String, val edit: Boolean = false) : PickerDialog()
}

private val AVATAR = 78.dp

/** A abertura espera a primeira capa aparecer (no máximo alguns instantes) para a tela de perfis não abrir preta. */
object StartupGate {
    var bannerReady by mutableStateOf(false)

    /** Chamado a cada abertura nova do app: a espera da capa volta a valer só nesta sessão. */
    fun reset() { bannerReady = false }
}

private val Soft = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
private val EaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val EaseMove = CubicBezierEasing(0.37f, 0f, 0.16f, 1f)

/** Fundo de arte limpa e nítida: só hosts de key art de verdade (sem miniaturas/pôsteres tortos). */
private val ART_HOSTS = listOf(
    "live.metahub.space/background/",
    "images.metahub.space/background/",
    "image.tmdb.org/t/p/",
    "images.justwatch.com/backdrop/",
)

/** O fundo é a mesma imagem do pôster (add-on errado mandou pôster no lugar da arte larga)? */
private val TMDB_FILE = Regex("image\\.tmdb\\.org/t/p/[^/]+/(.+)$")
private fun backgroundIsPoster(m: Meta, bg: String): Boolean {
    if (bg.contains("/poster/", true)) return true
    val p = Artwork.poster(m.poster) ?: return false
    val b = TMDB_FILE.find(bg.substringBefore('?'))?.groupValues?.get(1) ?: return false
    val f = TMDB_FILE.find(p.substringBefore('?'))?.groupValues?.get(1) ?: return false
    return b == f
}

/** Só entra no carrossel capa de catálogo de verdade: filme/série com arte larga oficial e limpa. */
private fun goodBanner(m: Meta): Boolean {
    if (m.type != "movie" && m.type != "series") return false
    if (Artwork.isChannel(m)) return false
    val bg = Artwork.background(m.background) ?: return false
    if (!bg.startsWith("http", true)) return false
    if (ART_HOSTS.none { bg.contains(it, true) }) return false
    if (backgroundIsPoster(m, bg)) return false
    val id = m.id.lowercase()
    if (id.startsWith("ia:") || id.startsWith("kc-") || id.startsWith("tv:")) return false
    val name = m.name.trim()
    if (name.length !in 2..70) return false
    val lower = name.lowercase()
    val junk = listOf("tv aberta", "band ", "globo", "record", "sbt", "canal ", "sex madness", "star odyssey")
    if (junk.any { lower.contains(it) }) return false
    return true
}

/** Nota de qualidade da capa: arte oficial + logotipo do título, com variação estável ao longo do dia. */
private fun bannerQuality(m: Meta): Int {
    val bg = Artwork.background(m.background).orEmpty()
    val logo = Artwork.logo(m.logo).orEmpty()
    var s = when {
        bg.contains("metahub.space/background/", true) -> 46
        bg.contains("image.tmdb.org/t/p/", true) -> 40
        bg.contains("justwatch.com/backdrop/", true) -> 30
        else -> 0
    }
    if (logo.isNotBlank() && (logo.contains("metahub.space/logo/", true) || logo.contains("image.tmdb.org/t/p/", true) ||
            logo.contains("justwatch.com/", true))) s += 30
    if (!m.description.isNullOrBlank()) s += 6
    if (!m.releaseInfo.isNullOrBlank()) s += 4
    if (m.genres.isNotEmpty()) s += 4
    return s
}

/**
 * Capas conhecidas para o topo da escolha de perfis quando os catálogos ainda não
 * chegaram (instalação limpa, onboarding ou abertura offline): arte larga do
 * MetaHub, logotipo do MetaHub e pôster do TMDB dos mesmos títulos da capa.
 */
private data class FallbackBanner(
    val id: String,
    val type: String,
    val name: String,
    val year: String,
    val genres: List<String>,
    val poster: String,
)

private val FALLBACK_BANNERS = listOf(
    FallbackBanner("tt21357150", "movie", "Vingadores: Doutor Destino", "2026", listOf("Action", "Adventure", "Science Fiction"), "aSzeVbyyU65420A1646YfHcf6Zt.jpg"),
    FallbackBanner("tt22084616", "movie", "Homem-Aranha: Um Novo Dia", "2026", listOf("Action", "Adventure", "Science Fiction"), "x0nvYzQpyJc5pdT9lMnkMuYAg0O.jpg"),
    FallbackBanner("tt1160419", "movie", "Duna", "2021", listOf("Science Fiction", "Adventure"), "uzERcfV2rSHNhW5eViQiO9hNiA7.jpg"),
    FallbackBanner("tt0241527", "movie", "Harry Potter e a Pedra Filosofal", "2001", listOf("Adventure", "Fantasy"), "4rtsbE9aQ1qw4gv7yYwaNYfWFoS.jpg"),
    FallbackBanner("tt6263850", "movie", "Deadpool & Wolverine", "2024", listOf("Action", "Comedy", "Science Fiction"), "cJFqqiDYprqExaXatu4AaoMzDG2.jpg"),
    FallbackBanner("tt0371746", "movie", "Homem de Ferro", "2008", listOf("Action", "Science Fiction", "Adventure"), "mqN7RxojEiPoh3FTSTwOtwg7KAu.jpg"),
    FallbackBanner("tt0388629", "series", "One Piece", "1999", listOf("Action", "Adventure", "Animation"), "9ltisibeD4gzqjM1AzmQwCdyirQ.jpg"),
    FallbackBanner("tt1213218", "series", "Batman: Os Bravos e Destemidos", "2024", listOf("Animation", "Action", "Adventure"), "gTit8fYeQ0kp9FKFnsh9HQapbhT.jpg"),
    FallbackBanner("tt9140560", "series", "WandaVision", "2021", listOf("Science Fiction", "Drama", "Mystery"), "8mAyDNSCZDiejPTm4lwgbztut7y.jpg"),
    FallbackBanner("tt7631058", "series", "O Senhor dos Anéis: Os Anéis de Poder", "2022", listOf("Fantasy", "Drama", "Action"), "8FPCnfOftiLTHg5wnJxVdtlF8EN.jpg"),
    FallbackBanner("tt1399103", "movie", "Transformers: O Lado Oculto da Lua", "2011", listOf("Action", "Science Fiction", "Adventure"), "1B1o592zAr0pny4qPGceT56Ug2m.jpg"),
    FallbackBanner("tt27419420", "movie", "Street Fighter", "2026", listOf("Action", "Adventure"), "yxLlhLztByJ7vQA8PzaCLtSh77G.jpg"),
)

internal fun fallbackBanners(day: Long): List<Meta> {
    val base = FALLBACK_BANNERS.map { b ->
        Meta(
            id = b.id,
            type = b.type,
            name = b.name,
            poster = "https://image.tmdb.org/t/p/w500/${b.poster}",
            background = "https://live.metahub.space/background/medium/${b.id}/img",
            logo = "https://images.metahub.space/logo/medium/${b.id}/img",
            releaseInfo = b.year,
            genres = b.genres,
        )
    }
    // Varia a ordem ao longo do dia para não abrir sempre com o mesmo título.
    val shift = ((day % base.size) + base.size).toInt() % base.size
    return base.drop(shift) + base.take(shift)
}

internal fun pickBanners(rows: List<HomeRow>, day: Long): List<Meta> {
    fun key(m: Meta) = SearchRank.norm(m.name).ifEmpty { m.id }
    fun daily(m: Meta): Long = ((m.id.hashCode().toLong() * 31 + day) * 2654435761L) and 0xffffL
    fun choose(pool: List<Meta>): List<Meta> {
        // Se o mesmo título aparece em vários catálogos, fica a fonte com a arte melhor.
        val best = LinkedHashMap<String, Pair<Meta, Long>>()
        pool.forEach { m ->
            val k = key(m)
            val score = bannerQuality(m) + (daily(m) % 36L)
            val cur = best[k]
            if (cur == null || score > cur.second) best[k] = m to score
        }
        return best.values
            .sortedWith(compareByDescending<Pair<Meta, Long>> { it.second }.thenBy { it.first.id })
            .map { it.first }
            .take(12)
    }
    val strict = rows.flatMap { it.items }.filter(::goodBanner)
    val picked = choose(strict)
    if (picked.isNotEmpty()) return picked
    // Reserva: se nenhum catálogo moderno respondeu, aceita arte larga de outros hosts,
    // ainda descartando pôster no lugar de fundo e canais.
    val loose = rows.flatMap { it.items }.filter { m ->
        if (m.type != "movie" && m.type != "series") return@filter false
        if (Artwork.isChannel(m)) return@filter false
        val bg = Artwork.background(m.background) ?: return@filter false
        if (!bg.startsWith("http", true) || bg.contains("metahub.space/logo", true)) return@filter false
        if (backgroundIsPoster(m, bg)) return@filter false
        val id = m.id.lowercase()
        if (id.startsWith("ia:") || id.startsWith("kc-") || id.startsWith("tv:")) return@filter false
        val name = m.name.trim()
        name.length in 2..70 && !(name.lowercase().let { l ->
            listOf("tv aberta", "band ", "globo", "record", "sbt", "canal ", "sex madness", "star odyssey").any { l.contains(it) }
        })
    }
    val pickedLoose = choose(loose)
    if (pickedLoose.isNotEmpty()) return pickedLoose
    // Último recurso: capas conhecidas (arte oficial dos mesmos títulos da capa)
    // para o topo nunca abrir vazio em instalação limpa ou offline.
    return fallbackBanners(day)
}

/**
 * Guarda as capas da última vez em que o catálogo carregou, para a tela de escolha de perfil
 * já abrir com imagens de verdade assim que o app inicia, antes da internet responder.
 */
internal object BannerStore {
    private const val PREFS = "netcine_picker"
    private const val KEY = "banners_v2"

    fun load(ctx: Context): List<Meta> {
        return try {
            val raw = AppPrefs.open(ctx.applicationContext, PREFS).getString(KEY, null)
                ?: return emptyList()
            val arr = JSONArray(raw)
            val out = ArrayList<Meta>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val genres = o.optJSONArray("genres")?.let { g ->
                    (0 until g.length()).map { g.optString(it) }.filter { it.isNotBlank() }
                } ?: emptyList()
                val m = Meta(
                    id = o.optString("id"),
                    type = o.optString("type"),
                    name = o.optString("name"),
                    poster = Artwork.poster(o.optString("poster").ifBlank { null }),
                    background = Artwork.background(o.optString("background").ifBlank { null }),
                    logo = Artwork.logo(o.optString("logo").ifBlank { null }),
                    releaseInfo = o.optString("releaseInfo").ifBlank { null },
                    genres = genres,
                )
                if (m.id.isNotBlank() && m.name.isNotBlank() && !com.lumen.app.ContentFilter.isGame(m.id, m.name) && goodBanner(m)) out.add(m)
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun save(ctx: Context, list: List<Meta>) {
        try {
            val arr = JSONArray()
            list.take(12).forEach { m ->
                arr.put(
                    JSONObject()
                        .put("id", m.id)
                        .put("type", m.type)
                        .put("name", m.name)
                        .put("poster", m.poster ?: "")
                        .put("background", m.background ?: "")
                        .put("logo", m.logo ?: "")
                        .put("releaseInfo", m.releaseInfo ?: "")
                        .put("genres", JSONArray(m.genres)),
                )
            }
            AppPrefs.open(ctx.applicationContext, PREFS)
                .edit().putString(KEY, arr.toString()).apply()
        } catch (_: Throwable) {
        }
    }
}

/** Atualiza em segundo plano as capas da próxima abertura com os catálogos recém-carregados. */
internal fun updateBannerStore(ctx: Context, rows: List<HomeRow>) {
    if (BuildConfig.TV || rows.isEmpty()) return
    runCatching {
        val picked = pickBanners(rows, System.currentTimeMillis() / 86_400_000L)
        if (picked.isNotEmpty()) BannerStore.save(ctx, picked)
    }
}

/**
 * Capa remota que só aparece quando a imagem carrega de fato (fade suave).
 * Enquanto ela não chega — ou se todas as fontes falharem — a arte local de
 * reserva continua visível por baixo, sem buraco preto no topo.
 */
@Composable
private fun RemoteBanner(m: Meta, name: String, modifier: Modifier = Modifier) {
    val chain = remember(m.id, m.background, m.poster) {
        Artwork.chain(m.background, m.poster, m.id, "background")
    }
    var idx by remember(m.id) { mutableIntStateOf(0) }
    val alpha = remember(m.id) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val target = chain.getOrNull(idx) ?: return
    val request = remember(target) {
        ImageRequest.Builder(ctx).data(target).crossfade(false).build()
    }
    AsyncImage(
        model = request,
        contentDescription = name,
        contentScale = ContentScale.Crop,
        alignment = Alignment.Center,
        onSuccess = {
            scope.launch { alpha.animateTo(1f, tween(460, easing = EaseOut)) }
        },
        onError = {
            if (idx + 1 < chain.size) idx += 1
        },
        modifier = modifier.graphicsLayer { this.alpha = alpha.value },
    )
}

/**
 * Tela "Escolha o seu perfil": o topo mostra capas que se alternam com fade e zoom lento; embaixo,
 * os perfis (até 5), o botão + quando ainda cabe mais um e o botão Editar. Ao escolher, os outros
 * somem, o avatar vai para o centro e depois voa até a aba do perfil enquanto o app aparece.
 */
@Composable
fun ProfilePicker(vm: AppViewModel, start: Boolean, onFinished: () -> Unit) {
    var chosen by remember { mutableStateOf<String?>(null) }
    var chosenPin by remember { mutableStateOf<String?>(null) }
    var chosenBio by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<PickerDialog?>(null) }
    var input by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf(false) }
    var pinMessage by remember { mutableStateOf<String?>(null) }
    var editTarget by remember { mutableStateOf<String?>(null) }
    var editPin by remember { mutableStateOf<String?>(null) }
    var shownEdit by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(editTarget) {
        if (editTarget == null) {
            shownEdit = null
            editPin = null
        } else {
            shownEdit = editTarget
        }
    }
    var createNew by remember { mutableStateOf(false) }
    var createPin by remember { mutableStateOf<String?>(null) }
    var guardianForCreate by remember { mutableStateOf(false) }
    // Criação de perfil: a pessoa escolhe o bonequinho ou uma foto da galeria
    // já na criação (bonequinho sorteado a cada abertura, para não ser sempre
    // o mesmo).
    var newPreset by remember { mutableIntStateOf(Random.nextInt(AVATAR_PRESETS.size)) }
    var newPhoto by remember { mutableStateOf<Uri?>(null) }
    var choosing by remember { mutableStateOf(false) }
    val createScope = rememberCoroutineScope()
    val galleryPick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) { newPhoto = uri; choosing = false }
    }
    val intro = remember { Animatable(0f) }
    val bannerIn = remember { Animatable(0f) }
    val uiAlpha = remember { Animatable(1f) }
    val sel = remember { Animatable(0f) }
    val fly = remember { Animatable(0f) }
    val bgAlpha = remember { Animatable(1f) }
    val rects = remember { mutableStateMapOf<String, Rect>() }
    val firstTileFocus = remember { FocusRequester() }
    val doneFocus = remember { FocusRequester() }
    val pinFocus = remember { FocusRequester() }
    val addFocus = remember { FocusRequester() }

    // Digital: o prompt do sistema aparece antes de qualquer animação de entrada;
    // sucesso entra pela política do ViewModel e qualquer falha/“Usar PIN” abre o PIN.
    val unlock = rememberBiometricUnlock(
        onSuccess = { name ->
            input = ""
            pinError = false
            pinMessage = null
            dialog = null
            chosenPin = null
            chosenBio = true
            chosen = name
        },
        onFallback = { name ->
            input = ""
            pinError = false
            pinMessage = null
            dialog = PickerDialog.Pin(name)
        },
    )

    fun beginCreate() {
        if (!vm.profilesLoaded) { vm.toast("Carregando perfis..."); return }
        createPin = null
        when (vm.createGuard()) {
            ParentalPolicy.CreateGuard.Open -> { createPin = null; createNew = true }
            ParentalPolicy.CreateGuard.BlockedNoGuardian -> vm.toast(NEED_GUARDIAN_PIN_MSG)
            ParentalPolicy.CreateGuard.RequireGuardianPin -> guardianForCreate = true
        }
    }

    // TV: o primeiro bloco (o primeiro perfil ou o botão Adicionar) já abre em foco,
    // com o contorno branco. Ao fechar um diálogo ou uma tela interna, o foco volta para ele.
    if (BuildConfig.TV) {
        LaunchedEffect(start, vm.profiles.size, dialog, createNew, editTarget, chosen, editing, guardianForCreate) {
            if (start && chosen == null && dialog == null && !createNew && editTarget == null && !guardianForCreate) {
                delay(60)
                runCatching {
                    if (editing) doneFocus.requestFocus() else firstTileFocus.requestFocus()
                }
            }
        }
    }

    // Capas: usa na hora as que ficaram guardadas da última vez e troca a ordem a cada
    // abertura, para não abrir sempre com o mesmo título; quando o catálogo novo chega,
    // atualiza o que fica guardado para a próxima.
    val ctx = LocalContext.current
    val seed = remember { Random(System.nanoTime()) }
    val day = remember { System.currentTimeMillis() / 86_400_000L }
    var idx by remember { mutableStateOf(0) }
    // Na televisão a tela de perfis é fundo preto liso: nada de capas atrás dos perfis.
    // No celular começa já com as capas conhecidas (arte local + títulos), sem esperar
    // catálogo nem internet: instalação limpa ou logo após o onboarding nunca fica preta.
    val initial = remember(day) { fallbackBanners(day).shuffled(seed) }
    var banners by remember { mutableStateOf(if (BuildConfig.TV) emptyList() else initial) }
    var usingFallback by remember { mutableStateOf(!BuildConfig.TV) }
    var storedChecked by remember { mutableStateOf(BuildConfig.TV) }
    // Ler e decodificar o JSON guardado fica fora da thread principal: a abertura não espera por ele.
    LaunchedEffect(Unit) {
        if (BuildConfig.TV) return@LaunchedEffect
        // A arte local de reserva já está na tela; a abertura não precisa segurar a rede.
        StartupGate.bannerReady = true
        val stored = withContext(Dispatchers.IO) { BannerStore.load(ctx) }
        if (stored.isNotEmpty() && usingFallback && chosen == null) {
            banners = stored.shuffled(seed)
            usingFallback = false
            idx = 0
        }
        storedChecked = true
    }
    // A escolha das capas usa a lista pronta em memória e, quando o catálogo novo chega,
    // atualiza as capas guardadas para a próxima abertura (fora da thread principal).
    val live by produceState<List<Meta>?>(initialValue = null, key1 = vm.homeRows) {
        value = if (BuildConfig.TV) emptyList() else withContext(Dispatchers.Default) {
            pickBanners(vm.homeRows, System.currentTimeMillis() / 86_400_000L)
        }
    }
    LaunchedEffect(live, storedChecked) {
        if (!storedChecked) return@LaunchedEffect
        val l = live
        if (!BuildConfig.TV && l != null && l.isNotEmpty()) {
            if ((banners.isEmpty() || usingFallback) && chosen == null) {
                banners = l.shuffled(seed)
                usingFallback = false
                idx = 0
            }
            if (!usingFallback) {
                // Gravar o JSON das capas é pequeno, mas não precisa rodar na thread da interface.
                withContext(Dispatchers.IO) { BannerStore.save(ctx, l) }
            }
        }
    }
    // Deixa as capas seguintes em cache para a troca ser instantânea, sem concorrer
    // com a primeira imagem (que é pedida pela própria tela).
    LaunchedEffect(banners.map { it.id }) {
        if (BuildConfig.TV || banners.isEmpty()) return@LaunchedEffect
        val loader = ctx.imageLoader
        banners.forEach { m ->
            val url = Artwork.chain(m.background, m.poster, m.id, "background").firstOrNull() ?: return@forEach
            loader.enqueue(ImageRequest.Builder(ctx).data(url).crossfade(false).build())
        }
    }

    LaunchedEffect(start) {
        if (!start) return@LaunchedEffect
        // Celular: entrada um pouco mais curta e adiantada, para os perfis já
        // estarem se acomodando enquanto o logo da abertura some.
        intro.animateTo(1.8f, tween(if (BuildConfig.TV) 1300 else 1320, easing = LinearEasing))
    }
    // A capa já aparece enquanto a abertura ainda está saindo: nada de tela preta.
    LaunchedEffect(banners.isNotEmpty()) {
        if (banners.isNotEmpty()) bannerIn.animateTo(1f, tween(700, easing = EaseOut))
    }
    val textIn = remember { Animatable(0f) }
    LaunchedEffect(banners.isNotEmpty(), start) {
        if (banners.isNotEmpty()) {
            if (!start) delay(250)
            textIn.animateTo(1f, tween(650, easing = EaseOut))
        }
    }
    // Cada capa troca um pouco mais rápido que antes, mantendo a passagem suave.
    LaunchedEffect(banners.size, chosen, start) {
        if (!start || banners.size < 2 || chosen != null) return@LaunchedEffect
        delay(2800)
        while (true) {
            delay(4700)
            val n = banners.size
            if (n < 2) break
            idx = (idx + 1) % n
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            // Fundo lido só no desenho: o fade final não recompõe a tela inteira.
            .drawBehind { drawRect(Color.Black.copy(alpha = bgAlpha.value)) }
            .then(if (BuildConfig.TV) Modifier.focusProperties { canFocus = false } else Modifier)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { /* bloqueia o que está por baixo */ },
    ) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.toPx() }
        val hPx = with(density) { maxHeight.toPx() }
        val navInset = WindowInsets.navigationBars.getBottom(density)
        val panelH = 250.dp + with(density) { navInset.toDp() }
        val panelFrac = if (maxHeight > 0.dp) ((maxHeight - panelH) / maxHeight).coerceIn(0.25f, 0.85f) else 0.68f

        // ---- capa do topo
        // No celular a arte local de reserva fica sempre visível no topo (nunca preto);
        // as capas remotas entram por cima com fade assim que carregam, girando a cada
        // poucos segundos. Na TV o fundo continua preto liso.
        if (!BuildConfig.TV) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = uiAlpha.value }) {
                Box(Modifier.fillMaxWidth().fillMaxHeight(0.8f).clipToBounds()) {
                    Image(
                        painter = painterResource(R.drawable.picker_fallback),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (banners.isNotEmpty()) {
                        Box(Modifier.fillMaxSize().graphicsLayer { alpha = bannerIn.value }) {
                            Crossfade(
                                targetState = banners[idx.coerceIn(0, banners.size - 1)],
                                animationSpec = tween(1100, easing = FastOutSlowInEasing),
                                label = "capa",
                            ) { m ->
                                val zoom = remember(m.id) { Animatable(1f) }
                                LaunchedEffect(m.id) { zoom.animateTo(1.085f, tween(5600, easing = LinearEasing)) }
                                Box(Modifier.fillMaxSize().graphicsLayer { scaleX = zoom.value; scaleY = zoom.value }) {
                                    RemoteBanner(m, vm.title(m), Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                }
                // A arte some num degradê até o preto puro do fundo do app antes do painel de perfis.
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.5f),
                            panelFrac * 0.32f to Color.Transparent,
                            panelFrac * 0.58f to Color.Transparent,
                            panelFrac * 0.84f to Color.Black.copy(alpha = 0.72f),
                            panelFrac to Color.Black.copy(alpha = 0.96f),
                            1f to Color.Black,
                        ),
                    ),
                )
            }
        }

        // ---- título da capa + chamada + "Escolha o seu perfil" + perfis
        val profiles = vm.profiles
        val topRow = if (profiles.isEmpty()) listOf(Tile.Add) else profiles.take(3).map { Tile.Person(it) }
        val bottomRow = buildList<Tile> {
            profiles.drop(3).forEach { add(Tile.Person(it)) }
            if (profiles.isNotEmpty() && profiles.size < 5) add(Tile.Add)
            add(Tile.Edit)
        }
        // TV: uma única fileira — perfis, "+" e, logo ao lado dele, o lápis de gerenciar.
        val tvRow = buildList<Tile> {
            profiles.forEach { add(Tile.Person(it)) }
            if (profiles.size < 5) add(Tile.Add)
            if (profiles.isNotEmpty() && !editing) add(Tile.Edit)
        }
        val totalTiles = if (BuildConfig.TV) tvRow.size else topRow.size + bottomRow.size
        // Painel curvo do fundo dos perfis: domo raso (sobe ~14dp no centro) em cinza-escuro
        // neutro (como na referência), mais claro que o preto puro do fundo do app.
        // Os cartões e opções de perfil continuam com as próprias cores.
        if (!BuildConfig.TV) {
            Canvas(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .height(panelH)
                    .graphicsLayer { alpha = uiAlpha.value },
            ) {
                val w = size.width
                val rise = 14.dp.toPx()
                val path = Path().apply {
                    moveTo(0f, rise)
                    quadraticTo(w / 2f, -rise, w, rise)
                    lineTo(w, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                drawPath(
                    path,
                    Brush.verticalGradient(
                        0f to Color(0xFF1A1A1A),
                        0.28f to Color(0xFF1E1E1E),
                        0.60f to Color(0xFF232323),
                        1f to Color(0xFF2A2A2A),
                        startY = 0f,
                        endY = size.height,
                    ),
                )
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .then(if (BuildConfig.TV) Modifier.tvFocusGate(editTarget != null || createNew || guardianForCreate) else Modifier)
                .padding(bottom = with(density) { navInset.toDp() } + if (BuildConfig.TV) 18.dp else 8.dp),
            // Televisão: perfis no centro da tela, sobre o fundo preto.
            verticalArrangement = if (BuildConfig.TV) Arrangement.Center else Arrangement.Bottom,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (banners.isNotEmpty()) {
                Crossfade(
                    targetState = banners[idx.coerceIn(0, banners.size - 1)],
                    animationSpec = tween(700, easing = FastOutSlowInEasing),
                    modifier = Modifier.graphicsLayer { alpha = textIn.value * uiAlpha.value },
                    label = "titulo",
                ) { m ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Cover(
                            m.logo, vm.title(m), Modifier.fillMaxWidth(0.55f).height(64.dp),
                            id = m.id, kind = "logo", fit = true,
                            placeholder = {
                                Text(
                                    vm.title(m), color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold,
                                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                        val caption = when {
                            m.genres.isNotEmpty() -> m.genres.take(3).joinToString(" • ") { genrePt(it) }
                            !m.releaseInfo.isNullOrBlank() -> m.releaseInfo
                            else -> ""
                        }
                        if (caption.isNotEmpty()) {
                            Text(
                                caption, color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(22.dp))
            }
            Crossfade(
                targetState = editing,
                animationSpec = tween(320, easing = FastOutSlowInEasing),
                modifier = Modifier.graphicsLayer {
                    alpha = ((intro.value - 0.2f) / 0.5f).coerceIn(0f, 1f) * uiAlpha.value
                },
                label = "subtitulo",
            ) { ed ->
                Text(
                    if (BuildConfig.TV) (if (ed) "Gerenciar perfis:" else "Quem está assistindo?")
                    else if (ed) "Editar perfis" else "Escolha o seu perfil",
                    color = if (BuildConfig.TV) Color.White else Color(0xFFB3B3B3),
                    fontSize = if (BuildConfig.TV) 36.sp else 16.sp,
                    fontWeight = if (BuildConfig.TV) FontWeight.Medium else FontWeight.Normal,
                )
            }
            Spacer(Modifier.height(if (BuildConfig.TV) 16.dp else 26.dp))

            // Sempre duas fileiras, centralizadas: os perfis ocupam a de cima
            // (até 3, um ao lado do outro) e só descem quando passa disso — o
            // quarto fica exatamente abaixo do primeiro. Com um ou dois perfis a
            // fileira continua no centro da tela (nada jogado para o canto), e
            // Adicionar/Editar forma um grupo centralizado na fileira de baixo.
            var order = 0
            // No celular os tiles começam antes e terminam juntos, acompanhando o
            // fade do logo. Na TV ficam os mesmos tempos de sempre.
            val stagger = if (BuildConfig.TV) 0.07f else 0.04f
            val span = if (BuildConfig.TV) 0.7f else 0.58f
            (if (BuildConfig.TV) listOf(tvRow) else listOf(topRow, bottomRow)).forEach { row ->
                Row(
                    Modifier.fillMaxWidth().padding(bottom = if (BuildConfig.TV) 18.dp else 4.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    row.forEachIndexed { idx, t ->
                        if (idx > 0) Spacer(Modifier.width(if (BuildConfig.TV) 34.dp else 14.dp))
                        val myOrder = order++
                        // os de baixo/direita entram primeiro, subindo e ganhando opacidade
                        val d = (totalTiles - 1 - myOrder) * stagger
                        // intro.value é lido dentro do graphicsLayer: a animação de
                        // entrada roda só na fase de desenho, sem recompor os perfis.
                        Box(
                            Modifier.width(if (BuildConfig.TV) 136.dp else 106.dp).graphicsLayer {
                                val p = EaseOut.transform(((intro.value - d) / span).coerceIn(0f, 1f))
                                val fade = if (t is Tile.Person && t.name == chosen) 1f else uiAlpha.value
                                alpha = p * fade
                                translationY = (1f - p) * 34.dp.toPx()
                            },
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            TileView(
                                tile = t,
                                editing = editing,
                                hidden = t is Tile.Person && t.name == chosen,
                                modifier = if (BuildConfig.TV && myOrder == 0) Modifier.focusRequester(firstTileFocus) else Modifier,
                                onBounds = { n, r -> rects[n] = r },
                            ) {
                                if (chosen != null) return@TileView
                                when (t) {
                                    is Tile.Person -> when {
                                        editing && vm.profileNeedsPin(t.name) -> {
                                            input = ""; pinError = false; dialog = PickerDialog.Pin(t.name, edit = true)
                                        }
                                        editing -> { editPin = null; editTarget = t.name }
                                        vm.profileNeedsPin(t.name) && vm.profileCanUseBiometric(t.name) -> unlock(t.name)
                                        vm.profileNeedsPin(t.name) -> {
                                            input = ""; pinError = false; dialog = PickerDialog.Pin(t.name)
                                        }
                                        else -> { chosenBio = false; chosenPin = null; chosen = t.name }
                                    }
                                    Tile.Add -> beginCreate()
                                    Tile.Edit -> editing = !editing
                                }
                            }
                        }
                    }
                }
            }
            if (BuildConfig.TV && editing) {
                var doneFocused by remember { mutableStateOf(false) }
                Spacer(Modifier.height(14.dp))
                Text(
                    "Concluído",
                    color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .then(if (BuildConfig.TV) Modifier.focusRequester(doneFocus) else Modifier)
                        .onFocusChanged { doneFocused = it.isFocused }
                        .clip(RoundedCornerShape(4.dp))
                        .background(Gold)
                        .then(if (doneFocused) Modifier.border(3.dp, Color.White, RoundedCornerShape(4.dp)) else Modifier)
                        .clickable { editing = false }
                        .padding(horizontal = 40.dp, vertical = 12.dp),
                )
            }
        }

        // ---- tela "Editar perfil", por cima de tudo
        AnimatedVisibility(
            visible = editTarget != null,
            enter = slideInHorizontally(tween(320, easing = FastOutSlowInEasing)) { it / 5 } + fadeIn(tween(260)),
            exit = slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { it / 5 } + fadeOut(tween(220)),
        ) {
            shownEdit?.let { n ->
                key(n, editPin) {
                    EditProfileScreen(vm, n, pin = editPin) {
                        editTarget = null
                        shownEdit = null
                        editPin = null
                        editing = false
                    }
                }
            }
        }
        // ---- criar perfil novo (tela cheia, igual editar perfil)
        AnimatedVisibility(
            visible = createNew,
            enter = slideInHorizontally(tween(320, easing = FastOutSlowInEasing)) { it / 5 } + fadeIn(tween(260)),
            exit = slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { it / 5 } + fadeOut(tween(220)),
        ) {
            if (createNew) {
                EditProfileScreen(
                    vm, profileName = "", onBack = { createNew = false; createPin = null },
                    create = true, onCreated = {}, guardianPin = createPin,
                )
            }
        }

        // ---- avatar escolhido: vai ao centro e depois voa até a aba do perfil
        val who = chosen
        if (who != null) {
            val r = rects[who]
            if (r != null) {
                val startC = r.center
                val midC = androidx.compose.ui.geometry.Offset(wPx / 2f, hPx * 0.46f)
                val itemW = (wPx - with(density) { 32.dp.toPx() }) / 4f
                // Celular: voa até a aba Minha Netcine embaixo. Televisão: voa
                // até o item do perfil na faixa lateral (46dp da esquerda).
                val navC = if (BuildConfig.TV) {
                    androidx.compose.ui.geometry.Offset(
                        with(density) { 79.dp.toPx() },
                        with(density) { 39.dp.toPx() },
                    )
                } else {
                    androidx.compose.ui.geometry.Offset(
                        wPx - with(density) { 16.dp.toPx() } - itemW / 2f,
                        hPx - navInset - with(density) { 32.dp.toPx() },
                    )
                }
                val sMid = 176f / 78f
                val sNav = 26f / 78f
                val sizePx = with(density) { AVATAR.toPx() }
                // Posição, escala e alpha são lidos no offset/graphicsLayer: o
                // avatar voa a 60 fps sem recompor a tela de perfis a cada quadro.
                Box(
                    Modifier
                        .offset {
                            val f = fly.value
                            val s = sel.value
                            val cx = if (f > 0f) lerp(midC.x, navC.x, f) else lerp(startC.x, midC.x, s)
                            val cy = if (f > 0f) lerp(midC.y, navC.y, f) else lerp(startC.y, midC.y, s)
                            IntOffset((cx - sizePx / 2f).roundToInt(), (cy - sizePx / 2f).roundToInt())
                        }
                        .size(AVATAR)
                        .graphicsLayer {
                            val f = fly.value
                            val s = sel.value
                            val sc = if (f > 0f) lerp(sMid, sNav, f) else lerp(1f, sMid, s)
                            scaleX = sc
                            scaleY = sc
                            alpha = if (f > 0.88f) 1f - (f - 0.88f) / 0.12f else 1f
                        },
                ) { ProfileAvatar(who, AVATAR) }
            }
        }
    }

    // ---- sequência da escolha
    LaunchedEffect(chosen) {
        val name = chosen ?: return@LaunchedEffect
        coroutineScope {
            val f = async { uiAlpha.animateTo(0f, tween(300, easing = FastOutSlowInEasing)) }
            val s = async { sel.animateTo(1f, tween(560, easing = CubicBezierEasing(0.32f, 0f, 0.2f, 1f))) }
            f.await(); s.await()
        }
        // Entra no perfil e começa a revelar a tela de trás enquanto o avatar
        // ainda voa até a barra; a sequência inteira fica ágil, sem travar.
        delay(380)
        if (!vm.user?.name.equals(name, true)) {
            val entered = if (chosenBio) vm.enterProfileWithBiometric(name) else vm.enterProfile(name, chosenPin)
            if (!entered) {
                // Entrada recusada: restaura o seletor em vez de escondê-lo e deixar a tela preta.
                uiAlpha.snapTo(1f)
                sel.snapTo(0f)
                chosen = null
                chosenPin = null
                chosenBio = false
                return@LaunchedEffect
            }
        } else {
            vm.showProfileSheet = false
            vm.goHome()
        }
        coroutineScope {
            val f = async { fly.animateTo(1f, tween(720, easing = EaseMove)) }
            val b = async { delay(140); bgAlpha.animateTo(0f, tween(620, easing = FastOutSlowInEasing)) }
            f.await(); b.await()
        }
        onFinished()
    }

    // ---- criar perfil / PIN
    val dlg = dialog
    if (dlg is PickerDialog.Add) {
        if (BuildConfig.TV) {
            LaunchedEffect(choosing) {
                delay(80)
                runCatching { addFocus.requestFocus() }
            }
        }
        AlertDialog(
            onDismissRequest = { dialog = null },
            containerColor = Color(0xFF2B2B2B),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text(if (choosing) "Escolha um ícone" else "Adicionar perfil", fontWeight = FontWeight.Bold) },
            text = {
                if (choosing) {
                    // Segundo passo: todos os bonequinhos e a foto da galeria.
                    // Tocar em um volta para a tela do nome já com ele escolhido.
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.focusRequester(addFocus).clickable { choosing = false }.padding(bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LIcon("back", Color.White, 20.dp)
                            Text(
                                "Voltar", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                        Column(
                            Modifier.fillMaxWidth().height(300.dp).verticalScroll(rememberScrollState()),
                        ) {
                            val cells: List<Int> = listOf(-1) + AVATAR_PRESETS.indices.toList()
                            cells.chunked(4).forEach { rowCells ->
                                Row(
                                    Modifier.fillMaxWidth().padding(bottom = 14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    rowCells.forEach { i ->
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            if (i == -1) {
                                                Box(
                                                    Modifier.size(64.dp).clip(RoundedCornerShape(14.dp))
                                                        .background(Color(0xFF3A3A3A))
                                                        .then(
                                                            if (newPhoto != null) Modifier.border(3.dp, Color.White, RoundedCornerShape(14.dp))
                                                            else Modifier,
                                                        )
                                                        .clickable { galleryPick.launch("image/*") },
                                                    contentAlignment = Alignment.Center,
                                                ) { LIcon("plus", Color.White, 26.dp) }
                                                Text(
                                                    "Galeria", color = Muted, fontSize = 11.sp,
                                                    modifier = Modifier.padding(top = 5.dp),
                                                )
                                            } else {
                                                val pr = AVATAR_PRESETS[i]
                                                val sel = newPhoto == null && newPreset == i
                                                Box(
                                                    Modifier
                                                        .then(if (sel) Modifier.border(3.dp, Color.White, RoundedCornerShape(14.dp)) else Modifier)
                                                        .clickable { newPreset = i; newPhoto = null; choosing = false },
                                                ) { AvatarArt(pr.top, pr.bottom, pr.face, 64.dp, corner = 0.24f) }
                                                Spacer(Modifier.height(19.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Primeiro passo: nome + o avatar sorteado da vez (lápis no
                    // canto inferior direito). Tocar em qualquer parte do avatar
                    // abre a escolha. Janela baixa: o nome nunca fica fora da tela.
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.clickable { choosing = true }) {
                            val uri = newPhoto
                            if (uri != null) {
                                AsyncImage(
                                    model = uri,
                                    contentDescription = "Foto do perfil",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(96.dp).clip(RoundedCornerShape(22.dp)),
                                )
                            } else {
                                val pr = AVATAR_PRESETS[newPreset]
                                AvatarArt(pr.top, pr.bottom, pr.face, 96.dp, corner = 0.24f)
                            }
                            Box(
                                Modifier.align(Alignment.BottomEnd).offset(x = 5.dp, y = 5.dp)
                                    .size(29.dp).clip(RoundedCornerShape(7.dp)).background(Color.White),
                                contentAlignment = Alignment.Center,
                            ) { LIcon("edit", Color.Black, 18.dp) }
                        }
                        Spacer(Modifier.height(9.dp))
                        Text("Toque no avatar para trocar", color = Muted, fontSize = 12.5.sp)
                        Spacer(Modifier.height(16.dp))
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it.take(20) },
                            singleLine = true,
                            label = { Text("Nome do perfil") },
                            modifier = Modifier.fillMaxWidth().focusRequester(addFocus),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = if (BuildConfig.TV) Color.White else Gold, unfocusedBorderColor = Muted,
                                focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Gold,
                            ),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = {
                    val created = ProfilePrefs.normalizeName(input)
                    if (created.isNotEmpty() && vm.createProfile(created, createPin)) {
                        val uri = newPhoto
                        if (uri != null) {
                            createScope.launch {
                                withContext(Dispatchers.IO) { ProfilePrefs.savePhoto(ctx, created, uri) }
                            }
                        } else {
                            ProfilePrefs.setAvatar(created, "p$newPreset")
                        }
                        createPin = null
                        dialog = null
                    }
                }) {
                    Text("Salvar", color = Gold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = { TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = { dialog = null }) { Text("Cancelar", color = Color.White) } },
        )
    }
    if (dlg is PickerDialog.Pin) {
        val initialLock = remember(dlg) {
            vm.pinLockedMs(dlg.name).takeIf { it > 0L }?.let { vm.pinLockedText(it) }
        }
        LaunchedEffect(dlg) {
            pinError = initialLock != null
            pinMessage = initialLock
            if (BuildConfig.TV) {
                delay(80)
                runCatching { pinFocus.requestFocus() }
            }
        }
        AlertDialog(
            onDismissRequest = { dialog = null },
            containerColor = Color(0xFF2B2B2B),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text("Perfil bloqueado", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it.filter(Char::isDigit).take(4); pinError = false; pinMessage = null },
                        singleLine = true,
                        isError = pinError,
                        label = { Text("PIN de 4 dígitos") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = if (BuildConfig.TV) Modifier.focusRequester(pinFocus) else Modifier,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = if (BuildConfig.TV) Color.White else Gold, unfocusedBorderColor = Muted,
                            focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Gold,
                        ),
                    )
                    if (pinError) Text(pinMessage ?: "PIN incorreto.", color = Color(0xFFFF6B6B), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                }
            },
            confirmButton = {
                TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = {
                    when (val r = vm.verifyProfilePin(dlg.name, input)) {
                        is PinResult.Ok -> {
                            dialog = null
                            if (dlg.edit) { editPin = input; editTarget = dlg.name }
                            else { chosenBio = false; chosenPin = input; chosen = dlg.name }
                        }
                        is PinResult.Locked -> {
                            pinError = true; pinMessage = vm.pinLockedText(r.remainingMs); input = ""
                        }
                        is PinResult.Wrong -> {
                            pinError = true; pinMessage = null; input = ""
                        }
                    }
                }) { Text(if (dlg.edit) "Continuar" else "Entrar", color = Gold, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), onClick = { dialog = null }) { Text("Cancelar", color = Color.White) } },
        )
    }
    if (guardianForCreate) {
        GuardianPinDialog(
            vm = vm,
            onDismiss = { guardianForCreate = false },
            onOk = { pin ->
                guardianForCreate = false
                createPin = pin
                createNew = true
            },
        )
    }
}

@Composable
private fun TileView(
    tile: Tile,
    editing: Boolean,
    hidden: Boolean,
    modifier: Modifier = Modifier,
    onBounds: (String, Rect) -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val tileShape = RoundedCornerShape(14.dp)
    Column(
        modifier.graphicsLayer { alpha = if (hidden) 0f else 1f }
            .onFocusChanged { focused = it.isFocused }
            .then(if (BuildConfig.TV && focused) Modifier.border(3.dp, Color.White, tileShape) else Modifier)
            .clip(tileShape).clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(AVATAR),
            contentAlignment = Alignment.Center,
        ) {
            when (tile) {
                is Tile.Person -> {
                    Box(Modifier.onGloballyPositioned { onBounds(tile.name, it.boundsInRoot()) }) {
                        ProfileAvatar(tile.name, AVATAR)
                    }
                    if (editing) {
                        val shape = RoundedCornerShape(AVATAR * 0.24f)
                        Box(
                            Modifier.size(AVATAR).clip(shape).background(Color.Black.copy(alpha = 0.66f))
                                .border(1.5.dp, Color.White.copy(alpha = 0.38f), shape),
                            contentAlignment = Alignment.Center,
                        ) { LIcon("edit", Color.White, 30.dp, stroke = 2.2f) }
                    }
                }
                Tile.Add -> Box(
                    Modifier.size(AVATAR).clip(RoundedCornerShape(AVATAR * 0.24f)).background(Color.White.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) { LIcon("plus", Color.White, 34.dp) }
                Tile.Edit -> Box(
                    Modifier.size(AVATAR).clip(RoundedCornerShape(AVATAR * 0.24f))
                        .background(if (editing) Color(0xFF505050) else Color.White.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) { if (editing) LIcon("close", Color.White, 30.dp, stroke = 2.4f) else LIcon("edit", Color.White, 30.dp) }
            }
        }
        Text(
            when (tile) {
                is Tile.Person -> tile.name
                Tile.Add -> "Adicionar"
                Tile.Edit -> if (editing) "Pronto" else if (BuildConfig.TV) "Gerenciar" else "Editar"
            },
            color = Color.White.copy(alpha = 0.92f),
            fontSize = if (BuildConfig.TV) 19.sp else 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 7.dp).graphicsLayer { alpha = 1f },
        )
    }
}
