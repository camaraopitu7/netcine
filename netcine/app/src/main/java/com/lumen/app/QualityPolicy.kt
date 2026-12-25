package com.lumen.app

/**
 * Fase 6: política de qualidade das fontes.
 *
 * Prioridade: dublado em pt-BR primeiro; dentro de cada idioma,
 * 1080p > 720p > 480p. O 4K fica por último (arquivos enormes demoram a
 * abrir e a preencher o buffer), atrás até do 480p/360p. O piso preferencial
 * é 720p, mas 480p/360p continuam como reserva quando não existe fonte ≥720p.
 * Links diretos vêm antes de torrents na mesma faixa de qualidade.
 */
object QualityPolicy {
    const val PREFERRED_MIN = 720
    const val PREFERRED_MAX = 1080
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
     * 5 = 1080p, 4 = 720p, 3 = 480p/desconhecida, 2 = 360p (ou outra baixa),
     * 1 = 4K (último recurso).
     */
    fun tierOf(res: Int): Int = when {
        res >= 2160 -> 1
        res >= 1080 -> 5
        res >= 720 -> 4
        res >= 480 -> 3
        res > 0 -> 2
        else -> 3
    }

    fun isPreferred(s: StreamItem): Boolean {
        val res = resolutionOf(s)
        return res in PREFERRED_MIN..PREFERRED_MAX
    }

    /**
     * 1080p/720p (e qualidade desconhecida) liberam a reprodução na hora.
     * 480p/360p esperam um instante por uma fonte melhor; 4K não conta como
     * fonte preferencial porque costuma demorar muito para começar.
     */
    fun meetsPreferredFloor(s: StreamItem): Boolean {
        val res = resolutionOf(s)
        return res == 0 || res in PREFERRED_MIN..PREFERRED_MAX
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
     * Ordem de reprodução para o "Assistir": dublado em pt-BR primeiro; depois
     * o grupo preferencial (1080p/720p, ou desconhecida) antes do fallback
     * (480p > 360p > 4K); links diretos antes de torrents; por fim a faixa de
     * qualidade (1080p > 720p > 480p > 360p > 4K). Com audiodescrição ligada,
     * fontes AD vêm antes de todas as outras. A ordenação é estável: empates
     * mantêm a ordem original.
     */
    fun order(streams: List<StreamItem>, wantsAd: Boolean): List<StreamItem> {
        fun orderGroup(list: List<StreamItem>): List<StreamItem> =
            list.sortedWith(
                compareBy<StreamItem> { if (it.dubbed) 0 else 1 }
                    // Grupo preferencial (720p–1080p ou desconhecida) antes do fallback.
                    .thenBy { if (meetsPreferredFloor(it)) 0 else 1 }
                    // Dentro do grupo: 1080p > 720p > 480p > 360p > 4K.
                    .thenByDescending { tierOf(resolutionOf(it)) }
                    // Mesma qualidade: link direto antes de torrent.
                    .thenBy { if (it.torrent) 1 else 0 }
            )
        if (!wantsAd) return orderGroup(streams)
        val (ad, normal) = streams.partition { it.audioDescription }
        return orderGroup(ad) + orderGroup(normal)
    }
}
