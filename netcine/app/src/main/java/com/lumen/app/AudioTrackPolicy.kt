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
    val ad: Boolean = false,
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
                .put("ad", choice.ad)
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
            val ad = o.optBoolean("ad", false) || key.split('|').getOrNull(2) == "1"
            if (key.isEmpty() && tag == null && label == null) null
            else AudioManualChoice(key, tag, label, ordinal, ad)
        }.getOrNull()
    }
}

enum class AudioPickReason {
    MANUAL,
    MANUAL_FALLBACK,
    AD_PREFERRED,
    PROFILE_PREFERRED,
    SECONDARY_PREFERRED,
    ORIGINAL,
    KEEP_CURRENT,
    ONLY_TRACK,
    FALLBACK_TRACK,
    PREFERRED_MISSING,
    UNIDENTIFIED,
    NONE,
}

/**
 * Resultado da política de áudio.
 * - [index] é a faixa que deve ser fixada/forçada, ou null quando a seleção atual já é a certa.
 * - [manualMissing] indica que havia escolha manual, mas o alvo sumiu desta fonte.
 * - [preferredMissing] indica que o idioma preferido do perfil não existe nesta fonte.
 * - [unidentified] indica que não foi possível identificar o idioma das faixas (≠ ausência).
 */
data class AudioPick(
    val index: Int?,
    val reason: AudioPickReason,
    val manualMissing: Boolean = false,
    val preferredMissing: Boolean = false,
    val unidentified: Boolean = false,
)

/**
 * Hierarquia única de idioma para áudio: preferência efetiva do perfil
 * (pt expande para pt-BR > pt genérico > pt-PT), depois idioma original,
 * depois as demais faixas de forma determinística.
 */
object AudioLanguagePolicy {
    /** Idiomas em ordem para constraints do Media3. */
    fun preferredLanguageChain(audioLang: String?): List<String> {
        val tag = normalizeLangTag(audioLang) ?: "pt"
        return when {
            // Escolha explícita de pt-PT não pode ser trocada por pt-BR só porque o perfil é pt.
            tag == "pt-pt" -> listOf("pt-pt", "pt", "pt-br", "pob")
            primaryLangCode(tag) == "pt" -> listOf("pt-br", "pt", "pt-pt", "pob")
            else -> listOf(tag, primaryLangCode(tag) ?: tag)
        }
    }

    private val subtitleOrCommentary = Regex(
        "(?:^|[^a-z0-9])(?:subs?|subtitles?|legendas?|legenda|cc|sdh|caption|captions|" +
            "comentarios?|comentários?|commentar(?:y|ies))(?:$|[^a-z0-9])",
        RegexOption.IGNORE_CASE,
    )
    private val labelTrail = Regex(
        "(?i)[\\s._-]*(?:\\[original]|\\(original\\)|[-–]?\\s*(?:audiodescri[cç][aã]o|audio\\s*description|" +
            "ad|commentary|coment[aá]rios?))\\s*$",
    )

