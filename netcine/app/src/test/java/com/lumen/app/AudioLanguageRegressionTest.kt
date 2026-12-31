package com.lumen.app

import com.lumen.app.cloud.CloudCodec
import com.lumen.app.cloud.CloudItemKind
import com.lumen.app.cloud.CloudMergePolicy
import com.lumen.app.cloud.CloudPayload
import com.lumen.app.cloud.LocalProfileSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Matriz de regressão do sistema de idiomas e faixas de áudio.
 *
 * Cobre a hierarquia pt-BR > pt > pt-PT > preferido/secundário > original,
 * escolha manual persistente, troca de fonte/falha, HLS EXT-X-MEDIA, DASH
 * multi-período, legendas sem efeito no áudio, audiodescrição, ranking de
 * fontes/download e normalização de perfil/sincronização.
 */
class LanguagesAndNormalizationTest {
    @Test
    fun normalizesLanguageCodesAndNames() {
        assertEquals("pt-br", normalizeLangTag("pt-BR"))
        assertEquals("pt-br", normalizeLangTag("pob"))
        assertEquals("pt-br", normalizeLangTag("pt_br"))
        assertEquals("pt-br", normalizeLangTag("Português (Brasil)"))
        assertEquals("pt", normalizeLangTag("por"))
        assertEquals("pt", normalizeLangTag("Portuguese"))
        assertEquals("pt-pt", normalizeLangTag("pt-PT"))
        assertEquals("pt-pt", normalizeLangTag("Português (Portugal)"))
        assertEquals("en", normalizeLangTag("eng"))
        assertEquals("en", normalizeLangTag("English"))
        assertEquals("es", normalizeLangTag("spa"))
        assertEquals("ru", normalizeLangTag("Russian"))
        assertNull(normalizeLangTag("und"))
        assertNull(normalizeLangTag("unknown"))
        assertNull(normalizeLangTag(""))
        assertNull(normalizeLangTag(null))
    }

    @Test
    fun doesNotConfusePortugueseVariants() {
        assertEquals(0, portugueseVariantRank("pt-BR"))
        assertEquals(1, portugueseVariantRank("pt"))
        assertEquals(2, portugueseVariantRank("pt-PT"))
        assertNull(portugueseVariantRank("en"))
        assertEquals("Português (Brasil)", languageTagDisplay("pt-BR"))
        assertEquals("Português (Portugal)", languageTagDisplay("pt-PT"))
        assertEquals("Português", languageTagDisplay("pt"))
        assertEquals("Inglês", languageTagDisplay("en"))
    }

    @Test
    fun profileAudioLangNormalizesWithoutInventingLanguage() {
        assertEquals("pt", normalizeProfileAudioLang("pt-BR"))
        assertEquals("pt", normalizeProfileAudioLang("por"))
        assertEquals("en", normalizeProfileAudioLang("en-US"))
        assertEquals("es", normalizeProfileAudioLang("es-ES"))
        // Valor vazio/corrompido cai no padrão pt em vez de virar idioma aleatório.
        assertEquals("pt", normalizeProfileAudioLang(""))
        assertEquals("pt", normalizeProfileAudioLang("und"))
        assertEquals("pt", normalizeProfileAudioLang(null))
    }

    @Test
    fun preferenceChainForPortugueseStartsWithBrazilianThenGenericThenPortugal() {
        val chain = AudioLanguagePolicy.preferredLanguageChain("pt")
        assertEquals(listOf("pt-br", "pt", "pt-pt", "pob"), chain)
        assertEquals(listOf("pt-br", "pt", "pt-pt", "pob"), AudioLanguagePolicy.preferredLanguageChain("pt-BR"))
        assertEquals(listOf("pt-pt", "pt", "pt-br", "pob"), AudioLanguagePolicy.preferredLanguageChain("pt-PT"))
        assertEquals(listOf("en", "en"), AudioLanguagePolicy.preferredLanguageChain("en"))
    }

    @Test
    fun syncableLanguagePreferencesAreCanonicalAndRejectGarbage() {
        assertEquals("pt", canonicalSyncPreference("audio", "pt-BR"))
        assertEquals("pt", canonicalSyncPreference("audio", "Portuguese"))
        assertEquals("en", canonicalSyncPreference("audio", "en-US"))
        assertEquals("es", canonicalSyncPreference("audio", "Español"))
        assertNull(canonicalSyncPreference("audio", "klingon"))
        assertNull(canonicalSyncPreference("audio", "bogus"))
        assertEquals("off", canonicalSyncPreference("sub", "off"))
        assertEquals("pt", canonicalSyncPreference("sub", "pt-PT"))
        assertNull(canonicalSyncPreference("sub", ""))
        assertEquals("14", canonicalSyncPreference("parental", "14"))
    }

    @Test
    fun cloudEffectivePrefsNormalizesLegacyLanguagesAndNeverPushesGarbage() {
        val snap = LocalProfileSnapshot(
            profileId = "perfil-1",
            name = "Ana",
            userData = UserData("Ana"),
            prefs = mapOf(
                "audio" to "pt-BR",
                "sub" to "Portuguese",
                "parental" to "bogus-value",
                "autonext" to "false",
                "pin" to "hash-secreto",
            ),
        )
        val eff = CloudCodec.effectivePrefs(snap)
        assertEquals("pt", eff["audio"])
        assertEquals("pt", eff["sub"])
        assertEquals("free", eff["parental"])
        assertEquals("false", eff["autonext"])
        assertFalse(eff.containsKey("pin"))
        // Valor de idioma fora do contrato cai no padrão em vez de envenenar o push.
        val bad = LocalProfileSnapshot(
            profileId = "perfil-1",
            name = "Ana",
            userData = UserData("Ana"),
            prefs = mapOf("audio" to "klingon", "sub" to "???"),
        )
        val badEff = CloudCodec.effectivePrefs(bad)
        assertEquals("pt", badEff["audio"])
        assertEquals("pt", badEff["sub"])
    }

