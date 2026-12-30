package com.lumen.app

import org.json.JSONObject
import java.util.Locale

/** Uma faixa de áudio real da mídia, já com o rótulo que o menu do player mostra. */
data class AudioTrackInfo(
    val lang: String,
    val label: String,
    val ad: Boolean,
    val selected: Boolean,
    /** Identidade estável da faixa (idioma + rótulo + ocorrência), independente do TrackGroup. */
    val key: String = "",
)

/** Escolha manual persistida: sobrevive a failover, troca de fonte e episódios seguintes. */
data class AudioManualChoice(
    val key: String,
    val langTag: String? = null,
    val label: String? = null,
    val ordinal: Int = 0,
)

/** Serializa a escolha manual localmente (sem dados de mídia/URL); formato estável e tolerante a lixo. */
internal object ManualAudioCodec {
    fun encode(choice: AudioManualChoice): String? {
        if (choice.key.isBlank() && choice.langTag == null && choice.label == null) return null
        return runCatching {
            JSONObject()
                .put("key", choice.key)
                .put("langTag", choice.langTag ?: JSONObject.NULL)
                .put("label", choice.label ?: JSONObject.NULL)
                .put("ordinal", choice.ordinal.coerceAtLeast(0))
                .toString()
        }.getOrNull()
    }

    fun decode(raw: String?): AudioManualChoice? {
        val s = raw?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            val o = JSONObject(s)
            val key = o.optString("key", "").trim()
            val tag = o.optString("langTag", "").trim()
                .takeIf { it.isNotEmpty() && it != "null" }
                ?.let { normalizeLangTag(it) ?: it }
            val label = o.optString("label", "").trim()
                .takeIf { it.isNotEmpty() && it != "null" }
            val ordinal = o.optInt("ordinal", 0).coerceAtLeast(0)
            if (key.isEmpty() && tag == null && label == null) null
            else AudioManualChoice(key, tag, label, ordinal)
        }.getOrNull()
    }
}

enum class AudioPickReason {
    MANUAL,
    AD_PREFERRED,
    PROFILE_PREFERRED,
    SECONDARY_PREFERRED,
    ORIGINAL,
    KEEP_CURRENT,
    ONLY_TRACK,
    FALLBACK_TRACK,
    NONE,
}

data class AudioPick(val index: Int?, val reason: AudioPickReason)

/**
 * Hierarquia única de idioma para áudio: preferência efetiva do perfil
 * (pt expande para pt-BR > pt genérico > pt-PT), depois idioma original,
 * depois as demais faixas de forma determinística. Nunca escolhe faixa
 * aleatória e nunca troca uma faixa preferida por causa de legenda/ABR.
 */
object AudioLanguagePolicy {
    /** Idiomas de idioma em ordem para constraints do Media3. */
    fun preferredLanguageChain(audioLang: String?): List<String> {
        val tag = normalizeLangTag(audioLang) ?: "pt"
        return when {
            // Escolha explícita de pt-PT (ex.: legenda/áudio manual em clipe ou
            // exportação) não pode ser trocada por pt-BR só porque o perfil é pt.
            tag == "pt-pt" -> listOf("pt-pt", "pt", "pt-br", "pob")
            primaryLangCode(tag) == "pt" -> listOf("pt-br", "pt", "pt-pt", "pob")
            else -> listOf(tag, primaryLangCode(tag) ?: tag)
        }
    }

    /** Reduz rótulos humanos inequívocos a um tag; não adivinha por URL/nome de arquivo. */
    fun inferTagFromLabel(label: String?): String? {
        val l = label?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (l.isEmpty()) return null
        val normalized = l.replace('_', ' ')
        val ptWord = Regex("portug(?:u[eê]s|ues|uese)")
        if (Regex("(?:^|[^a-z])(?:pt[-\\s]?br|ptbr|pob)(?:$|[^a-z])").containsMatchIn(l) ||
            ptWord.containsMatchIn(normalized) && (normalized.contains("brasil") || normalized.contains("brazil") || normalized.contains("dublad"))
        ) return "pt-br"
        if (ptWord.containsMatchIn(normalized) && normalized.contains("portugal")) return "pt-pt"
        if (ptWord.containsMatchIn(normalized) || Regex("(?:^|[^a-z])pt(?:$|[^a-z])").containsMatchIn(l)) return "pt"
        if (Regex("(?:^|[^a-z])(?:en[-\\s]?us|en[-\\s]?gb|english|ingl[eê]s)(?:$|[^a-z])").containsMatchIn(l)) return "en"
        if (Regex("(?:^|[^a-z])(?:es[-\\s]?es|spanish|espanhol|español|castellano)(?:$|[^a-z])").containsMatchIn(l)) return "es"
        if (Regex("(?:^|[^a-z])(?:russian|russo|ru)(?:$|[^a-z])").containsMatchIn(l)) return "ru"
        if (Regex("(?:^|[^a-z])(?:french|franc[eê]s)(?:$|[^a-z])").containsMatchIn(l)) return "fr"
        return null
    }

