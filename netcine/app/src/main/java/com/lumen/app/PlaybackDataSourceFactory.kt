@file:androidx.annotation.OptIn(markerClass = [UnstableApi::class])

package com.lumen.app

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

/**
 * Roteia cada abertura de fonte pelo esquema da URI: `magnet:` vai para o
 * motor de torrent; todo o resto (vídeo HTTP, legendas, capas) segue pelo
 * cliente HTTP padrão do player.
 *
 * O player usa a mesma fábrica para o vídeo principal e para as legendas. Sem
 * essa separação, uma legenda `https://...` de um filme em torrent era entregue
 * ao TorrentDataSource, que tentava interpretá-la como ímã.
 */
internal class SchemeRoutingDataSourceFactory(
    private val http: DataSource.Factory,
    private val torrent: DataSource.Factory,
) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        SchemeRoutingDataSource(http.createDataSource(), torrent.createDataSource())
}

private class SchemeRoutingDataSource(
    private val http: DataSource,
    private val torrent: DataSource,
) : BaseDataSource(/* isNetwork= */ true) {
    private var delegate: DataSource? = null
    private var opened = false

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val chosen = if (MediaFormatPolicy.isTorrentUri(dataSpec.uri.toString())) torrent else http
        val length = try {
            chosen.open(dataSpec)
        } catch (e: IOException) {
            throw e
        } catch (e: Throwable) {
            throw IOException(e.message ?: "Não foi possível abrir a fonte de dados.", e)
        }
        delegate = chosen
        opened = true
        transferStarted(dataSpec)
        return length
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val d = delegate ?: throw IOException("Fonte de dados não está aberta.")
        return d.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = delegate?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        delegate?.responseHeaders ?: emptyMap()

    override fun close() {
        val wasOpen = opened
        opened = false
        val d = delegate
        delegate = null
        if (d != null) runCatching { d.close() }
        if (wasOpen) transferEnded()
    }
}
