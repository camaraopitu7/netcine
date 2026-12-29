package com.lumen.app

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * Cache em disco, com limite e descarte LRU, dos vídeos HTTP do player
 * principal (links diretos, HLS e DASH). Voltar ao mesmo trecho, buscar de
 * novo ou retomar depois de uma falha de rede passa a ler do aparelho em vez
 * de baixar tudo outra vez.
 *
 * Fica em `cacheDir`, que o sistema pode limpar sem apagar dados do usuário.
 * Torrent tem cache próprio no motor e transmissão ao vivo não é gravada.
 * Qualquer falha do cache (disco cheio, índice corrompido) cai para a fonte
 * original por causa de `FLAG_IGNORE_CACHE_ON_ERROR` e do fallback abaixo.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
object PlayerMediaCache {
    private const val MAX_BYTES = 256L * 1024 * 1024
    private const val FRAGMENT_BYTES = 8L * 1024 * 1024

    @Volatile
    private var cache: SimpleCache? = null

    @Synchronized
    fun init(context: Context) {
        if (cache != null) return
        val dir = File(context.applicationContext.cacheDir, "player-media")
        cache = runCatching {
            SimpleCache(dir, LeastRecentlyUsedCacheEvictor(MAX_BYTES))
        }.getOrNull()
    }

    /** Envolve a fonte de dados HTTP do player; sem cache disponível devolve a original. */
    fun wrap(context: Context, upstream: DataSource.Factory): DataSource.Factory {
        if (cache == null) init(context)
        val c = cache ?: return upstream
        return try {
            CacheDataSource.Factory()
                .setCache(c)
                .setUpstreamDataSourceFactory(upstream)
                .setCacheWriteDataSinkFactory(
                    CacheDataSink.Factory().setCache(c).setFragmentSize(FRAGMENT_BYTES),
                )
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } catch (_: Exception) {
            upstream
        }
    }
}
