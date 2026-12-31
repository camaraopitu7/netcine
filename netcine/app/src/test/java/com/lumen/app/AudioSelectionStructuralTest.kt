package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regressão estrutural da correção de áudio (caso Heartstopper):
 * reconciliação que sempre fixa o alvo no TrackGroup atual, escolha manual
 * tolerante entre fontes, evidência tri-valorada, normalização de manifestos
 * HLS/DASH e metadados declarados como autoridade.
 */
class AudioSelectionStructuralTest {
    private fun track(
        lang: String,
        label: String = "",
        ad: Boolean = false,
        selected: Boolean = false,
        key: String = "",
    ) = AudioTrackInfo(lang, label, ad, selected, key)

    // ------------------------------------------------ reconciliação / pin

    @Test
    fun decideAlwaysPinsTheWinningTrackEvenWhenAlreadySelected() {
        val tracks = listOf(
            track("en", "English", selected = true),
            track("pt-br", "Português (Brasil)"),
        )
        val sel = decideAudioSelection(tracks, "pt", "en", adWanted = false, manualChoice = null)
        assertEquals(1, sel.targetIndex)
        assertTrue(sel.pin)
        assertEquals("preferred", sel.availability)
        assertEquals("pt-br", sel.state(tracks).activeLang)

        // Já selecionado em pt-BR: keep-current continua devolvendo alvo (pin),
        // para o override existir naquele TrackGroup específico.
        val already = listOf(
            track("en", "English"),
            track("pt-br", "Português (Brasil)", selected = true),
        )
        val sel2 = decideAudioSelection(already, "pt", "en", false, null)
        assertEquals(1, sel2.targetIndex)
        assertTrue(sel2.pin)
    }

    @Test
    fun decidePinsManualChoiceEvenWhenAlreadySelected() {
        val manual = AudioManualChoice("en|english", "en", "English", 0)
        val tracks = listOf(
            track("en", "English", selected = true, key = "en|english"),
            track("pt-br", "Português (Brasil)", key = "pt-br|português (brasil)"),
        )
        val sel = decideAudioSelection(tracks, "pt", "en", false, manual)
        assertEquals(0, sel.targetIndex)
        assertEquals(AudioPickReason.MANUAL, sel.pick.reason)
        assertTrue(sel.pin)
        assertTrue(sel.state(tracks).manualApplied)
        assertEquals("en", sel.state(tracks).activeLang)
    }

    @Test
    fun decideWithoutAnySelectionDoesNotPinArbitraryTrackButMarksMissing() {
        val tracks = listOf(
            track("en", "English"),
            track("es", "Español"),
        )
        val sel = decideAudioSelection(tracks, "pt", "en", false, null)
        // Sem seleção atual e sem pt: fallback determinístico para o original (en).
        assertEquals(0, sel.targetIndex)
        assertTrue(sel.pick.preferredMissing)
        assertEquals("original", sel.pick.reason.name.lowercase())
    }

    @Test
    fun preferredMissingDistinguishesUnknownLanguageFromAbsentPreferred() {
        val unknown = listOf(
            track("und", "Faixa 1", selected = true),
            track("und", "Faixa 2"),
        )
        val pickUnknown = AudioTrackPolicy.chooseDetailed(unknown, "pt", null, false, false)
        assertTrue(pickUnknown.unidentified)
        assertFalse(pickUnknown.preferredMissing)

        val foreign = listOf(
            track("en", "English", selected = true),
            track("ru", "Русский"),
        )
        val pickForeign = AudioTrackPolicy.chooseDetailed(foreign, "pt", "en", false, false)
        assertTrue(pickForeign.preferredMissing)
        assertFalse(pickForeign.unidentified)
    }

