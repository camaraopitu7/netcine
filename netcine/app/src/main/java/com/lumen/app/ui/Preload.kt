package com.lumen.app.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Dimension
import coil.size.Size
import com.lumen.app.Artwork
import com.lumen.app.BuildConfig
import com.lumen.app.HomeRow
import com.lumen.app.Meta
import kotlinx.coroutines.delay

/**
 * Pré-carregamento de capas: assim que os catálogos chegam, as primeiras capas de cada
 * fileira são baixadas para o cache em disco em segundo plano. Quando o usuário rola até
 * lá, a imagem já está no aparelho e aparece sem esperar a rede.
 */
object Preload {
    private const val MAX_DONE = 900
    // LRU limitado: sem teto, a lista crescia durante o uso prolongado do app.
    private val done = object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > MAX_DONE
    }
    private val lock = Any()
    private fun markOnce(url: String): Boolean = synchronized(lock) {
        if (done.containsKey(url)) false else { done[url] = true; true }
    }

    /** Troca de perfil: permite pré-carregar de novo os mesmos títulos para o novo perfil. */
    fun reset() = synchronized(lock) { done.clear() }

    fun warm(ctx: Context, metas: List<Meta>, perList: Int = 10) {
        val loader = ctx.imageLoader
        val density = ctx.resources.displayMetrics.density
        metas.take(perList).forEach { m ->
            val landscape = Artwork.isChannel(m)
            // Tamanho aproximado do cartão: decodifica pequeno, sem ocupar memória à toa.
            val wDp = when {
                BuildConfig.TV && landscape -> 320
                BuildConfig.TV -> 230
                landscape -> 162
                else -> 118
            }
            val w = (wDp * density).toInt()
            val h = (if (landscape) w * 9 / 16 else w * 3 / 2).coerceAtLeast(1)
            val kind = if (landscape) "background" else "poster"
            val src = if (landscape) m.background ?: m.poster else m.poster ?: m.background
            val url = Artwork.chain(src, id = m.id, kind = kind).firstOrNull() ?: return@forEach
            if (!markOnce(url)) return@forEach
            loader.enqueue(
                ImageRequest.Builder(ctx)
                    .data(url)
                    .size(Size(Dimension.Pixels(w), Dimension.Pixels(h)))
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build(),
            )
        }
    }

    /** Fundo e logotipo de um título (tela de detalhes), para abrir já com a arte pronta. */
    fun warmBackdrop(ctx: Context, m: Meta) {
        val loader = ctx.imageLoader
        val dm = ctx.resources.displayMetrics
        val bgW = dm.widthPixels.coerceIn(320, 1280)
        val bgH = (bgW * 9 / 16).coerceAtLeast(1)
        val logoW = ((if (BuildConfig.TV) 440 else 200) * dm.density).toInt()
        val logoH = (logoW * 9 / 16).coerceAtLeast(1)
        val bgUrl = Artwork.chain(m.background ?: m.poster, id = m.id, kind = "background").firstOrNull()
        val logoUrl = m.logo?.let { Artwork.logo(it) }
        if (bgUrl != null && markOnce(bgUrl)) {
            loader.enqueue(
                ImageRequest.Builder(ctx)
                    .data(bgUrl)
                    .size(Size(Dimension.Pixels(bgW), Dimension.Pixels(bgH)))
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build(),
            )
        }
        if (logoUrl != null && markOnce(logoUrl)) {
            loader.enqueue(
                ImageRequest.Builder(ctx)
                    .data(logoUrl)
                    .size(Size(Dimension.Pixels(logoW), Dimension.Pixels(logoH)))
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build(),
            )
        }
    }
}

@Composable
fun HomePreload(rows: List<HomeRow>, ranked: List<Meta>) {
    val ctx = LocalContext.current.applicationContext
    LaunchedEffect(rows.size, ranked.size) {
        // Espera a tela terminar de montar antes de usar a rede para o pré-carregamento.
        delay(700)
        // Antes eram ~120 pedidos de uma vez: eles ocupavam a fila de rede e a decodificação
        // e as capas que estavam na tela apareciam atrasadas (principalmente em TV box).
        // Agora vão em lotes pequenos, uma fileira por vez, e em menor quantidade.
        val perList = if (BuildConfig.TV) 6 else 8
        Preload.warm(ctx, ranked, if (BuildConfig.TV) 8 else 12)
        rows.take(if (BuildConfig.TV) 6 else 8).forEach {
            delay(250)
            Preload.warm(ctx, it.items, perList)
        }
    }
}
