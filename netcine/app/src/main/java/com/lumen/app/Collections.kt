package com.lumen.app

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Coleção/franquia real de um título, usando os dados abertos do Wikidata:
 * P8345 (franquia) e P179 (série de obras, ex.: trilogias). Assim "Breaking Bad"
 * traz "Better Call Saul" e "El Camino", mas não títulos que só têm nome parecido.
 */
object Collections {
    private data class Rel(val imdb: String, val type: String)

    private const val FAIL_TTL_MS = 5 * 60_000L
    private const val MAX_FAILED = 128

    private val cache = ConcurrentHashMap<String, List<Rel>>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val inFlight = SingleFlight<String, List<Pair<String, String>>>()

    private val SERIES_CLASSES = setOf(
        "Q5398426", // série de televisão
        "Q1259759", // minissérie
        "Q15416", // programa de televisão
        "Q117467246", // série de televisão de animação
    )
    private val MOVIE_CLASSES = setOf(
        "Q11424", // filme
        "Q506240", // telefilme
        "Q24862", // curta-metragem
        "Q93204", // filme documental
        "Q17517379", // curta-metragem de animação
        "Q202866", // filme de animação
    )

    private fun typeOf(kinds: Set<String>): String? = when {
        kinds.any { it in MOVIE_CLASSES } && kinds.none { it in SERIES_CLASSES } -> "movie"
        kinds.any { it in SERIES_CLASSES } && kinds.none { it in MOVIE_CLASSES } -> "series"
        kinds.any { it in SERIES_CLASSES } -> "series"
        kinds.any { it in MOVIE_CLASSES } -> "movie"
        else -> null
    }

    /** Outras obras da mesma franquia/série (sem o próprio título), pela ordem do banco. */
    suspend fun related(imdbId: String): List<Pair<String, String>> {
        val seed = imdbId.trim()
        if (seed.isEmpty()) return emptyList()
        cache[seed]?.let { return it.map { r -> r.imdb to r.type } }
        if (recentlyFailed(seed)) return emptyList()
        return inFlight.run(seed) {
            cache[seed]?.let { return@run it.map { r -> r.imdb to r.type } }
            if (recentlyFailed(seed)) return@run emptyList()
            val query = """
                SELECT DISTINCT ?imdb ?kind WHERE {
                  VALUES ?seed { "$seed" }
                  ?work wdt:P345 ?seed .
                  {
                    ?work wdt:P8345 ?grp . ?item wdt:P8345 ?grp .
                  } UNION {
                    ?work wdt:P179 ?grp . ?item wdt:P179 ?grp .
                  }
                  ?item wdt:P345 ?imdb ; wdt:P31 ?kind .
                  FILTER(?imdb != ?seed)
                } LIMIT 60
            """.trimIndent()
            val url = "https://query.wikidata.org/sparql?format=json&query=" + Uri.encode(query)
            val body = withTimeoutOrNull(7_000) {
                try {
                    Http.get(url, retries = 1)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
            if (body.isNullOrBlank()) {
                markFailed(seed)
                return@run emptyList()
            }
            val kinds = LinkedHashMap<String, MutableSet<String>>()
            runCatching {
                val arr = JSONObject(body).optJSONObject("results")?.optJSONArray("bindings") ?: return@runCatching
                for (i in 0 until arr.length()) {
                    val b = arr.optJSONObject(i) ?: continue
                    val imdb = b.optJSONObject("imdb")?.optString("value")?.trim().orEmpty()
                    val kind = b.optJSONObject("kind")?.optString("value").orEmpty().substringAfterLast('/')
                    if (imdb.isEmpty() || kind.isEmpty() || imdb == seed) continue
                    kinds.getOrPut(imdb) { LinkedHashSet() } += kind
                }
            }
            val out = kinds.mapNotNull { (imdb, ks) -> typeOf(ks)?.let { Rel(imdb, it) } }
            cache[seed] = out
            out.map { r -> r.imdb to r.type }
        }.getOrDefault(emptyList())
    }

    private fun recentlyFailed(seed: String): Boolean {
        val t = failedAt[seed] ?: return false
        if (System.currentTimeMillis() - t < FAIL_TTL_MS) return true
        failedAt.remove(seed, t)
        return false
    }

    private fun markFailed(seed: String) {
        val now = System.currentTimeMillis()
        failedAt[seed] = now
        if (failedAt.size > MAX_FAILED) {
            failedAt.forEach { (k, t) -> if (now - t >= FAIL_TTL_MS) failedAt.remove(k, t) }
        }
    }

    /** Monta os cartões da coleção: busca cada obra relacionada pelo id no catálogo do Cinemeta. */
    suspend fun load(m: Meta, addons: List<Addon>, repo: Repository): List<Meta> {
        val imdb = Artwork.imdbId(m.id) ?: return fallbackByName(m, addons, repo)
        val rel = related(imdb)
        if (rel.isEmpty()) return fallbackByName(m, addons, repo)
        val sameType = rel.filter { it.second == m.type }
        val others = rel.filter { it.second != m.type && it.second == "movie" }
        val ordered = (sameType + others).distinctBy { it.first }.take(10)
        val metas = coroutineScope {
            ordered.map { (id, type) ->
                async {
                    runCatching { AddonApi.cinemetaMeta(type, id) }.getOrNull()
                }
            }.awaitAll()
        }
        val found = dedupeMetas(metas.filterNotNull().filter { it.id != m.id && !sameTitle(it, m) })
        if (found.isNotEmpty()) return found
        return fallbackByName(m, addons, repo)
    }

    /** Reserva quando o Wikidata não conhece a franquia: só nomes que começam pelo nome base. */
    private suspend fun fallbackByName(m: Meta, addons: List<Addon>, repo: Repository): List<Meta> {
        val base = m.name.substringBefore(":").replace(Regex("\\s+(\\d+|[IVX]+)$"), "").trim()
        if (base.length < 3) return emptyList()
        val n = norm(base)
        val out = dedupeMetas(
            runCatching { repo.search(addons, base) }.getOrDefault(emptyList())
                .filter { it.id != m.id && it.type == m.type && !sameTitle(it, m) },
        ).filter { c ->
            val cn = norm(c.name)
            cn == n || cn.startsWith("$n ") || cn.startsWith("$n:")
        }
        return out
    }

    private fun norm(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
}
