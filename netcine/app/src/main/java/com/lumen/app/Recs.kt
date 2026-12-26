package com.lumen.app

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

fun SavedTitle.toMeta() = Titles.localizeMeta(Meta(
    id = id, type = type, name = name, poster = Artwork.poster(poster),
    background = Artwork.background(background), genres = genres, releaseInfo = releaseInfo,
    ageRating = ageRating,
))
fun WatchEntry.toMeta() = Titles.localizeMeta(Meta(
    id = id, type = type, name = name, poster = Artwork.poster(poster),
    background = Artwork.background(background), genres = genres, releaseInfo = releaseInfo,
    ageRating = ageRating,
))

/** Chave canônica do título guardado, independente do id do add-on de origem. */
fun SavedTitle.canonicalStateKey(): String = metaStateKey(toMeta())
fun WatchEntry.canonicalStateKey(): String = metaStateKey(toMeta())

/** Chave canônica do episódio (ou do filme) no histórico: não colide episódios da mesma série. */
fun canonicalHistoryKey(m: Meta, season: Int, episode: Int): String {
    val key = metaStateKey(m)
    return if (season > 0 && episode > 0) "$key|s$season|e$episode" else key
}
fun WatchEntry.canonicalHistoryKey(): String = canonicalHistoryKey(toMeta(), season, episode)

/** Busca o registro do histórico pela chave bruta antiga ou pela chave canônica já migrada. */
fun UserData.watchEntry(key: String): WatchEntry? =
    history[key]
        ?: history.values.firstOrNull {
            it.key == key || it.id == key || normalizeStateKey(it.key) == normalizeStateKey(key)
        }

/** Estado de um download (chave = id do episódio/título): casa com o histórico pela identidade canônica. */
fun UserData.watchFor(key: String, m: Meta, season: Int, episode: Int): WatchEntry? {
    history[canonicalHistoryKey(m, season, episode)]?.let { return it }
    return history.values.firstOrNull {
        it.canonicalHistoryKey() == canonicalHistoryKey(m, season, episode) || it.key == key
    }
}

/**
 * Nota do título: procura pela chave canônica, por chaves antigas com o id cru
 * e, quando o título salvo veio de um add-on sem IMDb, pelo mesmo título salvo.
 */
fun UserData.ratingFor(m: Meta): Int {
    ratings[metaStateKey(m)]?.let { return it }
    ratings[normalizeStateKey(m.id)]?.let { return it }
    val same = listOf(ratedTitles, list, trailers).asSequence().flatten()
        .firstOrNull { sameTitle(it.toMeta(), m) } ?: return 0
    val saved = same.toMeta()
    return ratings[metaStateKey(saved)] ?: ratings[normalizeStateKey(same.id)] ?: 0
}

/**
 * Recomendações no estilo dos serviços de streaming. Sinais do gosto da pessoa:
 * o que terminou, o que largou no começo, o que guardou, trailers vistos e as notas
 * (amei, gostei, não gostei). Sinais recentes pesam mais. Depois de pontuar, a lista é
 * diversificada (não vêm dez títulos iguais em sequência) e recebe uma variação diária,
 * para a tela inicial não ficar sempre igual.
 */
object Recs {
    private const val DAY = 86_400_000.0
    private const val HALF_LIFE_DAYS = 45.0

    private fun decay(t: Long, now: Long): Double =
        0.5.pow(((now - t).coerceAtLeast(0L)) / DAY / HALF_LIFE_DAYS)

