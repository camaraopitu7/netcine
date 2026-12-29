package com.lumen.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import coil.request.ImageRequest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import com.lumen.app.Artwork
import com.lumen.app.BuildConfig
import com.lumen.app.Meta
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.focus.onFocusChanged

/** Clique com efeito de mola: o item afunda um pouco ao tocar e volta com suavidade.
 *  Na televisão, o item em foco (controle remoto) cresce um pouco e ganha a
 *  borda vermelha, para dar para ver onde a seleção está. */
fun Modifier.bounceClick(enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    // O foco só existe na televisão: no celular não cria estado nem ouvinte por cartão.
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.95f
            BuildConfig.TV && focused -> 1.10f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 650f),
        label = "bounce",
    )
    this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .then(
            if (BuildConfig.TV) {
                Modifier.onFocusChanged { focused = it.isFocused }
                    .then(if (focused) Modifier.border(3.dp, Color.White, RoundedCornerShape(10.dp)) else Modifier)
            } else Modifier,
        )
        .clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
}

/** Cor estável por título, para quando a capa não carrega. */
fun hueColor(name: String, light: Float = 0.30f): Color {
    val h = ((name.hashCode() and 0x7fffffff) % 360).toFloat()
    return Color.hsv(h, 0.55f, light + 0.1f)
}

/**
 * Capa de verdade (vinda do add-on). Sem imagem — ou se a imagem falhar — mostra
 * um fundo colorido com o símbolo de filme e o nome, em vez de um retângulo vazio.
 *
 * [plainDark] é o acabamento dos canais de TV: fundo preto liso (com um brilho
 * suave atrás do símbolo) e o logotipo da emissora maior, sem borrão esticado
 * preenchendo o restante do retângulo.
 */
@Composable
fun Cover(
    url: String?, name: String, modifier: Modifier = Modifier,
    fallbackUrl: String? = null, fit: Boolean = false, plainDark: Boolean = false,
    backdrop: Boolean = true,
    id: String? = null, kind: String = "poster",
    onLoaded: (() -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
) {
    // Várias fontes oficiais em sequência: se uma falhar, tenta a próxima antes do aviso.
    val chain = remember(url, fallbackUrl, id, kind) { Artwork.chain(url, fallbackUrl, id, kind) }
    var idx by remember(url, fallbackUrl, id, kind) { mutableIntStateOf(0) }
    val loaded = remember(url, fallbackUrl, id, kind) { BooleanArray(1) }
    fun reportLoaded() {
        if (loaded[0]) return
        loaded[0] = true
        onLoaded?.invoke()
    }
    val ctx = LocalContext.current
    val target = chain.getOrNull(idx)?.takeIf { it.isNotBlank() }
    // O pedido é montado uma vez por URL, para rolar a lista sem recriar tudo.
    val request = remember(target) {
        target?.let {
            ImageRequest.Builder(ctx).data(it)
                .crossfade(false)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
        }
    }
    val showPlaceholder = target == null
    if (showPlaceholder) LaunchedEffect(Unit) { reportLoaded() }
    // O degradê de fundo é montado uma vez por título (antes era refeito a cada recomposição).
    val bg = remember(name, fit, plainDark) {
        when {
            plainDark -> Brush.linearGradient(listOf(Color(0xFF17171D), Color(0xFF050506)))
            fit -> Brush.linearGradient(listOf(Color(0xFF23232B), Color(0xFF0E0E12)))
            else -> Brush.linearGradient(listOf(hueColor(name, 0.35f), hueColor(name + "x", 0.10f)))
        }
    }
    Box(
        if (backdrop) modifier.background(bg) else modifier,
        contentAlignment = Alignment.Center,
    ) {
        if (showPlaceholder) {
            if (placeholder != null) {
                placeholder()
            } else if (fit && plainDark) {
                ChannelPlaceholder(name)
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(8.dp),
                ) {
                    LIcon("film", Color.White.copy(alpha = 0.22f), 24.dp, stroke = 1.3f)
                    Text(
                        name,
                        color = Color.White.copy(alpha = 0.86f),
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 11.5.sp,
                        lineHeight = 14.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 5.dp),
                    )
                }
            }
        } else {
            if (plainDark) {
                // Canal de TV: preto liso com um brilho suave atrás do símbolo —
                // o detalhezinho que enfeita sem esticar a imagem.
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.radialGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent)),
                    ),
                )
            }
            AsyncImage(
                model = request,
                contentDescription = name,
                contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
                alignment = Alignment.Center,
                onSuccess = { reportLoaded() },
                onError = {
                    // Quando todas as fontes falham, avisa quem espera (ex.: abertura)
                    // para não ficar preso no tempo limite; o fallback visual já ocupa o lugar.
                    if (idx + 1 < chain.size) idx += 1
                    else {
                        idx = chain.size
                        reportLoaded()
                    }
                },
                modifier = (if (fit) {
                    // Canal: símbolo da emissora maior (margem mínima + leve ampliação).
                    Modifier.fillMaxSize().padding(if (plainDark) 3.dp else 6.dp)
                        .then(
                            if (plainDark) Modifier.graphicsLayer { scaleX = 1.07f; scaleY = 1.07f }
                            else Modifier,
                        )
                } else Modifier.fillMaxSize()),
            )
        }
    }
}

