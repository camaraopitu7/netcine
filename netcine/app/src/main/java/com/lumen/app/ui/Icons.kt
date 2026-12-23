package com.lumen.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Ícones desenhados em uma grade de 24x24: traço (contorno) ou preenchido. */
private class Glyph(val d: String, val filled: Boolean = false)

private fun circle(cx: Float, cy: Float, r: Float) =
    "M${cx - r} $cy a$r $r 0 1 0 ${2 * r} 0 a$r $r 0 1 0 ${-2 * r} 0"

private val GLYPHS: Map<String, List<Glyph>> = mapOf(
    "home" to listOf(
        Glyph("M3.8 10.4 11.2 3.9a1.2 1.2 0 0 1 1.6 0l7.4 6.5V19a1.5 1.5 0 0 1-1.5 1.5H5.3A1.5 1.5 0 0 1 3.8 19z"),
        Glyph("M9 15.3h6"),
    ),
    // Clipes: dois quadradinhos arredondados sobrepostos com o play no da frente.
    "clips" to listOf(
        Glyph("M6.2 3.5h5.6A2.7 2.7 0 0 1 14.5 6.2v5.6a2.7 2.7 0 0 1-2.7 2.7H6.2a2.7 2.7 0 0 1-2.7-2.7V6.2a2.7 2.7 0 0 1 2.7-2.7z"),
        Glyph("M7.6 6.8 11.4 9l-3.8 2.2z", true),
        Glyph("M14.5 8.4h1.7a3.2 3.2 0 0 1 3.2 3.2v4.7a3.2 3.2 0 0 1-3.2 3.2h-4.7"),
    ),
    // Rolo de filme, usado quando a capa não existe ou não carregou.
    "film" to listOf(
        Glyph("M3 5h18v14H3z"),
        Glyph("M7.5 5v14M16.5 5v14"),
        Glyph("M3 9h4.5M3 15h4.5M16.5 9H21M16.5 15H21"),
    ),
    "search" to listOf(Glyph(circle(11f, 11f, 7f)), Glyph("M20 20l-3.5-3.5")),
    // Microfone da busca por voz.
    "mic" to listOf(
        Glyph("M12 3a3 3 0 0 0-3 3v6a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3z"),
        Glyph("M5 11a7 7 0 0 0 14 0"),
        Glyph("M12 18v3M8 21h8"),
    ),
    "user" to listOf(Glyph(circle(12f, 8f, 4f)), Glyph("M4 21c0-4.4 3.6-7 8-7s8 2.6 8 7")),
    // Carinha sorridente da barra inferior, igual à do perfil.
    "profile" to listOf(
        Glyph(circle(12f, 12f, 9f)),
        Glyph(circle(9f, 10f, 1f), true),
        Glyph(circle(15f, 10f, 1f), true),
        Glyph("M8.4 14.2c1 1.4 2.2 2.1 3.6 2.1s2.6-.7 3.6-2.1"),
    ),
    "subs" to listOf(
        Glyph("M4 5h16a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z"),
        Glyph("M7 12h4"), Glyph("M13 12h4"), Glyph("M7 15.5h6"),
    ),
    "edit" to listOf(Glyph("M4 20h4L20 8l-4-4L4 16z"), Glyph("M14.5 5.5l4 4")),
    // Lápis de contorno da folha Perfil, igual à referência (sem sublinhado).
    "pencil" to listOf(Glyph("M17 3a2.85 2.85 0 1 1 4 4L7.5 20.5 2 22l1.5-5.5z"), Glyph("M15 5l4 4")),
    "help" to listOf(Glyph(circle(12f, 12f, 9f)), Glyph("M9.4 9.2a2.7 2.7 0 1 1 4.3 2.2c-.9.7-1.7 1.3-1.7 2.7"), Glyph("M12 17.4h.01")),
    "logout" to listOf(Glyph("M10 4H5a1 1 0 0 0-1 1v14a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-5"), Glyph("M15 3h6v6"), Glyph("M21 3l-10 10")),
    "trash" to listOf(Glyph("M4 7h16M9 7V4h6v3M6 7l1 14h10l1-14")),
    "back" to listOf(Glyph("M15 5l-7 7 7 7")),
    // Seta de voltar com haste (barra do topo dos detalhes, como na referência).
    "arrowBack" to listOf(Glyph("M20 12H4"), Glyph("M10 6l-6 6 6 6")),
    "ff" to listOf(Glyph("M3.5 6l8 6-8 6V6zM12 6l8 6-8 6V6z", true)),
    "play" to listOf(Glyph("M7 4.5v15a1 1 0 0 0 1.5.9l12-7.5a1 1 0 0 0 0-1.8l-12-7.5A1 1 0 0 0 7 4.5z", true)),
    "pause" to listOf(Glyph("M6 4h4.5v16H6z M13.5 4H18v16h-4.5z", true)),
    "plus" to listOf(Glyph("M12 5v14M5 12h14")),
    "minus" to listOf(Glyph("M5 12h14")),
    "check" to listOf(Glyph("M5 12.5l4.5 4.5L19 7")),
    // Baixado (igual à referência): quadrado de cantos arredondados com o check dentro.
    "downloaded" to listOf(
        Glyph("M6 4h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z"),
        Glyph("M8 12.2l2.9 2.9 5.4-5.6"),
    ),
    "share" to listOf(
        Glyph(circle(18f, 5f, 2.6f), true),
        Glyph(circle(6f, 12f, 2.6f), true),
        Glyph(circle(18f, 19f, 2.6f), true),
        Glyph("M8.3 10.8l7.4-4.3M8.3 13.2l7.4 4.3"),
    ),
    "copy" to listOf(
        Glyph("M9 9h10a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1V10a1 1 0 0 1 1-1z"),
        Glyph("M5 15H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h10a1 1 0 0 1 1 1v1"),
    ),
    "download" to listOf(Glyph("M12 3v12M7 10l5 5 5-5"), Glyph("M5 20h14")),
    // Downloads inteligentes: seta de baixar com uma estrela no canto.
    "dlsmart" to listOf(
        Glyph("M10 4v11M6 11l4 4 4-4"),
        Glyph("M4 20h12"),
        Glyph("M18.6 2.4l.7 1.9 1.9.7-1.9.7-.7 1.9-.7-1.9-1.9-.7 1.9-.7z", true),
    ),
    "chev" to listOf(Glyph("M6 9l6 6 6-6")),
    "close" to listOf(Glyph("M6 6l12 12M18 6L6 18")),
    "clock" to listOf(Glyph(circle(12f, 12f, 9f)), Glyph("M12 7v5l3 2")),
    "list" to listOf(Glyph("M8 6h13M8 12h13M8 18h13M3 6h.01M3 12h.01M3 18h.01")),
    "puzzle" to listOf(Glyph("M10 4a2 2 0 1 1 4 0v2h4v4h-2a2 2 0 1 0 0 4h2v6h-6v-2a2 2 0 1 0-4 0v2H4v-6h2a2 2 0 1 0 0-4H4V6h6z")),
    "cog" to listOf(
        Glyph("M19.4 13a7.5 7.5 0 0 0 0-2l2-1.5-2-3.4-2.3 1a7.5 7.5 0 0 0-1.7-1l-.4-2.5h-4l-.4 2.5a7.5 7.5 0 0 0-1.7 1l-2.3-1-2 3.4 2 1.5a7.5 7.5 0 0 0 0 2l-2 1.5 2 3.4 2.3-1a7.5 7.5 0 0 0 1.7 1l.4 2.5h4l.4-2.5a7.5 7.5 0 0 0 1.7-1l2.3 1 2-3.4z"),
        Glyph(circle(12f, 12f, 3f)),
    ),
    // Controle de videogame (Game ID do perfil).
    "gamepad" to listOf(
        Glyph("M7 8h10a5 5 0 0 1 4.8 6.4l-.8 2.6a2.6 2.6 0 0 1-4.5 1L14.8 16H9.2l-1.7 2a2.6 2.6 0 0 1-4.5-1l-.8-2.6A5 5 0 0 1 7 8z"),
        Glyph("M8 11v4M6 13h4"),
        Glyph(circle(15.6f, 12.6f, 0.9f), true),
        Glyph(circle(17.6f, 14.4f, 0.9f), true),
    ),
    // Escudo do controle parental.
    "shield" to listOf(
        Glyph("M12 3l7 3.8v5.4c0 4.2-2.8 7.6-7 9.3-4.2-1.7-7-5.1-7-9.3V6.8z"),
        Glyph("M12 8.5v4.2M12 15.7h.01"),
    ),
    // Idioma de exibição: ideograma + letra A.
    "translate" to listOf(
        Glyph("M3 5.5h9M7.5 3v2.5M4.2 9.8c2.6 0 5.8-2.4 5.8-4.3M4.5 5.8c1.4 2.8 4 5 6.3 5.6"),
        Glyph("M13.5 20l3.7-10 3.7 10"),
        Glyph("M14.8 16.4h4.8"),
    ),
    // Idiomas de áudio e legendas: balão de fala com quatro linhas.
    "audioSubs" to listOf(
        Glyph("M4 5h16a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1h-5l-2 2.5V16H4a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z"),
        Glyph("M7 9h4M13 9h4M7 12h4M13 12h4"),
    ),
    // Exibição das legendas: balão de fala com "A A".
    "subsDisplay" to listOf(
        Glyph("M4 5h16a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1h-5l-2 2.5V16H4a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z"),
        Glyph("M6.4 13.2l1.8-4 1.8 4M7 12.2h2.4"),
        Glyph("M12.8 13.2l2.2-5 2.2 5M13.6 11.6h2.8"),
    ),
    // Próximo episódio automático: tela com play e seta entrando no canto.
    "autoNext" to listOf(
        Glyph("M20 9v9a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2h8"),
        Glyph("M20 3l-4 4M16 3h4v4"),
        Glyph("M10 9l5 3-5 3z", true),
    ),
    // Prévias automáticas: setas em ciclo em volta do play.
    "autoPreview" to listOf(
        Glyph("M4.5 12a7.5 7.5 0 0 1 12.9-5.2"),
        Glyph("M19.5 12a7.5 7.5 0 0 1-12.9 5.2"),
        Glyph("M17.8 3.2v4.2h-4.2"),
        Glyph("M6.2 20.8v-4.2h4.2"),
        Glyph("M10.2 8.6l5.2 3.4-5.2 3.4z", true),
    ),
    "swap" to listOf(Glyph("M7 4L3 8l4 4M3 8h14M17 20l4-4-4-4M21 16H7")),
    "cloud" to listOf(Glyph("M7 18a4 4 0 0 1-.5-8A6 6 0 0 1 18 11a3.5 3.5 0 0 1-.5 7z")),
    "lock" to listOf(Glyph("M7 11h10a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-6a2 2 0 0 1 2-2z"), Glyph("M8 11V8a4 4 0 0 1 8 0v3")),
    "unlock" to listOf(Glyph("M7 11h10a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-6a2 2 0 0 1 2-2z"), Glyph("M8 11V8a4 4 0 0 1 7.5-2")),
    "sun" to listOf(Glyph(circle(12f, 12f, 4f)), Glyph("M12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.5 1.5M17.5 17.5L19 19M5 19l1.5-1.5M17.5 6.5L19 5")),
    "speed" to listOf(Glyph("M4 18a9 9 0 1 1 16 0"), Glyph("M12 14l4-5")),
    "eps" to listOf(Glyph("M5 8h12a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2z"), Glyph("M7 4h14v11")),
    "lang" to listOf(Glyph("M5 5h14a3 3 0 0 1 3 3v8a3 3 0 0 1-3 3H5a3 3 0 0 1-3-3V8a3 3 0 0 1 3-3z"), Glyph("M6 11h3M11 11h6M6 14.5h6")),
    "next" to listOf(Glyph("M6 5l9 7-9 7z"), Glyph("M19 5v14")),
    "replay" to listOf(Glyph("M4 12a8 8 0 1 0 3-6.2"), Glyph("M4 3v5h5")),
    // Repetir o trecho: seta circular com o play dentro (canto direito do editor de recorte).
    "replayPlay" to listOf(Glyph("M4.5 12a7.5 7.5 0 1 0 2.3-5.4"), Glyph("M4 3.5v5h5"), Glyph("M10.4 8.4l5.2 3.6-5.2 3.6z", true)),
    "forward" to listOf(Glyph("M20 12a8 8 0 1 1-3-6.2"), Glyph("M20 3v5h-5")),
    "external" to listOf(Glyph("M14 3h7v7M21 3l-9 9M19 14v6H4V5h6")),
    "thumb" to listOf(Glyph("M1 21h4V9H1v12zm22-11c0-1.1-.9-2-2-2h-6.31l.95-4.57.03-.32c0-.41-.17-.79-.44-1.06L14.17 1 7.59 7.59C7.22 7.95 7 8.45 7 9v10c0 1.1.9 2 2 2h9c.83 0 1.54-.5 1.84-1.22l3.02-7.05c.09-.23.14-.47.14-.73v-2z")),
    "heart" to listOf(Glyph("M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z")),
    "volume" to listOf(Glyph("M3 10v4h4l5 4V6L7 10z"), Glyph("M16 8.5a5 5 0 0 1 0 7M18.5 6a8.5 8.5 0 0 1 0 12")),
    "mute" to listOf(Glyph("M3 10v4h4l5 4V6L7 10z"), Glyph("M16 9l5 6M21 9l-5 6")),
    "info" to listOf(Glyph(circle(12f, 12f, 9f)), Glyph("M12 11v5M12 8h.01")),
    // Transmitir para a TV: tela com as ondas no canto.
    "cast" to listOf(
        Glyph("M2 8V6a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-8"),
        Glyph("M2 12a8 8 0 0 1 8 8"),
        Glyph("M2 16a4 4 0 0 1 4 4"),
        Glyph(circle(3f, 19f, 1.1f), true),
    ),
    // Sino de novidades.
    "bell" to listOf(
        Glyph("M6 16v-6a6 6 0 0 1 12 0v6l2 2H4z"),
        Glyph("M10 21a2 2 0 0 0 4 0"),
    ),
    // Três pontinhos (mais opções).
    "kebab" to listOf(
        Glyph(circle(12f, 5f, 1.4f), true),
        Glyph(circle(12f, 12f, 1.4f), true),
        Glyph(circle(12f, 19f, 1.4f), true),
    ),
    // Foguete das telas de atualização.
    "rocket" to listOf(
        Glyph("M12 2c3.4 2.2 5.4 5.6 5.4 9.9 0 1.6-.3 3.1-.9 4.5H7.5c-.6-1.4-.9-2.9-.9-4.5C6.6 7.6 8.6 4.2 12 2z"),
        Glyph(circle(12f, 9f, 1.7f)),
        Glyph("M8.6 16.4 6.2 20l3.2-1M15.4 16.4 17.8 20l-3.2-1"),
    ),
    // Tesoura de Recortar (ref. da barra do player): argolas à esquerda, lâminas abertas à direita.
    "scissors" to listOf(
        Glyph(circle(6f, 6f, 3f)),
        Glyph(circle(6f, 18f, 3f)),
        Glyph("M8.4 15.6L20 5"),
        Glyph("M8.4 8.4L20 19"),
    ),
    // Câmera do Instagram (contorno arredondado, lente e flash).
    "insta" to listOf(
        Glyph("M7.5 3.5h9a4 4 0 0 1 4 4v9a4 4 0 0 1-4 4h-9a4 4 0 0 1-4-4v-9a4 4 0 0 1 4-4z"),
        Glyph(circle(12f, 12f, 3.6f)),
        Glyph(circle(16.8f, 7.2f, 1f), true),
    ),
    // Três pontinhos na horizontal (Mais opções do compartilhamento).
    "moreH" to listOf(
        Glyph(circle(5f, 12f, 1.6f), true),
        Glyph(circle(12f, 12f, 1.6f), true),
        Glyph(circle(19f, 12f, 1.6f), true),
    ),
    // Copiar link: dois quadradinhos sobrepostos com o check no da frente.
    "copyCheck" to listOf(
        Glyph("M10 3.5h8A2 2 0 0 1 20 5.5v8a2 2 0 0 1-2 2h-8"),
        Glyph("M5.5 9.5h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-8a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2z"),
        Glyph("M7.2 15.4l2.1 2.1 4-4.2"),
    ),
    // Acessibilidade (pessoa estilizada).
    "access" to listOf(Glyph("M12 2c1.1 0 2 .9 2 2s-.9 2-2 2-2-.9-2-2 .9-2 2-2zm9 7h-6v13h-2v-6h-2v6H9V9H3V7h18v2z", true)),
    // Marca do GitHub (botão "Ver Atualização no GitHub").
    "github" to listOf(
        Glyph(
            "M12 2C6.48 2 2 6.58 2 12.26c0 4.54 2.87 8.4 6.84 9.76.5.1.68-.22.68-.49 0-.24-.01-.87-.01-1.71-2.78.62-3.37-1.37-3.37-1.37-.45-1.18-1.11-1.5-1.11-1.5-.91-.63.07-.62.07-.62 1 .07 1.53 1.06 1.53 1.06.89 1.56 2.34 1.11 2.91.85.09-.66.35-1.11.63-1.37-2.22-.26-4.56-1.14-4.56-5.07 0-1.12.39-2.03 1.03-2.75-.1-.26-.45-1.3.1-2.71 0 0 .84-.27 2.75 1.05A9.4 9.4 0 0 1 12 6.83c.85 0 1.71.12 2.51.35 1.91-1.32 2.75-1.05 2.75-1.05.55 1.41.2 2.45.1 2.71.64.72 1.03 1.63 1.03 2.75 0 3.94-2.34 4.81-4.57 5.06.36.32.68.94.68 1.9 0 1.37-.01 2.47-.01 2.81 0 .27.18.6.69.49A10.27 10.27 0 0 0 22 12.26C22 6.58 17.52 2 12 2z",
            true,
        ),
    ),
)

@Composable
fun LIcon(
    name: String,
    tint: Color,
    size: Dp = 24.dp,
    stroke: Float = 2f,
    modifier: Modifier = Modifier,
    rotate: Float = 0f,
    solid: Boolean = false,
) {
    val glyphs = GLYPHS[name] ?: return
    val paths = remember(name) { glyphs.map { g -> PathParser().parsePathString(g.d).toPath() to g.filled } }
    Canvas(modifier.size(size)) {
        val k = this.size.width / 24f
        withTransform({ scale(k, k, pivot = Offset.Zero); rotate(rotate, pivot = Offset(12f, 12f)) }) {
            paths.forEach { (p: Path, filled) ->
                if (filled || solid) drawPath(p, tint, style = Fill)
                else drawPath(p, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