    @Test
    fun explicitDeclaredLanguageBeatsLabelExceptStrongPortugueseOverGenericEnglish() {
        // "und" com rótulo humano pode ser resolvido.
        assertEquals("pt-br", AudioLanguagePolicy.trackTag("und", "Português (Brasil)"))
        // MKV sem Language: o Media3 reporta "eng" por padrão; rótulo inequívoco
        // em português prevalece para a faixa não tocar em inglês.
        assertEquals("pt-br", AudioLanguagePolicy.trackTag("en", "Português (Brasil)"))
        assertEquals("pt", AudioLanguagePolicy.trackTag("en", "Dublado"))
        // Código já em português e rótulo de variante: o código vence.
        assertEquals("pt-pt", AudioLanguagePolicy.trackTag("pt-PT", "Português (Brasil)"))
        // Idioma estrangeiro declarado com rótulo estrangeiro: código vence.
        assertEquals("en", AudioLanguagePolicy.trackTag("en", "Español"))
        assertNull(AudioLanguagePolicy.trackTag("und", "Server 3"))
    }
}

class AudioTrackHierarchyTest {
    private fun track(lang: String, label: String = "", ad: Boolean = false, selected: Boolean = false, key: String = "") =
        AudioTrackInfo(lang, label, ad, selected, key)

