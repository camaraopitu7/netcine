package com.lumen.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class TrailerSourcesTest {
    private lateinit var fake: FakeDailymotion

    @Before
    fun setUp() {
        TrailerSources.resetForTest(clearPrefs = true)
        fake = FakeDailymotion { listOf() }
        fake.start()
    }

    @After
    fun tearDown() {
        fake.shutdown()
    }

    @Test
    fun searchDailymotionParsesPublicFields() = runBlocking {
        fake.onMetadata = null
        fake.server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val video = FakeVideo(
                    id = "abc123",
                    title = "Duna Trailer Dublado",
                    duration = 141,
                    language = "pt",
                    owner = "Canal Qualquer",
                    verified = false,
                    views = 37L,
                )
                return MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(org.json.JSONObject().put("list", org.json.JSONArray().put(video.toJson())).toString())
            }
        }
        val list = TrailerSources.searchDailymotion("Duna trailer dublado", 5)
        assertNotNull(list)
        val c = list!!.single()
        assertEquals("dm:abc123", c.id)
        assertEquals("Duna Trailer Dublado", c.sourceTitle)
        assertEquals(141, c.durationSeconds)
        assertEquals("Canal Qualquer", c.owner)
        assertEquals(37L, c.views)
        assertEquals("pt", c.language)
        assertTrue(TrailerPolicy.isDubbed(c))
    }

    @Test
    fun searchDailymotionDoesNotTrustVerifiedBadgeFromTvChannel() = runBlocking {
        fake.server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val tv = FakeVideo(
                    id = "tv123",
                    title = "Duna Trailer Dublado | Chamada da Record",
                    owner = "Record TV",
                    verified = true,
                )
                return MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(org.json.JSONObject().put("list", org.json.JSONArray().put(tv.toJson())).toString())
            }
        }
        val list = TrailerSources.searchDailymotion("Duna trailer dublado", 5)
        assertNotNull(list)
        val c = list!!.single()
        assertFalse(c.verified)
        assertFalse(TrailerPolicy.isOfficialTrailerSource(c))
        assertFalse(TrailerPolicy.clipRelevant(listOf("Duna"), c, "2021", false))
    }

    @Test
    fun resolveDailymotionFollowsMetadataToHlsMaster() = runBlocking {
        val masterUrl = fake.server.url("/hls/master.m3u8").toString()
        fake.onMetadata = { id ->
            if (id != "vid1") null else {
                val json = org.json.JSONObject().put(
                    "qualities",
                    org.json.JSONObject().put(
                        "auto",
                        org.json.JSONArray().put(
                            org.json.JSONObject()
                                .put("type", "application/x-mpegURL")
                                .put("url", masterUrl),
                        ),
                    ),
                ).put("duration", 42)
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Set-Cookie", "dm_cookie=teste; Path=/; HttpOnly")
                    .setBody(json.toString())
            }
        }
        fake.server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                if (path.startsWith("/player/metadata/video/")) {
                    val id = path.substringAfter("/player/metadata/video/")
                    return fake.onMetadata?.invoke(id) ?: MockResponse().setResponseCode(404)
                }
                if (path == "/hls/master.m3u8") {
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-STREAM-INF:BANDWIDTH=200000\nindex.m3u8\n")
                }
                return MockResponse().setResponseCode(404)
            }
        }
        val stream = TrailerSources.resolve(
            TrailerClip(
                id = "dm:vid1",
                title = "Trailer",
                sourceTitle = "Trailer",
                source = "Dailymotion",
            ),
            force = true,
        )
        assertNotNull(stream)
        assertEquals(masterUrl, stream!!.url)
        assertTrue(stream.hls)
        assertEquals("dm_cookie=teste", stream.headers["Cookie"])
        assertEquals("https://www.dailymotion.com/", stream.headers["Referer"])
    }

    @Test
    fun searchDailymotionFlagsUnverifiedCreatorPromoDescription() = runBlocking {
        val promo = org.json.JSONObject().put("list", org.json.JSONArray().put(
            FakeVideo(
                id = "promo1",
                title = "Duna Trailer Dublado",
                description = "Bem-Vindo ao Portal Super Filmes! Link abaixo é do nosso bot de Filmes e Séries.",
                owner = "Portal Filmes",
                verified = false,
            ).toJson(),
        )).toString()
        fake.server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(promo)
        }
        val list = TrailerSources.searchDailymotion("Duna trailer dublado", 5)
        assertNotNull(list)
        assertTrue(list!!.single().spam)
    }

    @Test
    fun resolveDoesNotWaitForHlsMasterProbe() = runBlocking {
        val masterUrl = fake.server.url("/hls/master.m3u8").toString()
        val masterHits = AtomicInteger(0)
        fake.server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                if (path.startsWith("/player/metadata/video/")) {
                    val json = org.json.JSONObject().put(
                        "qualities",
                        org.json.JSONObject().put(
                            "auto",
                            org.json.JSONArray().put(
                                org.json.JSONObject()
                                    .put("type", "application/x-mpegURL")
                                    .put("url", masterUrl),
                            ),
                        ),
                    ).put("duration", 42)
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setHeader("Set-Cookie", "dm_cookie=teste; Path=/; HttpOnly")
                        .setBody(json.toString())
                }
                if (path == "/hls/master.m3u8") {
                    masterHits.incrementAndGet()
                    return MockResponse().setResponseCode(403).setBody("negado")
                }
                return MockResponse().setResponseCode(404)
            }
        }
        val stream = TrailerSources.resolve(
            TrailerClip(
                id = "dm:vid-master", title = "Trailer", sourceTitle = "Trailer",
                source = "Dailymotion",
            ),
            force = true,
        )
        assertNotNull(stream)
        assertEquals(masterUrl, stream!!.url)
        assertTrue(stream.hls)
        assertEquals(0, masterHits.get())
    }

    @Test
    fun unresolvedWhenMetadataDoesNotOfferPlayableUrl() = runBlocking {
        fake.onMetadata = { _ ->
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"qualities":{"auto":[]}}""")
        }
        val stream = TrailerSources.resolve(
            TrailerClip(id = "dm:sem", title = "Trailer", sourceTitle = "Trailer", source = "Dailymotion"),
            force = true,
        )
        assertEquals(null, stream)
    }

    @Test
    fun officialDailymotionSearchesVerifiedOwnersAndCachesPerOwner() = runBlocking {
        val paths = CopyOnWriteArrayList<String>()
        fake.server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                paths += path
                if (path == "/user/xo8br/videos") {
                    val v = FakeVideo(
                        id = "x8ch8qm", title = "Dragon Ball Super: Super Herói Trailer Dulado",
                        duration = 57, language = "en", owner = "adorocinema", verified = true,
                    )
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody(org.json.JSONObject().put("list", org.json.JSONArray().put(v.toJson())).toString())
                }
                if (path.startsWith("/user/")) {
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"list":[]}""")
                }
                return MockResponse().setResponseCode(404)
            }
        }
        val first = TrailerSources.searchDailymotionOfficial("Dragon Ball Super: Super-Herói trailer dublado")
        assertNotNull(first)
        val clip = first!!.single()
        assertEquals("dm:x8ch8qm", clip.id)
        assertEquals("adorocinema", clip.owner)
        assertTrue(clip.verified)
        assertTrue(TrailerPolicy.isOfficialTrailerSource(clip))
        assertTrue(TrailerPolicy.isDubbed(clip))
        assertEquals(3, paths.count { it.startsWith("/user/") && it.endsWith("/videos") })
        // Segunda busca igual sai do cache por owner+consulta, sem novas requisições.
        TrailerSources.searchDailymotionOfficial("Dragon Ball Super: Super-Herói trailer dublado")
        assertEquals(3, paths.count { it.startsWith("/user/") && it.endsWith("/videos") })
    }

    @Test
    fun searchYouTubeAcceptsOnlyOfficialChannels() = runBlocking {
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
                    FakeYouTubeVideo(
                        id = "4vi6ZWe_3Yc",
                        title = "Wandinha | Trailer da temporada 01 | Dublado (Brasil) [4K]",
                        owner = "Trailers em Português",
                        channelId = "UClONba3MjCLpwVBG0sqt1cQ",
                        length = "2:18",
                    ),
                    FakeYouTubeVideo(
                        id = "leg1",
                        title = "A Lenda de Zelda | Trailer Oficial | Legendado",
                        owner = "Sony Pictures Brasil",
                        channelId = "UC9NXpIA01HVRhYgcEbs80Nw",
                        length = "2:05",
                    ),
                    // Canal comum só com "Legendado" não entra.
                    FakeYouTubeVideo(
                        id = "terceiro-leg",
                        title = "Wandinha Trailer Legendado",
                        owner = "Canal Comum",
                        channelId = "UCcomum",
                        length = "2:00",
                    ),
                    // Canal de TV com chamada/trailer próprio também fica de fora.
                    FakeYouTubeVideo(
                        id = "tv-dub",
                        title = "Wandinha Trailer Dublado | Chamada da Record",
                        owner = "Record TV",
                        channelId = "UCrecord",
                        length = "2:00",
                    ),
                    // Fan edit disfarçado de dublado também fica de fora.
                    FakeYouTubeVideo(
                        id = "fan-dub",
                        title = "Wandinha Trailer Dublado | Fan Edit",
                        owner = "Canal Fan",
                        channelId = "UCfan",
                        length = "2:00",
                    ),
                ),
            )
        }
        val list = TrailerSources.searchYouTube("Wandinha trailer oficial dublado")
        assertNotNull(list)
        assertEquals(
            listOf("yt:855QySYhW1s", "yt:leg1"),
            list!!.map { it.id },
        )
        val official = list[0]
        assertEquals("YouTube", official.source)
        assertEquals("Netflix Brasil", official.owner)
        assertTrue(official.verified)
        assertTrue(official.audioPtBr)
        assertTrue(TrailerPolicy.isDubbed(official))
        assertTrue(TrailerPolicy.isOfficialTrailerSource(official))
        assertEquals(133, official.durationSeconds)
        assertTrue(official.poster.orEmpty().contains("855QySYhW1s"))

        val subbed = list[1]
        assertTrue(subbed.verified)
        assertFalse(subbed.audioPtBr)
        assertFalse(TrailerPolicy.isDubbed(subbed))

        assertTrue(fake.lastYouTubeSearchUrl.contains("hl=pt-BR"))
        assertTrue(fake.lastYouTubeSearchUrl.contains("gl=BR"))
        assertTrue(fake.lastYouTubeSearchUrl.contains("EgIQAQ"))
        assertTrue(fake.lastYouTubeSearchUrl.contains("search_query="))
        assertEquals(1, fake.youTubeSearchCount.get())
        TrailerSources.searchYouTube("Wandinha trailer oficial dublado")
        assertEquals(1, fake.youTubeSearchCount.get())
    }

    @Test
    fun searchYouTubeParsesLegacyRendererIgnoresShortsAndKeepsUtf8() = runBlocking {
        fake.onYouTubeSearch = {
            youTubeSearchHtml(
                videos = listOf(
                    FakeYouTubeVideo(
                        id = "legacy1",
                        title = "Wandinha: Temporada 2 | Trailer oficial | Netflix",
                        owner = "Netflix Brasil",
                        channelId = "UCc1l5mTmAv2GC_PXrBpqyKQ",
                        length = "2:13",
                        views = "1.094.588 visualizações",
                        description = "Trailer dublado da nova temporada",
                    ),
                ),
                legacyRenderer = true,
                shorts = listOf(
                    FakeYouTubeVideo(
                        id = "short1",
                        title = "Wandinha #shorts",
                        owner = "Netflix Brasil",
                        channelId = "UCc1l5mTmAv2GC_PXrBpqyKQ",
                    ),
                ),
            )
        }
        val list = TrailerSources.searchYouTube("Wandinha trailer oficial dublado")
        assertNotNull(list)
        assertEquals(listOf("yt:legacy1"), list!!.map { it.id })
        val c = list[0]
        assertEquals("Netflix Brasil", c.owner)
        assertEquals(133, c.durationSeconds)
        assertEquals(1_094_588L, c.views)
        assertTrue(c.description.orEmpty().contains("dublado"))
        assertTrue(c.audioPtBr)
        assertTrue(TrailerPolicy.isDubbed(c))
    }

    @Test
    fun searchYouTubeReturnsNullWhenPageHasNoInitialData() = runBlocking {
        fake.onYouTubeSearch = { "<html><body>Sem resultados</body></html>" }
        assertNull(TrailerSources.searchYouTube("Wandinha trailer oficial dublado"))
        assertNull(TrailerSources.searchYouTube("Wandinha trailer dublado"))
        // Duas falhas seguidas abrem o circuito e a terceira consulta não sai.
        assertNull(TrailerSources.searchYouTube("Wandinha trailer"))
        assertEquals(2, fake.youTubeSearchCount.get())
    }

    @Test
    fun resolveYouTubePrefers720pAvcWithAacAudio() = runBlocking {
        fake.onYouTubePlayer = { id, _ ->
            youTubePlayerJson(
                id,
                listOf(
                    FakeYouTubeFormat(
                        313, fake.server.url("/media/v4k").toString(), "video/mp4; codecs=\"avc1.640033\"",
                        bitrate = 20_000_000, height = 2160, quality = "2160p",
                    ),
                    FakeYouTubeFormat(
                        137, fake.server.url("/media/v1080").toString(), "video/mp4; codecs=\"avc1.640028\"",
                        bitrate = 4_500_000, height = 1080, quality = "1080p",
                    ),
                    FakeYouTubeFormat(
                        248, fake.server.url("/media/vvp9").toString(), "video/webm; codecs=\"vp9\"",
                        bitrate = 3_000_000, height = 1080, quality = "1080p",
                    ),
                    FakeYouTubeFormat(
                        136, fake.server.url("/media/v720").toString(), "video/mp4; codecs=\"avc1.64001F\"",
                        bitrate = 2_200_000, height = 720, quality = "720p",
                    ),
                    FakeYouTubeFormat(
                        135, fake.server.url("/media/v480").toString(), "video/mp4; codecs=\"avc1.4D401E\"",
                        bitrate = 1_100_000, height = 480, quality = "480p",
                    ),
                    FakeYouTubeFormat(
                        140, fake.server.url("/media/a140").toString(), "audio/mp4; codecs=\"mp4a.40.2\"",
                        bitrate = 128_000, quality = "medium",
                    ),
                    FakeYouTubeFormat(
                        139, fake.server.url("/media/a139").toString(), "audio/mp4; codecs=\"mp4a.40.5\"",
                        bitrate = 48_000, quality = "low",
                    ),
                    FakeYouTubeFormat(
                        251, fake.server.url("/media/a251").toString(), "audio/webm; codecs=\"opus\"",
                        bitrate = 160_000, quality = "medium",
                    ),
                ),
            )
        }
        val stream = TrailerSources.resolve(
            TrailerClip(
                id = "yt:abc123", title = "Trailer", sourceTitle = "Trailer",
                source = "YouTube", owner = "Netflix Brasil", verified = true,
            ),
            force = true,
        )
        assertNotNull(stream)
        assertEquals(fake.server.url("/media/v720").toString(), stream!!.url)
        assertEquals(fake.server.url("/media/a140").toString(), stream.audioUrl)
        assertFalse(stream.hls)
        assertTrue(stream.rangeRequired)
        assertTrue(stream.expiresAt > System.currentTimeMillis() + 60_000L)
        assertTrue(stream.headers["User-Agent"].orEmpty().isNotBlank())
        assertTrue(fake.lastYouTubePlayerBody.contains("\"clientName\":\"IOS_PRODUCER\""))
        assertTrue(fake.lastYouTubePlayerBody.contains("\"hl\":\"pt-BR\""))
    }

    @Test
    fun resolveYouTubeFallsBackTo1080pWhen720pIsMissing() = runBlocking {
        fake.onYouTubePlayer = { id, _ ->
            youTubePlayerJson(
                id,
                listOf(
                    FakeYouTubeFormat(
                        137, fake.server.url("/media/v1080-only").toString(),
                        "video/mp4; codecs=\"avc1.640028\"", bitrate = 4_500_000, height = 1080,
                    ),
                    FakeYouTubeFormat(
                        140, fake.server.url("/media/a140-only").toString(),
                        "audio/mp4; codecs=\"mp4a.40.2\"", bitrate = 128_000,
                    ),
                ),
            )
        }
        val stream = TrailerSources.resolve(
            TrailerClip(
                id = "yt:only1080", title = "Trailer", sourceTitle = "Trailer",
                source = "YouTube", verified = true,
            ),
            force = true,
        )
        assertNotNull(stream)
        assertEquals(fake.server.url("/media/v1080-only").toString(), stream!!.url)
        assertEquals(fake.server.url("/media/a140-only").toString(), stream.audioUrl)
    }

    @Test
    fun resolveYouTubeOpensCircuitAfterTwoPlayabilityFailures() = runBlocking {
        fake.onYouTubePlayer = { id, _ -> youTubePlayerJson(id, emptyList(), playability = "ERROR") }
        for (vid in listOf("bad1", "bad2", "bad3")) {
            val stream = TrailerSources.resolve(
                TrailerClip(
                    id = "yt:$vid", title = "Trailer", sourceTitle = "Trailer",
                    source = "YouTube", verified = true,
                ),
                force = true,
            )
            assertNull(stream)
        }
        // Cada título tenta IOS_PRODUCER e, como reserva, VISIONOS; depois de
        // duas falhas completas o circuito abre e o terceiro título nem sai.
        assertEquals(4, fake.youTubePlayerCount.get())
    }

    @Test
    fun resolveYouTubeFallsBackToVisionosWithVisitorData() = runBlocking {
        var visionosCalls = 0
        fake.onYouTubePlayer = { id, body ->
            if (body.contains("\"clientName\":\"IOS_PRODUCER\"")) {
                youTubePlayerJson(id, emptyList(), playability = "LOGIN_REQUIRED")
            } else {
                visionosCalls++
                if (visionosCalls == 1) {
                    JSONObject()
                        .put("playabilityStatus", JSONObject().put("status", "LOGIN_REQUIRED"))
                        .put(
                            "responseContext",
                            JSONObject().put("visitorData", "visitor-de-teste"),
                        )
                        .toString()
                } else {
                    youTubePlayerJson(
                        id,
                        listOf(
                            FakeYouTubeFormat(
                                136, fake.server.url("/media/vision-v720").toString(),
                                "video/mp4; codecs=\"avc1.4D401F\"", bitrate = 2_200_000, height = 720,
                            ),
                            FakeYouTubeFormat(
                                140, fake.server.url("/media/vision-a140").toString(),
                                "audio/mp4; codecs=\"mp4a.40.2\"", bitrate = 128_000,
                            ),
                        ),
                    )
                }
            }
        }
        val stream = TrailerSources.resolve(
            TrailerClip(
                id = "yt:visionos", title = "Trailer", sourceTitle = "Trailer",
                source = "YouTube", verified = true,
            ),
            force = true,
        )
        assertNotNull(stream)
        assertEquals(fake.server.url("/media/vision-v720").toString(), stream!!.url)
        assertEquals(fake.server.url("/media/vision-a140").toString(), stream.audioUrl)
        assertEquals(3, fake.youTubePlayerCount.get())
    }

    @Test
    fun prefetchYouTubeCachesFirstVideoAndAudioBytesWithRange() = runBlocking {
        val mediaPaths = CopyOnWriteArrayList<String>()
        fake.onYouTubePlayer = { id, _ ->
            youTubePlayerJson(
                id,
                listOf(
                    FakeYouTubeFormat(
                        137, fake.server.url("/media/prefetch-video").toString(),
                        "video/mp4; codecs=\"avc1.640028\"", bitrate = 4_500_000, height = 1080,
                    ),
                    FakeYouTubeFormat(
                        140, fake.server.url("/media/prefetch-audio").toString(),
                        "audio/mp4; codecs=\"mp4a.40.2\"", bitrate = 128_000, quality = "medium",
                    ),
                ),
            )
        }
        fake.onMedia = { request ->
            val path = request.requestUrl?.encodedPath.orEmpty()
            mediaPaths += path
            MockResponse().setResponseCode(206)
                .setHeader("Content-Type", if (path.contains("audio")) "audio/mp4" else "video/mp4")
                .setBody(okio.Buffer().write(ByteArray(64 * 1024)))
        }
        val stream = TrailerSources.resolve(
            TrailerClip(
                id = "yt:prefetch", title = "Trailer", sourceTitle = "Trailer",
                source = "YouTube", owner = "Netflix Brasil", verified = true,
            ),
            force = true,
        )
        assertNotNull(stream)
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        TrailerMediaCache.init(ctx)
        TrailerMediaCache.prefetch(stream!!)
        assertTrue(mediaPaths.contains("/media/prefetch-video"))
        assertTrue(mediaPaths.contains("/media/prefetch-audio"))
        assertTrue(fake.mediaRanges.isNotEmpty())
        // O Range inicial precisa ser aberto: um bloco fechado (1 MiB) faz o CDN
        // devolver só esse trecho e o extrator de MP4 termina em EOF no meio do
        // arquivo. `bytes=0-` devolve o arquivo inteiro e aceita seeks depois.
        assertEquals("bytes=0-", TrailerSources.YT_INITIAL_RANGE)
        assertTrue(
            "Ranges enviados: ${fake.mediaRanges}",
            fake.mediaRanges.isNotEmpty() && fake.mediaRanges.all { it == TrailerSources.YT_INITIAL_RANGE },
        )
        assertFalse(TrailerSources.YT_INITIAL_RANGE.matches(Regex("bytes=0-\\d+")))
    }
}
