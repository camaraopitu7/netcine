package com.lumen.app

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Busca inteligente: ignora acentos e maiúsculas, aceita erros de digitação, dá mais peso ao
 * nome exato e ao começo do nome, e usa nota do título e gosto da pessoa para desempatar.
 */
object SearchRank {
    // Normalização é o caminho mais quente do app (títulos, variantes, dedupe e
    // busca). O antigo Normalizer + duas regex ICU travava a thread principal;
    // agora é um laço simples com cache limitado para textos repetidos.
    private val normCache = object : LinkedHashMap<String, String>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 8192
    }

    /** Texto sem acento, minúsculo, só letras e números separados por um espaço. */
    fun norm(s: String): String {
        if (s.isEmpty()) return ""
        if (s.length > 240) return computeNorm(s)
        synchronized(normCache) { normCache[s]?.let { return it } }
        val out = computeNorm(s)
        synchronized(normCache) { normCache[s] = out }
        return out
    }

    private fun computeNorm(s: String): String {
        var ascii = true
        for (i in s.indices) {
            if (s[i].code >= 128) { ascii = false; break }
        }
        val raw = s.lowercase(java.util.Locale.ROOT)
        val lowered = if (ascii) raw else java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD)
        val out = StringBuilder(lowered.length)
        var pendingSpace = false
        var i = 0
        while (i < lowered.length) {
            val cp = lowered.codePointAt(i)
            i += Character.charCount(cp)
            val type = Character.getType(cp)
            if (type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt()
            ) continue
            val keep = cp < 128 && ((cp >= 'a'.code && cp <= 'z'.code) || (cp >= '0'.code && cp <= '9'.code))
            if (keep) {
                if (pendingSpace && out.isNotEmpty()) out.append(' ')
                pendingSpace = false
                out.append(cp.toChar())
            } else {
                pendingSpace = true
            }
        }
        return out.toString()
    }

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

    private data class TitleMatch(val tier: Int, val relevance: Double)

    private data class Scored(
        val m: Meta,
        val tier: Int,
        val rel: Double,
        val tie: Double,
        val pop: Double,
    )

    /**
     * Classifica o quanto o título combina com a busca, em faixas que não se invertem:
     * 0 nome exato, 1 começa pelo texto, 2 contém o texto, 3 palavras fortes,
     * 4 algumas palavras, 5 apenas semelhante (palavra parcial/parecida).
     */
    private fun matchName(n: String, qn: String, qts: List<String>): TitleMatch? {
        if (n.isEmpty()) return null
        if (n == qn) return TitleMatch(0, 100.0)
        if (n.startsWith(qn)) return TitleMatch(1, 88.0 - min(8.0, abs(n.length - qn.length) * 0.2))
        if (n.contains(qn)) return TitleMatch(2, 76.0 - min(8.0, abs(n.length - qn.length) * 0.2))
        val nts = n.split(' ')
        val per = qts.map { tokenScore(it, nts) }
        val cov = per.average()
        val hits = per.count { it > 0.0 }
        val bestTok = per.maxOrNull() ?: 0.0
        return when {
            cov >= 0.55 -> TitleMatch(3, 40.0 + 26.0 * cov)
            hits >= 2 -> TitleMatch(4, 26.0 + 18.0 * cov)
            hits >= 1 -> TitleMatch(5, 10.0 + 18.0 * bestTok)
            else -> null
        }
    }

    private fun matchOf(m: Meta, qn: String, qts: List<String>): TitleMatch? {
        val raw = matchName(norm(m.name), qn, qts)
        // Títulos oficiais em pt-BR também participam da busca sem mudar a identidade canônica.
        val local = runCatching { TitleLocalizer.localizeName(m.name, m.id, m.releaseInfo, m.genres) }
            .getOrDefault(m.name)
        if (local == m.name) return raw
        val loc = matchName(norm(local), qn, qts)
        if (raw == null) return loc
        if (loc == null) return raw
        return if (loc.tier < raw.tier || (loc.tier == raw.tier && loc.relevance > raw.relevance)) loc else raw
    }

    /** Pontuação de relevância do título para o texto digitado. 0 = não combina. */
    fun score(m: Meta, query: String): Double {
        val qn = norm(query)
        if (qn.isEmpty()) return 0.0
        return matchOf(m, qn, qn.split(' '))?.relevance ?: 0.0
    }

    /**
     * Popularidade (quantidade de votos IMDb/TMDB) pesa de forma forte nos nomes
     * que realmente combinam com a busca: um filme popular pode passar à frente de
     * um homônimo exato pouco conhecido (ex.: "O Espetacular Homem-Aranha" 2012/2014
     * na frente da série animada de 2008), sem nunca deixar um resultado de nome
     * fraco subir na frente dos bons.
     */
    private fun popularityBoost(votes: Long): Double =
        if (votes <= 0L) 0.0 else min(110.0, ln(1.0 + votes.toDouble()) * 7.5)

    /**
     * Homônimo exato sem nenhum dado próprio (sem votos e sem nota) ao lado de uma
     * obra popular do mesmo nome e tipo costuma ser ficha duplicada/errada de
     * catálogo (ex.: "O Espetacular Homem-Aranha" 2025 sem nota nem votos ao lado
     * do filme de 2012). Não funde as obras: só tira a ficha fraca da lista. Obras
     * com nota/votos continuam separadas normalmente.
     */
    internal fun suppressUnbackedHomonyms(list: List<Meta>): List<Meta> {
        if (list.size <= 1) return list
        val keyed = list.map { it to (canonicalTitleName(it) to metaTypeKey(it)) }
        val bestVotes = HashMap<Pair<String, String>, Long>()
        for ((m, key) in keyed) {
            if (m.votes > 0L) {
                val old = bestVotes[key] ?: 0L
                if (m.votes > old) bestVotes[key] = m.votes
            }
        }
        val out = ArrayList<Meta>(list.size)
        for ((m, key) in keyed) {
            val unbacked = m.votes <= 0L && m.rating.isNullOrBlank()
            if (unbacked && (bestVotes[key] ?: 0L) >= 500L) continue
            out += m
        }
        return out
    }

    /**
     * Ordena pelo quão perto o título está do texto digitado. Nome exato vem
     * sempre antes de "começa com", que vem antes de "contém"; dentro de cada
     * faixa, votos/popularidade somam à relevância e nota, gosto e ordem
     * original desempatam. Títulos apenas semelhantes entram depois dos melhores,
     * sem nunca passar na frente deles.
     */
    fun rank(
        list: List<Meta>,
        query: String,
        u: UserData? = null,
        limit: Int = 80,
        alreadyUnique: Boolean = false,
    ): List<Meta> {
        val pool = if (alreadyUnique) list else dedupeMetas(list)
        val qn = norm(query)
        if (qn.isEmpty()) return pool.take(limit)
        val qts = qn.split(' ')
        val aff = if (u != null) Recs.affinity(u) else emptyMap()
        val scored = pool.mapIndexedNotNull { i, m ->
            val mt = matchOf(m, qn, qts) ?: return@mapIndexedNotNull null
            val rating = m.rating?.toDoubleOrNull() ?: 5.0
            var tie = rating * 0.45
            if (aff.isNotEmpty() && m.genres.isNotEmpty()) {
                tie += (m.genres.sumOf { aff[it] ?: 0.0 } / sqrt(m.genres.size.toDouble())).coerceIn(-1.0, 1.0) * 2.0
            }
            if (u != null && u.ratingFor(m) == -1) tie -= 1.5
            tie -= i * 0.0005
            Scored(m, mt.tier, mt.relevance, tie, popularityBoost(m.votes))
        }
        if (scored.isEmpty()) return pool.take(limit)
        val strong = scored.filter { it.tier <= 2 }.sortedWith(
            compareBy<Scored> { it.tier }
                .thenByDescending { it.rel + it.pop + it.tie * 0.6 }
                .thenByDescending { it.rel }
                .thenByDescending { it.tie },
        )
        val weak = scored.filter { it.tier > 2 }.sortedWith(
            compareBy<Scored> { it.tier }
                .thenByDescending { it.rel }
                .thenByDescending { it.tie },
        )
        return suppressUnbackedHomonyms((strong + weak).map { it.m }).take(limit)
    }

    /** Resultados instantâneos, só com o que o app já carregou (sem rede). */
    fun local(pool: List<Meta>, query: String, alreadyUnique: Boolean = false): List<Meta> {
        val qn = norm(query)
        if (qn.length < 2) return emptyList()
        val unique = if (alreadyUnique) pool else dedupeMetas(pool)
        return rank(unique, query, null, unique.size, alreadyUnique = true)
            .filter { score(it, query) >= 40.0 }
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
