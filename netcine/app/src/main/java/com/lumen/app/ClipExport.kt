@file:OptIn(UnstableApi::class)

package com.lumen.app

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import android.os.Looper
import com.lumen.app.ui.mediaFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Exporta o trecho escolhido para um MP4 H.264/AAC no cache do aparelho.
 * A fonte usa os mesmos cabeçalhos do player (via [mediaFactory]), então
 * servidores que exigem User-Agent/Referer também funcionam no recorte.
 */
object ClipExport {

    /** Devolve o arquivo exportado ou null se falhou/cancelou. Roda na thread principal. */
    suspend fun export(
        context: Context,
        req: PlayRequest,
        startMs: Long,
        endMs: Long,
        onProgress: (Int) -> Unit,
    ): File? = withContext(Dispatchers.Main) {
        val app = context.applicationContext
        val dir = File(app.cacheDir, "clips").apply { runCatching { mkdirs() } }
        val now = System.currentTimeMillis()
        // Limpa recortes antigos (mais de um dia) para o cache não crescer sem fim.
        runCatching {
            dir.listFiles()?.forEach { f ->
                if (now - f.lastModified() > 24L * 60L * 60L * 1000L) f.delete()
            }
        }
        val safeStart = startMs.coerceAtLeast(0L)
        val safeEnd = endMs.coerceAtLeast(safeStart + 1L)
        val file = File(dir, "clip_$now.mp4")
        var transformer: Transformer? = null
        var pollJob: Job? = null
        try {
            val decoder = DefaultDecoderFactory.Builder(app).build()
            val sourceFactory = DefaultMediaSourceFactory(mediaFactory(app, req))
            val loaders = ExoPlayerAssetLoader.Factory(app, decoder, Clock.DEFAULT, sourceFactory)
            val done = CompletableDeferred<Boolean>()
            val t = Transformer.Builder(app)
                .setAssetLoaderFactory(loaders)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setLooper(Looper.getMainLooper())
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        done.complete(true)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        done.complete(false)
                    }
                })
                .build()
            transformer = t
            val item = MediaItem.Builder()
                .setUri(req.url)
                .apply {
                    when {
                        req.dash -> setMimeType(MimeTypes.APPLICATION_MPD)
                        req.hls -> setMimeType(MimeTypes.APPLICATION_M3U8)
                    }
                }
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(safeStart)
                        .setEndPositionMs(safeEnd)
                        .build(),
                )
                .build()
            val edited = EditedMediaItem.Builder(item).build()
            pollJob = launch {
                val holder = ProgressHolder()
                while (isActive) {
                    val state = runCatching { t.getProgress(holder) }
                        .getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED)
                    val p = if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        holder.progress.coerceIn(0, 100)
                    } else 0
                    onProgress(p)
                    delay(160)
                }
            }
            try {
                t.start(edited, file.absolutePath)
            } catch (e: Exception) {
                runCatching { t.cancel() }
                return@withContext null
            }
            val ok = done.await()
            if (ok && file.exists() && file.length() > 0L) {
                onProgress(100)
                file
            } else {
                runCatching { file.delete() }
                null
            }
        } catch (e: CancellationException) {
            runCatching { transformer?.cancel() }
            runCatching { file.delete() }
            throw e
        } catch (e: Exception) {
            runCatching { transformer?.cancel() }
            runCatching { file.delete() }
            null
        } finally {
            pollJob?.cancel()
        }
    }

    /** URI content:// pelo FileProvider para anexar o recorte em apps de compartilhamento. */
    fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}
