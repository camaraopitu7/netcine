package com.lumen.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lumen.app.AppViewModel
import com.lumen.app.Artwork
import com.lumen.app.AvatarHistoryItem
import com.lumen.app.BuildConfig
import com.lumen.app.ContentFilter
import com.lumen.app.HomeRow
import com.lumen.app.IconCast
import com.lumen.app.Meta
import com.lumen.app.ProfilePrefs
import com.lumen.app.Recs
import com.lumen.app.SearchRank
import com.lumen.app.UserData
import com.lumen.app.dedupeMetas
import com.lumen.app.metaStateKey
import com.lumen.app.normalizeStateKey
import com.lumen.app.toMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.pow
import kotlin.random.Random

private val PickerSubText = Color(0xFFB5B5B5)
private val PickerTileBg = Color(0xFF242424)

/**
 * Séries populares com IMDb confirmado: garantem títulos com personagens reais mesmo em um
 * perfil novo, sem add-ons de séries instalados ou sem histórico. A ordem em que aparecem
 * continua sendo sorteada de forma própria para cada perfil.
 */
private val PickerFallbackTitles: List<Meta> = listOf(
    "tt4574334" to "Stranger Things",
    "tt6468322" to "La Casa de Papel",
    "tt5753856" to "Dark",
    "tt0903747" to "Breaking Bad",
    "tt3032476" to "Better Call Saul",
    "tt0944947" to "Game of Thrones",
    "tt0108778" to "Friends",
    "tt0141842" to "The Sopranos",
    "tt0386676" to "The Office",
    "tt0898266" to "The Big Bang Theory",
    "tt0411008" to "Lost",
    "tt3107288" to "The Flash",
    "tt2193021" to "Arrow",
    "tt1520211" to "The Walking Dead",
    "tt2356777" to "Mr. Robot",
    "tt0455275" to "Prison Break",
    "tt1475582" to "Sherlock",
    "tt0773262" to "Dexter",
    "tt0460681" to "Supernatural",
    "tt2741602" to "The Blacklist",
    "tt2306299" to "Vikings",
    "tt2442560" to "Peaky Blinders",
    "tt5180504" to "The Witcher",
    "tt1856010" to "House of Cards",
    "tt1586680" to "Shameless",
    "tt0285331" to "24 Horas",
    "tt0460649" to "How I Met Your Mother",
    "tt2707408" to "Narcos",
    "tt0185906" to "Band of Brothers",
    "tt0098904" to "Seinfeld",
    "tt0121955" to "South Park",
    "tt1844624" to "American Horror Story",
    "tt1837492" to "13 Reasons Why",
    "tt3322312" to "Demolidor",
    "tt4236770" to "Yellowstone",
    "tt5071412" to "Ozark",
    "tt1442437" to "Modern Family",
    "tt0290978" to "The Office (Reino Unido)",
).map { (id, title) -> Meta(id = id, type = "series", name = title) }

/**
 * Seletor personalizado de ícones ("Escolha um ícone").
 *
 * - Os clássicos: carinhas prontas (ordem própria de cada perfil) + Galeria.
 * - Histórico: os últimos ícones usados por este perfil.
 * - Linhas por título: somente séries com foto real de personagem confirmada no TVmaze
 *   ("Só personagens confirmados"), com o logotipo oficial do título quando disponível e
 *   arte estilizada própria como reserva.
 * - A ordem dos títulos vem do que o perfil assiste agora, já assistiu, curtiu, salvou e dos
 *   gêneros que consome; cada perfil recebe uma seleção diferente.
 * - Começa com ~14 linhas, acrescenta mais 6 ao chegar perto do fim e busca mais catálogos
 *   quando o pool local acaba, então a rolagem continua aparecendo mais títulos.
 */
