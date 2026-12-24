package com.lumen.app

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject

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

/** MockWebServer do Dailymotion: cada busca recebe a lista devolvida por [onSearch]. */
class FakeDailymotion(
    var onSearch: (String) -> List<FakeVideo>,
) {
    val server = MockWebServer()
    val searchCount = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile var failSearches = false
    @Volatile var onMetadata: ((String) -> MockResponse?)? = null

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
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody(JSONObject().put("list", arr).toString())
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