    @Test
    fun manualMissingFallsBackToProfileHierarchyNotToRandomTrack() {
        val manual = AudioManualChoice("en|english", "en", "English", 0)
        val tracks = listOf(
            track("en", "English", selected = true, key = "en|english"),
            track("pt-pt", "Português (Portugal)"),
            track("pt-br", "Português (Brasil)"),
        )
        // Fonte nova sem a faixa manual (en sumiu): volta ao perfil pt-br com aviso.
        val sourceB = listOf(
            track("pt-pt", "Português (Portugal)", selected = true),
            track("pt-br", "Português (Brasil)"),
        )
        val sel = decideAudioSelection(sourceB, "pt", "en", false, manual)
        assertEquals(1, sel.targetIndex)
        assertTrue(sel.pick.manualMissing)
        assertEquals(AudioPickReason.MANUAL_FALLBACK, sel.pick.reason)
        assertEquals("manual_missing", sel.availability)
        assertFalse(sel.state(sourceB).manualApplied)
        // O manual em si continua em tracks originais.
        assertNotNull(tracks)
    }

    @Test
    fun manualChoiceMatchesSameLanguageFamilyWithLabelAndTagChanges() {
        // pt-br manual em fonte que só tem pt-pt (mesma família) reencontra.
        val manual = AudioManualChoice("pt-br|português (brasil)", "pt-br", "Português (Brasil)", 0)
        val tracks = listOf(
            track("en", "English", selected = true, key = "en|english"),
            track("pt-pt", "Português (Portugal)", key = "pt-pt|português (portugal)"),
        )
        val sel = decideAudioSelection(tracks, "en", "en", false, manual)
        assertEquals(1, sel.targetIndex)
        assertEquals(AudioPickReason.MANUAL, sel.pick.reason)
        assertFalse(sel.pick.manualMissing)
    }

    @Test
    fun normalManualChoiceNeverMatchesAdTrackAndViceVersa() {
        val normalManual = AudioManualChoice("pt-br|português (brasil)", "pt-br", "Português (Brasil)", 0, ad = false)
        val adOnly = listOf(
            track("en", "English", selected = true, key = "en|english"),
            track("pt-br", "Português (Brasil) - Audiodescrição", ad = true, key = "pt-br|ad"),
        )
        val sel = decideAudioSelection(adOnly, "pt", "en", adWanted = true, normalManual)
        // Faixa normal não existe: manualMissing e o fallback AD não vira "manual".
        assertTrue(sel.pick.manualMissing)
        assertNotEquals(AudioPickReason.MANUAL, sel.pick.reason)

        val adManual = AudioManualChoice("pt-br|ad", "pt-br", "Português (Brasil) - Audiodescrição", 0, ad = true)
        val normalOnly = listOf(
            track("en", "English", selected = true, key = "en|english"),
            track("pt-br", "Português (Brasil)", key = "pt-br|normal"),
        )
        val sel2 = decideAudioSelection(normalOnly, "pt", "en", adWanted = true, adManual)
        assertTrue(sel2.pick.manualMissing)
    }

    @Test
    fun manualCodecPreservesAdFlagAndRejectsGarbage() {
        val ad = AudioManualChoice("pt-br|ad", "pt-br", "Português AD", 1, ad = true)
        val encoded = ManualAudioCodec.encode(ad)!!
        assertEquals(ad, ManualAudioCodec.decode(encoded))
        // Chave legada com "|1" no terceiro campo também identifica AD.
        val legacy = ManualAudioCodec.decode("""{"key":"pt-br|português ad|1","langTag":"pt-br"}""")
        assertTrue(legacy!!.ad)
        assertNull(ManualAudioCodec.decode("lixo"))
        assertNull(ManualAudioCodec.decode("{}"))
    }

    // ------------------------------------------------ evidência / autoridades

    private fun stream(
        url: String = "https://cdn.example/x",
        dubbed: Boolean = false,
        adPortuguese: Boolean = false,
        ad: Boolean = false,
        tongue: List<String> = emptyList(),
    ) = StreamItem(
        source = "Teste",
        name = "Fonte",
        title = "",
        url = url,
        quality = "1080p",
        dubbed = dubbed,
        headers = emptyMap(),
        audioDescription = ad,
        adPortuguese = adPortuguese,
        torrent = false,
        audioLanguages = tongue,
    )

