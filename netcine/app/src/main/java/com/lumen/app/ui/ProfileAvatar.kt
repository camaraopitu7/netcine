package com.lumen.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lumen.app.AppViewModel
import com.lumen.app.ProfilePrefs
import kotlin.math.abs

/** Paleta dos avatares: cor de cima (mais forte) e de baixo (mais clara), como nos perfis da Netflix. */
private val AVATAR_COLORS = listOf(
    Color(0xFFE809A0) to Color(0xFFF264C4), // rosa
    Color(0xFFE50914) to Color(0xFFF2606A), // vermelho
    Color(0xFF05323F) to Color(0xFF557F8E), // azul-petróleo
    Color(0xFF0A6EE5) to Color(0xFF4A98F2), // azul
    Color(0xFFE6B00A) to Color(0xFFF4CB4A), // amarelo
)

/** Cor do perfil derivada do nome: o mesmo perfil mantém a mesma cor sempre. */
fun profileColors(name: String): Pair<Color, Color> {
    val i = (name.trim().lowercase().hashCode() and 0x7fffffff) % AVATAR_COLORS.size
    return AVATAR_COLORS[i]
}

/** Carinhas: 0 sorriso, 1 sorriso aberto, 2 piscando, 3 surpresa. */
class AvatarPreset(val top: Color, val bottom: Color, val face: Int)

val AVATAR_PRESETS: List<AvatarPreset> = listOf(
    AvatarPreset(Color(0xFF05323F), Color(0xFF557F8E), 0),
    AvatarPreset(Color(0xFFE50914), Color(0xFFF2606A), 0),
    AvatarPreset(Color(0xFFE809A0), Color(0xFFF264C4), 0),
    AvatarPreset(Color(0xFF0A6EE5), Color(0xFF4A98F2), 0),
    AvatarPreset(Color(0xFFE6B00A), Color(0xFFF4CB4A), 0),
    AvatarPreset(Color(0xFF5B2A86), Color(0xFF9B6BC8), 1),
    AvatarPreset(Color(0xFF0B6B3A), Color(0xFF3FA66B), 1),
    AvatarPreset(Color(0xFFE5630A), Color(0xFFF29A4A), 2),
    AvatarPreset(Color(0xFF0B7A7A), Color(0xFF4FBFBF), 2),
    AvatarPreset(Color(0xFFB0060F), Color(0xFFE8606A), 3),
    AvatarPreset(Color(0xFF1F3FA8), Color(0xFF6F8FE8), 1),
    AvatarPreset(Color(0xFFC2078A), Color(0xFFF58AD0), 2),
    AvatarPreset(Color(0xFFC79200), Color(0xFFF7D96B), 3),
    AvatarPreset(Color(0xFF05323F), Color(0xFF557F8E), 2),
    AvatarPreset(Color(0xFF2B3A67), Color(0xFF8091C4), 0),
    AvatarPreset(Color(0xFF1B7F4A), Color(0xFF7BD4A0), 3),
)

private fun DrawScope.drawFace(face: Int) {
    val w = size.width
    val h = size.height
    val eye = w * 0.06f
    val sw = (w * 0.05f).coerceAtLeast(2f)
    if (face == 2) {
        // olho esquerdo piscando
        val wink = Path().apply {
            moveTo(w * 0.14f, h * 0.35f)
            quadraticBezierTo(w * 0.20f, h * 0.27f, w * 0.27f, h * 0.35f)
        }
        drawPath(wink, Color.White, style = Stroke(width = sw, cap = StrokeCap.Round))
    } else {
        drawCircle(Color.White, eye, Offset(w * 0.20f, h * 0.33f))
    }
    drawCircle(Color.White, eye, Offset(w * 0.80f, h * 0.33f))
    when (face) {
        1 -> {
            val grin = Path().apply {
                moveTo(w * 0.40f, h * 0.52f)
                cubicTo(w * 0.45f, h * 0.82f, w * 0.80f, h * 0.82f, w * 0.86f, h * 0.52f)
                close()
            }
            drawPath(grin, Color.White)
        }
        3 -> drawCircle(Color.White, w * 0.075f, Offset(w * 0.64f, h * 0.64f), style = Stroke(width = sw))
        else -> {
            val smile = Path().apply {
                moveTo(w * 0.42f, h * 0.55f)
                quadraticBezierTo(w * 0.64f, h * 0.70f, w * 0.87f, h * 0.55f)
            }
            drawPath(smile, Color.White, style = Stroke(width = sw, cap = StrokeCap.Round))
        }
    }
}