/**
 * Arte de reserva para canal de TV sem logotipo carregado: fundo escuro com um
 * filete vermelho no topo, um selo redondo branco com a marca do canal (como o
 * círculo branco do SBT, com o resto do nome embaixo) e o nome bem legível.
 * Nada de retângulo cinza apagado.
 */
@Composable
private fun ChannelPlaceholder(name: String) {
    val lower = name.lowercase()
    val isSbt = lower.startsWith("sbt")
    val badge = when {
        isSbt -> "SBT"
        lower.contains("globoplay") -> "GP"
        lower.contains("tnt") -> "TNT"
        else -> name.split(Regex("\\s+")).filter { it.length >= 2 }.take(2)
            .joinToString("") { it.first().uppercase() }.ifBlank { "TV" }
    }
    val subtitle = if (isSbt) name.substring(3).trim().ifBlank { "Brasil" } else name
    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF17171D), Color(0xFF050506)))),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(3.dp).background(Gold))
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Box(
                Modifier.size(52.dp).clip(CircleShape).background(Color.White)
                    .border(1.dp, Color.Black.copy(alpha = 0.25f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    badge,
                    color = Color.Black,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = if (badge.length > 2) 15.sp else 19.sp,
                    maxLines = 1,
                )
            }
            Text(
                subtitle,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 7.dp),
            )
        }
    }
}

@Composable
fun PlayCircle(
    size: androidx.compose.ui.unit.Dp = 40.dp,
    modifier: Modifier = Modifier,
    ring: Color = Color.White,
    ringWidth: androidx.compose.ui.unit.Dp = 2.dp,
    fill: Float = 0.45f,
    icon: String = "play",
    iconScale: Float = 0.42f,
    fillColor: Color = Color.Black,
) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(fillColor.copy(alpha = fill))
            .border(ringWidth, ring, CircleShape),
        contentAlignment = Alignment.Center,
    ) { LIcon(icon, Color.White, size * iconScale) }
}

@Composable
fun ProgressLine(
    frac: Float,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 3.dp,
    track: Color = Color.White.copy(alpha = 0.3f),
    color: Color = Gold,
) {
    Box(modifier.fillMaxWidth().height(height).background(track)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(frac.coerceIn(0f, 1f)).background(color))
    }
}


/**
 * Linha de título como na busca da Netflix: capa 16:9 à esquerda, nome simples e
 * botão de play redondo à direita. Medidas em proporção da largura da tela, para ficar igual ao print.
 */
@Composable
fun TitleRow(meta: Meta, onOpen: () -> Unit, onPlay: () -> Unit, title: String = meta.name, icon: String = "play") {
    // Largura da tela vem da configuração: evita um BoxWithConstraints por linha
    // (cada um fazia sua própria medição/subcomposição na rolagem da busca).
    val rowW = LocalConfiguration.current.screenWidthDp.dp
    Box(Modifier.fillMaxWidth()) {
        // Na televisão a largura é enorme: capa e botão têm tamanho fixo, senão
        // a fileira inteira vira uma capa gigante por linha.
        val cover = if (BuildConfig.TV) 250.dp else rowW * 0.372f
        val circle = if (BuildConfig.TV) 54.dp else rowW * 0.085f
        val channel = Artwork.isChannel(meta)
        Row(
            Modifier.fillMaxWidth().bounceClick(onClick = onOpen).padding(vertical = 4.5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(cover).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp))) {
                Cover(
                    meta.background ?: meta.poster, title, Modifier.fillMaxSize(),
                    fallbackUrl = Artwork.poster(meta.poster), id = meta.id, kind = "thumb",
                    fit = channel || meta.background.isNullOrBlank(),
                    plainDark = channel,
                )
            }
            Text(
                title,
                fontWeight = FontWeight.Bold,
                fontSize = if (BuildConfig.TV) 21.sp else 18.sp,
                lineHeight = if (BuildConfig.TV) 27.sp else 22.sp,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 8.5.dp, end = 8.dp),
            )
            Box(Modifier.bounceClick(onClick = onPlay)) {
                // Igual à referência: preenchimento quase preto (#0F0F0F) e contorno
                // cinza suave (branco a 32%), sem o anel claro que chamava atenção.
                PlayCircle(
                    circle,
                    ring = Color.White.copy(alpha = 0.32f),
                    ringWidth = 1.4.dp,
                    fill = 1f,
                    fillColor = Color(0xFF0F0F0F),
                    icon = icon,
                    iconScale = 0.46f,
                )
            }
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontSize = if (BuildConfig.TV) 25.sp else 18.sp,
        modifier = Modifier.padding(
            start = if (BuildConfig.TV) 48.dp else 16.dp,
            end = if (BuildConfig.TV) 48.dp else 16.dp,
            top = if (BuildConfig.TV) 26.dp else 18.dp,
            bottom = if (BuildConfig.TV) 14.dp else 10.dp,
        ),
    )
}