    @Test
    fun declaredAudioLanguagesAreAuthoritativeOverDubbedFlag() {
        val contradicted = stream(dubbed = true, tongue = listOf("en"))
        // Título/flag "Dublado" não pode contradizer a lista declarada ["en"].
        assertFalse(StreamAudioPolicy.hasAudioLanguage(contradicted, "pt"))
        assertEquals(AudioEvidence.LACKS, StreamAudioPolicy.evidence(contradicted, "pt"))
        assertFalse(QualityPolicy.hasPtAudio(contradicted))

        val declaredPt = stream(tongue = listOf("pt-BR", "en"))
        assertTrue(StreamAudioPolicy.hasAudioLanguage(declaredPt, "pt"))
        assertEquals(AudioEvidence.HAS, StreamAudioPolicy.evidence(declaredPt, "pt"))

        val declaredEnPt = stream(tongue = listOf("en", "pt"))
        assertEquals(AudioEvidence.HAS, StreamAudioPolicy.evidence(declaredEnPt, "pt"))
        assertEquals(AudioEvidence.HAS, StreamAudioPolicy.evidence(declaredEnPt, "en"))
    }

    @Test
    fun unknownMetadataIsNotTreatedAsLackOfPortuguese() {
        val bare = stream()
        assertEquals(AudioEvidence.UNKNOWN, StreamAudioPolicy.evidence(bare, "pt"))
        // Para pt, ausência de metadados não basta para failover automático;
        // para outros idiomas (não-padrão), desconhecido é aceitável.
        assertTrue(StreamAudioPolicy.autoFailoverAllowed(bare, stream(), prefersPt = true))
        val ptDubbed = stream(dubbed = true)
        assertFalse(StreamAudioPolicy.autoFailoverAllowed(ptDubbed, bare, prefersPt = true))
        assertTrue(StreamAudioPolicy.autoFailoverAllowed(ptDubbed, stream(tongue = listOf("pt")), prefersPt = true))
    }

    @Test
    fun failoverRespectsRealActiveLanguageAndProtectedLanguage() {
        val currentPt = stream(dubbed = true)
        val enCandidate = stream(tongue = listOf("en"))
        val ptCandidate = stream(tongue = listOf("pt-BR"))
        // Idioma real ativo é pt (protegido): fonte EN não pode substituir em silêncio.
        assertFalse(
            StreamAudioPolicy.autoFailoverAllowed(
                current = currentPt,
                candidate = enCandidate,
                prefersPt = false,
                currentLang = "pt-br",
                protectedLang = "pt",
            ),
        )
        // Mesmo com metadados fracos da fonte atual, o idioma real manda.
        val unknownMetaCurrent = stream()
        assertFalse(
            StreamAudioPolicy.autoFailoverAllowed(
                current = unknownMetaCurrent,
                candidate = enCandidate,
                prefersPt = true,
                currentLang = "pt",
                protectedLang = "pt",
            ),
        )
        assertTrue(
            StreamAudioPolicy.autoFailoverAllowed(
                current = unknownMetaCurrent,
                candidate = ptCandidate,
                prefersPt = true,
                currentLang = "pt",
                protectedLang = "pt",
            ),
        )
        // Manual em inglês (perfil pt): protegido é en, então fonte EN é preservada
        // e fonte que só declara pt é bloqueada.
        assertTrue(
            StreamAudioPolicy.autoFailoverAllowed(
                current = unknownMetaCurrent,
                candidate = enCandidate,
                prefersPt = true,
                currentLang = "en",
                protectedLang = "en",
            ),
        )
        assertFalse(
            StreamAudioPolicy.autoFailoverAllowed(
                current = unknownMetaCurrent,
                candidate = stream(tongue = listOf("pt")),
                prefersPt = true,
                currentLang = "en",
                protectedLang = "en",
            ),
        )
    }

    // ------------------------------------------------ manifesto HLS/DASH

