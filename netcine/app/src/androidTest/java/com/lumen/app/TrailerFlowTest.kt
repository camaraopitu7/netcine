package com.lumen.app

import android.app.Application
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fluxo real do AppViewModel com o Dailymotion simulado no MockWebServer:
 * escolha de idioma, fallback, single-flight, retry, upgrade para dublado e
 * crescimento do feed de Clipes sem o teto antigo de 30 itens.
 */
@RunWith(AndroidJUnit4::class)
class TrailerFlowTest {
    private lateinit var fake: FakeDailymotion
    private lateinit var vm: AppViewModel
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Before
    fun setUp() {
        TrailerSources.resetForTest(clearPrefs = true)
        fake = FakeDailymotion { emptyList() }
        fake.start()
        val app = ApplicationProvider.getApplicationContext<Application>()
        // Isola também o usuário salvo: um usuário deixado por outra classe faz
        // o AppViewModel iniciar um reload paralelo que cancelaria o feed do teste.
        app.getSharedPreferences("netcine_users", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("lumen_users", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        isolateAppAddonsForTests(app)
        instrumentation.runOnMainSync { vm = AppViewModel(app) }
    }

    @After
    fun tearDown() {
        fake.shutdown()
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun awaitUntil(timeoutMs: Long = 10_000L, condition: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (condition()) return true
            SystemClock.sleep(50)
        }
        return condition()
    }

    private fun clipOf(m: Meta): TrailerClip? {
        var out: TrailerClip? = null
        onMain { out = vm.trailerClip(m) }
        return out
    }

    private fun pendingOf(m: Meta): Boolean {
        var out = true
        onMain { out = vm.trailerPending(m) }
        return out
    }

    /** Espera o aquecimento em segundo plano do clipe do YouTube terminar no servidor simulado. */
    private fun drainWarmYouTube() {
        awaitUntil(3_000L) { fake.youTubePlayerCount.get() > 0 }
        SystemClock.sleep(150L)
    }

    @Test
    fun untrustedDubbedChannelIsIgnoredAndOfficialOriginalWins() = runBlocking {
        val name = "Aventura Azul Teste"
        fake.onSearch = { q ->
            if (q.contains("dublado", ignoreCase = true)) {
                listOf(
                    FakeVideo(
                        id = "dub1", title = "$name Trailer Dublado", language = "en",
                        owner = "Canal Pequeno", verified = false, views = 7L,
                    ),
                )
            } else {
                listOf(
                    FakeVideo(
                        id = "orig1", title = "$name Official Trailer", language = "en",
                        owner = "Warner Bros", verified = true, views = 5_000_000L,
                    ),
                )
            }
        }
        val m = metaFor(name, 1)
        vm.loadTrailer(m, fast = true)
        val c = clipOf(m)
        assertNotNull(c)
        assertEquals("dm:orig1", c!!.id)
        assertFalse(TrailerPolicy.isDubbed(c))
    }

    @Test
    fun tvChannelNarrationAndThirdPartyAreNeverShown() = runBlocking {
        val name = "So Canal TV Teste"
        fake.onSearch = { q ->
            if (q.contains("dublado", ignoreCase = true)) {
                listOf(
                    FakeVideo(
                        id = "tv-dub", title = "$name Trailer Dublado | Narração",
                        language = "pt", owner = "Record TV", verified = true,
                    ),
                    FakeVideo(
                        id = "yt-dub", title = "$name Trailer Dublado",
                        language = "pt", owner = "Canal Pequeno", verified = false,
                    ),
                )
            } else emptyList()
        }
        val m = metaFor(name, 35)
        vm.loadTrailer(m, fast = true)
        assertTrue(awaitUntil { !pendingOf(m) })
        assertNull(clipOf(m))
    }

    @Test
    fun fallbackOriginalKeepsTrailerWhenNoDubbedExists() = runBlocking {
        val name = "Original Filme Teste"
        fake.onSearch = {
            listOf(
                FakeVideo(
                    id = "orig2", title = "$name Trailer Oficial", language = "en",
                    owner = "Filmow", verified = true, views = 4L,
                ),
            )
        }
        val m = metaFor(name, 2)
        vm.loadTrailer(m, fast = true)
        val c = clipOf(m)
        assertNotNull(c)
        assertEquals("dm:orig2", c!!.id)
        assertFalse(TrailerPolicy.isDubbed(c))
        assertEquals(1, TrailerPolicy.languageTier(c))
        assertFalse(pendingOf(m))
    }

    @Test
    fun spanishOnlyIsRejectedAndEndsLoading() = runBlocking {
        val name = "Espanhol Filme Teste"
        fake.onSearch = {
            listOf(
                FakeVideo(
                    id = "es1", title = "$name Tráiler Oficial en Español", language = "es",
                    owner = "Netflix Brasil", verified = true, views = 900_000L,
                ),
            )
        }
        val m = metaFor(name, 3)
        vm.loadTrailer(m, fast = true)
        assertTrue(awaitUntil { !pendingOf(m) })
        assertNull(clipOf(m))
    }

    @Test
    fun concurrentLoadsShareOneSearchRequest() = runBlocking {
        val name = "Single Flight Teste"
        fake.onSearch = {
            listOf(
                FakeVideo(
                    id = "sf1", title = "$name Trailer Oficial", language = "en",
                    owner = "Filmow", verified = true,
                ),
            )
        }
        val m = metaFor(name, 4)
        fake.searchCount.set(0)
        coroutineScope {
            listOf(async { vm.loadTrailer(m, fast = true) }, async { vm.loadTrailer(m, fast = true) }).awaitAll()
        }
        // A rodada curta tem 4 consultas distintas; o segundo pedido aguarda o mesmo job.
        assertEquals(4, fake.searchCount.get())
        assertNotNull(clipOf(m))
    }

    @Test
    fun retryAfterTemporaryFailureFindsTrailer() = runBlocking {
        val name = "Retry Filme Teste"
        fake.failSearches = true
        val m = metaFor(name, 5)
        vm.loadTrailer(m, fast = true)
        assertTrue(awaitUntil { !pendingOf(m) })
        assertNull(clipOf(m))

        fake.failSearches = false
        fake.onSearch = {
            listOf(
                FakeVideo(
                    id = "retry1", title = "$name Trailer Oficial", language = "en",
                    owner = "Filmow", verified = true,
                ),
            )
        }
        onMain { vm.retryTrailer(m) }
        assertTrue(awaitUntil { clipOf(m)?.id == "dm:retry1" })
        assertEquals("dm:retry1", clipOf(m)?.id)
    }

    @Test
    fun detailsUpgradeFallbackToDubbedInBackground() = runBlocking {
        val name = "Cidade Dourada Teste"
        fake.onSearch = { q ->
            val dubbedQuery = q.contains("oficial dublado", ignoreCase = true) ||
                q.contains("final dublado", ignoreCase = true)
            if (dubbedQuery) {
                listOf(
                    FakeVideo(
                        id = "upDub", title = "$name Trailer Oficial Dublado",
                        language = "en", owner = "Filmow", verified = true, views = 5L,
                    ),
                )
            } else {
                listOf(
                    FakeVideo(
                        id = "upOrig", title = "$name Trailer Oficial",
                        language = "en", owner = "Filmow", verified = true, views = 5L,
                    ),
                )
            }
        }
        val m = metaFor(name, 6)
        vm.loadTrailer(m, fast = true)
        assertEquals("dm:upOrig", clipOf(m)?.id)
        assertFalse(TrailerPolicy.isDubbed(clipOf(m)!!))

        vm.loadTrailer(m, fast = false)
        assertTrue(awaitUntil { clipOf(m)?.id == "dm:upDub" })
        assertEquals("dm:upDub", clipOf(m)?.id)
        assertTrue(TrailerPolicy.isDubbed(clipOf(m)!!))
    }

    @Test
    fun clipsPreloadUsesOnlyFastRoundWithoutFullUpgrade() {
        val name = "Preload Clipe Teste"
        val namedSearches = AtomicInteger(0)
        fake.onSearch = { q ->
            if (!q.contains(name, ignoreCase = true)) emptyList() else {
                namedSearches.incrementAndGet()
                listOf(
                    FakeVideo(
                        id = "preload1",
                        title = "$name Trailer Oficial",
                        language = "en",
                        owner = "Filmow", verified = true,
                        views = 9L,
                    ),
                )
            }
        }
        val m = metaFor(name, 12)
        onMain { vm.preloadClips(listOf(m)) }
        assertTrue(awaitUntil(8_000L) { clipOf(m) != null })
        // Deixa passar qualquer busca extra que uma rodada completa dispararia.
        SystemClock.sleep(500)
        // Só a rodada curta (4 consultas); a busca completa faria novas rodadas
        // com "trailer oficial dublado", teaser etc. no mesmo título.
        assertEquals(4, namedSearches.get())
        assertEquals("dm:preload1", clipOf(m)?.id)
    }

    @Test
    fun fastRoundPicksDubbedWithExtraTitleWord() = runBlocking {
        val name = "Deserto Vermelho Teste"
        fake.onSearch = { q ->
            if (q.contains("dublado", ignoreCase = true)) {
                listOf(
                    FakeVideo(
                        id = "dub-filme", title = "$name Filme Trailer Dublado", language = "pt",
                        owner = "Filmow", verified = true, views = 10L,
                    ),
                )
            } else {
                listOf(
                    FakeVideo(
                        id = "orig-ingles", title = "$name Official Trailer", language = "en",
                        owner = "Warner Bros", verified = true, views = 500_000L,
                    ),
                )
            }
        }
        val m = metaFor(name, 20)
        vm.loadTrailer(m, fast = true)
        val c = clipOf(m)
        assertNotNull(c)
        assertEquals("dm:dub-filme", c!!.id)
        assertTrue(TrailerPolicy.isDubbed(c))
    }

    @Test
    fun openingClipsUpgradesFallbackToDubbed() {
        val name = "Clipe Fallback Teste"
        fake.onSearch = { q ->
            if (q.contains("oficial dublado", ignoreCase = true) ||
                q.contains("final dublado", ignoreCase = true)
            ) {
                listOf(
                    FakeVideo(
                        id = "clipDub", title = "$name Trailer Oficial Dublado", language = "pt",
                        owner = "Filmow", verified = true, views = 10L,
                    ),
                )
            } else {
                listOf(
                    FakeVideo(
                        id = "clipOrig", title = "$name Trailer Oficial", language = "en",
                        owner = "Filmow", verified = true, views = 10L,
                    ),
                )
            }
        }
        val m = metaFor(name, 21).copy(poster = "https://exemplo.invalid/poster.jpg")
        onMain { vm.refreshClipFeed(listOf(m), UserData("Teste")) }
        assertTrue(
            "feed não publicou o clipe",
            awaitUntil(10_000L) {
                var ready = false
                onMain { ready = !vm.clipsLoading && vm.clipFeed.any { it.id == m.id } }
                ready
            },
        )
        assertEquals("dm:clipOrig", clipOf(m)?.id)
        assertFalse(TrailerPolicy.isDubbed(clipOf(m)!!))
        onMain { vm.selectTab(1) }
        assertTrue(
            "abrir Clipes não subiu o fallback para dublado",
            awaitUntil(10_000L) { clipOf(m)?.id == "dm:clipDub" },
        )
        assertEquals("dm:clipDub", clipOf(m)?.id)
        assertTrue(TrailerPolicy.isDubbed(clipOf(m)!!))
    }

    @Test
    fun clipsFeedPublishesFallbackAndGrowsBeyondThirty() {
        val count = 34
        val names = (1..count).map { "Feed Teste %02d".format(it) }
        fake.onSearch = { q ->
            val hit = names.firstOrNull { q.contains(it, ignoreCase = true) }
            if (hit == null) emptyList() else listOf(
                FakeVideo(
                    id = "feed-${names.indexOf(hit)}",
                    title = "$hit Trailer Oficial",
                    language = "en",
                    owner = "Filmow", verified = true,
                    views = 8L,
                ),
            )
        }
        val metas = names.mapIndexed { i, n -> metaFor(n, 100 + i) }
        onMain { vm.refreshClipFeed(metas, UserData("Teste")) }
        var loading = true
        var size = 0
        val done = awaitUntil(90_000L) {
            onMain {
                loading = vm.clipsLoading
                size = vm.clipFeed.size
            }
            !loading
        }
        assertTrue("feed ainda estava carregando o feed: size=$size", done)
        assertTrue("feed deveria passar de 30, veio $size", size >= 31)
        val feed = mutableListOf<Meta>()
        onMain { feed += vm.clipFeed }
        assertTrue("feed deveria passar de 30, veio ${feed.size}", feed.size >= 31)
        assertTrue("feed não pode passar de $count: ${feed.size}", feed.size <= count)
        val first = feed.first()
        val clip = clipOf(first)
        assertNotNull(clip)
        assertFalse(TrailerPolicy.isSpanishClip(clip!!))
        assertTrue(TrailerPolicy.languageTier(clip) > 0)
    }

    @Test
    fun fastRoundFindsOfficialYouTubeTrailerUsingLocalizedTitle() = runBlocking {
        val name = "Wednesday"
        fake.onSearch = { q ->
            if (q.contains("trailer", ignoreCase = true)) {
                listOf(
                    FakeVideo(
                        id = "orig-wed", title = "Wednesday Official Trailer",
                        language = "en", owner = "Filmow", verified = true, views = 50L,
                    ),
                )
            } else emptyList()
        }
        fake.onYouTubeSearch = { q ->
            if (!q.contains("Wandinha", ignoreCase = true)) null else youTubeSearchHtml(
                listOf(
                    FakeYouTubeVideo(
                        id = "855QySYhW1s",
                        title = "Wandinha: Temporada 2 | Trailer oficial | Netflix",
                        owner = "Netflix Brasil",
                        channelId = "UCc1l5mTmAv2GC_PXrBpqyKQ",
                        length = "2:13",
                    ),
                ),
            )
        }
        val m = metaFor(name, 30, type = "series")
        vm.loadTrailer(m, fast = true)
        val c = clipOf(m)
        assertNotNull(c)
        assertEquals("yt:855QySYhW1s", c!!.id)
        assertTrue(c.audioPtBr)
        assertTrue(TrailerPolicy.isDubbed(c))
        assertEquals(3, TrailerPolicy.languageTier(c))
        // A rodada rápida continua com as mesmas 4 buscas globais do Dailymotion.
        assertEquals(4, fake.searchCount.get())
        assertTrue(fake.lastYouTubeSearchQuery.contains("Wandinha", ignoreCase = true))
        drainWarmYouTube()
    }

    @Test
    fun fastRoundIgnoresNonOfficialYouTubeDubbedChannel() = runBlocking {
        val name = "Wandinha Teste Canal"
        fake.onSearch = {
            listOf(
                FakeVideo(
                    id = "orig-canal", title = "$name Trailer Oficial",
                    language = "en", owner = "Filmow", verified = true, views = 80L,
                ),
            )
        }
        fake.onYouTubeSearch = { q ->
            if (!q.contains("dublado", ignoreCase = true)) null else youTubeSearchHtml(
                listOf(
                    FakeYouTubeVideo(
                        id = "dub-yt-canal",
                        title = "$name | Trailer Dublado (Brasil)",
                        owner = "Trailers em Português",
                        channelId = "UClONba3MjCLpwVBG0sqt1cQ",
                        length = "2:10",
                    ),
                ),
            )
        }
        val m = metaFor(name, 32)
        vm.loadTrailer(m, fast = true)
        val c = clipOf(m)
        assertNotNull(c)
        assertEquals("dm:orig-canal", c!!.id)
        assertTrue(TrailerPolicy.isOfficialTrailerSource(c))
        assertFalse(TrailerPolicy.isDubbed(c))
        assertTrue(fake.youTubeSearchCount.get() > 0)
    }

    @Test
    fun fastRoundReturnsYouTubeDubbedWithoutWaitingForSlowDailymotion() = runBlocking {
        val name = "Rapido Filme Teste"
        fake.searchDelayMs = 1_500L
        fake.onSearch = {
            listOf(
                FakeVideo(
                    id = "slow-dm", title = "$name Trailer Oficial Dublado",
                    language = "pt", owner = "Filmow", verified = true, views = 10L,
                ),
            )
        }
        fake.onYouTubeSearch = { q ->
            if (!q.contains("dublado", ignoreCase = true)) null else youTubeSearchHtml(
                listOf(
                    FakeYouTubeVideo(
                        id = "fast-yt",
                        title = "$name | Trailer Oficial Dublado",
                        owner = "Netflix Brasil",
                        channelId = "UCc1l5mTmAv2GC_PXrBpqyKQ",
                        length = "2:00",
                    ),
                ),
            )
        }
        val m = metaFor(name, 33)
        val started = SystemClock.uptimeMillis()
        vm.loadTrailer(m, fast = true)
        val elapsed = SystemClock.uptimeMillis() - started
        val c = clipOf(m)
        assertNotNull(c)
        assertEquals("yt:fast-yt", c!!.id)
        assertTrue("a rodada rápida esperou o Dailymotion lento: ${elapsed}ms", elapsed < 1_300L)
        drainWarmYouTube()
    }

    @Test
    fun fastRoundFindsOfficialYouTubeDubbedAfterSlowPage() = runBlocking {
        val name = "Rede Lenta Teste"
        // 3 s: acima do timeout antigo de 2,5 s e dentro do prazo real da página mobile.
        fake.youTubeSearchDelayMs = 3_000L
        fake.onSearch = {
            listOf(
                FakeVideo(
                    id = "orig-slow", title = "$name Trailer Oficial",
                    language = "en", owner = "Filmow", verified = true, views = 60L,
                ),
            )
        }
        fake.onYouTubeSearch = { q ->
            if (!q.contains("dublado", ignoreCase = true)) null else youTubeSearchHtml(
                listOf(
                    FakeYouTubeVideo(
                        id = "slow-yt-dub",
                        title = "$name | Trailer Oficial Dublado",
                        owner = "Netflix Brasil",
                        channelId = "UCc1l5mTmAv2GC_PXrBpqyKQ",
                        length = "2:05",
                    ),
                ),
            )
        }
        val m = metaFor(name, 34)
        vm.loadTrailer(m, fast = true)
        val c = clipOf(m)
        assertNotNull(c)
        assertEquals("yt:slow-yt-dub", c!!.id)
        assertTrue(c.audioPtBr)
        assertTrue(TrailerPolicy.isDubbed(c))
        drainWarmYouTube()
    }

    @Test
    fun fastRoundFindsOfficialDailymotionDubbedWithTypo() = runBlocking {
        val name = "Dragon Ball Super: Super Hero"
        fake.onSearch = {
            listOf(
                FakeVideo(
                    id = "orig-db", title = "$name Official Trailer", language = "en",
                    owner = "Warner Bros", verified = true, views = 90_000L,
                ),
            )
        }
        fake.onOwnerSearch = { owner, _ ->
            if (owner == "xo8br") {
                listOf(
                    FakeVideo(
                        id = "x8ch8qm", title = "Dragon Ball Super: Super Herói Trailer Dulado",
                        duration = 57, language = "en", owner = "adorocinema", verified = true,
                    ),
                )
            } else emptyList()
        }
        val m = metaFor(name, 31)
        vm.loadTrailer(m, fast = true)
        val c = clipOf(m)
        assertNotNull(c)
        assertEquals("dm:x8ch8qm", c!!.id)
        assertTrue(TrailerPolicy.isDubbed(c))
        assertEquals(4, fake.searchCount.get())
        assertEquals(3, fake.ownerSearchCount.get())
    }
}
