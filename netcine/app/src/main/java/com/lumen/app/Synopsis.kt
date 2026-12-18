package com.lumen.app

/**
 * Resumos curtos e no mesmo tom: pega só o começo da sinopse (sem entregar o
 * resto da história) e, quando o add-on não manda texto, monta uma linha curta
 * em português com os dados que o título já tem.
 */
object Synopsis {
    private val tailWords = setOf(
        "e", "ou", "mas", "que", "de", "da", "do", "das", "dos", "em", "no", "na", "nos", "nas",
        "para", "por", "com", "sem", "sobre", "entre", "a", "o", "as", "os", "um", "uma", "uns", "umas",
        "ao", "aos", "à", "às", "se", "quando", "enquanto", "como", "depois", "antes",
        "and", "or", "but", "that", "of", "to", "in", "on", "at", "for", "with", "from", "the", "a", "an", "as",
    )

    /**
     * Primeiro trecho curto, cortado em fim de frase ou de palavra.
     * Quando precisa encurtar, prefere uma frase inteira que caiba numa margem
     * um pouco maior; se ainda assim cortar, termina em palavra completa e sem
     * deixar conectivo solto antes das reticências.
     */
    fun short(text: String?, max: Int = 250): String? {
        val clean = text?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (clean.length <= max) return clean
        val sentenceLimit = minOf(clean.length, max + max / 4)
        val window = clean.substring(0, sentenceLimit)
        val stop = maxOf(window.lastIndexOf('.'), window.lastIndexOf('!'), window.lastIndexOf('?'))
        if (stop >= max / 2) return window.substring(0, stop + 1).trim()

        val cut = clean.substring(0, max + 1)
        val space = cut.lastIndexOf(' ')
        var body = (if (space > 0) cut.substring(0, space) else clean.substring(0, max))
            .trim()
            .trimEnd(',', ';', ':', '-', '–', '—', ' ')
        val words = body.split(' ')
        var n = words.size
        while (n > 1) {
            val last = words[n - 1].trim('(', '"', '“', '«').lowercase()
            if (last !in tailWords) break
            n--
        }
        if (n < words.size) body = words.subList(0, n).joinToString(" ").trimEnd(',', ';', ':', '-', '–', '—', ' ')
        return if (body.isEmpty()) clean.substring(0, max) + "…" else body + "…"
    }

    fun fallbackTitle(m: Meta): String {
        val g = m.genres.take(2).map { genrePt(it).lowercase() }.filter { it.isNotBlank() }.joinToString(" e ")
        val y = Regex("(19|20)\\d{2}").find(m.releaseInfo.orEmpty())?.value
        val kind = if (m.type == "series") "Série" else "Filme"
        val sb = StringBuilder(kind)
        if (g.isNotEmpty()) sb.append(" de ").append(g)
        if (y != null) sb.append(" (").append(y).append(")")
        m.rating?.takeIf { it.isNotBlank() }?.let { sb.append(" · nota ").append(it) }
        sb.append(".")
        return sb.toString()
    }

    fun fallbackEpisode(m: Meta, season: Int, episode: Int): String {
        val g = m.genres.take(2).map { genrePt(it).lowercase() }.filter { it.isNotBlank() }.joinToString(" e ")
        val kind = if (g.isNotEmpty()) " desta série de $g" else ""
        return if (season > 0) "Episódio $episode da temporada $season de ${m.name}$kind."
        else "Episódio $episode de ${m.name}$kind."
    }
}