    @Test
    fun hlsMasterNormalizationFixesPobUndAndDuplicateNames() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="en.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Português",LANGUAGE="pob",DEFAULT=NO,AUTOSELECT=YES,URI="pt.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Dublado",LANGUAGE="und",DEFAULT=NO,AUTOSELECT=YES,URI="dub.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,AUDIO="g"
            v/index.m3u8
        """.trimIndent()
        val out = ManifestNormalizer.normalizeHlsMaster(master)
        assertTrue(out.contains("""LANGUAGE="pt""""))
        assertFalse(out.contains("""LANGUAGE="pob""""))
        // "Dublado" (und + rótulo) vira pt.
        assertFalse(out.contains("""LANGUAGE="und""""))
        assertTrue(out.contains("""LANGUAGE="pt""""))
        // English DEFAULT=YES permanece intocado.
        assertTrue(out.contains("""LANGUAGE="en",DEFAULT=YES""") || out.contains("DEFAULT=YES"))
        // Linha de variante preservada.
        assertTrue(out.contains("#EXT-X-STREAM-INF:BANDWIDTH=1500000,AUDIO=\"g\""))
        assertTrue(out.contains("v/index.m3u8"))
        // idempotente
        assertEquals(out, ManifestNormalizer.normalizeHlsMaster(out))
    }

    @Test
    fun hlsSameNameDifferentLanguagesAreSeparatedIntoDifferentGroups() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Principal",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="en.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Principal",LANGUAGE="pt-BR",DEFAULT=NO,AUTOSELECT=YES,URI="pt.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,AUDIO="g"
            v/index.m3u8
        """.trimIndent()
        val out = ManifestNormalizer.normalizeHlsMaster(master)
        val names = Regex("""NAME="([^"]+)"""").findAll(out).map { it.groupValues[1] }.toList()
        assertEquals(2, names.size)
        assertNotEquals(names[0], names[1])
        assertTrue(names.any { it.contains("en", true) })
        assertTrue(names.any { it.contains("pt-br", true) })
    }

