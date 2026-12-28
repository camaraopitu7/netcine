package com.lumen.app

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Cache temporário (em cacheDir, com limite e descarte LRU) dos primeiros
 * segundos dos trailers/clipes HLS. Assim os três primeiros clipes abrem quase
 * na hora ao entrar na aba e os seguintes já ficam prontos durante a rolagem.
 *
 * O cache é o mesmo usado pelo ExoPlayer em [com.lumen.app.ui.TrailerPlayer]:
 * o que é baixado aqui é lido do disco pelo player, sem segunda requisição.
 */
@OptIn(UnstableApi::class)
object TrailerMediaCache {
    private const val MAX_CACHE_BYTES = 96L * 1024 * 1024
    private const val FRAGMENT_BYTES = 2L * 1024 * 1024
    private const val MAX_SEGMENTS = 3
    private const val MAX_SEGMENT_BYTES = 4 * 1024 * 1024
    private const val MAX_PLAYLIST_BYTES = 512 * 1024
    private const val NETWORK_GATE = 4
    // YouTube/DASH: primeiros segundos de vídeo e áudio (o player junta os dois).
    private const val YT_VIDEO_PREFETCH_BYTES = 2 * 1024 * 1024
    private const val YT_AUDIO_PREFETCH_BYTES = 512 * 1024

