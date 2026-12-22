package com.lumen.app.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import com.lumen.app.BuildConfig
import com.lumen.app.genrePt
import com.lumen.app.searchCardInfo
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import com.lumen.app.Artwork
import com.lumen.app.Meta

val Gold = Color(0xFFE50914) // vermelho de destaque (nome antigo mantido)
val Ink = Color(0xFF000000)
val Panel = Color(0xFF111114)
val Panel2 = Color(0xFF1B1B20)
val Muted = Color(0xFF9A9AA5)
val Snow = Color(0xFFF2F2F5)

private val NetcineTypography = Typography(
    headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
)

/** Efeito de vidro translúcido: brilho no topo, borda de luz e fundo semitransparente. */
fun Modifier.glass(shape: Shape = RoundedCornerShape(24.dp)): Modifier = this
    .clip(shape)
    .background(
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.06f)),
        ),
    )
    .border(
        1.dp,
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.50f), Color.White.copy(alpha = 0.08f)),
        ),
        shape,
    )

@Composable
fun NetcineTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Gold,
            onPrimary = Color.White,
            background = Ink,
            onBackground = Snow,
            surface = Ink,
            onSurface = Snow,
            surfaceVariant = Panel,
            onSurfaceVariant = Muted,
        ),
        typography = NetcineTypography,
    ) {
        // Na TV, todo clique padrão ganha contorno branco ao receber o foco das setas.
        if (BuildConfig.TV) {
            CompositionLocalProvider(LocalIndication provides TvFocusIndication) { content() }
        } else {
            content()
        }
    }
}

/**
 * Cartão de capa. [fixedLandscape] força a mesma geometria para a fileira
 * inteira: numa fileira mista, canal e filme ficam exatamente do mesmo
 * tamanho — o logotipo do canal aparece inteiro, com o fundo desfocado
 * preenchendo o retângulo, em vez de um cartão alto ao lado de um baixo.
 */
@Composable
fun PosterCard(
    meta: Meta,
    modifier: Modifier = Modifier,
    fixedLandscape: Boolean? = null,
    focusMemory: TvFocusMemory? = null,
    focusKey: String? = null,
    title: String = meta.name,
    onClick: () -> Unit,
) {
    val channel = Artwork.isChannel(meta)
    val landscape = fixedLandscape ?: channel
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .then(
                if (BuildConfig.TV) {
                    // Na TV o cartão lembra que foi o último em foco (para voltar a ele depois
                    // de fechar os detalhes) e mostra o título quando está selecionado.
                    Modifier
                        .then(
                            if (focusMemory != null && focusKey != null) Modifier.focusRequester(focusMemory.requester(focusKey))
                            else Modifier,
                        )
                        .onFocusChanged {
                            focused = it.isFocused
                            if (it.isFocused && focusMemory != null && focusKey != null) focusMemory.lastKey = focusKey
                        }
                } else Modifier,
            )
            .bounceClick(onClick = onClick)
            .aspectRatio(if (landscape) 16f / 9f else 2f / 3f)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF17171C)),
    ) {
        Cover(
            meta.poster ?: meta.background, title, Modifier.fillMaxSize(),
            id = meta.id, kind = if (channel || landscape) "background" else "poster",
            fit = channel, plainDark = channel,
        )
        if (channel) {
            // Canal de TV tem logotipo quadrado: aparece inteiro, com o nome embaixo.
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(0f to Color.Transparent, 0.55f to Color.Black.copy(alpha = 0.55f), 1f to Color.Black.copy(alpha = 0.9f)))
                    .padding(start = 6.dp, end = 6.dp, top = 14.dp, bottom = 5.dp),
            ) {
                Text(
                    title, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // Televisão, como nos grandes streamings: ao entrar em foco, o card
        // revela embaixo o título e as informações do título.
        if (BuildConfig.TV && focused && !channel) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.45f to Color.Black.copy(alpha = 0.72f),
                            1f to Color.Black.copy(alpha = 0.95f),
                        ),
                    )
                    .padding(start = 12.dp, end = 12.dp, top = 26.dp, bottom = 10.dp),
            ) {
                Column {
                    Text(
                        title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    val info = listOf(
                        searchCardInfo(meta),
                        meta.genres.take(2).joinToString(" • ") { genrePt(it) },
                    ).filter { it.isNotEmpty() }.joinToString(" • ")
                    if (info.isNotEmpty()) {
                        Text(
                            info, color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .bounceClick(onClick = onClick)
            .clip(RoundedCornerShape(50))
            .background(if (selected) Gold else Panel2)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text,
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
        )
    }
}