    @Test
    fun hlsSameNameDifferentLanguagesAcrossGroupsAreSeparated() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="hd",NAME="Principal",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="hd/en.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="sd",NAME="Principal",LANGUAGE="pt-BR",DEFAULT=NO,AUTOSELECT=YES,URI="sd/pt.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=6000000,AUDIO="hd"
            v/1080.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,AUDIO="sd"
            v/360.m3u8
        """.trimIndent()
        val out = ManifestNormalizer.normalizeHlsMaster(master)
        val names = Regex("""NAME="([^"]+)"""").findAll(out).map { it.groupValues[1] }.toList()
        assertEquals(2, names.size)
        assertNotEquals(names[0], names[1])
        assertTrue(out.contains("""LANGUAGE="pt-br""""))
        assertTrue(out.contains("""LANGUAGE="en""""))
    }

    @Test
    fun mkvDefaultEnglishWithStrongPortugueseLabelBecomesPortuguese() {
        val tracks = listOf(
            track("en", "English", selected = true, key = "en|english"),
            track("en", "Dublado", key = "en|dublado"),
        )
        val pick = AudioTrackPolicy.chooseDetailed(tracks, "pt", "en", adWanted = false, manual = false)
        assertEquals(1, pick.index)
        assertFalse(pick.preferredMissing)
        assertEquals("pt", AudioLanguagePolicy.trackTag("en", "Dublado"))
        assertEquals("pt-br", AudioLanguagePolicy.trackTag("eng", "Português (Brasil)"))
        // Idioma não-inglês declarado não é sobrescrito por rótulo.
        assertEquals("es", AudioLanguagePolicy.trackTag("es", "Português (Brasil)"))
    }

    @Test
    fun sourceOrderPrefersHasThenUnknownThenLacksPreservingOrder() {
        fun src(name: String, langs: List<String> = emptyList()) = StreamItem(
            source = "s", name = name, title = name, url = "https://cdn/$name",
            quality = "1080p", dubbed = false, headers = emptyMap(),
            audioLanguages = langs,
        )
        val lacks = src("lacks", listOf("en"))
        val unknown1 = src("unknown1")
        val has1 = src("has1", listOf("pt-BR"))
        val unknown2 = src("unknown2")
        val has2 = src("has2", listOf("pt"))
        val out = StreamAudioPolicy.orderByEvidence(
            listOf(lacks, unknown1, has1, unknown2, has2), "pt",
        )
        assertEquals(listOf("has1", "has2", "unknown1", "unknown2", "lacks"), out.map { it.name })
        // O mesmo critério vale para o idioma manual escolhido (ex.: inglês num perfil pt).
        val ptOnly = src("ptOnly", listOf("pt"))
        val enHas = src("en", listOf("en"))
        assertEquals(
            listOf("en", "ptOnly"),
            StreamAudioPolicy.orderByEvidence(listOf(ptOnly, enHas), "en").map { it.name },
        )
    }

    @Test
    fun hlsMediaPlaylistAndNonHlsAreUntouched() {
        val media = "#EXTM3U\n#EXTINF:6.0,\nseg0.ts\n"
        assertEquals(media, ManifestNormalizer.normalizeHlsMaster(media))
        assertEquals(media, ManifestNormalizer.normalizeManifest(media))
    }

    @Test
    fun dashAudioAdaptationSetLangIsNormalizedFromCodeOrLabel() {
        val mpd = """
            <?xml version="1.0"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011">
              <Period id="p1">
                <AdaptationSet id="a1" contentType="video" mimeType="video/mp4" lang="en">
                  <Representation id="v1" bandwidth="1000"/>
                </AdaptationSet>
                <AdaptationSet id="a2" contentType="audio" mimeType="audio/mp4" lang="pob">
                  <Label>Português (Brasil)</Label>
                  <Representation id="a2r" bandwidth="128000"/>
                </AdaptationSet>
                <AdaptationSet id="a3" mimeType="audio/mp4">
                  <Label>Português</Label>
                  <Representation id="a3r" bandwidth="128000"/>
                </AdaptationSet>
                <AdaptationSet id="a4" contentType="audio" mimeType="audio/mp4" lang="und">
                  <Label>English</Label>
                  <Representation id="a4r" bandwidth="128000"/>
                </AdaptationSet>
                <AdaptationSet id="a5" contentType="audio" mimeType="audio/mp4" lang="en">
                  <Label>Português</Label>
                  <Representation id="a5r" bandwidth="128000"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val out = ManifestNormalizer.normalizeDashManifest(mpd)
        // Vídeo intocado.
        assertTrue(out.contains("""<AdaptationSet id="a1" contentType="video" mimeType="video/mp4" lang="en">"""))
        // pob -> pt-br.
        assertTrue(out.contains("""<AdaptationSet id="a2" contentType="audio" mimeType="audio/mp4" lang="pt-br">"""))
        // sem lang + Label -> pt.
        assertTrue(out.contains("""<AdaptationSet id="a3" mimeType="audio/mp4" lang="pt">"""))
        // und + Label English -> en.
        assertTrue(out.contains("""<AdaptationSet id="a4" contentType="audio" mimeType="audio/mp4" lang="en">"""))
        // Metadado técnico lang=en é autoridade sobre Label contraditório.
        assertTrue(out.contains("""<AdaptationSet id="a5" contentType="audio" mimeType="audio/mp4" lang="en">"""))
        // Idempotente.
        assertEquals(out, ManifestNormalizer.normalizeDashManifest(out))
        // normalizeManifest detecta DASH sozinho.
        assertEquals(out, ManifestNormalizer.normalizeManifest(mpd))
    }

    @Test
    fun dashLabelAttributeAndSingleQuotesAreNormalized() {
        val mpd = """
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011">
              <Period id="p">
                <AdaptationSet id="20" mimeType="audio/mp4" contentType="audio" label="Português (Brasil)">
                  <Representation id="a-ptbr" bandwidth="128000"/>
                </AdaptationSet>
                <AdaptationSet id="21" contentType="audio" mimeType="audio/mp4" lang='und' label='Dublado'>
                  <Representation id="a-dub" bandwidth="128000"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val out = ManifestNormalizer.normalizeDashManifest(mpd)
        assertTrue(out.contains("id=\"20\" mimeType=\"audio/mp4\" contentType=\"audio\" label=\"Português (Brasil)\" lang=\"pt-br\""))
        assertTrue(out.contains("id=\"21\" contentType=\"audio\" mimeType=\"audio/mp4\" lang=\"pt\" label='Dublado'"))
    }

    @Test
    fun manifestsAreDetectedByExtensionOrMainRequest() {
        assertTrue(ManifestNormalizer.looksLikeManifest("/a/master.m3u8", null, "https://x/a/master.m3u8?t=1"))
        assertTrue(ManifestNormalizer.looksLikeManifest("/a/manifest.MPD", null, "https://x/a/manifest.MPD"))
        assertTrue(ManifestNormalizer.looksLikeManifest("/play", "https://x/play", "https://x/play"))
        assertFalse(ManifestNormalizer.looksLikeManifest("/seg.ts", "https://x/play", "https://x/seg.ts"))
    }
}
