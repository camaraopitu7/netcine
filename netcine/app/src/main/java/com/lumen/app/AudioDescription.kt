package com.lumen.app

/**
 * Reconhecimento de audiodescrição em nomes de fontes, arquivos e faixas.
 * Cobre os rótulos em português/inglês usados pelos add-ons e arquivos MKV/MP4/HLS.
 */
internal object AudioDescription {
    private val textRe = Regex(
        "(?:audio|áudio)[\\s._-]*descri|audiodescri|audionarra|" +
            "descri[çc][aã]o\\s+de\\s+[aá]udio|" +
            "descriptive\\s*(?:audio|video|version)|described\\s+video|" +
            "narra[çc][aã]o\\s+descritiva|\\bdvs\\b",
        RegexOption.IGNORE_CASE,
    )
    // "AD" isolado só em maiúsculas: evita falso positivo em títulos como "Ad Astra".
    private val adToken = Regex("(?:^|[^A-Za-z0-9])AD(?:$|[^A-Za-z0-9])")
    private val trackToken = Regex("\\bad\\b", RegexOption.IGNORE_CASE)

    fun matches(text: String?): Boolean {
        if (text == null || text.isBlank()) return false
        return textRe.containsMatchIn(text) || adToken.containsMatchIn(text)
    }

    /** Em rótulos de faixa de áudio o "ad" minúsculo também é seguro. */
    fun matchesTrack(text: String?): Boolean {
        if (text == null || text.isBlank()) return false
        return matches(text) || trackToken.containsMatchIn(text)
    }
}