    private val gate = Semaphore(NETWORK_GATE)
    @Volatile private var appContext: Context? = null
    @Volatile private var cache: SimpleCache? = null
    // Já aquecidos nesta sessão (por URL do stream resolvido, que expira e muda).
    private val ready = ConcurrentHashMap.newKeySet<String>()
    private val inflight = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    @Synchronized
    fun init(context: Context) {
        appContext = context.applicationContext
        if (cache != null) return
        val dir = File(context.applicationContext.cacheDir, "trailer-media")
        runCatching {
            cache = SimpleCache(dir, LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES))
        }
    }

    private fun ensureCache(context: Context?): SimpleCache? {
        if (cache == null && context != null) init(context)
        return cache
    }

    /**
     * Fonte do player: lê os trechos já gravados pelo prefetch e, ao passar
     * deles, continua direto no upstream sem escrever no cache. Só o prefetch
     * escreve no SimpleCache; assim um player nunca disputa a trava de escrita
     * de uma mesma URL com o prefetch (o que fazia o CacheDataSource.open
     * falhar com DataSourceException e derrubar o trailer).
     */
    fun playbackDataSourceFactory(context: Context, upstream: DataSource.Factory): DataSource.Factory {
        val c = runCatching { ensureCache(context) }.getOrNull() ?: return upstream
        return CacheDataSource.Factory()
            .setCache(c)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** Fonte de escrita do prefetch: baixa e guarda em fragmentos de 2 MiB. */
    fun dataSourceFactory(context: Context, upstream: DataSource.Factory): DataSource.Factory {
        val c = runCatching { ensureCache(context) }.getOrNull() ?: return upstream
        return CacheDataSource.Factory()
            .setCache(c)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(
                CacheDataSink.Factory().setCache(c).setFragmentSize(FRAGMENT_BYTES),
            )
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /**
     * Baixa para o cache o manifesto, o init (fMP4) e os primeiros segmentos de
     * vídeo e áudio do HLS. Idempotente e compartilhado entre chamadas iguais.
     */
    suspend fun prefetch(stream: TrailerStream) {
        if (!stream.hls && stream.audioUrl.isNullOrBlank()) return
        val ctx = appContext ?: return
        val c = runCatching { ensureCache(ctx) }.getOrNull() ?: return
        val key = stream.url + "|" + stream.audioUrl.orEmpty()
        if (key in ready) return
        val mine = CompletableDeferred<Unit>()
        val prev = inflight.putIfAbsent(key, mine)
        if (prev != null) {
            withTimeoutOrNull(20_000L) { prev.await() }
            return
        }
        try {
            val ok = runCatching { prefetchInternal(c, stream) }.getOrDefault(false)
            if (ok) {
                if (ready.size > 400) ready.clear()
                ready += key
            }
        } finally {
            inflight.remove(key, mine)
            mine.complete(Unit)
        }
    }

    private suspend fun prefetchInternal(c: SimpleCache, stream: TrailerStream): Boolean {
        val started = System.currentTimeMillis()
        try {
            if (!stream.hls) {
                warmProgressive(c, stream)
                return true
            }
            val first = readText(c, stream, stream.url, MAX_PLAYLIST_BYTES) ?: return false
            val plan = TrailerPrefetchPlan.parse(first, stream.url)
            if (plan.isMaster) {
                // Playlist de vídeo e de áudio são independentes: abre as duas em
                // paralelo (um RTT a menos antes de baixar os primeiros segmentos).
                val lists = listOfNotNull(plan.variantUrl, plan.audioPlaylistUrl).distinct()
                coroutineScope {
                    lists.map { listUrl ->
                        async {
                            val text = readText(c, stream, listUrl, MAX_PLAYLIST_BYTES) ?: return@async
                            warmMedia(c, stream, TrailerPrefetchPlan.parse(text, listUrl))
                        }
                    }.awaitAll()
                }
            } else {
                warmMedia(c, stream, plan)
            }
            return true
        } finally {
            PerfMetrics.record("trailer.prefetch_ms", System.currentTimeMillis() - started)
        }
    }

    private suspend fun warmMedia(c: SimpleCache, stream: TrailerStream, plan: TrailerPrefetchPlan.Plan) {
        val urls = ArrayList<String>()
        plan.mapUrl?.let { urls += it }
        urls += plan.segments.take(MAX_SEGMENTS)
        if (urls.isEmpty()) return
        coroutineScope {
            urls.map { url ->
                async {
                    if (!alreadyCached(c, url)) consume(c, stream, url, maxBytes = MAX_SEGMENT_BYTES)
                }
            }.awaitAll()
        }
    }

    private suspend fun warmProgressive(c: SimpleCache, stream: TrailerStream) {
        coroutineScope {
            val jobs = ArrayList<kotlinx.coroutines.Deferred<Unit>>()
            if (stream.url.isNotBlank()) {
                jobs += async {
                    if (!alreadyCached(c, stream.url)) {
                        consume(c, stream, stream.url, stream.headers, YT_VIDEO_PREFETCH_BYTES)
                    }
                }
            }
            stream.audioUrl?.takeIf { it.isNotBlank() }?.let { audio ->
                val headers = if (stream.audioHeaders.isNotEmpty()) stream.audioHeaders else stream.headers
                jobs += async {
                    if (!alreadyCached(c, audio)) {
                        consume(c, stream, audio, headers, YT_AUDIO_PREFETCH_BYTES)
                    }
                }
            }
            jobs.awaitAll()
        }
    }

    private fun alreadyCached(c: SimpleCache, url: String): Boolean = runCatching {
        c.getCachedSpans(url).any { it.isCached && it.position == 0L && it.length > 0L }
    }.getOrDefault(false)

    private fun sourceFactory(
        c: SimpleCache,
        stream: TrailerStream,
        headersOverride: Map<String, String>? = null,
    ): DataSource.Factory {
        val headers = HashMap(headersOverride ?: stream.headers)
        if (headers.keys.none { it.equals("User-Agent", true) }) headers["User-Agent"] = Http.PLAYER_UA
        val http = OkHttpDataSource.Factory(TrailerSources.mediaClientFor(stream))
            .setDefaultRequestProperties(headers)
        return CacheDataSource.Factory()
            .setCache(c)
            .setUpstreamDataSourceFactory(http)
            .setCacheWriteDataSinkFactory(
                CacheDataSink.Factory().setCache(c).setFragmentSize(FRAGMENT_BYTES),
            )
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    private fun spec(url: String): DataSpec = DataSpec.Builder()
        .setUri(url)
        .setKey(url)
        .setPosition(0L)
        .setLength(C.LENGTH_UNSET.toLong())
        .build()

    private suspend fun readText(c: SimpleCache, stream: TrailerStream, url: String, maxBytes: Int): String? =
        withContext(Dispatchers.IO) {
            gate.withPermit {
                runCatching {
                    val src = sourceFactory(c, stream).createDataSource()
                    try {
                        src.open(spec(url))
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(64 * 1024)
                        while (out.size() < maxBytes) {
                            val n = src.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                        out.toString(Charsets.UTF_8.name())
                    } finally {
                        runCatching { src.close() }
                    }
                }.getOrNull()
            }
        }

    private suspend fun consume(
        c: SimpleCache,
        stream: TrailerStream,
        url: String,
        headers: Map<String, String> = stream.headers,
        maxBytes: Int? = null,
    ) {
        val limit = maxBytes ?: MAX_SEGMENT_BYTES
        withContext(Dispatchers.IO) {
            gate.withPermit {
                runCatching {
                    val src = sourceFactory(c, stream, headers).createDataSource()
                    try {
                        src.open(spec(url))
                        val buf = ByteArray(64 * 1024)
                        var total = 0
                        while (total < limit) {
                            val n = src.read(buf, 0, minOf(buf.size, limit - total))
                            if (n <= 0) break
                            total += n
                        }
                    } finally {
                        runCatching { src.close() }
                    }
                }
            }
        }
    }
}