/** Ícone pronto (usado na escolha do avatar e no avatar do perfil). */
@Composable
fun AvatarArt(top: Color, bottom: Color, face: Int, size: Dp, corner: Float = 0.24f, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(size * corner))
            .background(Brush.verticalGradient(listOf(top, bottom))),
    ) { Canvas(Modifier.fillMaxSize()) { drawFace(face) } }
}

/** Avatar do perfil ativo: a leitura do usuário fica isolada neste composable. */
@Composable
fun ProfileAvatar(
    vm: AppViewModel,
    size: Dp,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    corner: Float = 0.24f,
) {
    ProfileAvatar(vm.user?.name ?: "?", size, modifier, selected, corner)
}

/**
 * Desenha qualquer avatar pelo spec salvo: carinha clássica ("pN"), foto da galeria ("photo",
 * com [photoModel]), personagem remoto ("icon|<url>") ou a carinha padrão do nome.
 * Usado no avatar do perfil e nas fileiras do seletor de ícones.
 */
@Composable
fun AvatarSpecArt(
    spec: String?,
    size: Dp,
    corner: Float = 0.24f,
    modifier: Modifier = Modifier,
    photoModel: Any? = null,
    photoCacheKey: String? = null,
    seed: String = "",
) {
    val shape = RoundedCornerShape(size * corner)
    if (spec != null && spec.startsWith("icon|")) {
        val url = spec.removePrefix("icon|").trim()
        if (url.isNotEmpty()) {
            var failed by remember(url, seed) { mutableStateOf(false) }
            val (light, dark) = profileColors("$seed|$url")
            Box(
                modifier
                    .size(size)
                    .clip(shape)
                    .background(Brush.verticalGradient(listOf(light, dark))),
            ) {
                if (!failed) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(url)
                            .crossfade(true)
                            .build(),
                        contentDescription = seed.takeIf { it.isNotBlank() },
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                        onError = { failed = true },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Canvas(Modifier.fillMaxSize()) { drawFace(1) }
                }
            }
            return
        }
    }
    if (spec == "photo" && photoModel != null) {
        var failed by remember(photoCacheKey, photoModel.toString()) { mutableStateOf(false) }
        if (!failed) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(photoModel)
                    .memoryCacheKey(photoCacheKey ?: photoModel.toString())
                    .build(),
                contentDescription = seed.takeIf { it.isNotBlank() },
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = modifier.size(size).clip(shape),
            )
            return
        }
    }
    val preset = if (spec != null && spec.startsWith("p")) {
        spec.drop(1).toIntOrNull()?.let { AVATAR_PRESETS.getOrNull(it) }
    } else null
    val (light, dark) = if (preset != null) preset.top to preset.bottom
    else profileColors(seed.ifBlank { spec ?: "?" })
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(light, dark))),
    ) { Canvas(Modifier.fillMaxSize()) { drawFace(preset?.face ?: 0) } }
}

/** Avatar quadrado arredondado: ícone escolhido, foto da galeria ou a carinha padrão. */
@Composable
fun ProfileAvatar(
    name: String,
    size: Dp,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    corner: Float = 0.24f,
) {
    val ver = ProfilePrefs.version // lê para redesenhar quando o avatar muda
    val spec = remember(name, ver) { ProfilePrefs.avatar(name) }
    val photo = remember(name, ver, spec) { if (spec == "photo") ProfilePrefs.photoFile(name) else null }
    val shape = RoundedCornerShape(size * corner)
    Box(modifier.size(size).clip(shape)) {
        AvatarSpecArt(
            spec = spec,
            size = size,
            corner = corner,
            photoModel = photo,
            photoCacheKey = photo?.let { it.path + "@" + it.lastModified() },
            seed = name,
        )
        if (selected) {
            Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.14f)))
        }
    }
}
