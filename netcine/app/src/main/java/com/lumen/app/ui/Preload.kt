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
    private val done = HashSet<String>()

    fun warm(ctx: Context, metas: List<Meta>, perList: Int = 10) {
        val loader = ctx.imageLoader
        val density = ctx.resources.displayMetrics.density
        // Tamanho aproximado do cartão: decodifica pequeno, sem ocupar memória à toa.
        val w = ((if (BuildConfig.TV) 230 else 118) * density).toInt()
        val h = (w * 1.5f).toInt()
        metas.take(perList).forEach { m ->
            val url = Artwork.chain(m.poster ?: m.background, id = m.id, kind = "poster").firstOrNull() ?: return@forEach
            if (!synchronized(done) { done.add(url) }) return@forEach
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
        listOfNotNull(
            Artwork.chain(m.background ?: m.poster, id = m.id, kind = "background").firstOrNull(),
            m.logo?.let { Artwork.logo(it) },
        ).forEach { url ->
            if (!synchronized(done) { done.add(url) }) return@forEach
            loader.enqueue(
                ImageRequest.Builder(ctx).data(url).memoryCachePolicy(CachePolicy.DISABLED).build(),
            )
        }
    }
}

@Composable
fun HomePreload(rows: List<HomeRow>, ranked: List<Meta>) {
    val ctx = LocalContext.current.applicationContext
    LaunchedEffect(rows.size, ranked.size) {
        // Espera a tela terminar de montar antes de usar a rede para o pré-carregamento.
        delay(900)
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
