package com.lumen.app

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** Resposta de vídeo do Dailymotion usada nos testes instrumentados. */
data class FakeVideo(
    val id: String,
    val title: String,
    val duration: Int = 130,
    val language: String = "en",
    val owner: String = "Canal Teste",
    val verified: Boolean = false,
    val views: Long = 10L,
    val description: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("description", description)
        .put("duration", duration)
        .put("thumbnail_720_url", JSONObject.NULL)
        .put("language", language)
        .put("owner.screenname", owner)
        .put("owner.verified", verified)
        .put("views_total", views)
}

/** Vídeo da busca do YouTube simulada (canal + título + duração "m:ss"). */
data class FakeYouTubeVideo(
    val id: String,
    val title: String,
    val owner: String,
    val channelId: String = "",
    val length: String = "2:10",
    val views: String = "10.000 visualizações",
    val description: String = "",
)

/** Formato adaptativo (DASH) devolvido pelo player InnerTube simulado. */
data class FakeYouTubeFormat(
    val itag: Int,
    val url: String,
    val mime: String,
    val bitrate: Long = 1_000_000L,
    val width: Int = 1920,
    val height: Int = 1080,
    val fps: Int = 24,
    val quality: String = "1080p",
)

/**
 * Página HTML de resultados de busca do YouTube no formato real: o
 * ytInitialData vem como string JavaScript com escapes \xNN e UTF-8 literal,
 * e os resultados usam videoWithContextRenderer (ou videoRenderer legado).
 */
fun youTubeSearchHtml(
    videos: List<FakeYouTubeVideo>,
    legacyRenderer: Boolean = false,
    shorts: List<FakeYouTubeVideo> = emptyList(),
): String {
    val contents = JSONArray()
    videos.forEach { v ->
        val ownerRun = JSONObject()
            .put("text", v.owner)
            .put(
                "navigationEndpoint",
                JSONObject().put(
                    "browseEndpoint",
                    JSONObject().put("browseId", v.channelId),
                ),
            )
        val renderer = JSONObject()
            .put("videoId", v.id)
            .put(
                if (legacyRenderer) "title" else "headline",
                JSONObject().put("runs", JSONArray().put(JSONObject().put("text", v.title))),
            )
            .put(
                if (legacyRenderer) "ownerText" else "shortBylineText",
                JSONObject().put("runs", JSONArray().put(ownerRun)),
            )
        if (legacyRenderer) {
            renderer.put("lengthText", JSONObject().put("simpleText", v.length))
            renderer.put("viewCountText", JSONObject().put("simpleText", v.views))
        } else {
            renderer.put(
                "lengthText",
                JSONObject().put("runs", JSONArray().put(JSONObject().put("text", v.length))),
            )
            renderer.put("shortViewCountText", JSONObject().put("simpleText", v.views))
        }
        if (v.description.isNotBlank()) {
            renderer.put(
                "detailedMetadataSnippets",
                JSONArray().put(
                    JSONObject().put(
                        "snippetText",
                        JSONObject().put("runs", JSONArray().put(JSONObject().put("text", v.description))),
                    ),
                ),
            )
        }
        val key = if (legacyRenderer) "videoRenderer" else "videoWithContextRenderer"
        contents.put(
            JSONObject().put(
                "itemSectionRenderer",
                JSONObject().put("contents", JSONArray().put(JSONObject().put(key, renderer))),
            ),
        )
    }
    shorts.forEach { v ->
        val short = JSONObject().put(
            "shortsLockupViewModel",
            JSONObject().put("entityId", "shorts-shelf-item-${v.id}").put(
                "overlayMetadata",
                JSONObject().put(
                    "primaryText",
                    JSONObject().put("content", v.title),
                ).put("secondaryText", JSONObject().put("content", v.owner)),
            ),
        )
        contents.put(
            JSONObject().put(
                "itemSectionRenderer",
                JSONObject().put("contents", JSONArray().put(short)),
            ),
        )
    }
    val data = JSONObject().put(
        "contents",
        JSONObject().put(
            "twoColumnSearchResultsRenderer",
            JSONObject().put(
                "primaryContents",
                JSONObject().put(
                    "sectionListRenderer",
                    JSONObject().put("contents", contents),
                ),
            ),
        ),
    ).toString()
    return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body>" +
        "<script>var ytInitialData = '" + jsHexEscaped(data) + "';</script></body></html>"
}