    /** Peso de cada gênero (e tipo) no gosto da pessoa, entre -1 e 1 (aproximadamente). */
    fun affinity(
        u: UserData,
        now: Long = System.currentTimeMillis(),
        pool: List<Meta> = emptyList(),
        extra: List<Meta> = emptyList(),
    ): Map<String, Double> {
        val a = HashMap<String, Double>()
        fun add(genres: List<String>, type: String, w: Double) {
            genres.forEach { g -> a[g] = (a[g] ?: 0.0) + w }
            a["type:$type"] = (a["type:$type"] ?: 0.0) + w * 0.5
        }
        u.history.values.forEach { e ->
            val frac = if (e.dur > 0) min(1.0, e.pos.toDouble() / e.dur) else 0.0
            val base = when {
                // O que já foi concluído pesa pouco: as sugestões olham principalmente
                // para o que a pessoa está assistindo agora.
                e.done -> 0.45
                frac < 0.08 && now - e.t > 2 * DAY -> -0.4 // começou e largou
                else -> 1.8 * (0.35 + 0.65 * frac)
            }
            add(e.genres, e.type, base * decay(e.t, now))
        }
        u.list.forEach { add(it.genres, it.type, 1.0) }
        u.trailers.forEachIndexed { i, s -> add(s.genres, s.type, 0.35 * 0.93.pow(i)) }

        val known = HashMap<String, Pair<List<String>, String>>()
        u.history.values.forEach { known[it.canonicalStateKey()] = it.genres to it.type }
        u.list.forEach { known[it.canonicalStateKey()] = it.genres to it.type }
        u.trailers.forEach { known[it.canonicalStateKey()] = it.genres to it.type }
        u.ratedTitles.forEach { known[it.canonicalStateKey()] = it.genres to it.type }
        u.ratings.forEach { (rawId, r) ->
            val (genres, type) = known[normalizeStateKey(rawId)] ?: return@forEach
            add(genres, type, when (r) { 2 -> 2.6; 1 -> 1.4; else -> -2.4 })
        }

        // Buscas recentes: procurar por um título ou gênero também revela o que a pessoa gosta.
        if (u.searches.isNotEmpty()) {
            val knownPool = dedupeMetas(
                u.history.values.map { it.toMeta() } + u.list.map { it.toMeta() } +
                    u.ratedTitles.map { it.toMeta() } + u.trailers.map { it.toMeta() } + pool,
            )
            val stop = setOf("the", "and", "dos", "das", "que", "com", "para", "uma", "um", "por", "los", "las", "del", "of")
            val allGenres = knownPool.flatMap { it.genres }.distinct()
            u.searches.take(10).forEachIndexed { i, raw ->
                val tokens = SearchRank.tokens(raw).filter { it.length >= 3 && it !in stop }
                if (tokens.isEmpty()) return@forEachIndexed
                val w = 0.9 * 0.86.pow(i)
                fun match(m: Meta, allTokens: Boolean): Boolean {
                    val nt = SearchRank.tokens(m.name)
                    fun hit(t: String) = nt.any { it == t || it.startsWith(t) || (t.length >= 4 && it.contains(t)) }
                    return if (allTokens) tokens.all { hit(it) } else tokens.any { hit(it) }
                }
                val strict = knownPool.filter { match(it, true) }.take(6)
                val matches = if (strict.isNotEmpty()) strict else knownPool.filter { match(it, false) }.take(4)
                matches.forEach { m ->
                    val g = m.genres
                    if (g.isNotEmpty()) {
                        val per = w / sqrt(matches.size.toDouble()) / sqrt(g.size.toDouble())
                        g.forEach { a[it] = (a[it] ?: 0.0) + per }
                    }
                    val tk = "type:${m.type}"
                    a[tk] = (a[tk] ?: 0.0) + w * 0.2 / matches.size
                }
                // Busca por gênero (ex.: "terror", "comédia") também conta.
                allGenres.forEach { g ->
                    val gt = SearchRank.tokens(g)
                    if (gt.isNotEmpty() && tokens.any { t -> gt.any { it == t || (t.length >= 4 && it.startsWith(t)) } }) {
                        a[g] = (a[g] ?: 0.0) + w * 0.6
                    }
                }
            }
        }
        // Resultados da última busca: mesmo quando o título pesquisado não está nos
        // catálogos da tela inicial, os gêneros dele moldam as recomendações.
        if (extra.isNotEmpty()) {
            val seeds = dedupeMetas(
                extra.filter { !ContentFilter.isGame(it.id, it.name) && it.genres.isNotEmpty() },
            ).take(6)
            if (seeds.isNotEmpty()) {
                val w = 0.9 / sqrt(seeds.size.toDouble())
                seeds.forEach { m -> add(m.genres, m.type, w) }
            }
        }
        val mx = a.values.maxOfOrNull { abs(it) } ?: 0.0
        if (mx > 0.0) a.keys.toList().forEach { a[it] = a[it]!! / mx }
        return a
    }

    /** Títulos já conhecidos (assistidos, na lista, avaliados ou com trailer visto) saem das escolhas. */
    internal fun seenMetas(u: UserData): List<Meta> =
        dedupeMetas(
            u.history.values.map { it.toMeta() } + u.list.map { it.toMeta() } +
                u.ratedTitles.map { it.toMeta() } + u.trailers.map { it.toMeta() },
        )

    /** Variação estável de cada dia: o mesmo título tem o mesmo "empurrãozinho" o dia todo. */
    private fun jitter(id: String, profile: String, now: Long): Double {
        val day = (now / DAY).toLong()
        var h = id.hashCode() * 31 + profile.lowercase().hashCode()
        h = h * 31 + day.toInt()
        h = h * 31 + (day ushr 32).toInt()
        h = h xor (h ushr 16)
        h *= 0x45d9f3b
        h = h xor (h ushr 16)
        val r = (h and 0x7fffffff) % 1000
        return (r / 1000.0 - 0.5) * 0.5
    }

    private fun overlap(a: Meta, b: Meta): Double {
        if (a.genres.isEmpty() || b.genres.isEmpty()) return if (a.type == b.type) 0.15 else 0.0
        val inter = a.genres.count { it in b.genres }.toDouble()
        val uni = (a.genres.size + b.genres.size - inter)
        return inter / uni + (if (a.type == b.type) 0.15 else 0.0)
    }

