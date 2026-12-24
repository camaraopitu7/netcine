package com.lumen.app

/** Uma faixa de áudio real da mídia, já com o rótulo que o menu do player mostra. */
data class AudioTrackInfo(
    val lang: String,
    val label: String,
    val ad: Boolean,
    val selected: Boolean,
)

/**
 * Regras de escolha automática da faixa de áudio. Ficam separadas do player
 * para poderem ser testadas na JVM e para nunca mais "esquecerem" o idioma do
 * perfil quando o ExoPlayer recria ou revela faixas no meio da reprodução
 * (HLS/DASH com faixas em etapas, troca de grupo, etc.).
 */
object AudioTrackPolicy {
    /** O código/descrição da faixa corresponde ao idioma pedido ("pt", "en", "es"...)? */
    fun langIs(raw: String?, code: String): Boolean {
        val s = raw?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
        if (s.isEmpty()) return false
        if (primaryLangCode(s) == code) return true
        return when (code) {
            "pt" -> s == "pob" || s == "pt" || s.startsWith("pt-") || s.startsWith("pt_")
            "en" -> s == "en" || s.startsWith("en-") || s.startsWith("en_")
            "es" -> s == "es" || s.startsWith("es-") || s.startsWith("es_")
            else -> false
        }
    }

    /** Considera também o rótulo: arquivos às vezes vêm com idioma "und" e rótulo "Português". */
    fun matches(lang: String?, label: String?, wanted: String): Boolean {
        if (langIs(lang, wanted)) return true
        val l = label?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
        if (l.isEmpty()) return false
        return when (wanted) {
            "pt" -> Regex("portugu|dublad|\\bpt[-_ ]?br\\b").containsMatchIn(l)
            "en" -> Regex("ingl|english|\\ben[-_ ]").containsMatchIn(l)
            "es" -> Regex("espanhol|español|spanish|castellano|\\bes[-_ ]").containsMatchIn(l)
            else -> false
        }
    }

    /**
     * Índice da faixa que deve ser forçada, ou null quando a faixa selecionada
     * já é a certa (ou quando o espectador escolheu manualmente no menu).
     *
     * - Com audiodescrição ligada: prefere AD no idioma do perfil, depois no
     *   idioma original, depois inglês e, por fim, qualquer AD real.
     * - Sem audiodescrição: nunca deixa uma faixa AD selecionada; se existir
     *   faixa normal no idioma do perfil, ela é reaplicada sempre que o player
     *   cair em outra (inclusive se a faixa em pt chegar depois da primeira
     *   lista de faixas ou se o grupo for recriado no meio do episódio).
     * - Se não há faixa no idioma preferido, mantém a faixa normal já
     *   selecionada em vez de trocar o idioma sozinho.
     */
    fun choose(
        tracks: List<AudioTrackInfo>,
        audioLang: String,
        originalLang: String?,
        adWanted: Boolean,
        manual: Boolean,
    ): Int? {
        if (tracks.isEmpty() || manual) return null
        val selectedIdx = tracks.indexOfFirst { it.selected }
        val current = tracks.getOrNull(selectedIdx)
        val orig = primaryLangCode(originalLang)

        if (adWanted) {
            val ads = tracks.indices.filter { tracks[it].ad }
            if (ads.isNotEmpty()) {
                fun adMatch(index: Int): Boolean {
                    val t = tracks[index]
                    return matches(t.lang, t.label, audioLang)
                }
                val picked = ads.firstOrNull(::adMatch)
                    ?: ads.firstOrNull { orig != null && primaryLangCode(tracks[it].lang) == orig }
                    ?: ads.firstOrNull { langIs(tracks[it].lang, "en") }
                    ?: ads.first()
                return if (selectedIdx == picked) null else picked
            }
            // Sem faixa AD real na fonte: não troca arbitrariamente; cai na regra normal.
        }

        val normals = tracks.indices.filter { !tracks[it].ad }
        if (normals.isEmpty()) return null
        val preferred = normals.firstOrNull { matches(tracks[it].lang, tracks[it].label, audioLang) }
        if (current != null) {
            if (current.ad) {
                val target = preferred ?: normals.first()
                return if (selectedIdx == target) null else target
            }
            if (preferred != null && selectedIdx != preferred) return preferred
            // Já está numa faixa normal; sem uma preferida disponível, respeita a atual.
            return null
        }
        return preferred ?: normals.first()
    }
}

/**
 * Em qual das duas fontes automáticas o failover pode cair sem trocar o idioma
 * que a pessoa está ouvindo? Se o perfil prefere português e a fonte atual é
 * dublada, uma fonte sem dublagem só entra por escolha manual — jamais sozinha.
 */
object StreamAudioPolicy {
    fun autoFailoverAllowed(current: StreamItem, candidate: StreamItem, prefersPt: Boolean): Boolean =
        !(prefersPt && current.dubbed && !candidate.dubbed)
}
