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

    /** Playlists/manifestos nunca são servidos do cache: sempre vão à rede. */
    internal fun isManifestUri(path: String?): Boolean {
        val p = path?.lowercase(java.util.Locale.ROOT).orEmpty()
        return p.endsWith(".m3u8") || p.endsWith(".m3u") || p.endsWith(".mpd")
    }

    /** Envolve a fonte de dados HTTP do player; sem cache disponível devolve a original. */
    fun wrap(context: Context, upstream: DataSource.Factory): DataSource.Factory {
        if (cache == null) init(context)
        val c = cache ?: return upstream
        return try {
            val cached = CacheDataSource.Factory()
                .setCache(c)
                .setUpstreamDataSourceFactory(upstream)
                .setCacheWriteDataSinkFactory(
                    CacheDataSink.Factory().setCache(c).setFragmentSize(FRAGMENT_BYTES),
                )
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            // Decide por requisição: segmentos vídeo/áudio podem usar o cache,
            // mas masters/playlists HLS e manifestos DASH nunca (um master VOD
            // carrega uma vez e um cache antigo congelaria faixas/idiomas/default).
            DataSource.Factory {
                object : DataSource {
                    private var delegate: DataSource? = null
                    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) = Unit
                    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
                        runCatching { delegate?.close() }
                        val d = if (isManifestUri(dataSpec.uri.path)) {
                            upstream.createDataSource()
                        } else {
                            cached.createDataSource()
                        }
                        delegate = d
                        return d.open(dataSpec)
                    }
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                        (delegate ?: throw IllegalStateException("fonte fechada")).read(buffer, offset, length)
                    override fun getUri(): android.net.Uri? = delegate?.uri
                    override fun close() {
                        runCatching { delegate?.close() }
                        delegate = null
                    }
                    override fun getResponseHeaders(): Map<String, List<String>> =
                        delegate?.responseHeaders ?: emptyMap()
                }
            }
        } catch (_: Exception) {
            upstream
        }
    }
}