    /**
     * Tag efetivo da faixa. O código técnico da mídia manda; só quando ele é
     * ausente/und/unknown é que um rótulo humano é considerado.
     */
    fun trackTag(lang: String?, label: String?): String? {
        val declared = normalizeLangTag(lang)
        if (declared != null) return declared
        return inferTagFromLabel(label)
    }

    fun primary(tag: String?): String? = primaryLangCode(tag)

    /** 0 = pt-BR, 1 = pt genérico, 2 = pt-PT; null para outros idiomas. */
    fun portugueseRank(tag: String?): Int? {
        val t = normalizeLangTag(tag) ?: return null
        if (primaryLangCode(t) != "pt") return null
        return when (t) {
            "pt-br" -> 0
            "pt", "pob" -> 1
            "pt-pt" -> 2
            else -> 1
        }
    }

    /**
     * Menor é melhor. null = metadado desconhecido (fica depois do original,
     * antes de um idioma explicitamente estrangeiro).
     */
    fun preferenceRank(tag: String?, audioLang: String?, originalLang: String?): Int? {
        val t = normalizeLangTag(tag) ?: return null
        val prefTag = normalizeLangTag(audioLang) ?: "pt"
        val prefPrimary = primaryLangCode(prefTag) ?: "pt"
        val origPrimary = primaryLangCode(originalLang)
        val tPrimary = primaryLangCode(t) ?: return null
        if (prefPrimary == "pt" && tPrimary == "pt") return portugueseRank(t) ?: 1
        if (tPrimary == prefPrimary) {
            if (t == prefTag) return 0
            return if (prefPrimary == "pt") portugueseRank(t) ?: 1 else 1
        }
        if (origPrimary != null && tPrimary == origPrimary) return 10
        // Perfil não-português: depois do original ainda prefere português a outro estrangeiro.
        if (isPortugueseTag(t)) return if (origPrimary == "pt") 10 else 20 + (portugueseRank(t) ?: 1)
        return 30
    }

    fun prefersPortuguese(audioLang: String?): Boolean = primaryLangCode(audioLang) == "pt"

    /** Faixa corresponde ao idioma preferido (qualquer variante de português, se for pt). */
    fun matchesPreferred(lang: String?, label: String?, audioLang: String?): Boolean {
        val t = trackTag(lang, label) ?: return false
        val pref = normalizeLangTag(audioLang) ?: "pt"
        val prefPrimary = primaryLangCode(pref) ?: "pt"
        if (prefPrimary == "pt") return primaryLangCode(t) == "pt"
        return primaryLangCode(t) == prefPrimary
    }
}

/**
 * Regras de escolha automática da faixa de áudio. Ficam separadas do player
 * para poderem ser testadas na JVM e para nunca "esquecerem" o idioma do
 * perfil quando o ExoPlayer recria ou revela faixas no meio da reprodução
 * (HLS/DASH com faixas em etapas, troca de grupo, período DASH etc.).
 */
object AudioTrackPolicy {
    /** O código/descrição da faixa corresponde ao idioma pedido ("pt", "en", "es"...)? */
    fun langIs(raw: String?, code: String): Boolean {
        val t = normalizeLangTag(raw) ?: return false
        val wanted = primaryLangCode(code) ?: code.lowercase(Locale.ROOT)
        return primaryLangCode(t) == wanted
    }

    /** Considera também o rótulo quando o idioma da faixa vem ausente/und. */
    fun matches(lang: String?, label: String?, wanted: String): Boolean {
        val t = AudioLanguagePolicy.trackTag(lang, label) ?: return false
        val wantedPrimary = primaryLangCode(wanted) ?: return false
        return primaryLangCode(t) == wantedPrimary
    }

    private fun manualIdentity(t: AudioTrackInfo): String {
        val tag = AudioLanguagePolicy.trackTag(t.lang, t.label).orEmpty()
        val lab = t.label.trim().lowercase(Locale.ROOT)
        return "$tag|$lab"
    }

