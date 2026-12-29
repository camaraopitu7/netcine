package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fase 2: saúde/latência dos add-ons, tempos de espera e renovação. */
class AddonHealthPolicyTest {
    private val now = 10_000_000L

    @Test
    fun fastHealthyAddonComesBeforeUnknownAndRecentlyFailed() {
        val stats = mapOf(
            "bad" to AddonStat(ok = 3, fail = 1, latencyMs = 300, lastOk = now - 60_000, lastFail = now - 10_000),
            "fast" to AddonStat(ok = 5, fail = 0, latencyMs = 400, lastOk = now - 1_000),
            "slow" to AddonStat(ok = 2, fail = 0, latencyMs = 4_000, lastOk = now - 1_000),
        )
        val out = AddonHealthPolicy.sort(listOf("unknown", "slow", "bad", "fast"), { it }, stats, now)
        assertEquals(listOf("fast", "slow", "unknown", "bad"), out)
    }

    @Test
    fun preservingOrderAmongEqualsKeepsStableRanking() {
        val out = AddonHealthPolicy.sort(listOf("a", "b", "c"), { it }, emptyMap(), now)
        assertEquals(listOf("a", "b", "c"), out)
    }

    @Test
    fun failureMovestheAddonToTheBackUntilItSucceedsAgain() {
        val failed = AddonHealthPolicy.next(AddonStat(ok = 8, latencyMs = 350, lastOk = now - 5_000), 0, ok = false, now = now)
        val stats = mapOf("wide" to failed, "other" to AddonStat(ok = 4, latencyMs = 3_000, lastOk = now - 1_000))
        assertEquals(listOf("other", "wide"), AddonHealthPolicy.sort(listOf("wide", "other"), { it }, stats, now))
        // Depois do TTL da falha, ele volta a competir pela latência (e é rápido).
        val later = now + AddonHealthPolicy.BAD_TTL_MS + 1
        assertEquals(listOf("wide", "other"), AddonHealthPolicy.sort(listOf("wide", "other"), { it }, stats, later))
    }

    @Test
    fun neverSucceededAddonStaysBehindUnknownAfterFailureTtl() {
        val failed = AddonStat(
            ok = 0,
            fail = 5,
            latencyMs = 0,
            lastFail = now - AddonHealthPolicy.BAD_TTL_MS - 1,
        )
        val out = AddonHealthPolicy.sort(
            listOf("failed", "unknown"),
            { it },
            mapOf("failed" to failed),
            now,
        )
        assertEquals(listOf("unknown", "failed"), out)
    }

    @Test
    fun successUsesMovingAverageAndResetsBadStanding() {
        val first = AddonHealthPolicy.next(null, 1_000, ok = true, now = now)
        assertEquals(1_000L, first.latencyMs)
        assertEquals(1, first.ok)
        val second = AddonHealthPolicy.next(first, 2_000, ok = true, now = now + 1)
        assertEquals((1_000 * 0.6 + 2_000 * 0.4).toLong(), second.latencyMs)
        assertEquals(2, second.ok)

        val bad = AddonHealthPolicy.next(second, 0, ok = false, now = now + 2)
        assertEquals(2, bad.ok)
        assertEquals(1, bad.fail)
        val good = AddonHealthPolicy.next(bad, 900, ok = true, now = now + 3)
        assertEquals(3, good.ok)
        assertEquals(0, good.fail)
        assertTrue(AddonHealthPolicy.score(good, now + 4) < AddonHealthPolicy.score(bad, now + 4))
    }

    @Test
    fun statEncodingRoundTripsAndRejectsGarbage() {
        val s = AddonStat(ok = 12, fail = 3, latencyMs = 1_234, lastOk = 111, lastFail = 222)
        assertEquals(s, AddonHealthPolicy.decode(AddonHealthPolicy.encode(s)))
        assertNull(AddonHealthPolicy.decode(null))
        assertNull(AddonHealthPolicy.decode("x,y,z"))
        assertNotNull(AddonHealthPolicy.decode("1,0,50,10,0"))
    }

    @Test
    fun tuningIsTunedForFastSources() {
        assertTrue(SpeedTuning.STREAM_ADDON_TIMEOUT_MS <= 5_000L)
        assertTrue(SpeedTuning.STREAM_GATE >= 12)
        assertTrue(SpeedTuning.DUB_WAIT_MS <= 1_000L)
        assertTrue(SpeedTuning.DIRECT_WAIT_MS <= 1_500L)
        assertTrue(SpeedTuning.QUALITY_WAIT_MS <= 1_000L)
        assertEquals(900L, SpeedTuning.DUB_WAIT_MS)
        assertEquals(600L, SpeedTuning.DIRECT_WAIT_MS)
        assertEquals(450L, SpeedTuning.QUALITY_WAIT_MS)
    }