@Composable
fun IconPickerScreen(
    vm: AppViewModel,
    profileName: String,
    create: Boolean,
    currentSpec: String?,
    history: List<AvatarHistoryItem>,
    photoModel: Any?,
    onPicked: (AvatarHistoryItem) -> Unit,
    onGallery: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    val state = remember(profileName, create) { IconPickerState() }
    val firstFocus = remember { FocusRequester() }
    if (BuildConfig.TV) {
        LaunchedEffect(Unit) {
            delay(90)
            runCatching { firstFocus.requestFocus() }
        }
    }
    // Perfil novo ainda não tem dados: a seleção vem dos catálogos e do sorteio próprio
    // desta criação; perfis existentes usam o histórico e o gosto guardados neles.
    val seedKey = remember(profileName, create) {
        if (create) "novo:${Random.nextLong()}" else profileName.lowercase()
    }
    val historyItems = remember(history, currentSpec) {
        if (history.isNotEmpty()) history
        else if (!currentSpec.isNullOrBlank()) {
            val label = when {
                currentSpec == "photo" -> "Galeria"
                currentSpec.startsWith("icon|") -> "Personagem"
                else -> "Clássico"
            }
            listOf(AvatarHistoryItem(currentSpec, label))
        } else emptyList()
    }

    LaunchedEffect(profileName, create) {
        val data = if (create) null else vm.userDataOf(profileName)
        val activeName = vm.user?.name
        val useRecs = !create && activeName != null && activeName.equals(profileName, ignoreCase = true)
        val recs = if (useRecs) vm.recs else emptyList()
        val rows = vm.homeRows
        val candidates = withContext(Dispatchers.Default) {
            IconPickerPlanner.rank(seedKey, data, recs, rows)
        }
        state.start(candidates)
    }

    val listState = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(nearEnd, state.rows.size, state.loadingMore, state.exhausted, state.moreError) {
        if (nearEnd && !state.loadingMore && !state.exhausted && !state.moreError) {
            state.appendMore(scope, vm)
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, top = 8.dp, end = 14.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onBack).tvFocusRing(CircleShape),
                contentAlignment = Alignment.Center,
            ) { LIcon("back", Color.White, 26.dp) }
            Text(
                "Escolha um ícone",
                color = Color.White,
                fontSize = 24.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp),
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 36.dp),
        ) {
            item(key = "classics_header") { PickerSectionTitle("Os clássicos") }
            item(key = "classics_row") {
                ClassicsRow(
                    seed = seedKey,
                    currentSpec = currentSpec,
                    firstFocus = if (BuildConfig.TV) firstFocus else null,
                    onPick = onPicked,
                    onGallery = onGallery,
                )
            }
            if (historyItems.isNotEmpty()) {
                item(key = "history_header") { PickerSectionTitle("Histórico") }
                item(key = "history_row") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(historyItems, key = { "h_${it.spec}" }) { item ->
                            HistoryTile(
                                item = item,
                                selected = currentSpec == item.spec,
                                photoModel = if (item.spec == "photo") photoModel else null,
                                onClick = { onPicked(item) },
                            )
                        }
                    }
                }
            }

            if (state.initializing) {
                item(key = "loading_initial") { PickerTitleSkeleton() }
            } else {
                items(state.rows, key = { "row_${metaStateKey(it)}" }) { meta ->
                    PickerTitleRow(
                        meta = meta,
                        title = vm.title(meta),
                        currentSpec = currentSpec,
                        onPick = onPicked,
                        onEmpty = { key -> state.removeRow(key, scope, vm) },
                    )
                }
            }

            if (state.loadingMore) {
                item(key = "more_loading") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.White.copy(alpha = 0.7f),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("Carregando mais títulos…", color = PickerSubText, fontSize = 13.sp)
                    }
                }
            }
            if (state.moreError) {
                item(key = "more_error") {
                    Box(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                state.retryMore(scope, vm)
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "Não consegui carregar mais títulos agora. Toque para tentar de novo.",
                            color = PickerSubText,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
            if (!state.initializing && state.rows.isEmpty() && !state.loadingMore) {
                item(key = "empty") {
                    Text(
                        "Nenhum título com personagens disponível agora. Volte quando estiver com internet ou depois de assistir algumas séries.",
                        color = PickerSubText,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 26.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerSectionTitle(text: String) {
    Text(
        text,
        color = Color.White,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 10.dp),
    )
}

@Composable
private fun ClassicsRow(
    seed: String,
    currentSpec: String?,
    firstFocus: FocusRequester?,
    onPick: (AvatarHistoryItem) -> Unit,
    onGallery: () -> Unit,
) {
    val order = remember(seed) {
        AVATAR_PRESETS.indices.shuffled(Random(seed.hashCode()))
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "gallery") {
            val shape = RoundedCornerShape(14.dp)
            Box(
                Modifier.size(80.dp)
                    .then(if (firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier)
                    .clip(shape)
                    .background(Color(0xFF2A2A2A))
                    .clickable(onClick = onGallery)
                    .tvFocusRing(shape),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LIcon("plus", Color.White, 28.dp)
                    Text("Galeria", color = Color(0xFFBFBFBF), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
                if (currentSpec == "photo") {
                    Box(Modifier.fillMaxSize().border(2.5.dp, Color.White, shape))
                }
            }
        }
        items(order, key = { "classic_$it" }) { idx ->
            val pr = AVATAR_PRESETS[idx]
            val spec = "p$idx"
            val shape = RoundedCornerShape(14.dp)
            Box(
                Modifier.size(80.dp)
                    .clip(shape)
                    .clickable { onPick(AvatarHistoryItem(spec, "Clássico")) }
                    .tvFocusRing(shape),
            ) {
                AvatarArt(pr.top, pr.bottom, pr.face, 80.dp, corner = 0.175f)
                if (currentSpec == spec) {
                    Box(Modifier.fillMaxSize().border(2.5.dp, Color.White, shape))
                }
            }
        }
    }
}

@Composable
private fun HistoryTile(
    item: AvatarHistoryItem,
    selected: Boolean,
    photoModel: Any?,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier.size(80.dp)
            .clip(shape)
            .clickable(onClick = onClick)
            .tvFocusRing(shape),
    ) {
        AvatarSpecArt(
            spec = item.spec,
            size = 80.dp,
            corner = 0.175f,
            photoModel = photoModel,
            photoCacheKey = photoModel?.toString(),
            seed = item.title ?: item.label,
        )
        if (selected) {
            Box(Modifier.fillMaxSize().border(2.5.dp, Color.White, shape))
        }
    }
}

@Composable
private fun PickerTitleRow(
    meta: Meta,
    title: String,
    currentSpec: String?,
    onPick: (AvatarHistoryItem) -> Unit,
    onEmpty: (String) -> Unit,
) {
    val key = remember(meta) { metaStateKey(meta) }
    var loaded by remember(key) { mutableStateOf<IconCast.Loaded?>(null) }
    var failed by remember(key) { mutableStateOf(false) }
    var attempt by remember(key) { mutableIntStateOf(0) }
    var removed by remember(key) { mutableStateOf(false) }

    LaunchedEffect(key, attempt) {
        failed = false
        when (val result = IconCast.load(meta)) {
            is IconCast.Result.Ok -> {
                if (result.loaded.characters.isEmpty()) {
                    if (!removed) {
                        removed = true
                        onEmpty(key)
                    }
                } else {
                    loaded = result.loaded
                }
            }
            IconCast.Result.Missing -> {
                if (!removed) {
                    removed = true
                    onEmpty(key)
                }
            }
            IconCast.Result.Error -> failed = true
        }
    }
    if (removed) return

    val imdb = remember(meta) { Artwork.imdbId(meta.id) }
    val logoUrl = remember(meta, loaded, imdb) {
        loaded?.logo?.takeIf { it.isNotBlank() }
            ?: meta.logo?.takeIf { it.isNotBlank() }
            ?: Artwork.logoFallbacks(imdb).firstOrNull()
    }
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        PickerTitleLogo(
            title = title,
            logoUrl = logoUrl,
            modifier = Modifier.padding(horizontal = 18.dp),
        )
        Spacer(Modifier.height(6.dp))
        val chars = loaded?.characters
        when {
            chars != null -> {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(chars, key = { it.url }) { ch ->
                        val item = AvatarHistoryItem(
                            spec = "icon|${ch.url}",
                            label = ch.name,
                            title = title,
                        )
                        CharacterTile(
                            character = ch,
                            selected = currentSpec == item.spec,
                            onClick = { onPick(item) },
                        )
                    }
                }
            }
            failed -> {
                Text(
                    "Não foi possível carregar os personagens agora. Toque para tentar de novo.",
                    color = PickerSubText,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier
                        .padding(horizontal = 18.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { attempt++ }
                        .padding(vertical = 10.dp),
                )
            }
            else -> {
                Row(
                    Modifier.padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    repeat(5) { SkeletonTile() }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun PickerTitleLogo(
    title: String,
    logoUrl: String?,
    modifier: Modifier = Modifier,
) {
    var failed by remember(logoUrl) { mutableStateOf(false) }
    Box(modifier.fillMaxWidth().heightIn(min = 34.dp, max = 44.dp), contentAlignment = Alignment.CenterStart) {
        if (logoUrl != null && !failed) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(logoUrl).crossfade(true).build(),
                contentDescription = title,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart,
                onError = { failed = true },
                modifier = Modifier.fillMaxWidth().height(38.dp),
            )
        } else {
            StylizedTitle(title)
        }
    }
}

/** Arte local de reserva para títulos sem logotipo carregado: tipografia e cor próprias do título. */
@Composable
private fun StylizedTitle(title: String) {
    val accents = remember {
        listOf(
            Color(0xFFE50914), Color(0xFFFFD60A), Color(0xFF4DA6FF),
            Color(0xFF2EC4B6), Color(0xFFF72585), Color.White,
        )
    }
    val h = title.hashCode()
    val accent = accents[(h and 0x7fffffff) % accents.size]
    val serif = ((h ushr 3) and 1) == 0
    val spaced = ((h ushr 5) and 1) == 0
    Text(
        title.uppercase(),
        color = accent,
        fontSize = 21.sp,
        lineHeight = 24.sp,
        fontWeight = if (spaced) FontWeight.Black else FontWeight.ExtraBold,
        fontStyle = if (serif) FontStyle.Italic else FontStyle.Normal,
        fontFamily = if (serif) FontFamily.Serif else FontFamily.SansSerif,
        letterSpacing = if (spaced) 2.sp else 0.4.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun CharacterTile(
    character: IconCast.Character,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.size(84.dp)
            .clip(shape)
            .background(PickerTileBg)
            .clickable(onClick = onClick)
            .tvFocusRing(shape),
    ) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(character.url)
                .crossfade(true)
                .build(),
            contentDescription = character.name,
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter,
            modifier = Modifier.fillMaxSize(),
        )
        if (selected) {
            Box(Modifier.fillMaxSize().border(2.5.dp, Color.White, shape))
        }
    }
}

@Composable
private fun SkeletonTile(size: Dp = 84.dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(Color(0xFF1B1B1B)),
    )
}

@Composable
private fun PickerTitleSkeleton() {
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Box(
            Modifier.padding(horizontal = 18.dp).width(140.dp).height(30.dp)
                .clip(RoundedCornerShape(8.dp)).background(Color(0xFF1B1B1B)),
        )
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            repeat(5) { SkeletonTile() }
        }
        Spacer(Modifier.height(8.dp))
    }
}

private class IconPickerState {
    var initializing by mutableStateOf(true)
        private set
    var rows by mutableStateOf<List<Meta>>(emptyList())
        private set
    var loadingMore by mutableStateOf(false)
        private set
    var exhausted by mutableStateOf(false)
        private set
    var moreError by mutableStateOf(false)
        private set

    private var queue: ArrayDeque<Meta> = ArrayDeque()
    private val seen = HashSet<String>()
    private var nextSkip = 20

    fun start(candidates: List<Meta>) {
        queue = ArrayDeque(candidates)
        seen.clear()
        rows = emptyList()
        nextSkip = 20
        loadingMore = false
        exhausted = false
        moreError = false
        fillRows(14)
        initializing = false
    }

    private fun fillRows(want: Int): Boolean {
        val out = rows.toMutableList()
        while (out.size < want && queue.isNotEmpty()) {
            val m = queue.removeFirst()
            val k = metaStateKey(m)
            if (k in seen) continue
            seen += k
            out += m
        }
        rows = out
        exhausted = out.size < want && queue.isEmpty()
        return out.size > 0
    }

    fun appendMore(scope: CoroutineScope, vm: AppViewModel) {
        if (loadingMore || moreError || exhausted) return
        if (queue.isNotEmpty()) {
            fillRows(rows.size + 6)
            return
        }
        loadingMore = true
        scope.launch {
            val more = runCatching { vm.moreIconTitles(nextSkip) }.getOrNull()
            nextSkip += 20
            if (more == null) {
                moreError = true
                loadingMore = false
                return@launch
            }
            val fresh = more.filter { m ->
                m.type == "series" && Artwork.imdbId(m.id) != null &&
                    !Artwork.isChannel(m) && !ContentFilter.isGame(m.id, m.name) &&
                    m.name.isNotBlank() && metaStateKey(m) !in seen
            }
            queue.addAll(fresh)
            fillRows(rows.size + 6)
            loadingMore = false
            if (fresh.isEmpty() && queue.isEmpty()) exhausted = true
        }
    }

    fun retryMore(scope: CoroutineScope, vm: AppViewModel) {
        if (loadingMore) return
        moreError = false
        exhausted = false
        appendMore(scope, vm)
    }

    fun removeRow(metaKey: String, scope: CoroutineScope, vm: AppViewModel) {
        val before = rows.size
        rows = rows.filterNot { metaStateKey(it) == metaKey }
        if (rows.size == before) return
        if (queue.isNotEmpty()) {
            fillRows(rows.size + 1)
        } else if (!moreError) {
            // Pede imediatamente mais um título para repor o lugar do que não tinha elenco.
            if (!exhausted) appendMore(scope, vm) else retryMore(scope, vm)
        }
    }
}

/** Monta a fila de títulos do seletor de acordo com o perfil. */
internal object IconPickerPlanner {
    private const val DAY_MS = 86_400_000.0

    fun rank(
        profileKey: String,
        u: UserData?,
        recs: List<Meta>,
        homeRows: List<HomeRow>,
        now: Long = System.currentTimeMillis(),
    ): List<Meta> {
        val rawPool = ArrayList<Meta>()
        if (u != null) {
            rawPool += u.history.values.map { it.toMeta() }
            rawPool += u.list.map { it.toMeta() }
            rawPool += u.ratedTitles.map { it.toMeta() }
            rawPool += u.trailers.map { it.toMeta() }
        }
        if (recs.isNotEmpty()) rawPool += recs
        rawPool += homeRows.flatMap { it.items }
        rawPool += PickerFallbackTitles
        val pool = dedupeMetas(rawPool.filter { !ContentFilter.isGame(it.id, it.name) })
        val aff = if (u != null) Recs.affinity(u, now, pool) else emptyMap()

        val histByKey = HashMap<String, MutableList<com.lumen.app.WatchEntry>>()
        u?.history?.values?.forEach { e ->
            val m = e.toMeta()
            val k1 = metaStateKey(m)
            histByKey.getOrPut(k1) { ArrayList() }.add(e)
            val k2 = normalizeStateKey(e.id)
            if (k2 != k1) histByKey.getOrPut(k2) { ArrayList() }.add(e)
        }
        val listKeys = HashSet<String>()
        u?.list?.forEach { listKeys += metaStateKey(it.toMeta()); listKeys += normalizeStateKey(it.id) }
        val trailerKeys = HashSet<String>()
        u?.trailers?.forEach { trailerKeys += metaStateKey(it.toMeta()); trailerKeys += normalizeStateKey(it.id) }

        val recIndex = HashMap<String, Int>()
        recs.forEachIndexed { index, m -> if (!recIndex.containsKey(metaStateKey(m))) recIndex[metaStateKey(m)] = index }

        val seed = profileKey.trim().lowercase().hashCode()
        fun decay(t: Long): Double =
            0.5.pow(((now - t).coerceAtLeast(0L)) / DAY_MS / 45.0)

        fun score(m: Meta): Double {
            val key = metaStateKey(m)
            var s = 0.0
            val entries = histByKey[key]
            if (!entries.isNullOrEmpty()) {
                val active = entries.filter { !it.done && it.pos > 15_000L }
                if (active.isNotEmpty()) {
                    val e = active.maxByOrNull { it.t }!!
                    val frac = if (e.dur > 0L) (e.pos.toFloat() / e.dur).coerceIn(0f, 1f) else 0f
                    s += 20.0 + 3.0 * frac + 4.0 * decay(e.t)
                } else {
                    val e = entries.maxByOrNull { it.t }!!
                    val frac = if (e.dur > 0L) (e.pos.toFloat() / e.dur).coerceIn(0f, 1f) else 0f
                    val dropped = frac < 0.08f && now - e.t > 2L * 86_400_000L
                    if (dropped) s -= 1.0 else s += 5.0 + 1.5 * decay(e.t)
                }
            }
            val r = u?.ratings?.get(key) ?: u?.ratings?.get(normalizeStateKey(m.id)) ?: 0
            s += when (r) {
                2 -> 14.0
                1 -> 8.0
                -1 -> -22.0
                else -> 0.0
            }
            if (key in listKeys || normalizeStateKey(m.id) in listKeys) s += 4.0
            if (key in trailerKeys || normalizeStateKey(m.id) in trailerKeys) s += 1.5

            var genreScore = 0.0
            m.genres.forEach { genreScore += aff[it] ?: 0.0 }
            s += genreScore * 6.0
            s += (aff["type:${m.type}"] ?: 0.0) * 2.0
            recIndex[key]?.let { index ->
                s += 2.5 * (1.0 - index.toDouble() / recs.size.coerceAtLeast(1))
            }
            s += stableJitter(seed, m.id)
            return s
        }

        val ranked = pool
            .filter { m ->
                m.type == "series" && !Artwork.isChannel(m) &&
                    !ContentFilter.isGame(m.id, m.name) && m.name.isNotBlank() &&
                    Artwork.imdbId(m.id) != null
            }
            .sortedByDescending(::score)

        val out = ArrayList<Meta>()
        val seenKeys = HashSet<String>()
        val seenNames = HashSet<String>()
        for (m in ranked) {
            if (!seenKeys.add(metaStateKey(m))) continue
            val nameKey = SearchRank.norm(m.name)
            if (nameKey.isNotBlank() && !seenNames.add(nameKey)) continue
            out += m
        }
        return out
    }

    private fun stableJitter(seed: Int, id: String): Double {
        var h = seed * 31 + id.hashCode()
        h = h xor (h ushr 16)
        h *= 0x45d9f3b
        h = h xor (h ushr 16)
        return ((h and 0x7fffffff) % 2001) / 1000.0 - 1.0
    }
}
