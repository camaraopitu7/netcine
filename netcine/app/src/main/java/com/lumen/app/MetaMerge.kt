package com.lumen.app

import java.text.Normalizer

/**
 * Junção de metadados vindos de fontes diferentes (mesmo título em add-ons distintos).
 * Prefere texto em português e sinopses mais completas, sem perder episódios.
 */
internal fun titleYear(m: Meta): String? =
    Regex("(19|20)\\d{2}").find(m.releaseInfo.orEmpty())?.value

/** Nome localizado do título, normalizado: base para reconhecer a mesma obra entre add-ons. */
internal fun canonicalTitleName(m: Meta): String =
    SearchRank.norm(Titles.localizeName(m.name, m.id, m.releaseInfo, m.genres))

/** Identidade base: título localizado normalizado + tipo (filme/série). */
internal fun metaBaseKey(m: Meta): String {
    val n = canonicalTitleName(m)
    val type = m.type.trim().lowercase()
    return if (n.isEmpty()) "id:${m.id}|$type" else "$n|$type"
}

/** Chave única para listas já sem duplicatas: identidade base + ano. */
internal fun metaKey(m: Meta): String = metaBaseKey(m) + "|" + (titleYear(m) ?: "0")

/** Mesmo título e tipo, e anos compatíveis (um ano ausente não separa a mesma obra). */
internal fun sameTitle(a: Meta, b: Meta): Boolean {
    if (metaBaseKey(a) != metaBaseKey(b)) return false
    val ya = titleYear(a)
    val yb = titleYear(b)
    return ya == null || yb == null || ya == yb
}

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
        (if (!m.director.isNullOrBlank()) 2 else 0) +
        (if (!m.ageRating.isNullOrBlank()) 2 else 0)
}

/** Junta dois registros do mesmo título: mantém a melhor base e todos os dados úteis. */
internal fun combineMeta(a: Meta, b: Meta): Meta {
    val best = if (metaQuality(a) >= metaQuality(b)) a else b
    val other = if (best === a) b else a
    val rating = listOfNotNull(a.rating, b.rating).maxByOrNull { it.toDoubleOrNull() ?: -1.0 }
    return best.copy(
        name = Titles.localizeName(best.name, best.id, best.releaseInfo, best.genres),
        poster = best.poster?.takeIf { it.isNotBlank() } ?: other.poster,
        background = best.background?.takeIf { it.isNotBlank() } ?: other.background,
        logo = best.logo?.takeIf { it.isNotBlank() } ?: other.logo,
        description = bestDescription(listOf(a.description, b.description)) ?: best.description ?: other.description,
        releaseInfo = best.releaseInfo?.takeIf { it.isNotBlank() } ?: other.releaseInfo,
        rating = rating,
        runtime = best.runtime ?: other.runtime,
        genres = (best.genres + other.genres).distinct(),
        videos = mergeVideoLists(best.videos, other.videos),
        cast = (best.cast + other.cast).distinct(),
        director = best.director ?: other.director,
        ageRating = best.ageRating ?: other.ageRating,
        posterShape = best.posterShape ?: other.posterShape,
    )
}

/**
 * Remove filmes/séries repetidos mesmo quando vêm de add-ons diferentes, com ids
 * diferentes ou nomes originais que viram o mesmo título em pt-BR. Mantém a ordem
 * da primeira aparição e junta os metadados da melhor opção disponível.
 */
internal fun dedupeMetas(list: List<Meta>): List<Meta> {
    if (list.isEmpty()) return list
    val out = ArrayList<Meta>(list.size)
    val slots = HashMap<String, MutableList<Int>>()
    for (raw in list) {
        if (ContentFilter.isGame(raw.id, raw.name)) continue
        val m = Titles.localizeMeta(raw)
        val base = metaBaseKey(m)
        val y = titleYear(m)
        val candidates = slots.getOrPut(base) { ArrayList(1) }
        var idx = -1
        for (ci in candidates) {
            val oy = titleYear(out[ci])
            if (oy == null || y == null || oy == y) {
                idx = ci
                break
            }
        }
        if (idx >= 0) {
            out[idx] = combineMeta(out[idx], m)
        } else {
            candidates += out.size
            out += m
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
    val slots = HashMap<String, MutableList<Pair<Int, Int>>>()
    for ((ri, row) in rows.withIndex()) {
        for (raw in row.items) {
            if (ContentFilter.isGame(raw.id, raw.name)) continue
            val m = Titles.localizeMeta(raw)
            val base = metaBaseKey(m)
            val y = titleYear(m)
            val locs = slots.getOrPut(base) { ArrayList(1) }
            var found: Pair<Int, Int>? = null
            for (loc in locs) {
                val oy = titleYear(out[loc.first].items[loc.second])
                if (oy == null || y == null || oy == y) {
                    found = loc
                    break
                }
            }
            if (found != null) {
                val old = out[found.first].items[found.second]
                out[found.first].items[found.second] = combineMeta(old, m)
            } else {
                out[ri].items += m
                locs += ri to (out[ri].items.size - 1)
            }
        }
    }
    return out.mapNotNull { r -> if (r.items.isEmpty()) null else HomeRow(r.title, r.items) }
}

private val marks = Regex("\\p{M}+")

private fun wordsOf(text: String): List<String> =
    Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        .replace(marks, "")
        .split(Regex("[^a-z0-9]+"))
        .filter { it.length >= 2 }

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
