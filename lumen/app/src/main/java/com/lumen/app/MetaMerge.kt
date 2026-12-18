package com.lumen.app

import java.text.Normalizer

/**
 * Junção de metadados vindos de fontes diferentes (mesmo título em add-ons distintos).
 * Prefere texto em português e sinopses mais completas, sem perder episódios.
 */
internal fun titleYear(m: Meta): String? =
    Regex("(19|20)\\d{2}").find(m.releaseInfo.orEmpty())?.value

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
