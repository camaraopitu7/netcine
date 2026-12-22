package com.lumen.app

/**
 * Junção de metadados vindos de fontes diferentes (mesmo título em add-ons distintos).
 * Prefere texto em português e sinopses mais completas, sem perder episódios.
 */
private val YEAR_RE = Regex("(19|20)\\d{2}")

internal fun titleYear(m: Meta): String? =
    YEAR_RE.find(m.releaseInfo.orEmpty())?.value

/** Id do IMDb embutido no id do título (tt1234567 ou tt1234567:2:5), em minúsculas. */
internal fun metaImdbId(m: Meta): String? = Artwork.imdbId(m.id)?.lowercase()

private fun metaTypeKey(m: Meta): String {
    val t = m.type.trim().lowercase()
    return when (t) {
        "series", "tv", "show", "tvshow", "tv show", "serie" -> "series"
        "movie", "film", "filme" -> "movie"
        else -> t.ifEmpty { "movie" }
    }
}

/** Nome localizado do título, normalizado: base para reconhecer a mesma obra entre add-ons. */
internal fun canonicalTitleName(m: Meta): String =
    SearchRank.norm(Titles.localizeName(m.name, m.id, m.releaseInfo, m.genres))

/** Identidade base: título localizado normalizado + tipo (filme/série). */
internal fun metaBaseKey(m: Meta): String {
    val n = canonicalTitleName(m)
    val type = metaTypeKey(m)
    return if (n.isEmpty()) "id:${m.id}|$type" else "$n|$type"
}

/**
 * Chave estável do estado do usuário (Minha lista, notas, trailers vistos).
 * O IMDb vem primeiro: o mesmo filme com nome em inglês, em português ou com
 * id de add-on diferente cai sempre na mesma chave. Sem IMDb, usa título + tipo + ano.
 */
internal fun metaStateKey(m: Meta): String {
    val imdb = metaImdbId(m)
    if (imdb != null) return "imdb:$imdb"
    return "ttl:${metaBaseKey(m)}|${titleYear(m) ?: "0"}"
}

/** Normaliza chaves antigas guardadas só com o id cru (ex.: "tt1234567"). */
internal fun normalizeStateKey(key: String): String {
    val imdb = Artwork.imdbId(key)
    return if (imdb != null) "imdb:${imdb.lowercase()}" else key
}

/** Chave única para listas já sem duplicatas. */
internal fun metaKey(m: Meta): String = metaStateKey(m)

private val ARTICLE_WORDS = setOf("the", "a", "an", "o", "os", "as", "um", "uma")

private fun nameVariants(m: Meta): Set<String> {
    val out = LinkedHashSet<String>()
    fun add(raw: String) {
        val n = SearchRank.norm(Titles.localizeName(raw, m.id, m.releaseInfo, m.genres))
        if (n.isEmpty()) return
        out += n
        val sp = n.indexOf(' ')
        if (sp > 0 && n.substring(0, sp) in ARTICLE_WORDS) {
            out += n.substring(sp + 1)
        }
    }
    add(m.name)
    Titles.titleSearchNames(m.name).forEach { add(it) }
    return out
}

private val TITLE_NOISE = setOf(
    "the", "a", "an", "o", "os", "as", "um", "uma", "of", "de", "do", "da", "dos", "das",
    "filme", "movie", "film", "serie", "series", "show", "temporada", "season",
)

private fun namesCompatible(va: Set<String>, vb: Set<String>): Boolean {
    if (va.isEmpty() || vb.isEmpty()) return false
    if (va.any { it in vb }) return true
    // Tolera só um qualificador genérico no fim ("... Filme", "... Série"), nunca
    // número de parte/sequência: "Duna" e "Duna: Parte 2" continuam obras diferentes.
    for (x in va) for (y in vb) {
        val (short, long) = if (x.length <= y.length) x to y else y to x
        if (!long.startsWith("$short ")) continue
        val extra = long.substring(short.length + 1).split(' ').filter { it.isNotEmpty() }
        if (extra.isNotEmpty() && extra.all { it in TITLE_NOISE }) return true
    }
    return false
}

