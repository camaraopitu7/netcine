package com.lumen.app

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Busca inteligente: ignora acentos e maiúsculas, aceita erros de digitação, dá mais peso ao
 * nome exato e ao começo do nome, e usa nota do título e gosto da pessoa para desempatar.
 */
object SearchRank {
    private val MARKS = Regex("\\p{M}+")
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    /** Texto sem acento, minúsculo, só letras e números separados por um espaço. */
    fun norm(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(MARKS, "")
            .replace(NON_ALNUM, " ")
            .trim()

    fun tokens(q: String): List<String> = norm(q).split(' ').filter { it.isNotEmpty() }

    // Números por extenso (português/inglês/ordinais) e romanos viram algarismos, para
    // "Parte Dois", "Part Two" e "Parte 2" combinarem com o mesmo título.
    private val CLIP_NUMBERS = mapOf(
        "um" to "1", "uma" to "1", "dois" to "2", "duas" to "2", "tres" to "3",
        "quatro" to "4", "cinco" to "5", "seis" to "6", "sete" to "7", "oito" to "8",
        "nove" to "9", "dez" to "10",
        "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
        "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
        "primeiro" to "1", "primeira" to "1", "segundo" to "2", "segunda" to "2",
        "terceiro" to "3", "terceira" to "3",
        "i" to "1", "ii" to "2", "iii" to "3", "iv" to "4", "v" to "5",
        "vi" to "6", "vii" to "7", "viii" to "8", "ix" to "9", "x" to "10",
    )

    /** Tokens para comparar títulos de trailer/clipe, já com os números padronizados. */
    fun clipTokens(s: String): List<String> = tokens(s).map { CLIP_NUMBERS[it] ?: it }

    /** Distância de edição limitada: devolve max+1 se passar do limite. */
    private fun lev(a: String, b: String, max: Int): Int {
        if (abs(a.length - b.length) > max) return max + 1
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                val c = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + c)
                if (cur[j] < rowMin) rowMin = cur[j]
            }
            if (rowMin > max) return max + 1
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    private fun allowed(len: Int) = if (len >= 7) 2 else if (len >= 4) 1 else 0

    /** Quanto a palavra digitada combina com alguma palavra do nome (0 a 1). */
    private fun tokenScore(qt: String, nameTokens: List<String>): Double {
        var best = 0.0
        for (nt in nameTokens) {
            val s = when {
                nt == qt -> 1.0
                qt.length >= 2 && nt.startsWith(qt) -> 0.9
                nt.length >= 3 && qt.startsWith(nt) -> 0.6
                else -> {
                    val d = lev(qt, nt, allowed(qt.length))
                    if (d <= allowed(qt.length) && qt.length >= 4) 0.78 - 0.15 * d else 0.0
                }
            }
            if (s > best) best = s
            if (best == 1.0) break
        }
        return best
    }

    /** Pontuação de relevância do título para o texto digitado. 0 = não combina. */
    fun score(m: Meta, query: String): Double {
        val qn = norm(query)
        if (qn.isEmpty()) return 0.0
        return score(m, qn, qn.split(' '))
    }

    private fun score(m: Meta, qn: String, qts: List<String>): Double {
        val n = norm(m.name)
        if (n.isEmpty()) return 0.0
        var base: Double
        if (n == qn) {
            base = 100.0
        } else if (n.startsWith(qn)) {
            base = 85.0
        } else {
            val nts = n.split(' ')
            val cov = qts.map { tokenScore(it, nts) }.average()
            base = if (cov >= 0.55) 30.0 + 45.0 * cov else 0.0
            if (n.contains(qn)) base = maxOf(base, 62.0)
            if (base == 0.0) return 0.0
        }
        base -= min(15.0, abs(n.length - qn.length) * 0.3)
        base += (m.rating?.toDoubleOrNull() ?: 5.0) * 0.6
        return base
    }

    /** Ordena por relevância; se nada combinar, devolve a lista como veio. */
    fun rank(list: List<Meta>, query: String, u: UserData? = null, limit: Int = 80): List<Meta> {
        val qn = norm(query)
        if (qn.isEmpty()) return list
        val qts = qn.split(' ')
        val aff = if (u != null) Recs.affinity(u) else emptyMap()
        val scored = list.distinctBy { it.id }.mapIndexed { i, m ->
            var s = score(m, qn, qts)
            if (s > 0) {
                if (aff.isNotEmpty() && m.genres.isNotEmpty()) {
                    s += (m.genres.sumOf { aff[it] ?: 0.0 } / sqrt(m.genres.size.toDouble())).coerceIn(-1.0, 1.0) * 4.0
                }
                if (u != null && u.ratings[m.id] == -1) s -= 6.0
                s -= i * 0.01 // desempate: a ordem original do add-on
            }
            m to s
        }.filter { it.second > 0 }
        if (scored.isEmpty()) return list.take(limit)
        return scored.sortedByDescending { it.second }.map { it.first }.take(limit)
    }

    /** Resultados instantâneos, só com o que o app já carregou (sem rede). */
    fun local(pool: List<Meta>, query: String): List<Meta> {
        val qn = norm(query)
        if (qn.length < 2) return emptyList()
        val qts = qn.split(' ')
        return pool.distinctBy { it.id }.map { it to score(it, qn, qts) }
            .filter { it.second >= 40.0 }
            .sortedByDescending { it.second }
            .map { it.first }
            .take(30)
    }

    /** Tenta consertar erros de digitação usando as palavras que o app já viu. */
    fun correct(query: String, vocab: Set<String>): String? {
        val ts = tokens(query)
        if (ts.isEmpty() || vocab.isEmpty()) return null
        var changed = false
        val fixed = ts.map { t ->
            if (t.length < 4 || t in vocab) return@map t
            var best: String? = null
            var bestD = allowed(t.length) + 1
            for (v in vocab) {
                if (v[0] != t[0] || abs(v.length - t.length) > 2) continue
                val d = lev(t, v, bestD - 1)
                if (d < bestD) { bestD = d; best = v }
            }
            if (best != null) { changed = true; best } else t
        }
        return if (changed) fixed.joinToString(" ") else null
    }
}