    @Test
    fun choosesBrazilianPortugueseEvenWhenEnglishIsDefaultSelected() {
        val tracks = listOf(
            track("en", "English", selected = true),
            track("pt-pt", "Português (Portugal)"),
            track("pt", "Português"),
            track("pt-br", "Português (Brasil)"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(tracks, "pt", "en", adWanted = false, manual = false)
        assertEquals(AudioPickReason.PROFILE_PREFERRED, pick.reason)
        assertEquals(3, pick.index)
    }

    @Test
    fun hierarchyFallsBackFromBrazilianToGenericToPortugal() {
        val generic = listOf(
            track("en", "English", selected = true),
            track("pt-pt", "Português (Portugal)"),
            track("pt", "Português"),
        )
        assertEquals(2, AudioTrackPolicy.chooseDetailed(generic, "pt", "en", false, false).index)
        val portugalOnly = listOf(
            track("en", "English", selected = true),
            track("pt-pt", "Português (Portugal)"),
        )
        assertEquals(1, AudioTrackPolicy.chooseDetailed(portugalOnly, "pt", "en", false, false).index)
    }

    @Test
    fun explicitPtPtProfilePrefersEuropeanOverBrazilian() {
        val tracks = listOf(
            track("en", "English", selected = true),
            track("pt-br", "Português (Brasil)"),
            track("pt-pt", "Português (Portugal)"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(tracks, "pt-PT", "en", adWanted = false, manual = false)
        assertEquals(2, pick.index)
        // pt-PT já selecionado não é rebaixado para pt-BR só porque existe pt-BR.
        val current = listOf(
            track("pt-pt", "Português (Portugal)", selected = true),
            track("pt-br", "Português (Brasil)"),
        )
        val keep = AudioTrackPolicy.chooseDetailed(current, "pt-PT", "en", adWanted = false, manual = false)
        assertNull(keep.index)
        assertEquals(AudioPickReason.KEEP_CURRENT, keep.reason)
        // pt genérico vem antes de pt-BR na hierarquia europeia explícita.
        val generic = listOf(
            track("pt-br", "Português (Brasil)"),
            track("pt", "Português"),
        )
        assertEquals(1, AudioTrackPolicy.chooseDetailed(generic, "pt-PT", "en", false, false).index)
        // pt-BR selecionado sobe para pt-PT quando o perfil pediu pt-PT.
        val upgrade = listOf(
            track("pt-br", "Português (Brasil)", selected = true),
            track("pt-pt", "Português (Portugal)"),
        )
        assertEquals(1, AudioTrackPolicy.chooseDetailed(upgrade, "pt-PT", "en", false, false).index)
    }

    @Test
    fun signalsPreferredLanguageMissingAndKeepsCurrentNormalTrack() {
        val tracks = listOf(
            track("en", "English", selected = true),
            track("es", "Español"),
            track("ru", "Русский"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(tracks, "pt", "en", adWanted = false, manual = false)
        assertNull(pick.index)
        assertEquals(AudioPickReason.PREFERRED_MISSING, pick.reason)
        assertTrue(pick.preferredMissing)
    }

    @Test
    fun recognizesPortugueseByLabelWhenLanguageIsUnd() {
        val tracks = listOf(
            track("en", "English", selected = true),
            track("und", "Português (Brasil)"),
        )
        assertEquals(1, AudioTrackPolicy.chooseDetailed(tracks, "pt", "en", false, false).index)
    }

    @Test
    fun profileWithEnglishPreferencePrefersEnglishButRemembersOriginal() {
        val tracks = listOf(
            track("pt-br", "Português (Brasil)", selected = true),
            track("en", "English"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(tracks, "en", "pt", adWanted = false, manual = false)
        assertEquals(1, pick.index)
        assertEquals(AudioPickReason.PROFILE_PREFERRED, pick.reason)
    }

    @Test
    fun doesNotConfuseOriginalLanguageWithProfilePreference() {
        // Perfil prefere pt, original é inglês: enquanto só existe inglês, não troca;
        // quando pt aparece, assume. Nunca usa o original como se fosse preferência.
        val first = listOf(track("en", "English", selected = true), track("es", "Español"))
        assertNull(AudioTrackPolicy.chooseDetailed(first, "pt", "en", false, false).index)
        val later = listOf(
            track("en", "English", selected = true),
            track("es", "Español"),
            track("pt-br", "Português (Brasil)"),
        )
        assertEquals(2, AudioTrackPolicy.chooseDetailed(later, "pt", "en", false, false).index)
    }

    @Test
    fun manualChoicePersistsAcrossRecreatedTrackGroupsAndBeatsProfile() {
        val manual = AudioManualChoice("en|english", "en", "English", 0)
        // Mesma faixa em um novo grupo (nova fonte/período): identidade estável reencontra.
        val recreated = listOf(
            track("pt-br", "Português (Brasil)", selected = true, key = "pt-br|português (brasil)"),
            track("en", "English", key = "en|english"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(
            recreated, "pt", "en", adWanted = false, manual = true, manualChoice = manual,
        )
        assertEquals(AudioPickReason.MANUAL, pick.reason)
        assertEquals(1, pick.index)
    }

    @Test
    fun manualChoiceMissingInNewSourceDoesNotSilentlyPickAnotherTrack() {
        val manual = AudioManualChoice("en|english", "en", "English", 0)
        val noEnglish = listOf(
            track("pt-br", "Português (Brasil)", selected = true, key = "pt-br|português (brasil)"),
            track("es", "Español", key = "es|español"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(
            noEnglish, "pt", "en", adWanted = false, manual = true, manualChoice = manual,
        )
        // A escolha manual sumiu: cai na hierarquia automática (pt-BR ativo)
        // e sinaliza manualMissing para a UI — nunca fica em silêncio.
        assertNull(pick.index)
        assertEquals(AudioPickReason.MANUAL_FALLBACK, pick.reason)
        assertTrue(pick.manualMissing)
        // Quando a faixa escolhida volta (outro período/fonte), é reaplicada.
        val back = noEnglish + track("en", "English", key = "en|english")
        assertEquals(2, AudioTrackPolicy.chooseDetailed(back, "pt", "en", false, true, manual).index)
    }

    @Test
    fun manualChoiceIdentifiesTrackByLanguageAndLabelNotIndex() {
        val chosen = AudioManualChoice("pt-pt|português (portugal)", "pt-pt", "Português (Portugal)", 0)
        val tracks = listOf(
            track("pt-br", "Português (Brasil)", selected = true, key = "pt-br|português (brasil)"),
            track("pt-pt", "Português (Portugal)", key = "pt-pt|português (portugal)"),
        )
        assertEquals(1, AudioTrackPolicy.chooseDetailed(tracks, "pt", "en", false, true, chosen).index)
    }

    @Test
    fun manualChoiceCodecRoundTripsAndRejectsInvalidStoredData() {
        val chosen = AudioManualChoice(
            key = "pt-br|português (brasil) - dublado",
            langTag = "pt-BR",
            label = "Português (Brasil) - Dublado",
            ordinal = 2,
        )
        val encoded = ManualAudioCodec.encode(chosen)
        assertNotNull(encoded)
        assertEquals(
            AudioManualChoice(chosen.key, "pt-br", chosen.label, 2),
            ManualAudioCodec.decode(encoded),
        )
        // Dados corrompidos ou vazios nunca derrubam o app nem viram escolha aleatória.
        assertNull(ManualAudioCodec.decode(null))
        assertNull(ManualAudioCodec.decode(""))
        assertNull(ManualAudioCodec.decode("{não é json"))
        assertNull(ManualAudioCodec.decode("{}"))
        assertNull(ManualAudioCodec.encode(AudioManualChoice("")))
    }

    @Test
    fun manualChoiceCodecPersistsAcrossAppRestartAndRejectsCorruptData() {
        val original = AudioManualChoice("pt-pt|português (portugal)", "PT-PT", "Português (Portugal)", 1)
        val encoded = ManualAudioCodec.encode(original)
        assertNotNull(encoded)
        val decoded = ManualAudioCodec.decode(encoded)
        assertEquals(original.copy(langTag = "pt-pt"), decoded)
        // Reinício do player/fonte com dados ruins não pode virar outro idioma.
        assertNull(ManualAudioCodec.decode(null))
        assertNull(ManualAudioCodec.decode(""))
        assertNull(ManualAudioCodec.decode("não é json"))
        assertNull(ManualAudioCodec.decode("{}"))
        assertNull(ManualAudioCodec.encode(AudioManualChoice("")))
        val negative = ManualAudioCodec.decode("""{"key":"en|english","ordinal":-9}""")
        assertEquals(0, negative?.ordinal)
    }

    @Test
    fun representationChangeWithinSameLanguageDoesNotInterrupt() {
        // DASH/ABR trocou a representação pt-BR por outra pt-BR: mantém sem override.
        val tracks = listOf(
            track("pt-br", "Português (Brasil) - 720p", selected = true),
        )
        val pick = AudioTrackPolicy.chooseDetailed(tracks, "pt", "en", adWanted = false, manual = false)
        assertEquals(AudioPickReason.KEEP_CURRENT, pick.reason)
        assertNull(pick.index)
    }

    @Test
    fun doesNotDowngradeBrazilianPortugueseToGenericWhenBothExist() {
        val tracks = listOf(
            track("pt-br", "Português (Brasil)", selected = true),
            track("pt", "Português"),
            track("pt-pt", "Português (Portugal)"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(tracks, "pt", "en", adWanted = false, manual = false)
        assertEquals(AudioPickReason.KEEP_CURRENT, pick.reason)
        assertNull(pick.index)
    }

    @Test
    fun audioDescriptionSelectionUsesRealAdTracksAndFollowsLanguage() {
        val tracks = listOf(
            track("en", "English", selected = true),
            track("pt-br", "Português (Brasil) - Audiodescrição", ad = true),
            track("en", "English - Audiodescrição", ad = true),
        )
        val pick = AudioTrackPolicy.chooseDetailed(tracks, "pt", "en", adWanted = true, manual = false)
        assertEquals(1, pick.index)
        assertEquals(AudioPickReason.AD_PREFERRED, pick.reason)

        // Desligar AD volta para a faixa normal em pt-BR, não mantém a AD.
        val withAdSelected = listOf(
            track("pt-br", "Português (Brasil)"),
            track("pt-br", "Português (Brasil) - Audiodescrição", ad = true, selected = true),
        )
        assertEquals(
            0,
            AudioTrackPolicy.chooseDetailed(withAdSelected, "pt", "en", adWanted = false, manual = false).index,
        )
    }

    @Test
    fun audioDescriptionDetectionRejectsTechnicalIdsAndFalsePositives() {
        assertFalse(AudioDescription.matchesTrack("audio-dash"))
        assertFalse(AudioDescription.matchesTrack("Ad Astra"))
        assertFalse(AudioDescription.matchesTrack("en"))
        assertFalse(AudioDescription.matchesTrack(null))
        assertTrue(AudioDescription.matchesTrack("Áudio AD"))
        assertTrue(AudioDescription.matchesTrack("Português - Audiodescrição"))
        assertTrue(AudioDescription.matchesTrack("English Audio Description"))
        assertTrue(AudioDescription.matchesTrack("AD"))
    }
}

class PlaybackLanguageMatrixTest {
    private fun track(lang: String, label: String = "", ad: Boolean = false, selected: Boolean = false, key: String = "") =
        AudioTrackInfo(lang, label, ad, selected, key)

    @Test
    fun profileSpanishPrefersSpanishThenOriginalThenPortuguese() {
        val tracks = listOf(
            track("pt-br", "Português (Brasil)", selected = true),
            track("en", "English"),
            track("es", "Español"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(tracks, "es", "en", adWanted = false, manual = false)
        assertEquals(2, pick.index)
        assertEquals(AudioPickReason.PROFILE_PREFERRED, pick.reason)

        // Sem espanhol e já tocando pt-BR, não troca sozinho no meio do vídeo.
        val noEs = listOf(
            track("pt-br", "Português (Brasil)", selected = true),
            track("en", "English"),
        )
        val keep = AudioTrackPolicy.chooseDetailed(noEs, "es", "en", adWanted = false, manual = false)
        assertNull(keep.index)
        assertEquals(AudioPickReason.PREFERRED_MISSING, keep.reason)
        assertTrue(keep.preferredMissing)

        // Sem seleção inicial e sem espanhol, usa o áudio original (en), não português.
        val noSelection = listOf(
            track("pt-br", "Português (Brasil)"),
            track("en", "English"),
        )
        val pickOrig = AudioTrackPolicy.chooseDetailed(noSelection, "es", "en", adWanted = false, manual = false)
        assertEquals(1, pickOrig.index)
        assertEquals(AudioPickReason.ORIGINAL, pickOrig.reason)
    }

    @Test
    fun brazilianPortugueseReplacesGenericAndPortugalButNotTheReverse() {
        val ptPtSelected = listOf(
            track("pt-pt", "Português (Portugal)", selected = true),
            track("pt-br", "Português (Brasil)"),
        )
        assertEquals(
            1,
            AudioTrackPolicy.chooseDetailed(ptPtSelected, "pt", "en", false, false).index,
        )
        val ptBrSelected = listOf(
            track("pt-br", "Português (Brasil)", selected = true),
            track("pt-pt", "Português (Portugal)"),
        )
        val keep = AudioTrackPolicy.chooseDetailed(ptBrSelected, "pt", "en", false, false)
        assertNull(keep.index)
        assertEquals(AudioPickReason.KEEP_CURRENT, keep.reason)
    }

    @Test
    fun audioDescriptionDisabledNeverSelectsAdTrack() {
        val tracks = listOf(
            track("en", "English", selected = true),
            track("pt-br", "Português (Brasil) - Audiodescrição", ad = true),
        )
        val pick = AudioTrackPolicy.chooseDetailed(tracks, "pt", "en", adWanted = false, manual = false)
        // Não existe faixa normal em pt: mantém a atual (en) e sinaliza ausência,
        // nunca cai na AD sozinha.
        assertNull(pick.index)
        assertEquals(AudioPickReason.PREFERRED_MISSING, pick.reason)
        assertTrue(pick.preferredMissing)
    }

    @Test
    fun withoutCurrentSelectionUsesOriginalThenSingleTrackThenNothing() {
        val orig = listOf(
            track("es", "Español"),
            track("en", "English"),
        )
        val pickOrig = AudioTrackPolicy.chooseDetailed(orig, "pt", "en", adWanted = false, manual = false)
        assertEquals(1, pickOrig.index)
        assertEquals(AudioPickReason.ORIGINAL, pickOrig.reason)

        val singleUnknown = listOf(track("und", "Faixa 1"))
        val pickOnly = AudioTrackPolicy.chooseDetailed(singleUnknown, "pt", null, adWanted = false, manual = false)
        assertEquals(0, pickOnly.index)
        assertEquals(AudioPickReason.ONLY_TRACK, pickOnly.reason)

        // Várias faixas sem idioma reconhecível e sem seleção: não escolhe índice aleatório.
        val severalUnknown = listOf(track("und", "Faixa 1"), track("und", "Faixa 2"))
        val pickNone = AudioTrackPolicy.chooseDetailed(severalUnknown, "pt", null, adWanted = false, manual = false)
        assertNull(pickNone.index)
        assertEquals(AudioPickReason.NONE, pickNone.reason)
    }

    @Test
    fun repeatedPlayerCreationReappliesProfileAndManualChoice() {
        val tracks = listOf(
            track("en", "English", selected = true, key = "en|english|0|0"),
            track("pt-br", "Português (Brasil)", key = "pt-br|português (brasil)|0|0"),
        )
        // Reinício/retomada sem escolha manual: perfil pt assume de novo.
        assertEquals(
            1,
            AudioTrackPolicy.chooseDetailed(tracks, "pt", "en", false, false).index,
        )
        // Reinício com escolha manual do título: escolha manual prevalece.
        // Se o player já está em inglês (a faixa escolhida), não há override extra.
        val manual = AudioManualChoice("en|english|0|0", "en", "English", 0)
        val pick = AudioTrackPolicy.chooseDetailed(tracks, "pt", "en", false, true, manual)
        assertNull(pick.index)
        assertEquals(AudioPickReason.MANUAL, pick.reason)
        // Se o player recria em pt-BR (padrão), a escolha manual reaplica inglês.
        val fresh = listOf(
            track("en", "English", key = "en|english|0|0"),
            track("pt-br", "Português (Brasil)", selected = true, key = "pt-br|português (brasil)|0|0"),
        )
        val reapplied = AudioTrackPolicy.chooseDetailed(fresh, "pt", "en", false, true, manual)
        assertEquals(0, reapplied.index)
        assertEquals(AudioPickReason.MANUAL, reapplied.reason)
    }

    @Test
    fun bufferingOrManifestRefreshDoesNotSwitchLanguage() {
        // Mesma assinatura lógica de faixas em ordem diferente (refresh de manifesto):
        // o idioma escolhido (pt-BR) continua e nada muda.
        val before = listOf(
            track("pt-br", "Português (Brasil)", selected = true),
            track("en", "English"),
        )
        val afterRefresh = listOf(
            track("en", "English"),
            track("pt-br", "Português (Brasil)", selected = true),
        )
        for (list in listOf(before, afterRefresh)) {
            val pick = AudioTrackPolicy.chooseDetailed(list, "pt", "en", false, false)
            assertNull(pick.index)
            assertEquals(AudioPickReason.KEEP_CURRENT, pick.reason)
        }
    }
}

class HlsAudioPolicyFixtureTest {
    private fun fixture(name: String): String {
        val stream = javaClass.classLoader?.getResourceAsStream(name)
        assertNotNull("fixture ausente: $name", stream)
        return stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    @Test
    fun parsesMediaPlaylistAsNonMaster() {
        val media = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            seg0.ts
        """.trimIndent()
        assertNull(HlsAudioPolicy.parse(media, "https://cdn.example/v/index.m3u8"))
    }

    @Test
    fun fixtureChoosesBrazilianPortugueseEvenWithEnglishDefaultYes() {
        val text = fixture("hls/master_multi_audio.m3u8")
        val master = HlsAudioPolicy.parse(text, "https://cdn.example/hls/master.m3u8")
        assertNotNull(master)
        master!!
        assertEquals(3, master.variants.size)
        assertEquals(7, master.audio.size)

        val groupA = master.audio.filter { it.groupId == "audio-a" }
        val picked = HlsAudioPolicy.chooseAudio(groupA, "pt")
        assertNotNull(picked)
        assertEquals("pt-br", picked!!.tag)
        assertEquals("https://cdn.example/hls/audio/pt-br.m3u8", picked.uri)
        assertTrue(picked.default.not())
        // ENGLISH DEFAULT=YES não vence pt-BR.
        assertEquals("en", groupA.first().tag)
        assertTrue(groupA.first().default)

        // Variante 1080 só tem grupo em inglês; com perfil pt a 720 com pt-BR vence.
        val variant = HlsAudioPolicy.chooseVariant(master, "pt")
        assertEquals("https://cdn.example/hls/video/720.m3u8", variant!!.url)
    }

    @Test
    fun heartstopperLikeFixtureRecognizesDubladoInEveryGroup() {
        val master = HlsAudioPolicy.parse(
            fixture("hls/heartstopper_like_master.m3u8"),
            "https://cdn.example/hls/heartstopper/master.m3u8",
        )!!
        val hq = master.audio.filter { it.groupId == "hq" }
        val pickedHq = HlsAudioPolicy.chooseAudio(hq, "pt")!!
        assertEquals("Dublado", pickedHq.name)
        assertEquals("pt", pickedHq.tag)
        assertFalse(pickedHq.ad)
        val dub = master.audio.filter { it.groupId == "dub" }
        val pickedDub = HlsAudioPolicy.chooseAudio(dub, "pt")!!
        assertEquals("pt-br", pickedDub.tag)
        // Com pt no grupo hq, a 1080p pode ser usada com áudio em português.
        assertEquals(
            "https://cdn.example/hls/heartstopper/video/1080.m3u8",
            HlsAudioPolicy.chooseVariant(master, "pt")!!.url,
        )
        // AD nunca é escolhida automaticamente mesmo com perfil pt.
        assertTrue(master.audio.any { it.ad })
        assertFalse(pickedHq.ad || pickedDub.ad)
    }

    @Test
    fun fixtureFallsBackPredictablyWhenGroupHasNoPortuguese() {
        val master = HlsAudioPolicy.parse(fixture("hls/master_multi_audio.m3u8"), "https://cdn.example/hls/master.m3u8")!!
        val groupB = master.audio.filter { it.groupId == "audio-b" }
        val picked = HlsAudioPolicy.chooseAudio(groupB, "pt")!!
        // Sem pt no grupo, escolhe a faixa normal declarada (DEFAULT/idioma conhecido),
        // nunca uma AD nem uma faixa aleatória sem idioma.
        assertEquals("en", picked.tag)
        assertFalse(picked.ad)
    }

    @Test
    fun recognizesPortugueseByNameWhenLanguageIsMissingOrUnd() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="en.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Português (Brasil)",LANGUAGE="und",DEFAULT=NO,AUTOSELECT=YES,URI="pt.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Português",DEFAULT=NO,AUTOSELECT=YES,URI="pt-generic.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Português (Portugal)",LANGUAGE="pt-PT",DEFAULT=NO,AUTOSELECT=YES,URI="pt-pt.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,AUDIO="g"
            v/index.m3u8
        """.trimIndent()
        val m = HlsAudioPolicy.parse(master, "https://cdn.example/master.m3u8")!!
        val picked = HlsAudioPolicy.chooseAudio(m.audio, "pt")!!
        assertEquals("https://cdn.example/pt.m3u8", picked.uri)
        assertEquals("pt-br", picked.tag)
    }

    @Test
    fun audioDescriptionRenditionNeverWinsOverNormalSameLanguage() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Português AD",LANGUAGE="pt-BR",CHARACTERISTICS="describes-video",DEFAULT=YES,AUTOSELECT=YES,URI="ad.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Português",LANGUAGE="pt-BR",DEFAULT=NO,AUTOSELECT=YES,URI="normal.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,AUDIO="g"
            v/index.m3u8
        """.trimIndent()
        val m = HlsAudioPolicy.parse(master, "https://cdn.example/master.m3u8")!!
        val picked = HlsAudioPolicy.chooseAudio(m.audio, "pt")!!
        assertEquals("https://cdn.example/normal.m3u8", picked.uri)
        assertFalse(picked.ad)
        assertTrue(m.audio.first().ad)
    }

    @Test
    fun resolvesRelativeUrisAndPreservesQuery() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Português",LANGUAGE="pt-BR",URI="../audio/pt.m3u8?token=abc"
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,AUDIO="g"
            sub/v.m3u8?x=1
        """.trimIndent()
        val m = HlsAudioPolicy.parse(master, "https://cdn.example/hls/v1/master.m3u8")!!
        assertEquals("https://cdn.example/hls/audio/pt.m3u8?token=abc", m.audio.single().uri)
        assertEquals("https://cdn.example/hls/v1/sub/v.m3u8?x=1", m.variants.single().url)
    }
}

class DashPeriodAndPlaybackFlowTest {
    private fun info(lang: String, label: String, selected: Boolean = false, key: String = "") =
        AudioTrackInfo(lang, label, ad = false, selected = selected, key = key)

    @Test
    fun multiPeriodFixtureIsAvailableAndDescribesExpectedLanguageProgression() {
        val stream = javaClass.classLoader?.getResourceAsStream("dash/multi_period.mpd")
        assertNotNull(stream)
        val xml = stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
        // Fixture controlada: P1 só en; P2 en + pt + pt-BR + pt-PT; P3 só pt/pt-BR/en.
        assertEquals(3, Regex("<Period\\b").findAll(xml).count())
        assertTrue(xml.contains("lang=\"pt-BR\""))
        assertTrue(xml.contains("lang=\"pt-PT\""))
        assertTrue(xml.contains("id=\"p1\"") && xml.contains("id=\"p2\"") && xml.contains("id=\"p3\""))
    }

    @Test
    fun dashPeriodChangeReappliesBrazilianPortugueseWhenTrackAppears() {
        // P1: só inglês selecionado pelo Media3 (sem pt disponível).
        val p1 = listOf(info("en", "English", selected = true))
        val pickP1 = AudioTrackPolicy.chooseDetailed(p1, "pt", "en", adWanted = false, manual = false)
        assertNull(pickP1.index)
        assertEquals(AudioPickReason.PREFERRED_MISSING, pickP1.reason)
        assertTrue(pickP1.preferredMissing)

        // P2: período seguinte revela pt-BR, pt e pt-PT em novas representações.
        val p2 = listOf(
            info("en", "English", selected = true),
            info("pt", "Português"),
            info("pt-br", "Português (Brasil)"),
            info("pt-pt", "Português (Portugal)"),
        )
        val pickP2 = AudioTrackPolicy.chooseDetailed(p2, "pt", "en", adWanted = false, manual = false)
        assertEquals(2, pickP2.index)
        assertEquals(AudioPickReason.PROFILE_PREFERRED, pickP2.reason)

        // P3: nova representação pt-BR (mudou id/banda) + faixas reordenadas.
        val p3 = listOf(
            info("en", "English"),
            info("pt", "Português"),
            info("pt-br", "Português (Brasil) 1080p", selected = true),
            info("pt-br", "Português (Brasil) 480p"),
        )
        val pickP3 = AudioTrackPolicy.chooseDetailed(p3, "pt", "en", adWanted = false, manual = false)
        assertEquals(AudioPickReason.KEEP_CURRENT, pickP3.reason)
        assertNull(pickP3.index)
    }

    @Test
    fun dashPeriodWithoutPortugueseKeepsCurrentWithoutArbitrarySwitch() {
        val p3 = listOf(
            info("pt-br", "Português (Brasil) 1080p", selected = true),
            info("pt", "Português"),
            info("en", "English"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(p3, "pt", "en", adWanted = false, manual = false)
        assertNull(pick.index)
        assertEquals(AudioPickReason.KEEP_CURRENT, pick.reason)
    }

    @Test
    fun subtitleTracksDoNotParticipateInAudioSelection() {
        // A lista de áudio não contém legendas; ainda que o perfil tenha legenda em
        // outro idioma, a escolha de áudio continua sendo pela hierarquia de áudio.
        val audio = listOf(
            info("en", "English", selected = true),
            info("pt-br", "Português (Brasil)"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(audio, "pt", "en", adWanted = false, manual = false)
        assertEquals(1, pick.index)
        // Preferência de legenda em es não muda a cadeia de áudio.
        assertEquals(listOf("pt-br", "pt", "pt-pt", "pob"), AudioLanguagePolicy.preferredLanguageChain("pt"))
        assertFalse(AudioLanguagePolicy.matchesPreferred("es", "Español", "pt"))
    }

    @Test
    fun manualChoiceSurvivesFailoverWithNewSourceTracks() {
        val manual = AudioManualChoice("en|english", "en", "English", 0)
        val sourceA = listOf(
            info("pt-br", "Português (Brasil)", selected = true, key = "pt-br|português (brasil)"),
            info("en", "English", key = "en|english"),
        )
        // Pessoa escolheu inglês manualmente; failover troca a fonte, mas o
        // identificador estável reencontra a faixa e reaplica sem cair em pt-BR.
        val pick = AudioTrackPolicy.chooseDetailed(
            sourceA, "pt", "en", adWanted = false, manual = true, manualChoice = manual,
        )
        assertEquals(1, pick.index)
        assertEquals(AudioPickReason.MANUAL, pick.reason)

        val sourceB = listOf(
            info("pt-br", "Português (Brasil)", key = "pt-br|português (brasil)"),
            info("en", "English", key = "en|english"),
            info("es", "Español", key = "es|español"),
        )
        assertEquals(1, AudioTrackPolicy.chooseDetailed(sourceB, "pt", "en", false, true, manual).index)
    }

    @Test
    fun manualChoiceSurvivesFailoverWhenLabelChangesButLanguageIsTheSame() {
        // A fonte seguinte tem o mesmo idioma (en) com outro rótulo e outra chave
        // estável; a escolha manual pelo idioma continua valendo.
        val manual = AudioManualChoice("en|english", "en", "English", 0)
        val newSource = listOf(
            info("pt-br", "Português (Brasil)", selected = true, key = "pt-br|português (brasil)|0"),
            info("en", "Inglês (EUA)", key = "en|inglês (eua)|0"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(newSource, "pt", "en", false, true, manual)
        assertEquals(1, pick.index)
        assertEquals(AudioPickReason.MANUAL, pick.reason)
    }
}

class StreamAudioRegressionTest {
    private fun stream(
        url: String,
        quality: String = "1080p",
        dubbed: Boolean = false,
        ad: Boolean = false,
        adPortuguese: Boolean = false,
        tongue: List<String> = emptyList(),
        torrent: Boolean = false,
    ) = StreamItem(
        source = "Teste",
        name = "Fonte",
        title = "",
        url = url,
        quality = quality,
        dubbed = dubbed,
        headers = emptyMap(),
        audioDescription = ad,
        adPortuguese = adPortuguese,
        torrent = torrent,
        audioLanguages = tongue,
    )

    @Test
    fun failoverBlocksSilentPortugueseToForeignSwitchOnlyForPtProfiles() {
        val ptDubbed = stream("pt", dubbed = true)
        val ptDeclared = stream("pt2", tongue = listOf("pt-BR"))
        val enDeclared = stream("en", tongue = listOf("en"))
        val unknown = stream("unk")

        assertFalse(StreamAudioPolicy.autoFailoverAllowed(ptDubbed, enDeclared, prefersPt = true))
        assertFalse(StreamAudioPolicy.autoFailoverAllowed(ptDubbed, unknown, prefersPt = true))
        assertFalse(StreamAudioPolicy.autoFailoverAllowed(ptDeclared, enDeclared, prefersPt = true))
        assertTrue(StreamAudioPolicy.autoFailoverAllowed(ptDubbed, ptDeclared, prefersPt = true))
        assertTrue(StreamAudioPolicy.autoFailoverAllowed(ptDeclared, ptDubbed, prefersPt = true))
        // Perfil não-preferente a pt pode cair em qualquer fonte.
        assertTrue(StreamAudioPolicy.autoFailoverAllowed(ptDubbed, enDeclared, prefersPt = false))
        // Fonte atual sem evidência de pt pode cair em qualquer fonte (não há o que preservar).
        assertTrue(StreamAudioPolicy.autoFailoverAllowed(enDeclared, ptDubbed, prefersPt = true))
        assertTrue(StreamAudioPolicy.autoFailoverAllowed(unknown, enDeclared, prefersPt = true))

        // Só restaram fontes sem pt: o app precisa reconhecer isso para explicar
        // que o failover foi bloqueado por idioma, não por falta de sinal.
        val onlyForeign = listOf(stream("en1", tongue = listOf("en")), stream("unk1"))
        assertTrue(StreamAudioPolicy.onlyNonPortugueseRemain(onlyForeign, prefersPt = true))
        assertFalse(StreamAudioPolicy.onlyNonPortugueseRemain(emptyList(), prefersPt = true))
        assertFalse(StreamAudioPolicy.onlyNonPortugueseRemain(onlyForeign + ptDubbed, prefersPt = true))
        assertFalse(StreamAudioPolicy.onlyNonPortugueseRemain(onlyForeign, prefersPt = false))

        // A mensagem "a fonte em português falhou" só vale quando a fonte que
        // falhou realmente tinha português e restaram apenas fontes sem pt.
        assertTrue(StreamAudioPolicy.failoverBlockedByLanguage(ptDubbed, onlyForeign, prefersPt = true))
        assertFalse(StreamAudioPolicy.failoverBlockedByLanguage(enDeclared, onlyForeign, prefersPt = true))
        assertFalse(StreamAudioPolicy.failoverBlockedByLanguage(null, onlyForeign, prefersPt = true))
        assertFalse(StreamAudioPolicy.failoverBlockedByLanguage(ptDubbed, emptyList(), prefersPt = true))
        assertFalse(StreamAudioPolicy.failoverBlockedByLanguage(ptDubbed, onlyForeign, prefersPt = false))
    }

    @Test
    fun audioLanguageEvidenceDoesNotComeFromWeakHeuristics() {
        // StreamItem só tem evidência forte: dubbed/adPortuguese/audioLanguages.
        val weakUrl = stream("https://cdn.example/pt_Portugues/audio_en_pt.m3u8", tongue = emptyList())
        assertFalse(StreamAudioPolicy.hasAudioLanguage(weakUrl, "pt"))
        assertFalse(QualityPolicy.hasPtAudio(weakUrl))
        val declared = stream("https://cdn.example/x.m3u8", tongue = listOf("pt-BR"))
        assertTrue(StreamAudioPolicy.hasAudioLanguage(declared, "pt"))
        assertTrue(QualityPolicy.hasPtAudio(declared))
        val adPt = stream("https://cdn.example/y.m3u8", adPortuguese = true)
        assertTrue(StreamAudioPolicy.hasAudioLanguage(adPt, "pt"))
    }

    @Test
    fun qualityOrderingPrefersPortugueseAndDeclaredLanguageOverUnknown() {
        val ptUnknownMeta = stream("pt720", "720p", dubbed = true)
        val declaredEn = stream("en1080", "1080p", tongue = listOf("en"))
        val unknown1080 = stream("unk1080", "1080p")
        val out = QualityPolicy.order(
            listOf(declaredEn, unknown1080, ptUnknownMeta),
            wantsAd = false,
            prefersPt = true,
        )
        assertEquals(listOf("pt720", "unk1080", "en1080"), out.map { it.url })
    }

    @Test
    fun foreignAudioDescriptionNeverBeatsPortugueseDubbed() {
        val foreignAd = stream("en-ad", "1080p", ad = true, adPortuguese = false, tongue = listOf("en"))
        val ptNormal = stream("pt-normal", "720p", dubbed = true)
        val out = QualityPolicy.order(
            listOf(foreignAd, ptNormal),
            wantsAd = true,
            prefersPt = true,
        )
        assertEquals(listOf("pt-normal", "en-ad"), out.map { it.url })
        // Mesmo sem o flag de preferência, AD estrangeira não passa na frente de
        // fonte normal dublada em português (a hierarquia de idioma vem primeiro).
        val outNoPref = QualityPolicy.order(listOf(foreignAd, ptNormal), wantsAd = true, prefersPt = false)
        assertEquals(listOf("pt-normal", "en-ad"), outNoPref.map { it.url })
    }

    @Test
    fun saveSpaceNeverDemotesPortugueseAudioForDownload() {
        val pt480 = stream("pt480", "480p", dubbed = true)
        val en1080 = stream("en1080", "1080p", tongue = listOf("en"))
        val pt1080 = stream("pt1080", "1080p", dubbed = true)
        val list = listOf(en1080, pt480, pt1080)
        // Só áudio pt, e "economizar espaço" inverte a resolução dentro do mesmo idioma.
        assertEquals(
            listOf("pt480", "pt1080", "en1080"),
            QualityPolicy.downloadOrder(list, saver = true, prefersPt = true).map { it.url },
        )
        // Sem preferência pt, a ordem por espaço é global como antes.
        assertEquals(
            listOf("pt480", "en1080", "pt1080").sortedBy { QualityPolicy.resolutionOf(list.first { s -> s.url == it }) },
            QualityPolicy.downloadOrder(list, saver = true, prefersPt = false).map { it.url },
        )
        // Perfil não-pt não força pt na frente.
        assertEquals(
            listOf("en1080", "pt1080", "pt480"),
            QualityPolicy.downloadOrder(list, saver = false, prefersPt = false).map { it.url },
        )
    }

    @Test
    fun cloudMergeAudioPreservesExplicitProfilePreferenceOverAppDefault() {
        fun pref(v: String) = CloudPayload.Preference(v)
        // pt é o padrão do app; um idioma explicitamente configurado no perfil
        // (ex.: en ou es) vence o padrão vindo de outro aparelho nos dois sentidos.
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("en"), pref("pt"), key = "audio") > 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("pt"), pref("en"), key = "audio") < 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("es"), pref("pt"), key = "audio") > 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("pt"), pref("es"), key = "audio") < 0)
        // Entre dois valores customizados, o desempate é simétrico e determinístico.
        assertEquals(
            Integer.signum(
                CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("es"), pref("en"), key = "audio"),
            ),
            -Integer.signum(
                CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("en"), pref("es"), key = "audio"),
            ),
        )
        assertEquals(0, CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("pt"), pref("pt"), key = "audio"))
    }

    @Test
    fun kotlinFallbackHasSameAudioEvidenceRulesAsRustCore() {
        val input = """
            [
              {"name":"Iracemaflix","title":"Stranger Things S01E01","url":"https://cdn.example/1080p/pt_Portugu%C3%AAs.m3u8"},
              {"name":"Iracemaflix","title":"Stranger Things S01E01","filename":"Stranger.DUBLADO.mkv","url":"https://cdn.example/en_English.m3u8"},
              {"name":"Outro","title":"Filme","description":"Versão dublada em português","url":"https://cdn.example/audio_en_pt/1080p/index.m3u8"},
              {"name":"Legenda","title":"Legendas pt-BR","url":"https://cdn.example/subs.m3u8"},
              {"name":"Declarado","title":"Filme","audioLanguages":["pt-BR"],"url":"https://cdn.example/audio_en_pt/outro.m3u8"},
              {"name":"Explicito","title":"Filme","dubbed":true,"url":"https://cdn.example/sem_marca.m3u8"}
            ]
        """.trimIndent()
        val arr = org.json.JSONArray(KotlinFallback.rankStreams(input))
        fun dubbed(part: String): Boolean {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.getString("url").contains(part)) return o.getBoolean("dubbed")
            }
            error("fonte ausente: $part")
        }
        // URL, nome de arquivo, descrição e linha de legenda não são evidência de áudio.
        assertFalse(dubbed("pt_Portugu"))
        assertFalse(dubbed("en_English"))
        assertFalse(dubbed("audio_en_pt/1080p/index"))
        assertFalse(dubbed("subs.m3u8"))
        // Idioma declarado pelo add-on ou marca visível de dublado conta.
        assertTrue(dubbed("audio_en_pt/outro.m3u8"))
        assertTrue(dubbed("sem_marca"))
    }
}

class PlaybackDiagnosticsTest {
    @Test
    fun diagnosticsFormatsTechnicalCodesWithoutLeakingUrlsOrControlChars() {
        val line = PlaybackDiagnostics.format(
            event = "audio_decision",
            language = "pt-BR",
            reason = "manual",
            detail = "url=https://cdn.example/secret/path?token=abc123\nlabel=Segredo",
        )
        assertTrue(line.startsWith("audio_decision "))
        assertTrue(line.contains("lang=pt-br"))
        assertTrue(line.contains("reason=manual"))
        assertTrue(line.contains("[url]"))
        assertFalse(line.contains("cdn.example"))
        assertFalse(line.contains("token"))
        assertFalse(line.contains("\n"))
        assertFalse(line.contains("\r"))
    }

    @Test
    fun diagnosticsHandlesUnknownLanguageAndMissingFields() {
        assertEquals("failover", PlaybackDiagnostics.format("failover", null, null, null))
        assertEquals(
            "failover lang=desconhecido reason=blocked detail=from=en",
            PlaybackDiagnostics.format(
                "failover",
                "??",
                "blocked",
                "from=${normalizeLangTag("en") ?: "desconhecido"}",
            ),
        )
    }
}
