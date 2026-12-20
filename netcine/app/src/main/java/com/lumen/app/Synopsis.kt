package com.lumen.app

/**
 * Resumo completo para exibição: só organiza os espaços e garante o ponto final.
 * Nunca corta a sinopse no meio nem deixa "..." — o texto do add-on ou a tradução
 * pt-BR aparece inteiro, para a pessoa entender a história toda.
 * O parâmetro [max] continua aceito por compatibilidade, mas não limita o texto.
 */
object Synopsis {
    private val trailingDots = Regex("(?:\\s*\\.{2,}|\\s*…)+\\s*$")

    fun short(text: String?, @Suppress("UNUSED_PARAMETER") max: Int = 250): String? {
        val clean = text
            ?.replace(Regex("<[^>]+>"), " ")
            ?.replace("&nbsp;", " ", ignoreCase = true)
            ?.replace("&amp;", "&", ignoreCase = true)
            ?.replace("&quot;", "\"", ignoreCase = true)
            ?.replace("&#39;", "'", ignoreCase = true)
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        var body = clean.replace(trailingDots, "").trimEnd()
        if (body.isEmpty()) return null
        return if (body.last() in ".!?") body else "$body."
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
