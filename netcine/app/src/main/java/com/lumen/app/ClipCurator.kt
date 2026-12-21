package com.lumen.app

import java.util.Calendar

/**
 * Curadoria do feed de clipes: dá destaque a títulos famosos e lançamentos
 * (ex.: Vingadores: Doutor Destino, Homem-Aranha, universo La Casa de Papel)
 * e a sugestões parecidas com o que a pessoa está assistindo agora — não com
 * o que ela já terminou. O feed em si não inclui o que já foi assistido.
 */
object ClipCurator {
    // Franquias e títulos de grande apelo popular (nomes normalizados, em pt e en).
    private val hot = listOf(
        "vingadores doutor destino", "doutor destino", "avengers doomsday", "doomsday",
        "homem aranha", "spider man", "aranha verso", "spider verse",
        "la casa de papel", "casa de papel", "berlim",
        "deadpool", "wolverine", "duna", "dune", "avatar", "batman", "superman",
        "velozes e furiosos", "fast furious", "missao impossivel", "mission impossible",
        "jurassic", "matrix", "senhor dos aneis", "lord of the rings", "aneis de poder",
        "rings of power", "star wars", "round 6", "squid game", "stranger things",
        "wandinha", "wednesday", "the last of us", "house of the dragon", "casa do dragao",
        "one piece", "gladiador", "gladiator", "sonic", "super mario", "barbie",
        "oppenheimer", "interestelar", "interstellar", "top gun", "piratas do caribe",
        "transformers", "pantera negra", "black panther", "capitao america",
        "guardioes da galaxia", "thor", "hulk", "flash", "aquaman", "mulher maravilha",
        "wonder woman", "john wick", "resident evil", "godzilla", "kong", "mortal kombat",
        "street fighter", "arcane", "herois", "the boys", "cobraland", "cobrakai",
        "dark", "round", "la casa", "elite", "elita",
    )

    // Franquias amplas: qualquer obra do universo ganha um empurrão.
    private val universes = listOf(
        "vingadores", "avengers", "marvel", "homem de ferro", "iron man", "spider",
        "aranha", "casa de papel", "dc comics", "liga da justica", "justice league",
        "harry potter", "monstros sa", "toy story", "frozen", "shrek", "kung fu panda",
        "como treinar seu dragao", "how to train your dragon", "divertida mente",
        "inside out", "moana", "encanto", "o poderoso chefao", "godfather",
        "missao impossivel", "velozes", "jurassic", "star wars", "senhor dos aneis",
        "hobbit", "matrix", "duna", "avatar", "planeta dos macacos", "alien",
        "predador", "predator", "exterminador", "terminator", "robo cop", "ghostbusters",
        "caça fantasmas", "os incriveis", "incredibles", "liga da justica",
    )

    private fun norm(s: String): String = SearchRank.norm(s)

    /** Títulos que a pessoa está assistindo agora (em andamento), dos mais recentes aos mais antigos. */
    fun currentlyWatching(u: UserData): List<Meta> =
        dedupeMetas(
            u.history.values
                .filter { !it.done && it.dur > 0 && it.pos > 15_000 && it.pos < it.dur * 0.97 }
                .sortedByDescending { it.t }
                .distinctBy { it.canonicalStateKey() }
                .map { it.toMeta() },
        ).take(4)

    private fun overlap(a: Meta, b: Meta): Double {
        if (a.genres.isEmpty() || b.genres.isEmpty()) return if (a.type == b.type) 0.12 else 0.0
        val inter = a.genres.count { it in b.genres }.toDouble()
        val uni = a.genres.size + b.genres.size - inter
        return inter / uni + (if (a.type == b.type) 0.15 else 0.0)
    }

    private fun hits(t: String, phrase: String): Boolean {
        // Frases curtas precisam bater como palavra inteira para "dark" não casar com "darkness".
        val p = norm(phrase)
        return if (p.length <= 4) Regex("\\b${Regex.escape(p)}\\b").containsMatchIn(t) else t.contains(p)
    }

    /**
     * Ordena os candidatos (já sem os títulos vistos) para o feed de clipes.
     * [ranked] vem do Recs.rank, com o gosto da pessoa e o que ela está assistindo.
     */
    fun pick(ranked: List<Meta>, u: UserData, now: Long = System.currentTimeMillis(), limit: Int = 36): List<Meta> {
        if (ranked.isEmpty()) return emptyList()
        val watching = currentlyWatching(u)
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        val year = cal.get(Calendar.YEAR)
        val pool = dedupeMetas(ranked.take(160))
        val n = pool.size.coerceAtLeast(1)
        val scored = pool.mapIndexed { idx, m ->
            val t = norm(m.name)
            var s = 1.4 * (1.0 - idx.toDouble() / n)
            // Famosos e franquias conhecidas.
            s += if (hot.any { hits(t, it) }) 3.4 else 0.0
            s += if (universes.any { hits(t, it) }) 1.5 else 0.0
            // Lançamentos e bem avaliados.
            val y = m.releaseInfo?.take(4)?.toIntOrNull() ?: t.takeIf { it.length == 4 }?.toIntOrNull()
            if (y != null) {
                s += when {
                    y >= year -> 1.3
                    y == year - 1 -> 0.9
                    y == year - 2 -> 0.45
                    else -> 0.0
                }
            }
            val rating = m.rating?.toDoubleOrNull()
            if (rating != null) {
                if (rating >= 8.2) s += 0.7 else if (rating >= 7.5) s += 0.4
            }
            // Parecido com o que está assistindo agora.
            if (watching.isNotEmpty()) {
                s += 2.4 * watching.maxOf { overlap(m, it) }
            }
            m to s
        }.sortedByDescending { it.second }
        val out = ArrayList<Meta>()
        for ((m, _) in scored) {
            if (out.size >= limit) break
            out += m
        }
        return out
    }
}
