package com.lumen.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumen.app.ui.ClipsScreen
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tela de Clipes com ViewModel real e Dailymotion simulado: mostra o primeiro
 * clipe (com HLS local gerado no workflow) e avança para o próximo título.
 */
@RunWith(AndroidJUnit4::class)
class ClipsUiTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var fake: FakeDailymotion
    private lateinit var vm: AppViewModel
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun readAsset(path: String): ByteArray? = runCatching {
        instrumentation.context.assets.open(path).use { it.readBytes() }
    }.getOrNull()

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        TrailerSources.resetForTest(clearPrefs = true)
        ctx.getSharedPreferences("netcine_users", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("lumen_users", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        val users = UserStore(ctx)
        users.save(UserData("Teste"), addToKnown = true)
        users.lastUser = "Teste"
        users.signedOut = false
        isolateAppAddonsForTests(ctx)
        fake = FakeDailymotion { emptyList() }
        fake.start()
        instrumentation.runOnMainSync { vm = AppViewModel(ctx as android.app.Application) }
        // A partir da Etapa 3 nenhum perfil é carregado sozinho no init: o teste
        // autentica explicitamente o perfil criado acima antes de usar o player.
        val end = android.os.SystemClock.uptimeMillis() + 10_000L
        while (!vm.profilesLoaded && android.os.SystemClock.uptimeMillis() < end) {
            android.os.SystemClock.sleep(20)
        }
        instrumentation.runOnMainSync { assertTrue(vm.enterProfile("Teste")) }
    }

    @After
    fun tearDown() {
        fake.shutdown()
    }

    /** Dailymotion simulado com busca por [names] e HLS local para qualquer metadata. */
    private fun installHlsDispatcher(names: List<String>, searchCount: java.util.concurrent.atomic.AtomicInteger? = null) {
        fake.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                if (path == "/videos") {
                    searchCount?.incrementAndGet()
                    val q = request.requestUrl?.queryParameter("search").orEmpty()
                    val hit = names.firstOrNull { q.contains(it, ignoreCase = true) }
                    val arr = JSONArray()
                    if (hit != null) {
                        arr.put(
                            FakeVideo(
                                id = "ui-${names.indexOf(hit)}",
                                title = "$hit Trailer Oficial",
                                language = "en",
                                owner = "Filmow",
                                verified = true,
                            ).toJson(),
                        )
                    }
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody(JSONObject().put("list", arr).toString())
                }
                if (path.startsWith("/player/metadata/video/")) {
                    val master = fake.server.url("/hls/index.m3u8").toString()
                    val json = JSONObject().put(
                        "qualities",
                        JSONObject().put(
                            "auto",
                            JSONArray().put(
                                JSONObject().put("type", "application/x-mpegURL").put("url", master),
                            ),
                        ),
                    ).put("duration", 3)
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody(json.toString())
                }
                if (path.startsWith("/hls/")) {
                    val bytes = readAsset(path.removePrefix("/"))
                    if (bytes == null) return MockResponse().setResponseCode(404)
                    val type = if (path.endsWith(".m3u8")) "application/vnd.apple.mpegurl" else "video/MP2T"
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", type)
                        .setBody(okio.Buffer().write(bytes))
                }
                return MockResponse().setResponseCode(404)
            }
        }
    }

    // Imagem local real: a capa carrega sem cair no texto de reserva (que
    // repetiria o título na árvore de semântica).
    private fun localPosterUri(): String {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val posterFile = java.io.File(ctx.cacheDir, "poster_teste.png")
        val png = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
            android.util.Base64.DEFAULT,
        )
        posterFile.writeBytes(png)
        return android.net.Uri.fromFile(posterFile).toString()
    }

    private fun waitForFeed(minSize: Int, timeoutMs: Long = 20_000L): Int {
        val end = android.os.SystemClock.uptimeMillis() + timeoutMs
        var size = 0
        while (android.os.SystemClock.uptimeMillis() < end) {
            instrumentation.runOnMainSync { size = vm.clipFeed.size }
            if (size >= minSize) break
            android.os.SystemClock.sleep(50)
        }
        return size
    }

    @Test
    fun clipsScreenShowsTrailerItemAndAdvancesToNext() {
        assumeTrue("fixture HLS ausente", readAsset("hls/index.m3u8") != null)
        val names = listOf("Filme Alfa Teste", "Filme Beta Teste")
        installHlsDispatcher(names)
        val posterUri = localPosterUri()
        val metas = names.mapIndexed { i, n ->
            metaFor(n, 200 + i).copy(poster = posterUri)
        }
        instrumentation.runOnMainSync {
            assertNotNull(vm.user)
            vm.refreshClipFeed(metas, vm.user!!)
        }
        waitForFeed(2, 15_000L)
        var feedSize = 0
        var firstTitle = ""
        var secondTitle = ""
        instrumentation.runOnMainSync {
            feedSize = vm.clipFeed.size
            vm.clipFeed.getOrNull(0)?.let { firstTitle = vm.title(it) }
            vm.clipFeed.getOrNull(1)?.let { secondTitle = vm.title(it) }
        }
        assertTrue("feed de clipes ficou com $feedSize item(ns)", feedSize >= 2)
        assertTrue("primeiro título vazio", firstTitle.isNotBlank())
        assertTrue("segundo título vazio", secondTitle.isNotBlank())
        assertTrue("títulos repetidos: $firstTitle / $secondTitle", firstTitle != secondTitle)
        compose.setContent { ClipsScreen(vm) }
        // O primeiro quadro no emulador sem GPU pode demorar depois de testes pesados.
        compose.waitUntil(30_000L) {
            runCatching {
                compose.onNodeWithText(firstTitle, substring = true).assertIsDisplayed()
            }.isSuccess
        }
        compose.onNodeWithText(firstTitle, substring = true).assertIsDisplayed()
        assertTrue(
            compose.onAllNodesWithText("Sem trailer disponível para este título.", substring = true)
                .fetchSemanticsNodes().isEmpty(),
        )
        compose.onRoot().performTouchInput { swipeUp() }
        compose.waitUntil(15_000L) {
            runCatching {
                compose.onNodeWithText(secondTitle, substring = true).assertIsDisplayed()
            }.isSuccess
        }
        compose.onNodeWithText(secondTitle, substring = true).assertIsDisplayed()
    }

    /**
     * O clipe seguinte precisa já estar composto e preparado antes do swipe:
     * assim o player dele entra pronto quando o paginador assenta, sem a tela
     * ficar congelada/carregando depois do gesto.
     */
    @Test
    fun clipsScreenPreComposesNextPageBeforeSwipe() {
        assumeTrue("fixture HLS ausente", readAsset("hls/index.m3u8") != null)
        val names = listOf("Filme Gama Teste", "Filme Delta Teste")
        installHlsDispatcher(names)
        val posterUri = localPosterUri()
        val metas = names.mapIndexed { i, n ->
            metaFor(n, 250 + i).copy(poster = posterUri)
        }
        instrumentation.runOnMainSync {
            vm.refreshClipFeed(metas, UserData("Teste"))
        }
        assertEquals(2, waitForFeed(2, 15_000L))
        val titles = mutableListOf<String>()
        instrumentation.runOnMainSync {
            vm.clipFeed.take(2).forEach { titles += vm.title(it) }
        }
        compose.setContent { ClipsScreen(vm) }
        // O emulador sem GPU às vezes leva dezenas de segundos para o primeiro
        // quadro; a página vizinha continua sendo exigida depois do primeiro título.
        compose.waitUntil(30_000L) {
            runCatching {
                compose.onNodeWithText(titles[0], substring = true).assertIsDisplayed()
            }.isSuccess
        }
        compose.waitUntil(10_000L) {
            // A página vizinha já composta existe na árvore semântica mesmo fora da tela.
            runCatching {
                compose.onNodeWithText(titles[1], substring = true).assertExists()
            }.isSuccess
        }
        compose.onRoot().performTouchInput { swipeUp() }
        compose.waitUntil(15_000L) {
            runCatching {
                compose.onNodeWithText(titles[1], substring = true).assertIsDisplayed()
            }.isSuccess
        }
        compose.onNodeWithText(titles[1], substring = true).assertIsDisplayed()
    }

    /**
     * Regressão da rolagem travada: com um feed grande já publicado, passar por
     * vários clipes não pode reiniciar buscas completas de trailer (o feed já
     * confirmou cada título; a rolagem só pré-carrega a rodada curta/cache).
     */
    @Test
    fun clipsScreenScrollsLargeFeedWithoutSearchStorm() {
        assumeTrue("fixture HLS ausente", readAsset("hls/index.m3u8") != null)
        val names = (1..8).map { "Clipe Rolo %02d".format(it) }
        val searches = java.util.concurrent.atomic.AtomicInteger(0)
        installHlsDispatcher(names, searches)
        val posterUri = localPosterUri()
        val metas = names.mapIndexed { i, n -> metaFor(n, 300 + i).copy(poster = posterUri) }
        instrumentation.runOnMainSync {
            assertNotNull(vm.user)
            vm.refreshClipFeed(metas, vm.user!!)
        }
        // Espera o feed inteiro ser confirmado e sai do carregando.
        val end = android.os.SystemClock.uptimeMillis() + 30_000L
        var size = 0
        while (android.os.SystemClock.uptimeMillis() < end) {
            var loading = true
            instrumentation.runOnMainSync {
                loading = vm.clipsLoading
                size = vm.clipFeed.size
            }
            if (!loading && size >= names.size) break
            android.os.SystemClock.sleep(50)
        }
        assertTrue("feed de clipes ficou com $size item(ns)", size >= names.size)
        val titles = mutableListOf<String>()
        instrumentation.runOnMainSync {
            vm.clipFeed.take(4).forEach { titles += vm.title(it) }
        }
        val beforeSearches = searches.get()
        compose.setContent { ClipsScreen(vm) }
        compose.waitUntil(30_000L) {
            runCatching {
                compose.onNodeWithText(titles[0], substring = true).assertIsDisplayed()
            }.isSuccess
        }
        for (i in 1..3) {
            compose.onRoot().performTouchInput { swipeUp() }
            compose.waitUntil(15_000L) {
                runCatching {
                    compose.onNodeWithText(titles[i], substring = true).assertIsDisplayed()
                }.isSuccess
            }
            compose.onNodeWithText(titles[i], substring = true).assertIsDisplayed()
        }
        val extraSearches = searches.get() - beforeSearches
        assertTrue(
            "rolar os clipes disparou buscas extras demais: $extraSearches",
            extraSearches <= 8,
        )
    }
}
