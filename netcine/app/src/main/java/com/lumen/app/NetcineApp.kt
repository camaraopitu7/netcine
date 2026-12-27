package com.lumen.app

import android.app.Application
import android.graphics.Bitmap
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Configura o carregamento de imagens do app inteiro: mais conexões em paralelo,
 * cache em memória e em disco maior, sem esperar animação de fade e com o mesmo
 * User-Agent de navegador que os servidores de capas esperam.
 */
class NetcineApp : Application(), ImageLoaderFactory {
    @Volatile private var loader: ImageLoader? = null

    override fun onCreate() {
        super.onCreate()
        // Uma falha numa thread de apoio (rede, disco) não precisa fechar o app inteiro:
        // registra localmente e segue. Erros na thread principal e Errors graves continuam
        // como antes; em builds de debug a exceção também é repassada ao Android para não
        // esconder bugs durante o desenvolvimento.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            val main = t === android.os.Looper.getMainLooper().thread
            if (!main && e !is Error) {
                runCatching { android.util.Log.w("Netcine", "falha em ${t.name}", e) }
                runCatching {
                    val f = java.io.File(filesDir, "background_errors.log")
                    if (f.length() > 256 * 1024) f.delete()
                    f.appendText("${System.currentTimeMillis()} ${t.name}: ${e.message}\n")
                }
                if (BuildConfig.DEBUG) previous?.uncaughtException(t, e)
            } else {
                previous?.uncaughtException(t, e)
            }
        }
        // Diagnóstico leve das fases 1–4: uma linha por amostra no Logcat (tag NetcinePerf).
        PerfMetrics.sink = { msg ->
            runCatching { android.util.Log.d("NetcinePerf", msg) }
        }
        AutoUpdate.schedule(this)
    }

    /**
     * Troca de perfil/saída: limpa só o cache em memória (rápido e sem tocar em disco).
     * O cache em disco de capas é compartilhado pelo aparelho e reaproveitado.
     */
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun clearImageMemory() {
        val l = loader ?: return
        runCatching { l.memoryCache?.clear() }
    }

    /** Limpeza completa (memória + disco), disponível para manutenção explícita. */
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun clearImageCaches() {
        val l = loader ?: return
        Thread {
            runCatching { l.memoryCache?.clear() }
            runCatching { l.diskCache?.clear() }
        }.apply {
            name = "netcine-image-clean"
            isDaemon = true
            start()
        }
    }

    override fun newImageLoader(): ImageLoader {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 16
        }
        val client = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor { chain ->
                val req = chain.request()
                val b = req.newBuilder()
                if (req.header("User-Agent") == null) b.header("User-Agent", Http.PLAYER_UA)
                if (req.header("Accept") == null) b.header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                chain.proceed(b.build())
            }
            .build()
        val built = ImageLoader.Builder(this)
            .okHttpClient(client)
            .crossfade(false)
            // Muitos servidores de capas mandam "no-cache"/"no-store": por padrão o Coil
            // obedece e baixa a mesma capa de novo a cada vez, ignorando o cache de 300 MB.
            // Capas não mudam, então o cache em disco passa a valer sempre.
            .respectCacheHeaders(false)
            .bitmapConfig(Bitmap.Config.ARGB_8888)
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.25).build() }
            .diskCache {
                DiskCache.Builder()
                    // Guardadas em filesDir (armazenamento persistente), não em cacheDir:
                    // limpar o cache do sistema não apaga as capas já baixadas.
                    .directory(filesDir.resolve("capas"))
                    .maxSizeBytes(300L * 1024 * 1024)
                    .build()
            }
            .build()
        loader = built
        return built
    }
}
