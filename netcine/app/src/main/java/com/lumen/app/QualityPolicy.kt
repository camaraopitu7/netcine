package com.lumen.app

/**
 * Fase 6: política de qualidade das fontes.
 *
 * Prioridade: dublado em pt-BR primeiro; dentro de cada idioma,
 * 4K > 1080p > 720p > 480p > 360p. O 4K é aproveitado quando a fonte já o
 * entrega na mesma leva (ex.: FenixFlix), sem esperar por ele quando só há
 * 1080p/720p na mão. O piso preferencial é 720p; 480p/360p ficam como reserva
 * quando não existe fonte ≥720p. Links diretos vêm antes de torrents na mesma
 * faixa de qualidade.
 */
object QualityPolicy {
    const val PREFERRED_MIN = 720
    const val PREFERRED_MAX = 2160
    const val FALLBACK_MIN = 480

    /** Resolução numérica a partir do rótulo de qualidade e do texto da fonte. */
    fun resolutionOf(quality: String, text: String = ""): Int {
        val t = "$quality $text".lowercase()
        return when {
            "2160" in t || "4k" in t || "uhd" in t -> 2160
            "1440" in t -> 1440
            "1080" in t -> 1080
            "720" in t -> 720
            "480" in t || "576" in t -> 480
            "360" in t -> 360
            else -> 0
        }
    }

    fun resolutionOf(s: StreamItem): Int =
        resolutionOf(s.quality, s.name + " " + s.title + " " + s.torrentFileName)

    /**
     * Faixa de preferência (quanto maior, melhor):
     * 6 = 4K, 5 = 1080p, 4 = 720p, 3 = 480p/desconhecida, 2 = 360p (ou outra baixa).
     */
    fun tierOf(res: Int): Int = when {
        res >= 2160 -> 6
        res >= 1080 -> 5
        res >= 720 -> 4
        res >= 480 -> 3
        res > 0 -> 2
        else -> 3
    }

    fun isPreferred(s: StreamItem): Boolean {
        val res = resolutionOf(s)
        return res in PREFERRED_MIN..PREFERRED_MAX || res >= 2160
    }

    /**
     * 4K, 1080p, 720p e qualidade desconhecida liberam a reprodução na hora.
     * 480p/360p esperam um instante por uma fonte melhor (inclusive 4K/1080p).
     */
    fun meetsPreferredFloor(s: StreamItem): Boolean {
        val res = resolutionOf(s)
        return res == 0 || res >= PREFERRED_MIN
    }

    fun isFallbackResolution(s: StreamItem): Boolean {
        val res = resolutionOf(s)
        return res > 0 && res < PREFERRED_MIN
    }

    fun label(res: Int): String = when {
        res >= 2160 -> "4K"
        res >= 1440 -> "1440p"
        res >= 1080 -> "1080p"
        res >= 720 -> "720p"
        res >= 480 -> "480p"
        res >= 360 -> "360p"
        else -> ""
    }

    /**
     * A fonte tem evidência de áudio em português? Quando `audioLanguages` é
     * declarado pelo add-on, ele manda: um título "Dublado" não contradiz
     * `audioLanguages=["en"]`. Sem lista declarada, valem `dubbed`/`adPortuguese`.
     */
    fun hasPtAudio(s: StreamItem): Boolean {
        val declared = s.audioLanguages.mapNotNull { normalizeLangTag(it) }
        if (declared.isNotEmpty()) return declared.any { primaryLangCode(it) == "pt" }
        return s.dubbed || s.adPortuguese
    }

    /**
     * Hierarquia de áudio da fonte: pt-BR (0) > pt genérico (1) > pt-PT/outra
     * variante pt (2) > idioma desconhecido (3) > idioma declarado sem pt (4).
     * `dubbed`/`adPortuguese` sem variante declarada contam como pt genérico.
     */
    private fun langRank(s: StreamItem): Int {
        val declared = s.audioLanguages.mapNotNull { normalizeLangTag(it) }.distinct()
        if (hasPtAudio(s)) {
            return declared.mapNotNull { t ->
                if (primaryLangCode(t) != "pt") return@mapNotNull null
                when (t) {
                    "pt-br" -> 0
                    "pt" -> 1
                    else -> 2
                }
            }.minOrNull() ?: 1
        }
        return if (declared.isNotEmpty()) 4 else 3
    }

    private fun adRank(s: StreamItem, wantsAd: Boolean, prefersPt: Boolean): Int = when {
        wantsAd -> when {
            !s.audioDescription -> 1
            // Com preferência por português, uma AD sem português nunca passa
            // na frente de uma fonte normal dublada em pt.
            prefersPt && langRank(s) != 0 -> 2
            else -> 0
        }
        s.audioDescription -> 1
        else -> 0
    }

    private fun sortStreams(
        streams: List<StreamItem>,
        wantsAd: Boolean,
        prefersPt: Boolean,
        autoplay: Boolean,
    ): List<StreamItem> = streams.sortedWith(
        compareBy<StreamItem> { langRank(it) }
            .thenBy { adRank(it, wantsAd, prefersPt) }
            .thenBy { if (it.dubbed) 0 else 1 }
            .thenBy { if (!autoplay || (!it.torrent && meetsPreferredFloor(it))) 0 else 1 }
            .thenBy { if (meetsPreferredFloor(it)) 0 else 1 }
            .thenByDescending { tierOf(resolutionOf(it)) }
            .thenBy { if (it.torrent) 1 else 0 }
    )

    /**
     * Ordem de reprodução para o "Assistir": áudio em português primeiro;
     * com AD ligada, AD em português vem antes da versão normal, mas AD
     * estrangeira nunca passa na frente de fonte normal dublada. Depois o
     * grupo preferencial (4K/1080p/720p, ou desconhecida), links diretos antes
     * de torrents e a faixa de qualidade (4K > 1080p > 720p > 480p > 360p).
     * A ordenação é estável: empates mantêm a ordem original.
     */
    fun order(streams: List<StreamItem>, wantsAd: Boolean, prefersPt: Boolean = false): List<StreamItem> =
        sortStreams(streams, wantsAd, prefersPt, autoplay = false)

    /**
     * Ordem do início automático: mesma prioridade de idioma/AD e de qualidade
     * da lista manual, mas um link direto ≥720p (ou de qualidade desconhecida)
     * passa na frente de qualquer torrent. Torrent saudável 1080p não pode
     * segurar o player enquanto um direto 720p abre em segundos; torrents
     * continuam antes dos links diretos de resolução de reserva (480p/360p).
     */
    fun autoplayOrder(streams: List<StreamItem>, wantsAd: Boolean, prefersPt: Boolean = false): List<StreamItem> =
        sortStreams(streams, wantsAd, prefersPt, autoplay = true)

    /**
     * Ordem de download: se o perfil prefere português, fontes com áudio em
     * português ficam primeiro. "Economizar espaço" (saver) inverte apenas a
     * qualidade DENTRO do mesmo idioma — nunca joga a fonte dublada para trás.
     */
    fun downloadOrder(streams: List<StreamItem>, saver: Boolean, prefersPt: Boolean): List<StreamItem> {
        val base = streams.sortedWith(
            compareBy<StreamItem> { if (prefersPt && !hasPtAudio(it)) 1 else 0 }
                .thenBy { if (saver) resolutionOrHigh(it) else -resolutionOrHigh(it) }
        )
        return base
    }

    private fun resolutionOrHigh(s: StreamItem): Int = resolutionOf(s).let { if (it <= 0) 2160 else it }
}