/** Escapa a string JS como no HTML do YouTube: ASCII em \xNN e UTF-8 literal. */
fun jsHexEscaped(text: String): String = buildString {
    for (ch in text) {
        when {
            ch == '\\' -> append("\\\\")
            ch.code in 0x20..0x7e -> append("\\x").append(ch.code.toString(16).padStart(2, '0'))
            ch.code < 0x20 -> append("\\x").append(ch.code.toString(16).padStart(2, '0'))
            else -> append(ch)
        }
    }
}

/** Resposta do player InnerTube (IOS) com formatos adaptativos de vídeo e áudio. */
fun youTubePlayerJson(
    videoId: String,
    formats: List<FakeYouTubeFormat>,
    playability: String = "OK",
    expiresInSeconds: Int = 21_600,
): String {
    val af = JSONArray()
    formats.forEach { f ->
        val o = JSONObject()
            .put("itag", f.itag)
            .put("url", f.url)
            .put("mimeType", f.mime)
            .put("bitrate", f.bitrate)
            .put("width", f.width)
            .put("height", f.height)
            .put("fps", f.fps)
            .put("qualityLabel", f.quality)
            .put("contentLength", 1_000_000)
        af.put(o)
    }
    return JSONObject()
        .put("videoDetails", JSONObject().put("videoId", videoId))
        .put("playabilityStatus", JSONObject().put("status", playability))
        .put("streamingData", JSONObject().put("expiresInSeconds", expiresInSeconds).put("adaptiveFormats", af))
        .toString()
}

