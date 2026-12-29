package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Início rápido: link direto antes de torrent e espera curta por uma fonte melhor. */
class FastStartPolicyTest {
    private fun stream(
        url: String,
        quality: String = "",
        dubbed: Boolean = true,
        torrent: Boolean = false,
        seeders: Int = -1,
        ad: Boolean = false,
        adPortuguese: Boolean = false,
        title: String = "",
    ) = StreamItem(
        source = "Teste",
        name = "Fonte",
        title = title,
        url = url,
        quality = quality,
        dubbed = dubbed,
        headers = emptyMap(),
        audioDescription = ad,
        adPortuguese = adPortuguese,
        torrent = torrent,
        seeders = seeders,
    )

    @Test
    fun autoplayPrefersDirect720OverTorrent1080() {
        val direct720 = stream("direct720", "720p")
        val torrent1080 = stream("torrent1080", "1080p", torrent = true, seeders = 20)

        val auto = QualityPolicy.autoplayOrder(listOf(torrent1080, direct720), wantsAd = false)

        assertEquals(listOf("direct720", "torrent1080"), auto.map { it.url })
        // A ordem manual/da lista de qualidade continua valorizando 1080p.
        assertEquals(
            listOf("torrent1080", "direct720"),
            QualityPolicy.order(listOf(torrent1080, direct720), wantsAd = false).map { it.url },
        )
    }

    @Test
    fun autoplayKeepsDubbedAndAudioDescriptionPriority() {
        val dubbedTorrent = stream("dubTorrent", "720p", dubbed = true, torrent = true, seeders = 10)
        val originalDirect = stream("origDirect", "1080p", dubbed = false)
        val adTorrent = stream("adTorrent", "720p", torrent = true, seeders = 10, ad = true, adPortuguese = true)
        val normalDirect = stream("normalDirect", "1080p", ad = false)

        val dubbed = QualityPolicy.autoplayOrder(listOf(originalDirect, dubbedTorrent), wantsAd = false)
        assertEquals(listOf("dubTorrent", "origDirect"), dubbed.map { it.url })

        val ad = QualityPolicy.autoplayOrder(listOf(normalDirect, adTorrent), wantsAd = true)
        assertEquals(listOf("adTorrent", "normalDirect"), ad.map { it.url })
    }

    @Test
    fun sourceEligibilityMatchesAutoplayFilter() {
        assertFalse(StartSourcePolicy.isAutoPlayable(stream("cam", "1080p", title = "HDCAM")))
        assertFalse(StartSourcePolicy.isAutoPlayable(stream("zero", "1080p", torrent = true, seeders = 0)))
        assertTrue(StartSourcePolicy.isAutoPlayable(stream("ok", "1080p", torrent = true, seeders = -1)))
        assertTrue(StartSourcePolicy.isSlowTorrent(stream("slow", "720p", torrent = true, seeders = 2)))
        assertFalse(StartSourcePolicy.isSlowTorrent(stream("fast", "720p", torrent = true, seeders = 3)))
    }

    @Test
    fun rememberedTorrentDoesNotPreemptCachedDirectReady() {
        val torrent = stream("t", "1080p", torrent = true, seeders = 20)
        val direct = stream("d", "720p", dubbed = true)
        assertFalse(
            StartSourcePolicy.canReuseRemembered(
                remembered = torrent,
                cached = listOf(direct),
                wantsAd = false,
                wantsPt = true,
            ),
        )
        assertTrue(
            StartSourcePolicy.canReuseRemembered(
                remembered = torrent,
                cached = listOf(stream("orig", "1080p", dubbed = false)),
                wantsAd = false,
                wantsPt = true,
            ),
        )
        assertTrue(StartSourcePolicy.canReuseRemembered(torrent, null, wantsAd = false, wantsPt = true))
        assertTrue(StartSourcePolicy.canReuseRemembered(direct, null, wantsAd = false, wantsPt = true))
        assertFalse(
            StartSourcePolicy.canReuseRemembered(
                remembered = stream("slow", "720p", torrent = true, seeders = 1),
                cached = listOf(direct),
                wantsAd = false,
                wantsPt = true,
            ),
        )
    }

