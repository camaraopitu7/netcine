package com.lumen.app

import java.text.Normalizer

/**
 * Mantém fora da experiência os títulos que na verdade são jogos (ex.: "La Casa de Papel: O Jogo"),
 * mesmo quando algum add-on os devolve como se fossem filme ou série.
 * A regra é conservadora: só bloqueia o jogo preso ao nome de uma obra/franquia ou edições de jogo,
 * para não tirar filmes e séries legítimos que tenham "jogo" ou "game" no nome.
 */
object ContentFilter {
    private val knownGames = setOf("tt26340796")

    private val marks = Regex("\\p{M}+")

    private fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(marks, "")

    /** "La Casa de Papel: O Jogo", "Franquia - The Game", "Título: Jogo Oficial"... */
    private val gameSuffix = Regex(
        "(:|\\s[-–—]\\s)\\s*(o\\s+jogo(\\s+oficial)?|jogo\\s+oficial|the\\s+game(\\s+official)?|the\\s+video\\s?game|o\\s+game)\\s*$",
    )

    /** Edições que só existem em jogo. */
    private val gameEdition = Regex(
        "\\b(game\\s+of\\s+the\\s+year\\s+edition|video\\s?game|jogo\\s+eletronico|jogo\\s+oficial)\\b",
    )

    fun isGame(id: String, name: String): Boolean {
        if (id.trim().lowercase() in knownGames) return true
        val n = norm(name)
        return gameSuffix.containsMatchIn(n) || gameEdition.containsMatchIn(n)
    }
}