    private fun findManual(tracks: List<AudioTrackInfo>, manual: AudioManualChoice): Int? {
        if (manual.key.isNotBlank()) {
            val exact = tracks.indexOfFirst { it.key == manual.key }
            if (exact >= 0) return exact
        }
        val wantedTag = normalizeLangTag(manual.langTag)
        val wantedLabel = manual.label?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (wantedTag != null) {
            val tagMatches = tracks.indices.filter { i ->
                AudioLanguagePolicy.trackTag(tracks[i].lang, tracks[i].label) == wantedTag
            }
            if (tagMatches.isNotEmpty()) {
                val sameLabel = if (wantedLabel.isEmpty()) emptyList() else tagMatches.filter { i ->
                    tracks[i].label.trim().lowercase(Locale.ROOT) == wantedLabel
                }
                val pool = sameLabel.ifEmpty { tagMatches }
                val ordinal = manual.ordinal.coerceAtLeast(0)
                return pool.getOrNull(ordinal) ?: pool.last()
            }
        }
        if (wantedLabel.isNotEmpty()) {
            val labelMatches = tracks.indices.filter { i ->
                tracks[i].label.trim().lowercase(Locale.ROOT) == wantedLabel
            }
            if (labelMatches.isNotEmpty()) {
                val ordinal = manual.ordinal.coerceAtLeast(0)
                return labelMatches.getOrNull(ordinal) ?: labelMatches.last()
            }
        }
        return null
    }

    fun chooseDetailed(
        tracks: List<AudioTrackInfo>,
        audioLang: String,
        originalLang: String?,
        adWanted: Boolean,
        manual: Boolean,
        manualChoice: AudioManualChoice? = null,
    ): AudioPick {
        if (tracks.isEmpty()) return AudioPick(null, AudioPickReason.NONE)
        val selectedIdx = tracks.indexOfFirst { it.selected }
        val current = tracks.getOrNull(selectedIdx)

        if (manual) {
            if (manualChoice == null) return AudioPick(null, AudioPickReason.MANUAL)
            val idx = findManual(tracks, manualChoice)
            if (idx == null || idx == selectedIdx) return AudioPick(null, AudioPickReason.MANUAL)
            return AudioPick(idx, AudioPickReason.MANUAL)
        }

        val orig = primaryLangCode(originalLang)
        val prefPrimary = primaryLangCode(audioLang) ?: "pt"

        // Mexer em faixa de áudio nunca deve escolher uma faixa AD quando o
        // recurso não está ligado. Com AD ligada, só considera AD real e
        // escolhe seguindo a mesma hierarquia de idioma (preferido > original > en > qualquer AD).
        if (adWanted) {
            val ads = tracks.indices.filter { tracks[it].ad }
            if (ads.isNotEmpty()) {
                val picked = ads.minWithOrNull(
                    compareBy<Int> { i ->
                        val t = tracks[i]
                        AudioLanguagePolicy.preferenceRank(
                            AudioLanguagePolicy.trackTag(t.lang, t.label), audioLang, originalLang,
                        ) ?: 40
                    }.thenBy { i ->
                        val t = tracks[i]
                        when {
                            AudioLanguagePolicy.matchesPreferred(t.lang, t.label, audioLang) -> 0
                            langIs(t.lang, "en") -> 1
                            else -> 2
                        }
                    }.thenBy { it },
                ) ?: ads.first()
                return if (picked == selectedIdx) AudioPick(null, AudioPickReason.AD_PREFERRED)
                else AudioPick(picked, AudioPickReason.AD_PREFERRED)
            }
            // Sem faixa AD real na fonte: cai na regra normal.
        }

        val normals = tracks.indices.filter { !tracks[it].ad }
        if (normals.isEmpty()) return AudioPick(null, AudioPickReason.NONE)

        val normalRanked = normals.minWithOrNull(
            compareBy<Int> { i ->
                val t = tracks[i]
                AudioLanguagePolicy.preferenceRank(
                    AudioLanguagePolicy.trackTag(t.lang, t.label), audioLang, originalLang,
                ) ?: 90
            }.thenBy { it },
        )
        val preferred = normalRanked?.takeIf { i ->
            val t = tracks[i]
            val rank = AudioLanguagePolicy.preferenceRank(
                AudioLanguagePolicy.trackTag(t.lang, t.label), audioLang, originalLang,
            )
            // Só é "preferida" quando bate com o idioma do perfil (qualquer variante
            // para pt, ou o idioma configurado se o perfil não prefere português).
            rank != null && rank <= 2 && AudioLanguagePolicy.matchesPreferred(t.lang, t.label, audioLang)
        }

        if (preferred != null) {
            if (current != null && !current.ad && variantMatchesCurrent(current, tracks[preferred], audioLang)) {
                // Já está numa variante preferida equivalente (ex.: ABR trocou
                // representação pt-BR por outra pt-BR): não interrompe.
                return AudioPick(null, AudioPickReason.KEEP_CURRENT)
            }
            return AudioPick(preferred, AudioPickReason.PROFILE_PREFERRED)
        }

        // Sem idioma preferido disponível: nunca troca sozinho uma faixa normal
        // por outra. Se a atual é AD (e AD desligada) ou ainda não há seleção,
        // usa o idioma original, depois uma única faixa normal, depois uma faixa
        // conhecida determinística — nunca "primeira faixa" por acaso.
        if (current != null && !current.ad) {
            return AudioPick(null, AudioPickReason.KEEP_CURRENT)
        }
        if (orig != null) {
            val originalPick = normals.firstOrNull { i ->
                primaryLangCode(AudioLanguagePolicy.trackTag(tracks[i].lang, tracks[i].label)) == orig
            }
            if (originalPick != null) {
                return if (originalPick == selectedIdx) AudioPick(null, AudioPickReason.KEEP_CURRENT)
                else AudioPick(originalPick, AudioPickReason.ORIGINAL)
            }
        }
        if (normals.size == 1) {
            val only = normals[0]
            return if (only == selectedIdx) AudioPick(null, AudioPickReason.KEEP_CURRENT)
            else AudioPick(only, AudioPickReason.ONLY_TRACK)
        }
        if (current == null) return AudioPick(null, AudioPickReason.NONE)
        val known = normals.firstOrNull { i ->
            AudioLanguagePolicy.trackTag(tracks[i].lang, tracks[i].label) != null
        }
        if (known != null) {
            return if (known == selectedIdx) AudioPick(null, AudioPickReason.KEEP_CURRENT)
            else AudioPick(known, AudioPickReason.FALLBACK_TRACK)
        }
        // Todas as faixas sem idioma reconhecível e sem seleção atual: não força
        // índice arbitrário; deixa o player decidir e permite escolha manual.
        return AudioPick(null, AudioPickReason.NONE)
    }

