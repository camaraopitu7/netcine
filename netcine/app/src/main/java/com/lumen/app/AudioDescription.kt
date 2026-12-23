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
    // Em rótulos de faixa/ids técnicos, "ad" cercado por separadores também vale
    // (ex.: "audio_ad", "pt-ad", "ad_track", "ad/descricao").
    private val trackToken = Regex("(?:^|[^a-z0-9])ad(?:$|[^a-z0-9])", RegexOption.IGNORE_CASE)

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
