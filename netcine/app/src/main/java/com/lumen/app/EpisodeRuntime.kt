package com.lumen.app

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Duração real de cada episódio, em minutos, consultada uma vez por série e
 * guardada em memória e no aparelho. O catálogo do add-on quase nunca manda a
 * duração do episódio (só a duração média da série), então aqui buscamos no
 * catálogo do IMDb pelo id IMDb e, se ele falhar, na TVMaze.
 */
object EpisodeRuntime {
    private val mem = ConcurrentHashMap<String, Map<Int, Int>>()
    private val inFlight = SingleFlight<String, Map<Int, Int>>()

    fun key(season: Int, episode: Int): Int = (season shl 12) or (episode and 0xfff)

    /** 47 -> "47m"; 65 -> "1h 5m"; 120 -> "2h". */
    fun format(minutes: Int?): String? {
        if (minutes == null || minutes <= 0) return null
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }

    fun memory(imdbId: String): Map<Int, Int>? = mem[imdbId]

    private fun file(ctx: Context, imdbId: String): File =
        File(ctx.filesDir, "eprt_" + Integer.toHexString(imdbId.hashCode()) + ".json")

    private fun readDisk(ctx: Context, imdbId: String): Map<Int, Int> = runCatching {
        val f = file(ctx, imdbId)
        if (!f.exists() || f.length() > 600_000L) return@runCatching emptyMap()
        val o = JSONObject(f.readText())
        val out = HashMap<Int, Int>()
        o.keys().forEach { k ->
            val n = k.toIntOrNull()
            val v = o.optInt(k, 0)
            if (n != null && v > 0) out[n] = v
        }
        out
    }.getOrDefault(emptyMap())

    private fun saveDisk(ctx: Context, imdbId: String, data: Map<Int, Int>) {
        runCatching {
            val o = JSONObject()
            data.forEach { (k, v) -> o.put(k.toString(), v) }
            val f = file(ctx, imdbId)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(o.toString())
                tmp.delete()
            }
        }
    }

    suspend fun load(ctx: Context, imdbId: String): Map<Int, Int> {
        mem[imdbId]?.let { return it }
        val appCtx = ctx.applicationContext ?: ctx
        return inFlight.run(imdbId) {
            withContext(Dispatchers.IO) { loadNow(appCtx, imdbId) }
        }.getOrDefault(emptyMap())
    }

    private suspend fun loadNow(ctx: Context, imdbId: String): Map<Int, Int> {
        mem[imdbId]?.let { return it }
        val local = readDisk(ctx, imdbId)
        if (local.isNotEmpty()) {
            mem[imdbId] = local
            return local
        }
        // O catálogo do IMDb traz a duração exata de cada episódio em segundos;
        // a TVMaze fica de reserva e às vezes arredonda a duração para o horário.
        val fresh = fetchImdb(imdbId).ifEmpty { fetchTvmaze(imdbId) }
        if (fresh.isNotEmpty()) {
            mem[imdbId] = fresh
            saveDisk(ctx, imdbId, fresh)
        }
        return fresh
    }

    /** Reserva: TVMaze devolve todos os episódios de uma vez, com runtime em minutos. */
    private suspend fun fetchTvmaze(imdbId: String): Map<Int, Int> {
        val showId = try {
            val o = JSONObject(Http.get("https://api.tvmaze.com/lookup/shows?imdb=$imdbId", retries = 1))
            o.optInt("id", 0)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0
        }
        if (showId <= 0) return emptyMap()
        val arr = try {
            JSONArray(Http.get("https://api.tvmaze.com/shows/$showId/episodes?specials=1", retries = 1))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return emptyMap()
        }
        val out = HashMap<Int, Int>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val s = e.optInt("season", -1)
            val n = e.optInt("number", -1)
            if (s < 0 || n < 0) continue
            val rt = if (e.has("runtime") && !e.isNull("runtime")) e.optInt("runtime", 0) else 0
            if (rt > 0) out[key(s, n)] = rt
        }
        return out
    }

    /** Catálogo público do IMDb (tempo em segundos, convertido para minutos), em páginas de 250. */
    private suspend fun fetchImdb(imdbId: String): Map<Int, Int> {
        val out = HashMap<Int, Int>()
        var after: String? = null
        for (page in 0 until 8) {
            val afterArg = if (after != null) ", after: \"$after\"" else ""
            val q = "query { title(id:\"$imdbId\") { episodes { episodes(first: 250$afterArg) { " +
                "pageInfo { hasNextPage endCursor } edges { node { runtime { seconds } " +
                "series { episodeNumber { episodeNumber seasonNumber } } } } } } } }"
            val body = JSONObject().put("query", q).toString()
            val raw = try {
                Http.postJson(
                    "https://api.graphql.imdb.com/", body,
                    mapOf(
                        "x-imdb-client-name" to "imdb-web-next",
                        "x-imdb-user-country" to "US",
                        "x-imdb-user-language" to "en-US",
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                break
            }
            val root = runCatching { JSONObject(raw) }.getOrNull() ?: break
            val eps = root.optJSONObject("data")?.optJSONObject("title")
                ?.optJSONObject("episodes")?.optJSONObject("episodes") ?: break
            val edges = eps.optJSONArray("edges") ?: break
            for (i in 0 until edges.length()) {
                val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                val sec = node.optJSONObject("runtime")?.optInt("seconds", 0) ?: 0
                val ep = node.optJSONObject("series")?.optJSONObject("episodeNumber") ?: continue
                val s = ep.optInt("seasonNumber", -1)
                val n = ep.optInt("episodeNumber", -1)
                if (s < 0 || n < 0 || sec <= 0) continue
                val mins = ((sec + 30) / 60).coerceAtLeast(1)
                out[key(s, n)] = mins
            }
            val info = eps.optJSONObject("pageInfo")
            val more = info?.optBoolean("hasNextPage") == true
            val cur = info?.optString("endCursor")
            if (!more || cur.isNullOrBlank() || cur == after) break
            after = cur
        }
        return out
    }
}
