package com.lumen.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Créditos verificados de séries: criadores (apenas a função "Creator" da
 * equipe na TVmaze) e, de reserva, o elenco principal. Não usa writer/director
 * de add-on como se fossem criadores — em séries esses campos costumam listar
 * diretores de episódio ou roteiristas convidados, não quem criou a obra.
 */
object SeriesCredits {
    data class Info(
        val creators: List<String> = emptyList(),
        val cast: List<String> = emptyList(),
    )

    private val cache = ConcurrentHashMap<String, Info>()
    private val misses = ConcurrentHashMap<String, Long>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Info?>>()

    // Falhas temporárias (rede/TVmaze fora) não podem marcar o título como sem
    // criadores para sempre; depois desse intervalo tenta de novo.
    private const val MISS_TTL_MS = 10 * 60 * 1000L

    suspend fun fetch(imdbId: String): Info? {
        val key = imdbId.trim().lowercase()
        if (key.isEmpty()) return null
        cache[key]?.let { return it }
        val missAt = misses[key]
        if (missAt != null && System.currentTimeMillis() - missAt < MISS_TTL_MS) return null
        val mine = CompletableDeferred<Info?>()
        val prev = inFlight.putIfAbsent(key, mine)
        if (prev != null) return prev.await()
        try {
            val info = load(key)
            if (info != null) {
                cache[key] = info
                misses.remove(key)
            } else {
                misses[key] = System.currentTimeMillis()
            }
            mine.complete(info)
            return info
        } catch (e: CancellationException) {
            mine.complete(null)
            throw e
        } catch (_: Throwable) {
            mine.complete(null)
            return null
        } finally {
            inFlight.remove(key, mine)
        }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    private suspend fun load(imdbId: String): Info? = withContext(Dispatchers.IO) {
        val show = attempt {
            JSONObject(Http.get("https://api.tvmaze.com/lookup/shows?imdb=$imdbId", retries = 1))
        } ?: return@withContext null
        val showId = show.optInt("id", 0)
        if (showId <= 0) return@withContext null
        coroutineScope {
            val crewD = async {
                attempt { JSONArray(Http.get("https://api.tvmaze.com/shows/$showId/crew", retries = 1)) }
            }
            val castD = async {
                attempt { JSONArray(Http.get("https://api.tvmaze.com/shows/$showId/cast", retries = 1)) }
            }
            val crew = crewD.await()
            val castArr = castD.await()
            val creators = ArrayList<String>()
            if (crew != null) for (i in 0 until crew.length()) {
                val c = crew.optJSONObject(i) ?: continue
                if (!c.optString("type").contains("creator", ignoreCase = true)) continue
                val name = c.optJSONObject("person")?.optString("name").orEmpty().trim()
                if (name.isNotEmpty() && name !in creators) creators += name
            }
            val cast = ArrayList<String>()
            if (castArr != null) for (i in 0 until castArr.length()) {
                val p = castArr.optJSONObject(i)?.optJSONObject("person") ?: continue
                val name = p.optString("name").orEmpty().trim()
                if (name.isNotEmpty() && name !in cast) cast += name
            }
            Info(creators.take(4), cast.take(12))
        }
    }
}