    /** Reduz rótulos humanos inequívocos a um tag; nunca usa URL/nome de arquivo. */
    fun inferTagFromLabel(label: String?): String? {
        val raw = label?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > 64) return null
        val low = raw.lowercase(Locale.ROOT)
        if (subtitleOrCommentary.containsMatchIn(low)) return null
        val stripped = raw.replace(labelTrail, "").trim().ifEmpty { raw }
        // "Dublado"/"Nacional" isolados: normalizeLangTag já reconhece Dublado; nacional aqui.
        if (Regex("(?:^|[^a-z0-9])nacional(?:$|[^a-z0-9])", RegexOption.IGNORE_CASE).containsMatchIn(stripped)) {
            return "pt"
        }
        return normalizeLangTag(stripped)
    }

    /**
     * Tag efetivo da faixa. O código técnico da mídia manda, exceto quando um
     * rótulo humano inequivocamente em português contradiz um código não
     * português — caso clássico do MKV do Media3, que reporta "eng" por padrão
     * quando a faixa não declara Language e o nome real é "Português (Brasil)"
     * ou "Dublado". Nesse conflito o rótulo humano prevalece (é o que a pessoa
     * vê e escolhe no menu). Para os demais idiomas, só o rótulo é usado quando
     * o código é ausente/und/unknown.
     */
    fun trackTag(lang: String?, label: String?): String? {
        val declared = normalizeLangTag(lang)
        val fromLabel = inferTagFromLabel(label)
        if (declared != null) {
            // O extrator Matroska do Media3 reporta "en" quando a faixa não tem
            // Language; nesse caso (e em manifests que dizem "en" mas rotulam
            // "Português"/"Dublado") o rótulo inequívoco em português prevalece.
            if (fromLabel != null && primaryLangCode(fromLabel) == "pt" && primaryLangCode(declared) == "en") {
                return fromLabel
            }
            return declared
        }
        return fromLabel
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
     * Menor é melhor. null = metadado desconhecido (não é preferido nem
     * estrangeiro reconhecido; fica para depois das faixas identificadas).
     */
    fun preferenceRank(tag: String?, audioLang: String?, originalLang: String?): Int? {
        val t = normalizeLangTag(tag) ?: return null
        val prefTag = normalizeLangTag(audioLang) ?: "pt"
        val prefPrimary = primaryLangCode(prefTag) ?: "pt"
        val origPrimary = primaryLangCode(originalLang)
        val tPrimary = primaryLangCode(t) ?: return null
        if (prefPrimary == "pt" && tPrimary == "pt") {
            // Escolha explícita de pt-PT (perfil ou manual): a hierarquia
            // europeia vale ali (pt-PT > pt > pt-BR), sem o pt-BR roubar a faixa.
            return if (prefTag == "pt-pt") {
                when (t) {
                    "pt-pt" -> 0
                    "pt" -> 1
                    else -> 2
                }
            } else {
                portugueseRank(t) ?: 1
            }
        }
        if (tPrimary == prefPrimary) {
            if (t == prefTag) return 0
            return 1
        }
        if (origPrimary != null && tPrimary == origPrimary) return 10
        // Perfil não-português: depois do original ainda prefere português a outro estrangeiro.
        if (isPortugueseTag(t)) return if (origPrimary == "pt") 10 else 20 + (portugueseRank(t) ?: 1)
        return 30
    }

    fun prefersPortuguese(audioLang: String?): Boolean =
        primaryLangCode(normalizeLangTag(audioLang) ?: "pt") == "pt"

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

    private fun manualAd(choice: AudioManualChoice): Boolean =
        choice.ad || choice.key.split('|').getOrNull(2) == "1"

    private fun variantDistance(wanted: String?, candidate: String?): Int {
        val w = normalizeLangTag(wanted) ?: return 0
        val c = normalizeLangTag(candidate) ?: return 3
        if (w == c) return 0
        if (primaryLangCode(w) != "pt" || primaryLangCode(c) != "pt") return 1
        fun pos(t: String): Int = when (t) {
            "pt-br" -> 0
            "pt" -> 1
            "pt-pt" -> 2
            else -> 1
        }
        return kotlin.math.abs(pos(w) - pos(c)) + 1
    }

    private fun findManual(tracks: List<AudioTrackInfo>, manual: AudioManualChoice): Int? {
        val wantedAd = manualAd(manual)
        // Escolha normal nunca encontra faixa AD (e vice-versa): se o tipo pedido
        // não existe na fonte, a escolha manual está ausente.
        val nonAdTarget = tracks.indices.filter { tracks[it].ad == wantedAd }
        if (nonAdTarget.isEmpty()) return null
        // 1) identidade exata (mesma fonte/grupo).
        if (manual.key.isNotBlank()) {
            val exact = tracks.indexOfFirst { it.key == manual.key }
            if (exact >= 0) return exact
        }
        val wantedTag = normalizeLangTag(manual.langTag) ?: AudioLanguagePolicy.inferTagFromLabel(manual.label)
        val wantedLabel = manual.label?.trim()?.lowercase(Locale.ROOT).orEmpty()
        fun pickPool(pool: List<Int>): Int? {
            if (pool.isEmpty()) return null
            val sameLabel = if (wantedLabel.isEmpty()) emptyList() else pool.filter {
                tracks[it].label.trim().lowercase(Locale.ROOT) == wantedLabel
            }
            val chosen = sameLabel.ifEmpty { pool }
            val ordinal = manual.ordinal.coerceAtLeast(0)
            return chosen.getOrNull(ordinal) ?: chosen.first()
        }
        // 2) mesmo tag (respeitando normal/AD: escolha normal nunca vira AD).
        if (wantedTag != null) {
            val exactTag = nonAdTarget.filter {
                AudioLanguagePolicy.trackTag(tracks[it].lang, tracks[it].label) == wantedTag
            }
            pickPool(exactTag)?.let { return it }
            // 3) mesma família linguística (ex.: pt-BR manual encontra pt/pt-PT na fonte
            //    seguinte; pt genérico manual encontra pt-BR antes de pt-PT).
            val wantedPrimary = primaryLangCode(wantedTag)
            if (wantedPrimary != null) {
                val sameLang = nonAdTarget
                    .filter { primaryLangCode(AudioLanguagePolicy.trackTag(tracks[it].lang, tracks[it].label)) == wantedPrimary }
                    .sortedWith(compareBy<Int> { i ->
                        variantDistance(wantedTag, AudioLanguagePolicy.trackTag(tracks[i].lang, tracks[i].label))
                    }.thenBy { it })
                pickPool(sameLang)?.let { return it }
            }
        }
        // 4) mesmo rótulo humano (último recurso).
        if (wantedLabel.isNotEmpty()) {
            val labelMatches = nonAdTarget.filter {
                tracks[it].label.trim().lowercase(Locale.ROOT) == wantedLabel
            }
            pickPool(labelMatches)?.let { return it }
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
        val selectedIdx = tracks.indexOfFirst { it.selected }.takeIf { it >= 0 }

        if (manual) {
            if (manualChoice == null) return AudioPick(null, AudioPickReason.MANUAL)
            val idx = findManual(tracks, manualChoice)
            if (idx != null) {
                return if (idx == selectedIdx) AudioPick(null, AudioPickReason.MANUAL)
                else AudioPick(idx, AudioPickReason.MANUAL)
            }
            // Alvo manual sumiu desta fonte/período: nunca deixa o Media3 escolher
            // sozinho — aplica a hierarquia automática (perfil > original > ...) e
            // sinaliza que a escolha manual não estava disponível.
            val auto = chooseAuto(tracks, selectedIdx, audioLang, originalLang, adWanted)
            return auto.copy(reason = AudioPickReason.MANUAL_FALLBACK, manualMissing = true)
        }
        return chooseAuto(tracks, selectedIdx, audioLang, originalLang, adWanted)
    }

    private fun chooseAuto(
        tracks: List<AudioTrackInfo>,
        selectedIdx: Int?,
        audioLang: String,
        originalLang: String?,
        adWanted: Boolean,
    ): AudioPick {
        val current = tracks.getOrNull(selectedIdx ?: -1)
        val orig = primaryLangCode(originalLang)

        // Mexer em faixa de áudio nunca deve escolher uma faixa AD quando o
        // recurso não está ligado.
        if (adWanted) {
            val ads = tracks.indices.filter { tracks[it].ad }
            if (ads.isNotEmpty()) {
                val picked = ads.minWithOrNull(
                    compareBy<Int> { i ->
                        val t = tracks[i]
                        AudioLanguagePolicy.preferenceRank(
                            AudioLanguagePolicy.trackTag(t.lang, t.label), audioLang, originalLang,
                        ) ?: 50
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

        val ranked = normals.minWithOrNull(
            compareBy<Int> { i ->
                val t = tracks[i]
                AudioLanguagePolicy.preferenceRank(
                    AudioLanguagePolicy.trackTag(t.lang, t.label), audioLang, originalLang,
                ) ?: 60
            }.thenBy { i ->
                variantDistance(
                    normalizeLangTag(audioLang) ?: "pt",
                    AudioLanguagePolicy.trackTag(tracks[i].lang, tracks[i].label),
                )
            }.thenBy { it },
        )
        val preferred = ranked?.takeIf { i ->
            val t = tracks[i]
            AudioLanguagePolicy.matchesPreferred(t.lang, t.label, audioLang)
        }

        if (preferred != null) {
            val target = tracks[preferred]
            val keep = current != null && selectedIdx != null && !current.ad &&
                AudioLanguagePolicy.matchesPreferred(current.lang, current.label, audioLang) &&
                !isLowerPortugueseVariant(current, target, audioLang)
            return if (keep) AudioPick(null, AudioPickReason.KEEP_CURRENT)
            else AudioPick(preferred, AudioPickReason.PROFILE_PREFERRED)
        }

        // Nenhuma faixa no idioma preferido.
        val recognized = normals.filter {
            AudioLanguagePolicy.trackTag(tracks[it].lang, tracks[it].label) != null
        }
        val currentNormal = current != null && selectedIdx != null && !current.ad
        if (recognized.isEmpty()) {
            // Idioma desconhecido não é o mesmo que ausência do idioma preferido.
            return when {
                currentNormal -> AudioPick(null, AudioPickReason.UNIDENTIFIED, unidentified = true)
                normals.singleOrNull() != null -> AudioPick(normals[0], AudioPickReason.ONLY_TRACK, unidentified = true)
                else -> AudioPick(null, AudioPickReason.NONE, unidentified = true)
            }
        }

        // Há faixas reconhecidas, mas nenhuma no idioma preferido: escolhe um
        // fallback determinístico (atual normal > original > única > primeira
        // conhecida) e sinaliza a ausência para a UI e para a troca de fonte.
        if (currentNormal) {
            return AudioPick(null, AudioPickReason.PREFERRED_MISSING, preferredMissing = true)
        }
        if (orig != null) {
            val originalPick = recognized.firstOrNull { i ->
                primaryLangCode(AudioLanguagePolicy.trackTag(tracks[i].lang, tracks[i].label)) == orig
            }
            if (originalPick != null) {
                // Fallback determinístico para o original, mas marcado como
                // ausência do idioma preferido (UI/failover/diagnóstico).
                return AudioPick(originalPick, AudioPickReason.ORIGINAL, preferredMissing = true)
            }
        }
        if (normals.size == 1) {
            return AudioPick(normals[0], AudioPickReason.ONLY_TRACK, preferredMissing = true)
        }
        return AudioPick(recognized.first(), AudioPickReason.FALLBACK_TRACK, preferredMissing = true)
    }

    private fun isLowerPortugueseVariant(current: AudioTrackInfo, target: AudioTrackInfo, audioLang: String): Boolean {
        val prefTag = normalizeLangTag(audioLang) ?: "pt"
        if (primaryLangCode(prefTag) != "pt") return false
        fun rank(tag: String?): Int? {
            val t = normalizeLangTag(tag) ?: return null
            if (primaryLangCode(t) != "pt") return null
            if (prefTag == "pt-pt") return when (t) {
                "pt-pt" -> 0
                "pt" -> 1
                else -> 2
            }
            return AudioLanguagePolicy.portugueseRank(t)
        }
        val cRank = rank(AudioLanguagePolicy.trackTag(current.lang, current.label))
        val tRank = rank(AudioLanguagePolicy.trackTag(target.lang, target.label))
        return cRank != null && tRank != null && cRank > tRank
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
 * pessoa está ouvindo?
 */
enum class AudioEvidence { HAS, LACKS, UNKNOWN }

object StreamAudioPolicy {
    /**
     * Evidência de idioma da fonte: quando o add-on declara `audioLanguages`,
     * essa lista manda (um título "Dublado" nunca sobrepõe uma lista só com
     * inglês). `dubbed`/`adPortuguese` só valem quando não há lista declarada.
     */
    fun hasAudioLanguage(s: StreamItem, code: String): Boolean {
        val wanted = primaryLangCode(code) ?: code.lowercase(Locale.ROOT)
        val declared = s.audioLanguages.mapNotNull { normalizeLangTag(it) }
        if (declared.isNotEmpty()) {
            return declared.any { primaryLangCode(it) == wanted }
        }
        return when (wanted) {
            "pt" -> s.dubbed || s.adPortuguese
            else -> false
        }
    }

    /**
     * Evidência tri-valorada: ausência de metadados não é prova de que a fonte
     * NÃO tem o idioma. Só é LACKS quando o add-on declarou a lista de idiomas
     * sem ele (ou, para pt, quando há metadados fortes de idioma estrangeiro).
     */
    fun evidence(s: StreamItem, code: String): AudioEvidence {
        val wanted = primaryLangCode(code) ?: code.lowercase(Locale.ROOT)
        val declared = s.audioLanguages.mapNotNull { normalizeLangTag(it) }
        if (declared.isNotEmpty()) {
            return if (declared.any { primaryLangCode(it) == wanted }) AudioEvidence.HAS else AudioEvidence.LACKS
        }
        return when (wanted) {
            "pt" -> if (s.dubbed || s.adPortuguese) AudioEvidence.HAS else AudioEvidence.UNKNOWN
            else -> AudioEvidence.UNKNOWN
        }
    }

    /**
     * Ordena fontes por evidência do idioma: quem declara tê-lo (HAS) na frente,
     * depois metadados ausentes/desconhecidos (UNKNOWN) e por último quem declara
     * uma lista sem ele (LACKS). Preserva a ordem original dentro de cada grupo.
     */
    fun orderByEvidence(sources: List<StreamItem>, code: String): List<StreamItem> =
        if (sources.size <= 1) sources
        else sources.sortedByDescending {
            when (evidence(it, code)) {
                AudioEvidence.HAS -> 2
                AudioEvidence.UNKNOWN -> 1
                AudioEvidence.LACKS -> 0
            }
        }

    fun hasAudioLanguage(s: StreamItem, code: String, declaredOnly: Boolean): Boolean {
        if (!declaredOnly) return hasAudioLanguage(s, code)
        val wanted = primaryLangCode(code) ?: code.lowercase(Locale.ROOT)
        return s.audioLanguages.mapNotNull { normalizeLangTag(it) }.any { primaryLangCode(it) == wanted }
    }

    /**
     * @param currentLang idioma realmente ativo no player (detectado pelas
     * faixas reais), quando conhecido. Tem precedência sobre os metadados.
     * @param protectedLang idioma que o usuário quer preservar (escolha manual
     * ou preferência do perfil); se null, usa "pt" quando [prefersPt].
     */
    fun autoFailoverAllowed(
        current: StreamItem,
        candidate: StreamItem,
        prefersPt: Boolean,
        currentLang: String? = null,
        protectedLang: String? = null,
    ): Boolean {
        val protectedTag = normalizeLangTag(protectedLang)
            ?: if (prefersPt) "pt" else null
        if (protectedTag == null) return true
        val protectedPrimary = primaryLangCode(protectedTag) ?: protectedTag
        val curTag = normalizeLangTag(currentLang)
        val preserve = if (curTag != null) {
            primaryLangCode(curTag) == protectedPrimary
        } else {
            // Sem idioma real do player: só protege quando a fonte atual tem
            // evidência do idioma preferido.
            hasAudioLanguage(current, protectedPrimary)
        }
        if (!preserve) {
            // Ainda assim, se a candidata é declaradamente do idioma protegido,
            // trocar para ela é uma melhora, não uma perda.
            return true
        }
        // Preservando o idioma protegido: candidata precisa provar que o tem.
        // Para pt (idioma padrão do app), ausência de metadados não basta;
        // para outros idiomas, metadados ausentes são desconhecidos, não negativos.
        val ev = evidence(candidate, protectedPrimary)
        if (ev == AudioEvidence.HAS) return true
        if (protectedPrimary == "pt") return false
        return ev == AudioEvidence.UNKNOWN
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
