package com.lumen.app

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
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
}