/**
 * Fatos de identidade calculados uma única vez por registro durante uma operação
 * de dedupe/junção. Antes cada comparação com o índice recalculava nome
 * localizado, variantes (varrendo a tabela de títulos) e chaves-base.
 */
private class MetaFacts(val meta: Meta) {
    val imdb: String? = metaImdbId(meta)
    val type: String = metaTypeKey(meta)
    val year: Int? = titleYear(meta)?.toIntOrNull()
    val baseName: String by lazy { canonicalTitleName(meta) }
    val baseKey: String by lazy {
        val n = baseName
        if (n.isEmpty()) "id:${meta.id}|$type" else "$n|$type"
    }
    val variants: Set<String> by lazy { nameVariants(meta) }
}

/** Compara [m] com um título-base computando os fatos do base uma única vez. */
internal fun sameTitleMatcher(base: Meta): (Meta) -> Boolean {
    val bf = MetaFacts(base)
    return { m -> sameTitle(MetaFacts(m), bf) }
}

/** Compara [m] com uma lista de títulos já conhecidos, sem recalcular os fatos deles. */
internal fun sameTitleMatcher(others: List<Meta>): (Meta) -> Boolean {
    if (others.isEmpty()) return { false }
    val fs = others.map { MetaFacts(it) }
    return { m ->
        val f = MetaFacts(m)
        fs.any { sameTitle(it, f) }
    }
}

private fun yearsClose(a: Int?, b: Int?): Boolean =
    a == null || b == null || kotlin.math.abs(a - b) <= 1

/**
 * Registro sem nenhuma informação própria além do título (ano, capa, sinopse,
 * nota, gêneros, episódios...). Alguns add-ons de catálogo criam cópias assim,
 * às vezes com um id IMDb errado para a mesma obra.
 */
private fun isBareMeta(m: Meta): Boolean {
    val desc = m.description?.trim().orEmpty()
    return titleYear(m) == null &&
        m.poster.isNullOrBlank() && m.background.isNullOrBlank() && m.logo.isNullOrBlank() &&
        desc.isEmpty() && m.rating.isNullOrBlank() && m.runtime.isNullOrBlank() &&
        m.genres.isEmpty() && m.videos.isEmpty() && m.cast.isEmpty() && m.creators.isEmpty() &&
        m.director.isNullOrBlank() && m.ageRating.isNullOrBlank()
}

/** O outro registro tem dados suficientes para ser a obra "de verdade" desta duplicata. */
private fun hasMetaEvidence(m: Meta): Boolean {
    val desc = m.description?.trim().orEmpty()
    return titleYear(m) != null ||
        (!m.poster.isNullOrBlank() && desc.isNotEmpty()) ||
        (!m.background.isNullOrBlank() && desc.isNotEmpty())
}

private fun sameTitle(a: MetaFacts, b: MetaFacts): Boolean {
    val ia = a.imdb
    val ib = b.imdb
    if (ia != null && ib != null && ia != ib) {
        // Mesmo nome localizado + mesmo tipo, mas um dos lados é só um "esqueleto"
        // com IMDb divergente e sem ano/capa/sinopse (ex.: catálogo que inventa um
        // tt para "Vingadores - Era de Ultron" enquanto outro add-on tem o registro
        // completo de "Vingadores: Era de Ultron"). Junta no registro completo;
        // obras diferentes com o mesmo nome (remakes, séries homônimas) têm dados
        // próprios e continuam separadas.
        if (a.type != b.type || a.baseKey != b.baseKey) return false
        val aBare = isBareMeta(a.meta)
        val bBare = isBareMeta(b.meta)
        if (aBare == bBare) return false
        val rich = if (aBare) b.meta else a.meta
        return hasMetaEvidence(rich)
    }
    if (ia != null && ib != null) return true
    if (a.baseKey == b.baseKey) return yearsClose(a.year, b.year)
    if (!namesCompatible(a.variants, b.variants)) return false
    // Tipos diferentes (filme x série) só são a mesma obra quando compartilham IMDb.
    if (a.type != b.type) return false
    return yearsClose(a.year, b.year)
}

