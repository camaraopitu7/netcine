package com.lumen.app

/** Estado de áudio observado pelo player para UI, ViewModel e failover. */
data class AudioRuntimeState(
    val activeLang: String?,
    val availability: String,
    val manualLang: String?,
    val preferredMissing: Boolean,
    val manualMissing: Boolean,
    val unidentified: Boolean,
    val manualApplied: Boolean,
)

/**
 * Decisão única e testável de qual faixa de áudio deve ficar fixada no player.
 * Diferente de [AudioTrackPolicy.chooseDetailed], sempre devolve um alvo quando
 * existe qualquer faixa identificável/selecionada: o player instala um override
 * mesmo quando a faixa-alvo já está selecionada. Assim o Media3 não volta a
 * escolher sozinho quando reconstrói TrackGroups (HLS chunkless, DASH por
 * período, troca de qualidade/manifesto).
 */
data class AudioSelection(
    val targetIndex: Int?,
    val selectedIndex: Int?,
    val pick: AudioPick,
    val pin: Boolean,
    val availability: String,
    val manualTargetLang: String?,
) {
    fun state(tracks: List<AudioTrackInfo>): AudioRuntimeState {
        val active = tracks.getOrNull(targetIndex ?: selectedIndex ?: -1)
        val activeLang = active?.let { AudioLanguagePolicy.trackTag(it.lang, it.label) }
        return AudioRuntimeState(
            activeLang = activeLang,
            availability = availability,
            manualLang = manualTargetLang,
            preferredMissing = pick.preferredMissing,
            manualMissing = pick.manualMissing,
            unidentified = pick.unidentified,
            manualApplied = pick.reason == AudioPickReason.MANUAL && !pick.manualMissing,
        )
    }
}

internal fun manualTargetLang(choice: AudioManualChoice?): String? {
    if (choice == null) return null
    return normalizeLangTag(choice.langTag) ?: AudioLanguagePolicy.inferTagFromLabel(choice.label)
}

internal fun decideAudioSelection(
    tracks: List<AudioTrackInfo>,
    audioLang: String,
    originalLang: String?,
    adWanted: Boolean,
    manualChoice: AudioManualChoice?,
): AudioSelection {
    val pick = AudioTrackPolicy.chooseDetailed(
        tracks = tracks,
        audioLang = audioLang,
        originalLang = originalLang,
        adWanted = adWanted,
        manual = manualChoice != null,
        manualChoice = manualChoice,
    )
    val selected = tracks.indexOfFirst { it.selected }.takeIf { it >= 0 }
    val target = pick.index ?: selected
    val availability = when {
        tracks.isEmpty() -> "none"
        pick.manualMissing && pick.preferredMissing -> "manual_and_preferred_missing"
        pick.manualMissing -> "manual_missing"
        pick.preferredMissing -> "preferred_missing"
        pick.unidentified -> "unidentified"
        pick.reason == AudioPickReason.MANUAL -> "manual"
        pick.reason == AudioPickReason.AD_PREFERRED -> "ad"
        pick.reason == AudioPickReason.KEEP_CURRENT ||
            pick.reason == AudioPickReason.PROFILE_PREFERRED -> "preferred"
        pick.reason == AudioPickReason.ONLY_TRACK -> "only_track"
        pick.reason == AudioPickReason.ORIGINAL ||
            pick.reason == AudioPickReason.FALLBACK_TRACK -> "fallback"
        else -> "unknown"
    }
    // Fixa o alvo sempre que possível (inclusive quando já está selecionado):
    // é o que impede o Media3 de reescolher após reconstruir os TrackGroups.
    val pin = target != null
    return AudioSelection(
        targetIndex = target,
        selectedIndex = selected,
        pick = pick,
        pin = pin,
        availability = availability,
        manualTargetLang = manualTargetLang(manualChoice),
    )
}
