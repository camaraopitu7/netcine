package com.lumen.app

/**
 * Fase 6: política de qualidade das fontes.
 *
 * Prioridade: dublado em pt-BR primeiro; dentro de cada idioma, 4K > 1080p >
 * 720p. O piso preferencial é 720p, mas 480p continua como reserva quando não
 * existe nenhuma fonte ≥720p (nunca some da lista). Torrents ≥720p entram
 * antes de qualquer link 480p; links diretos vêm antes de torrents na mesma
 * faixa de qualidade.
 */
object QualityPolicy {
    const val PREFERRED_MIN = 720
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

    /** 0 = desconhecida, 1 = abaixo de 480p, 2 = 480p/desconhecida, 3 = 720p+, 4 = 1080p+, 5 = 4K. */
    fun tierOf(res: Int): Int = when {
        res >= 2160 -> 5
        res >= 1080 -> 4
        res >= 720 -> 3
        res >= 480 -> 2
        res > 0 -> 1
        else -> 2
    }

    fun isPreferred(s: StreamItem): Boolean = resolutionOf(s) >= PREFERRED_MIN

    /** Desconhecida não bloqueia o início rápido; 480p/360p esperam a chance de vir uma ≥720p. */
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
     * Ordem de reprodução para o "Assistir": dublado em pt-BR primeiro; depois
     * a faixa preferencial (≥720p, ou desconhecida) antes do fallback 480p;
     * links diretos antes de torrents; por fim a resolução (4K > 1080p > 720p).
     * Com audiodescrição ligada, fontes AD vêm antes de todas as outras.
     * A ordenação é estável: empates mantêm a ordem original.
     */
    fun order(streams: List<StreamItem>, wantsAd: Boolean): List<StreamItem> {
        fun orderGroup(list: List<StreamItem>): List<StreamItem> =
            list.sortedWith(
                compareBy<StreamItem> { if (it.dubbed) 0 else 1 }
                    // Grupo preferencial (≥720p ou desconhecida) antes do fallback 480p/360p.
                    .thenBy { if (tierOf(resolutionOf(it)) >= 3 || resolutionOf(it) == 0) 0 else 1 }
                    // Dentro do grupo: 4K > 1080p > 720p (e 480p > 360p no fallback).
                    .thenByDescending { tierOf(resolutionOf(it)) }
                    // Mesma qualidade: link direto antes de torrent.
                    .thenBy { if (it.torrent) 1 else 0 }
            )
        if (!wantsAd) return orderGroup(streams)
        val (ad, normal) = streams.partition { it.audioDescription }
        return orderGroup(ad) + orderGroup(normal)
    }
}
