package com.lumen.app

/**
 * Reconhecimento de audiodescrição em nomes de fontes, arquivos e faixas.
 * Cobre os rótulos em português/inglês usados pelos add-ons e arquivos MKV/MP4/HLS.
 */
internal object AudioDescription {
    private val textRe = Regex(
        "(?:audio|áudio|audio)[\\s._-]*(?:descri|descr[ií])|audiodescri|audionarra|" +
            "descri[çc][aã]o\\s+(?:de\\s+|em\\s+)?[aá]udio|descripci[oó]n\\s+de\\s+audio|" +
            "descriptive\\s*(?:audio|video|version)|described\\s+video|" +
            "audio[\\s._-]*descript(?:ion|ed|ive)|" +
            "narra[çc][aã]o\\s+descritiva|narraci[oó]n\\s+descriptiva|\\bdvs\\b|" +
            "describes[\\s._-]*video|accessibility[\\s._-]*describes",
        RegexOption.IGNORE_CASE,
    )
    // "AD" isolado em nomes de fontes só em maiúsculas: evita "Ad Astra".
    private val adToken = Regex("(?:^|[^A-Za-z0-9])AD(?:$|[^A-Za-z0-9])")
    // Em rótulos humanos de faixa, só aceita "AD" como palavra (maiúsculo) ou
    // junto de "áudio/faixa/track" — nunca em ids técnicos como "audio-dash".
    private val trackToken = Regex(
        "(?i)(?:^|[\\s/])(?:audio|faixa|track)[\\s._-]*ad(?:$|[\\s/])|" +
            "(?:^|[\\s/])ad[\\s._-]*(?:audio|track|faixa)(?:$|[\\s/])|" +
            "(?:^|[\\s/])pt[\\s._-]*ad(?:$|[\\s/])|" +
            "[\\s._-]+ad(?:$|[\\s/])"
    )

    fun matches(text: String?): Boolean {
        if (text == null || text.isBlank()) return false
        return textRe.containsMatchIn(text) || adToken.containsMatchIn(text)
    }

    /** Rótulo humano de faixa de áudio: "AD" maiúsculo ou "áudio AD", sem ids técnicos. */
    fun matchesTrack(text: String?): Boolean {
        if (text == null || text.isBlank()) return false
        return matches(text) || adToken.containsMatchIn(text) || trackToken.containsMatchIn(text)
    }
}
