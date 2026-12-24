package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTrackPolicyTest {
    private fun track(lang: String, label: String = "", ad: Boolean = false, selected: Boolean = false) =
        AudioTrackInfo(lang, label, ad, selected)

    @Test
    fun switchesToPortugueseWhenTheTrackAppearsAfterTheFirstSelection() {
        // Primeira lista veio só com inglês: o player selecionou inglês.
        val first = listOf(track("en", "Inglês", selected = true))
        assertNull(AudioTrackPolicy.choose(first, "pt", "en", adWanted = false, manual = false))

        // O HLS/DASH revela a faixa em pt depois: mesmo sem "primeira vez",
        // o idioma do perfil tem que assumir.
        val later = listOf(
            track("en", "Inglês", selected = true),
            track("pt-BR", "Português (Brasil)"),
        )
        assertEquals(1, AudioTrackPolicy.choose(later, "pt", "en", adWanted = false, manual = false))
    }

    @Test
    fun restoresPortugueseAfterThePlayerFallsBackToEnglishMidEpisode() {
        val tracks = listOf(
            track("en", "Inglês", selected = true),
            track("pt", "Português"),
        )
        assertEquals(1, AudioTrackPolicy.choose(tracks, "pt", "en", adWanted = false, manual = false))
    }

    @Test
    fun keepsSelectedNormalTrackWhenPreferredLanguageIsUnavailable() {
        val tracks = listOf(
            track("en", "Inglês", selected = true),
            track("es", "Espanhol"),
        )
        assertNull(AudioTrackPolicy.choose(tracks, "pt", "en", adWanted = false, manual = false))
    }

    @Test
    fun recognizesPortugueseTracksByLabelWhenLanguageIsUnknown() {
        val tracks = listOf(
            track("en", "Inglês", selected = true),
            track("und", "Português (Brasil)"),
        )
        assertEquals(1, AudioTrackPolicy.choose(tracks, "pt", "en", adWanted = false, manual = false))
        assertTrue(AudioTrackPolicy.matches("und", "Dublado PT-BR", "pt"))
    }

    @Test
    fun respectsManualChoiceEvenIfItIsAnotherLanguage() {
        val tracks = listOf(
            track("pt", "Português", selected = true),
            track("en", "Inglês"),
        )
        assertNull(AudioTrackPolicy.choose(tracks, "pt", "en", adWanted = false, manual = true))
    }

    @Test
    fun adPreferencePicksPortugueseAdThenOriginalThenAnyAd() {
        val tracks = listOf(
            track("en", "Inglês", selected = true),
            track("pt-BR", "Português - Audiodescrição", ad = true),
            track("en", "Inglês - Audiodescrição", ad = true),
        )
        assertEquals(1, AudioTrackPolicy.choose(tracks, "pt", "en", adWanted = true, manual = false))
        // Sem AD em pt, usa a AD no idioma original.
        val onlyOrig = listOf(
            track("pt", "Português", selected = true),
            track("en", "Inglês - Audiodescrição", ad = true),
        )
        assertEquals(1, AudioTrackPolicy.choose(onlyOrig, "pt", "en", adWanted = true, manual = false))
    }

    @Test
    fun disablingAdReturnsToNormalPortugueseTrack() {
        val tracks = listOf(
            track("pt", "Português"),
            track("pt-BR", "Português - Audiodescrição", ad = true, selected = true),
        )
        assertEquals(0, AudioTrackPolicy.choose(tracks, "pt", "en", adWanted = false, manual = false))
    }

    @Test
    fun failoverNeverSilentlySwitchesFromDubbedToEnglishWhenProfilePrefersPortuguese() {
        val dubbed = StreamItem("a", "Fenix", "", "https://x/1", "1080p", dubbed = true, headers = emptyMap())
        val english = StreamItem("b", "Torrentio", "", "https://x/2", "1080p", dubbed = false, headers = emptyMap())
        assertFalse(StreamAudioPolicy.autoFailoverAllowed(dubbed, english, prefersPt = true))
        assertTrue(StreamAudioPolicy.autoFailoverAllowed(dubbed, english, prefersPt = false))
        assertTrue(StreamAudioPolicy.autoFailoverAllowed(english, dubbed, prefersPt = true))
    }
}

class TrailerPrefetchPlanTest {
    @Test
    fun masterPlaylistChoosesLowestBandwidthVariantAndResolvesRelativeUrls() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="pt",URI="audio/pt.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
            video/720.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            video/360.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
            https://cdn.example/video/1080.m3u8
        """.trimIndent()
        val plan = TrailerPrefetchPlan.parse(master, "https://cdn.example/hls/master.m3u8")
        assertTrue(plan.isMaster)
        assertEquals("https://cdn.example/hls/video/360.m3u8", plan.variantUrl)
        assertEquals("https://cdn.example/hls/audio/pt.m3u8", plan.audioPlaylistUrl)
    }

    @Test
    fun mediaPlaylistCollectsInitMapAndFirstSegments() {
        val media = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:6.0,
            seg0.m4s
            #EXTINF:6.0,
            seg1.m4s
            #EXTINF:6.0,
            seg2.m4s
        """.trimIndent()
        val plan = TrailerPrefetchPlan.parse(media, "https://cdn.example/hls/360/index.m3u8")
        assertFalse(plan.isMaster)
        assertEquals("https://cdn.example/hls/360/init.mp4", plan.mapUrl)
        assertEquals(
            listOf(
                "https://cdn.example/hls/360/seg0.m4s",
                "https://cdn.example/hls/360/seg1.m4s",
                "https://cdn.example/hls/360/seg2.m4s",
            ),
            plan.segments,
        )
    }
}