/** Mesmo título: mesmo IMDb ou, sem IMDb divergente, nomes compatíveis e anos próximos. */
internal fun sameTitle(a: Meta, b: Meta): Boolean = sameTitle(MetaFacts(a), MetaFacts(b))

/**
 * Qualidade/riqueza de um registro para escolher qual fica como principal na
 * junção: texto em pt-BR, sinopse, episódios, arte, nota e dados extras.
 */
internal fun metaQuality(m: Meta): Int {
    val desc = m.description?.trim().orEmpty()
    val rating = m.rating?.toDoubleOrNull() ?: 0.0
    return (if (desc.isNotEmpty()) 40 + textRank(desc) * 5 else 0) +
        (if (m.videos.isNotEmpty()) {
            24 + minOf(14, m.videos.size) + minOf(10, m.videos.count { !it.overview.isNullOrBlank() } * 2)
        } else 0) +
        minOf(18, m.genres.size * 3) +
        (if (!m.poster.isNullOrBlank()) 8 else 0) +
        (if (!m.background.isNullOrBlank()) 8 else 0) +
        (if (!m.logo.isNullOrBlank()) 5 else 0) +
        (rating * 6.0).toInt() +
        (if (!m.releaseInfo.isNullOrBlank()) 4 else 0) +
        (if (!m.runtime.isNullOrBlank()) 2 else 0) +
        minOf(5, m.cast.size) +
        minOf(3, m.creators.size) +
        (if (!m.director.isNullOrBlank()) 2 else 0) +
        (if (!m.ageRating.isNullOrBlank()) 2 else 0) +
        (if (metaImdbId(m) != null) 6 else 0)
}

/** Rótulo curto para diferenciar obras homônimas na busca (ano e tipo). */
internal fun searchCardInfo(m: Meta): String {
    val year = titleYear(m)
    val kind = when (metaTypeKey(m)) {
        "series" -> "Série"
        "movie" -> "Filme"
        else -> ""
    }
    return listOfNotNull(year, kind.takeIf { it.isNotEmpty() }).joinToString(" · ")
}

/** Junta dois registros do mesmo título: mantém a melhor base e todos os dados úteis. */
internal fun combineMeta(a: Meta, b: Meta): Meta {
    val best = if (metaQuality(a) >= metaQuality(b)) a else b
    val other = if (best === a) b else a
    // O resultado precisa manter o id do IMDb quando qualquer fonte o conhece:
    // é ele que garante a mesma identidade em todas as telas e no estado salvo.
    val bestImdb = metaImdbId(best)
    val otherImdb = metaImdbId(other)
    val id = when {
        bestImdb != null -> best.id
        otherImdb != null -> other.id
        else -> best.id
    }
    val release = best.releaseInfo?.takeIf { it.isNotBlank() } ?: other.releaseInfo
    val genres = (best.genres + other.genres).distinct()
    val rating = listOfNotNull(a.rating, b.rating).maxByOrNull { it.toDoubleOrNull() ?: -1.0 }
    return best.copy(
        id = id,
        name = Titles.localizeName(best.name, id, release, genres),
        poster = best.poster?.takeIf { it.isNotBlank() } ?: other.poster,
        background = best.background?.takeIf { it.isNotBlank() } ?: other.background,
        logo = best.logo?.takeIf { it.isNotBlank() } ?: other.logo,
        description = bestDescription(listOf(a.description, b.description)) ?: best.description ?: other.description,
        releaseInfo = release,
        rating = rating,
        runtime = best.runtime ?: other.runtime,
        genres = genres,
        videos = mergeVideoLists(best.videos, other.videos),
        cast = (best.cast + other.cast).distinct(),
        creators = (best.creators + other.creators).distinct(),
        director = best.director ?: other.director,
        ageRating = best.ageRating ?: other.ageRating,
        posterShape = best.posterShape ?: other.posterShape,
    )
}

