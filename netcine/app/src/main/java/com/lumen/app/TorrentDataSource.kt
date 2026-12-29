@file:OptIn(UnstableApi::class)

package com.lumen.app

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

/**
 * Fonte de dados do player para torrents: entrega o arquivo de vídeo do torrent
 * direto ao Media3, no ritmo em que o libtorrent baixa as peças.
 */
class TorrentDataSource internal constructor(
    private val context: Context,
    private val fileIdx: Int,
    private val fileName: String,
) : BaseDataSource(/* isNetwork= */ true) {

    private var stream: TorrentEngine.Stream? = null
    private var currentUri: Uri? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        try {
            val magnet = dataSpec.uri.toString()
            if (!MediaFormatPolicy.isTorrentUri(magnet)) {
                throw IOException("Endereço de torrent inválido.")
            }
            val st = TorrentEngine.openStream(context, magnet, fileIdx, fileName)
            val pos = dataSpec.position.coerceAtLeast(0L)
            if (pos > st.length) throw IOException("Posição além do fim do vídeo do torrent.")
            val len = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else st.length - pos
            if (len < 0L) throw IOException("Trecho inválido no vídeo do torrent.")
            stream = st
            currentUri = dataSpec.uri
            position = pos
            remaining = len.coerceAtMost(st.length - pos)
            st.focus(pos)
            opened = true
            transferStarted(dataSpec)
            return remaining
        } catch (e: IOException) {
            stream = null
            currentUri = null
            throw e
        } catch (e: Throwable) {
            stream = null
            currentUri = null
            throw IOException(e.message ?: "Não foi possível abrir o vídeo do torrent.", e)
        }
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val st = stream ?: throw IOException("O torrent já foi fechado.")
        val toRead = minOf(length.toLong(), remaining).toInt()
        if (toRead <= 0) return C.RESULT_END_OF_INPUT
        try {
            val n = st.read(position, buffer, offset, toRead)
            if (n <= 0) {
                remaining = 0L
                return C.RESULT_END_OF_INPUT
            }
            position += n
            remaining -= n
            bytesTransferred(n)
            return n
        } catch (e: IOException) {
            throw e
        } catch (e: Throwable) {
            throw IOException(e.message ?: "Falha ao ler o vídeo do torrent.", e)
        }
    }

    override fun getUri(): Uri? = currentUri

    @Throws(IOException::class)
    override fun close() {
        val wasOpen = opened
        opened = false
        stream = null
        currentUri = null
        if (wasOpen) transferEnded()
    }

    /** Cria uma nova fonte para o mesmo torrent, com o arquivo escolhido do pedido. */
    class Factory(
        private val context: Context,
        private val fileIdx: Int,
        private val fileName: String,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            TorrentDataSource(context.applicationContext, fileIdx, fileName)
    }
}