    @Test
    fun directSourceOnPreferredQualityStartsWithoutWaiting() {
        assertEquals(0L, StreamWaitPolicy.waitMs(1, directAny = true, directMeetsFloor = true, onlyTorrents = false))
        // Fonte em qualidade baixa ainda espera um instante por 720p/1080p/4K.
        assertEquals(StreamWaitPolicy.LOW_QUALITY_WAIT_MS, StreamWaitPolicy.waitMs(1, directAny = true, directMeetsFloor = false, onlyTorrents = false))
        // Só torrents: espera curta por um link direto.
        assertEquals(StreamWaitPolicy.TORRENT_ONLY_WAIT_MS, StreamWaitPolicy.waitMs(1, directAny = false, directMeetsFloor = false, onlyTorrents = true))
        // Só fonte em outro idioma (sem dublagem): mantém a espera de idioma.
        assertEquals(StreamWaitPolicy.LANGUAGE_WAIT_MS, StreamWaitPolicy.waitMs(1, directAny = false, directMeetsFloor = false, onlyTorrents = false))
        // Lote sem nada tocável (ex.: só CAM): espera curta por uma fonte válida.
        assertEquals(StreamWaitPolicy.NO_PLAYABLE_WAIT_MS, StreamWaitPolicy.waitMs(0, directAny = false, directMeetsFloor = false, onlyTorrents = false))
    }
}

/** Fase 3: cache curto com revalidação em segundo plano. */
class CachePolicyTest {
    @Test
    fun freshRefreshStaleAndExpiredWindows() {
        val p = CachePolicy(softTtlMs = 100, hardTtlMs = 200, maxStaleMs = 400)
        assertEquals(CacheVerdict.MISS, p.verdict(0, present = false))
        assertEquals(CacheVerdict.FRESH, p.verdict(0))
        assertEquals(CacheVerdict.FRESH, p.verdict(100))
        assertEquals(CacheVerdict.REFRESH, p.verdict(101))
        assertEquals(CacheVerdict.REFRESH, p.verdict(200))
        assertEquals(CacheVerdict.STALE, p.verdict(201))
        assertEquals(CacheVerdict.STALE, p.verdict(400))
        assertEquals(CacheVerdict.EXPIRED, p.verdict(401))
        assertFalse(p.usable(CacheVerdict.EXPIRED))
        assertTrue(p.usable(CacheVerdict.STALE))
        assertTrue(p.needsRefresh(150))
        assertTrue(p.needsRefresh(350))
        assertFalse(p.needsRefresh(50))
        assertFalse(p.needsRefresh(401))
        assertEquals(CacheVerdict.FRESH, p.verdict(-50))
    }

    @Test
    fun streamCacheIsShortLivedButServedWhileRevalidating() {
        val p = SpeedTuning.streamsCache
        assertEquals(CacheVerdict.FRESH, p.verdict(30_000))
        assertEquals(CacheVerdict.REFRESH, p.verdict(3 * 60_000L))
        assertEquals(CacheVerdict.STALE, p.verdict(15 * 60_000L))
        assertEquals(CacheVerdict.EXPIRED, p.verdict(40 * 60_000L))
        assertTrue(p.hardTtlMs <= 5 * 60_000L)
    }

    @Test
    fun trailerListAndCatalogPoliciesKeepLongerWindows() {
        assertTrue(SpeedTuning.trailerListCache.softTtlMs >= 24 * 3600_000L)
        assertTrue(SpeedTuning.trailerListCache.maxStaleMs > SpeedTuning.trailerListCache.hardTtlMs)
        assertEquals(CacheVerdict.FRESH, SpeedTuning.catalogCache.verdict(60_000))
        assertTrue(SpeedTuning.catalogCache.needsRefresh(10 * 60_000L))
        assertEquals(CacheVerdict.FRESH, SpeedTuning.manifestCache.verdict(10 * 60_000L))
        assertTrue(SpeedTuning.manifestCache.needsRefresh(2 * 3600_000L))
    }
}

/** Fase 1: métricas leves de tempo. */
class PerfMetricsTest {
    @Test
    fun recordsSamplesAndExposesSummary() {
        PerfMetrics.reset()
        val seen = ArrayList<String>()
        PerfMetrics.sink = { seen += it }
        try {
            PerfMetrics.record("home_first", 120)
            PerfMetrics.record("home_first", 80)
            assertEquals(200L, PerfMetrics.timed("sum") { Thread.sleep(0); 200L })
            val snap = PerfMetrics.snapshot()["home_first"].orEmpty()
            assertTrue(snap.contains("n=2"))
            assertTrue(snap.contains("avg=100"))
            assertTrue(snap.contains("min=80"))
            assertTrue(snap.contains("max=120"))
            assertTrue(seen.any { it == "home_first=120ms" })
            assertTrue(seen.any { it.startsWith("sum=") })
            assertTrue(PerfMetrics.snapshot().containsKey("sum"))
        } finally {
            PerfMetrics.sink = null
            PerfMetrics.reset()
        }
    }
}