/** Índice de títulos únicos por IMDb e por nome+tipo, com busca por [sameTitle]. */
private class MetaSlots {
    val items = ArrayList<Meta>()
    private val facts = ArrayList<MetaFacts>()
    private val byImdb = HashMap<String, MutableList<Int>>()
    private val byBase = HashMap<String, MutableList<Int>>()
    private val byToken = HashMap<String, MutableList<Int>>()

    private fun register(f: MetaFacts, idx: Int) {
        f.imdb?.let { imdb ->
            val list = byImdb.getOrPut(imdb) { ArrayList(1) }
            if (idx !in list) list += idx
        }
        val list = byBase.getOrPut(f.baseKey) { ArrayList(1) }
        if (idx !in list) list += idx
        // Indexa também pela primeira palavra de cada variante do nome: assim um
        // título com "Filme"/"Série" no fim ou artigo diferente ainda é encontrado.
        for (v in f.variants) {
            val tok = v.substringBefore(' ')
            if (tok.isEmpty()) continue
            val bucket = byToken.getOrPut(tok) { ArrayList(1) }
            if (idx !in bucket) bucket += idx
        }
    }

    fun find(f: MetaFacts): Int {
        val cands = LinkedHashSet<Int>()
        f.imdb?.let { byImdb[it] }?.let { cands += it }
        byBase[f.baseKey]?.let { cands += it }
        for (v in f.variants) {
            val tok = v.substringBefore(' ')
            if (tok.isNotEmpty()) byToken[tok]?.let { cands += it }
        }
        for (i in cands) {
            if (i in items.indices && sameTitle(facts[i], f)) return i
        }
        return -1
    }

    fun add(m: Meta, f: MetaFacts): Int {
        val idx = items.size
        items += m
        facts += f
        register(f, idx)
        return idx
    }

    fun replace(idx: Int, merged: Meta, f: MetaFacts) {
        items[idx] = merged
        facts[idx] = f
        register(f, idx)
    }
}

/**
 * Remove filmes/séries repetidos mesmo quando vêm de add-ons diferentes, com ids
 * diferentes ou nomes originais que viram o mesmo título em pt-BR. Mantém a ordem
 * da primeira aparição e junta os metadados da melhor opção disponível.
 */
internal fun dedupeMetas(list: List<Meta>): List<Meta> {
    if (list.size <= 1) return list.filter { !ContentFilter.isGame(it.id, it.name) }.map { Titles.localizeMeta(it) }
    val out = ArrayList<Meta>(list.size)
    val slots = MetaSlots()
    for (raw in list) {
        if (ContentFilter.isGame(raw.id, raw.name)) continue
        val m = Titles.localizeMeta(raw)
        val f = MetaFacts(m)
        val idx = slots.find(f)
        if (idx >= 0) {
            val merged = combineMeta(out[idx], m)
            out[idx] = merged
            slots.replace(idx, merged, MetaFacts(merged))
        } else {
            out += m
            slots.add(m, f)
        }
    }
    return out
}

/** Junta listas e remove duplicatas canônicas (mesmo id, id diferente ou nome variante). */
internal fun mergeMetas(base: List<Meta>, extra: List<Meta>): List<Meta> =
    dedupeMetas(if (extra.isEmpty()) base else base + extra)

/**
 * Remove títulos repetidos também entre fileiras diferentes da tela inicial:
 * a melhor versão de cada obra fica na primeira fileira em que apareceu e as
 * demais cópias somem. Fileiras que ficarem vazias são descartadas.
 */