/** MockWebServer do Dailymotion/YouTube: cada busca recebe a lista devolvida pelos handlers. */
class FakeDailymotion(
    var onSearch: (String) -> List<FakeVideo>,
) {
    val server = MockWebServer()
    val searchCount = java.util.concurrent.atomic.AtomicInteger(0)
    val ownerSearchCount = java.util.concurrent.atomic.AtomicInteger(0)
    val youTubeSearchCount = java.util.concurrent.atomic.AtomicInteger(0)
    val youTubePlayerCount = java.util.concurrent.atomic.AtomicInteger(0)
    val mediaRequests = CopyOnWriteArrayList<String>()
    val mediaRanges = CopyOnWriteArrayList<String>()
    @Volatile var failSearches = false
    @Volatile var searchDelayMs: Long = 0L
    // Atraso da página de busca do YouTube (simula rede fria/lenta além do timeout curto).
    @Volatile var youTubeSearchDelayMs: Long = 0L
    @Volatile var onMetadata: ((String) -> MockResponse?)? = null
    @Volatile var onOwnerSearch: ((owner: String, query: String) -> List<FakeVideo>)? = null
    @Volatile var onYouTubeSearch: ((query: String) -> String?)? = null
    @Volatile var onYouTubePlayer: ((videoId: String, body: String) -> String?)? = null
    @Volatile var onMedia: ((RecordedRequest) -> MockResponse?)? = null
    @Volatile var lastYouTubeSearchQuery: String = ""
    @Volatile var lastYouTubeSearchUrl: String = ""
    @Volatile var lastYouTubePlayerBody: String = ""

    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                if (path.startsWith("/player/metadata/video/")) {
                    val id = path.substringAfter("/player/metadata/video/")
                    onMetadata?.invoke(id)?.let { return it }
                    return MockResponse().setResponseCode(404)
                }
                if (path == "/videos") {
                    searchCount.incrementAndGet()
                    if (failSearches) return MockResponse().setResponseCode(500).setBody("erro")
                    val q = request.requestUrl?.queryParameter("search").orEmpty()
                    val arr = JSONArray()
                    onSearch(q).forEach { arr.put(it.toJson()) }
                    val response = MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody(JSONObject().put("list", arr).toString())
                    val delay = searchDelayMs
                    if (delay > 0L) response.setBodyDelay(delay, java.util.concurrent.TimeUnit.MILLISECONDS)
                    return response
                }
                if (path.startsWith("/user/") && path.endsWith("/videos")) {
                    ownerSearchCount.incrementAndGet()
                    val owner = path.removePrefix("/user/").removeSuffix("/videos")
                    val q = request.requestUrl?.queryParameter("search").orEmpty()
                    val arr = JSONArray()
                    onOwnerSearch?.invoke(owner, q)?.forEach { arr.put(it.toJson()) }
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody(JSONObject().put("list", arr).toString())
                }
                if (path == "/results") {
                    youTubeSearchCount.incrementAndGet()
                    val url = request.requestUrl
                    val query = url?.queryParameter("search_query").orEmpty()
                    lastYouTubeSearchQuery = query
                    lastYouTubeSearchUrl = url?.toString().orEmpty()
                    val reply = onYouTubeSearch?.invoke(query)
                        ?: return MockResponse().setResponseCode(404)
                    val response = MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(reply)
                    val delay = youTubeSearchDelayMs
                    if (delay > 0L) response.setBodyDelay(delay, java.util.concurrent.TimeUnit.MILLISECONDS)
                    return response
                }
                if (path.startsWith("/youtubei/v1/search")) {
                    // O app não usa mais o InnerTube de busca (bloqueado neste IP).
                    return MockResponse().setResponseCode(403).setBody("<html>Sorry...</html>")
                }
                if (path.startsWith("/youtubei/v1/player")) {
                    youTubePlayerCount.incrementAndGet()
                    val body = request.body.readUtf8()
                    lastYouTubePlayerBody = body
                    val id = runCatching { JSONObject(body).optString("videoId") }.getOrDefault("")
                    val reply = onYouTubePlayer?.invoke(id, body)
                        ?: return MockResponse().setResponseCode(404)
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody(reply)
                }
                if (path.startsWith("/media/")) {
                    mediaRequests += path
                    val range = request.getHeader("Range")
                    if (range != null) mediaRanges += range
                    onMedia?.invoke(request)?.let { return it }
                    return MockResponse().setResponseCode(404)
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        TrailerSources.setEndpointsForTest(server.url("/").toString(), server.url("/").toString())
    }

    fun shutdown() {
        runCatching { server.shutdown() }
        TrailerSources.resetForTest(clearPrefs = true)
    }
}


/**
 * Isola o AppViewModel dos add-ons padrão do app durante os testes: sem catálogos
 * externos, o reload em segundo plano não monta um feed de Clipes paralelo que
 * cancelaria o feed do teste nem faria buscas extras no Dailymotion simulado.
 */
fun isolateAppAddonsForTests(ctx: android.content.Context) {
    ctx.getSharedPreferences("netcine", android.content.Context.MODE_PRIVATE).edit()
        .putString("addons", "[]")
        .putBoolean("stream_defaults_071", true)
        .putBoolean("stream_defaults_109", true)
        .putBoolean("stream_defaults_114", true)
        .putBoolean("stream_defaults_115", true)
        .putBoolean("stream_defaults_116", true)
        .putBoolean("stream_defaults_117", true)
        .putBoolean("stream_defaults_120", true)
        .putBoolean("ad_desc", false)
        .putString("ad_auto_addons", "[]")
        .putInt("ad_pack_version", 0)
        .commit()
}

fun metaFor(name: String, index: Int = 0, type: String = "movie") = Meta(
    id = "local:$type:$index:$name",
    type = type,
    name = name,
    releaseInfo = "2025",
)