    private fun variantMatchesCurrent(current: AudioTrackInfo, target: AudioTrackInfo, audioLang: String): Boolean {
        val cTag = AudioLanguagePolicy.trackTag(current.lang, current.label)
        val tTag = AudioLanguagePolicy.trackTag(target.lang, target.label)
        val prefPrimary = primaryLangCode(audioLang) ?: "pt"
        if (prefPrimary != "pt") return primaryLangCode(cTag) == primaryLangCode(tTag)
        val cRank = AudioLanguagePolicy.portugueseRank(cTag)
        val tRank = AudioLanguagePolicy.portugueseRank(tTag)
        // pt-BR só é substituído por pt-BR; pt genérico e pt-PT são inferiores.
        return cRank != null && tRank != null && cRank <= tRank
    }

    /**
     * Índice da faixa que deve ser forçada, ou null quando a faixa selecionada
     * já é a certa (ou quando há escolha manual).
     */
    fun choose(
        tracks: List<AudioTrackInfo>,
        audioLang: String,
        originalLang: String?,
        adWanted: Boolean,
        manual: Boolean,
    ): Int? = chooseDetailed(tracks, audioLang, originalLang, adWanted, manual).index
}

/**
 * Em qual fonte automática o failover pode cair sem trocar o idioma que a
 * pessoa está ouvindo? Se o perfil prefere português e a fonte atual tem áudio
 * em português (por dublagem reconhecida ou idioma declarado), uma fonte sem
 * português só entra por escolha manual.
 */
object StreamAudioPolicy {
    fun hasAudioLanguage(s: StreamItem, code: String): Boolean {
        val wanted = primaryLangCode(code) ?: code.lowercase(Locale.ROOT)
        if (s.audioLanguages.any { primaryLangCode(normalizeLangTag(it) ?: it) == wanted }) return true
        return when (wanted) {
            "pt" -> s.dubbed || s.adPortuguese
            else -> false
        }
    }

    fun autoFailoverAllowed(current: StreamItem, candidate: StreamItem, prefersPt: Boolean): Boolean {
        if (!prefersPt) return true
        val currentHasPt = hasAudioLanguage(current, "pt")
        if (!currentHasPt) return true
        return hasAudioLanguage(candidate, "pt")
    }

    /** Há fontes tocáveis, mas nenhuma com áudio em português (para explicar o bloqueio). */
    fun onlyNonPortugueseRemain(candidates: List<StreamItem>, prefersPt: Boolean): Boolean =
        prefersPt && candidates.isNotEmpty() && candidates.none { hasAudioLanguage(it, "pt") }

    /**
     * O failover foi bloqueado por idioma: a fonte que falhou tinha português,
     * o perfil prefere português e só restaram candidatas sem português.
     */
    fun failoverBlockedByLanguage(
        failed: StreamItem?,
        candidates: List<StreamItem>,
        prefersPt: Boolean,
    ): Boolean = failed != null && hasAudioLanguage(failed, "pt") && onlyNonPortugueseRemain(candidates, prefersPt)

    /** Explica em texto curto por que um failover foi bloqueado (diagnóstico sanitizado). */
    fun blockReason(current: StreamItem, candidate: StreamItem, prefersPt: Boolean): String? =
        if (autoFailoverAllowed(current, candidate, prefersPt)) null
        else "pt_source_to_non_pt_candidate"
}