internal fun dedupeHomeRows(rows: List<HomeRow>): List<HomeRow> {
    if (rows.isEmpty()) return rows
    class RowAcc(val title: String, val items: ArrayList<Meta>)

    val out = rows.map { RowAcc(it.title, ArrayList()) }
    val slots = MetaSlots()
    val locs = ArrayList<Pair<Int, Int>>()
    for ((ri, row) in rows.withIndex()) {
        for (raw in row.items) {
            if (ContentFilter.isGame(raw.id, raw.name)) continue
            val m = Titles.localizeMeta(raw)
            val f = MetaFacts(m)
            val idx = slots.find(f)
            if (idx >= 0) {
                val (ori, oii) = locs[idx]
                val merged = combineMeta(out[ori].items[oii], m)
                out[ori].items[oii] = merged
                slots.replace(idx, merged, MetaFacts(merged))
            } else {
                out[ri].items += m
                locs += ri to (out[ri].items.size - 1)
                slots.add(m, f)
            }
        }
    }
    return out.mapNotNull { r -> if (r.items.isEmpty()) null else HomeRow(r.title, r.items) }
}

private fun wordsOf(text: String): List<String> =
    SearchRank.norm(text).split(' ').filter { it.length >= 2 }

private val ptHints = setOf(
    "que", "nao", "uma", "para", "com", "por", "dos", "das", "nos", "nas", "seu", "sua",
    "quando", "depois", "entre", "sobre", "como", "mas", "foi", "era", "sao", "esta",
    "voce", "pelo", "pela", "tambem", "mais", "sem", "apos", "ele", "ela", "eles", "elas",
    "ao", "aos", "da", "do", "em", "na", "no", "um", "descobre", "precisa", "tenta",
)

private fun looksPt(text: String): Boolean {
    val words = wordsOf(text)
    if (words.size < 3) return false
    val hits = words.count { it in ptHints }
    return hits >= 2 && hits.toDouble() / words.size >= 0.12
}

private fun textRank(text: String): Int {
    val en = Translator.looksEnglish(text)
    val pt = !en && looksPt(text)
    return when {
        pt -> 2
        !en -> 1
        else -> 0
    }
}

private fun betterText(x: String, y: String): String {
    val rx = textRank(x)
    val ry = textRank(y)
    return if (rx != ry) {
        if (rx > ry) x else y
    } else if (x.length >= y.length) x else y
}

internal fun bestOverview(a: String?, b: String?): String? {
    val x = a?.trim()?.takeIf { it.isNotEmpty() }
    val y = b?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        x == null -> y
        y == null -> x
        x == y -> x
        else -> betterText(x, y)
    }
}

internal fun bestDescription(list: List<String?>): String? {
    val descs = list.mapNotNull { it?.trim()?.takeIf { d -> d.isNotEmpty() } }.distinct()
    if (descs.isEmpty()) return null
    return descs.maxWithOrNull(compareBy<String> { textRank(it) }.thenBy { it.length })
}

private fun videoKey(v: Video): String =
    if (v.season > 0 || v.episode > 0) "${v.season}:${v.episode}" else v.id

internal fun mergeVideoLists(a: List<Video>, b: List<Video>): List<Video> {
    if (a.isEmpty()) return b
    if (b.isEmpty()) return a
    val byKey = LinkedHashMap<String, Video>()
    (a + b).forEach { v ->
        val k = videoKey(v)
        val old = byKey[k]
        byKey[k] = if (old == null) v else old.copy(
            title = old.title.takeIf { it.isNotBlank() && it != "Episódio" } ?: v.title,
            thumbnail = old.thumbnail ?: v.thumbnail,
            overview = bestOverview(old.overview, v.overview),
            released = old.released ?: v.released,
            seasonName = old.seasonName ?: v.seasonName,
            runtime = old.runtime ?: v.runtime,
        )
    }
    return byKey.values.sortedWith(compareBy<Video>({ it.season }, { it.episode }))
}