    @Test
    fun waitsBrieflyForDirectWhenOnlyTorrentArrived() {
        val onlyTorrent = listOf(stream("t", "1080p", torrent = true, seeders = 20))
        assertEquals(
            SpeedTuning.DIRECT_SOURCE_WAIT_MS,
            StartSourcePolicy.waitBudgetMs(
                items = onlyTorrent,
                active = true,
                final = false,
                wantsAd = false,
                wantsPt = true,
            ),
        )
        // Quando a busca já terminou ou já há link direto bom, não espera mais.
        assertEquals(
            0L,
            StartSourcePolicy.waitBudgetMs(onlyTorrent, active = true, final = true, wantsAd = false, wantsPt = true),
        )
        val ready = onlyTorrent + stream("d", "720p", dubbed = true)
        assertTrue(StartSourcePolicy.hasDirectReady(ready, wantsAd = false, wantsPt = true))
        assertEquals(0L, StartSourcePolicy.waitBudgetMs(ready, active = true, final = false, wantsAd = false, wantsPt = true))
    }

    @Test
    fun waitsUntilTheFullBudgetWhenNothingPlayableArrivedYet() {
        val onlyCam = listOf(stream("cam", "1080p", title = "CAM"))
        assertEquals(
            SpeedTuning.FIRST_STREAMS_TIMEOUT_MS,
            StartSourcePolicy.waitBudgetMs(onlyCam, active = true, final = false, wantsAd = false, wantsPt = true),
        )
        assertEquals(
            SpeedTuning.FIRST_STREAMS_TIMEOUT_MS,
            StartSourcePolicy.waitBudgetMs(emptyList(), active = true, final = false, wantsAd = false, wantsPt = true),
        )
        assertEquals(0L, StartSourcePolicy.waitBudgetMs(emptyList(), active = false, final = false, wantsAd = false, wantsPt = true))
    }

    @Test
    fun directReadyRespectsLanguageAndAudioDescriptionPreferences() {
        val original = listOf(stream("orig", "1080p", dubbed = false))
        assertFalse(StartSourcePolicy.hasDirectReady(original, wantsAd = false, wantsPt = true))
        assertTrue(StartSourcePolicy.hasDirectReady(original, wantsAd = false, wantsPt = false))

        val normalDubbed = listOf(stream("normal", "1080p", dubbed = true, ad = false))
        assertFalse(StartSourcePolicy.hasDirectReady(normalDubbed, wantsAd = true, wantsPt = true))
        val adDubbed = listOf(stream("ad", "1080p", dubbed = true, ad = true, adPortuguese = true))
        assertTrue(StartSourcePolicy.hasDirectReady(adDubbed, wantsAd = true, wantsPt = true))
    }

    @Test
    fun phoneGivesUpOnTorrentSoonerThanTvAndKeepsHttpWindow() {
        assertEquals(20_000L, PlaybackTimeoutPolicy.startMs(torrent = true, tv = false))
        assertEquals(45_000L, PlaybackTimeoutPolicy.startMs(torrent = true, tv = true))
        assertEquals(8_000L, PlaybackTimeoutPolicy.startMs(torrent = false, tv = false))
        assertEquals(8_000L, PlaybackTimeoutPolicy.startMs(torrent = false, tv = true))
        assertEquals(20_000L, PlaybackTimeoutPolicy.stallMs(torrent = true))
        assertEquals(7_000L, PlaybackTimeoutPolicy.stallMs(torrent = false))
        assertTrue(SpeedTuning.DIRECT_SOURCE_WAIT_MS in 1_200L..2_500L)
        assertTrue(SpeedTuning.DIRECT_SOURCE_WAIT_MS < SpeedTuning.FIRST_STREAMS_TIMEOUT_MS)
    }
}