    /** Ordena o conjunto de títulos do mais ao menos provável de agradar, com variedade. */
    fun rank(
        pool: List<Meta>,
        u: UserData,
        now: Long = System.currentTimeMillis(),
        extra: List<Meta> = emptyList(),
        alreadyUnique: Boolean = false,
    ): List<Meta> {
        val uniquePool = if (alreadyUnique) pool else dedupeMetas(pool)
        val aff = affinity(u, now, uniquePool, extra)
        val seen = seenMetas(u)
        val seenMatcher = sameTitleMatcher(seen)
        val cands = uniquePool.filter { m ->
            !ContentFilter.isGame(m.id, m.name) &&
                !seenMatcher(m) &&
                u.ratingFor(m) != -1
        }
        if (cands.isEmpty()) return cands

        // Gêneros raros pesam mais: acertar "Documentário" diz mais do que acertar "Drama".
        val freq = HashMap<String, Int>()
        cands.forEach { m -> m.genres.forEach { freq[it] = (freq[it] ?: 0) + 1 } }
        val n = cands.size.toDouble()
        fun idf(g: String) = ln(1.0 + n / (1.0 + (freq[g] ?: 0))) / ln(1.0 + n)

        val scored = cands.map { m ->
            val g = if (m.genres.isEmpty()) 0.0
            else m.genres.sumOf { (aff[it] ?: 0.0) * (0.6 + idf(it)) } / sqrt(m.genres.size.toDouble())
            val t = aff["type:${m.type}"] ?: 0.0
            val q = (m.rating?.toDoubleOrNull() ?: 6.5) / 10.0
            m to (1.0 * g + 0.25 * t + 0.18 * q + jitter(m.id, u.name, now))
        }.sortedByDescending { it.second }

        // Diversificação (MMR): a cada escolha, desconta o que se parece com os últimos escolhidos.
        val remaining = scored.toMutableList()
        val picked = ArrayList<Meta>()
        val top = min(48, remaining.size)
        while (picked.size < top && remaining.isNotEmpty()) {
            val recent = picked.takeLast(8)
            var bestIdx = 0
            var bestVal = Double.NEGATIVE_INFINITY
            for (i in 0 until min(remaining.size, 80)) {
                val (m, s) = remaining[i]
                val pen = if (recent.isEmpty()) 0.0 else recent.maxOf { overlap(m, it) }
                val v = s - 0.5 * pen
                if (v > bestVal) { bestVal = v; bestIdx = i }
            }
            picked += remaining.removeAt(bestIdx).first
        }
        return picked + remaining.map { it.first }
    }

    /** Títulos parecidos com `base`: gêneros em comum, mesmo tipo, nomes da mesma franquia e nota. */
    fun similar(
        base: Meta,
        pool: List<Meta>,
        limit: Int = 12,
        alreadyUnique: Boolean = false,
    ): List<Meta> {
        val uniquePool = if (alreadyUnique) pool else dedupeMetas(pool)
        val baseWords = SearchRank.tokens(base.name).filter { it.length >= 4 }.toSet()
        val isBase = sameTitleMatcher(base)
        return uniquePool.filter { !isBase(it) }
            .map { m ->
                val shared = SearchRank.tokens(m.name).count { it in baseWords }
                val s = overlap(m, base) * 3.0 + (if (shared > 0) 1.2 else 0.0) +
                    ((m.rating?.toDoubleOrNull() ?: 6.0) / 10.0) * 0.4
                m to s
            }
            .filter { it.second >= 1.0 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    fun hasTaste(u: UserData) =
        u.history.isNotEmpty() || u.list.isNotEmpty() || u.ratings.isNotEmpty() || u.trailers.isNotEmpty() || u.searches.isNotEmpty()

    /** Último título assistido, para a linha "Porque você assistiu X". */
    fun lastWatched(u: UserData): WatchEntry? = u.history.values.maxByOrNull { it.t }

    /** Um título que a pessoa amou (ou gostou), para a linha "Porque você amou X". Varia a cada dia. */
    fun lovedBase(u: UserData, now: Long = System.currentTimeMillis()): Meta? {
        val loved = u.ratings.filterValues { it >= 1 }
        if (loved.isEmpty()) return null
        val byId = HashMap<String, Meta>()
        u.ratedTitles.forEach { byId[it.canonicalStateKey()] = it.toMeta() }
        u.list.forEach { byId.putIfAbsent(it.canonicalStateKey(), it.toMeta()) }
        u.history.values.forEach { byId.putIfAbsent(it.canonicalStateKey(), it.toMeta()) }
        val cands = loved.entries.sortedByDescending { it.value }.mapNotNull { byId[normalizeStateKey(it.key)] }
        if (cands.isEmpty()) return null
        val top = cands.take(3)
        return top[((now / DAY).toLong() % top.size).toInt()]
    }
}
