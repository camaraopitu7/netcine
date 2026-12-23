package com.lumen.app

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Elenco com fotos reais de personagens para o seletor de ícones.
 *
 * Fonte única: TVmaze (séries). Só entra personagem que tem foto própria de personagem
 * (`character.image`); ator sem foto de personagem, filme ou título sem elenco não vira linha.
 * O resultado fica em cache na memória e no aparelho para abrir rápido e continuar funcionando
 * sem internet depois da primeira vez.
 */
object IconCast {
    data class Character(val name: String, val actor: String?, val url: String)
    data class Loaded(val title: String, val logo: String?, val characters: List<Character>)

    sealed interface Result {
        data class Ok(val loaded: Loaded) : Result
        object Missing : Result
        object Error : Result
    }

    private sealed interface Fetched {
        data class Body(val text: String) : Fetched
        object NotFound : Fetched
        object Failed : Fetched
    }

    private val mem = ConcurrentHashMap<String, Loaded>()
    private val misses = ConcurrentHashMap<String, Long>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Result>>()
    private val gate = Semaphore(3)
    private var prefs: SharedPreferences? = null
    private const val MISS_TTL_MS = 10 * 60 * 1000L

    fun init(ctx: Context) {
        if (prefs != null) return
        prefs = AppPrefs.open(ctx.applicationContext, "netcine_icon_cast")
    }

    suspend fun load(m: Meta): Result {
        val imdb = Artwork.imdbId(m.id) ?: return Result.Missing
        val key = imdb.lowercase()
        mem[key]?.let { return Result.Ok(it) }
        val missAt = misses[key]
        if (missAt != null && System.currentTimeMillis() - missAt < MISS_TTL_MS) return Result.Missing
        diskRead(key)?.let {
            mem[key] = it
            return Result.Ok(it)
        }

        val mine = CompletableDeferred<Result>()
        val prev = inFlight.putIfAbsent(key, mine)
        if (prev != null) return prev.await()
        return try {
            val result = fetch(imdb, m)
            when (result) {
                is Result.Ok -> {
                    mem[key] = result.loaded
                    misses.remove(key)
                    diskWrite(key, result.loaded)
                }
                Result.Missing -> misses[key] = System.currentTimeMillis()
                Result.Error -> Unit
            }
            if (!mine.isCompleted) mine.complete(result)
            result
        } catch (e: CancellationException) {
            if (!mine.isCompleted) mine.complete(Result.Error)
            throw e
        } catch (_: Throwable) {
            if (!mine.isCompleted) mine.complete(Result.Error)
            Result.Error
        } finally {
            inFlight.remove(key, mine)
        }
    }

    private suspend fun fetch(imdb: String, m: Meta): Result {
        val lookup = gate.withPermit {
            fetchText("https://api.tvmaze.com/lookup/shows?imdb=$imdb")
        }
        val lookupBody = when (lookup) {
            is Fetched.Body -> lookup.text
            Fetched.NotFound -> return Result.Missing
            Fetched.Failed -> return Result.Error
        }
        val showId = runCatching { JSONObject(lookupBody).optInt("id", 0) }.getOrDefault(0)
        if (showId <= 0) return Result.Missing

        val castRes = gate.withPermit {
            fetchText("https://api.tvmaze.com/shows/$showId/cast")
        }
        val castBody = when (castRes) {
            is Fetched.Body -> castRes.text
            Fetched.NotFound -> return Result.Missing
            Fetched.Failed -> return Result.Error
        }
        val arr = runCatching { JSONArray(castBody) }.getOrNull() ?: return Result.Error
        val characters = ArrayList<Character>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val row = arr.optJSONObject(i) ?: continue
            val ch = row.optJSONObject("character") ?: continue
            val img = ch.optJSONObject("image")
            val rawUrl = img?.optString("medium")?.takeIf { it.isNotBlank() }
                ?: img?.optString("original")?.takeIf { it.isNotBlank() }
                ?: continue
            val url = rawUrl.trim().replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
            if (!url.startsWith("https://") || !seen.add(url)) continue
            val actor = row.optJSONObject("person")?.optString("name")?.trim()?.takeIf { it.isNotEmpty() }
            val name = ch.optString("name").trim().ifBlank { actor ?: "Personagem" }
            characters += Character(name, actor, url)
            if (characters.size >= 16) break
        }
        if (characters.isEmpty()) return Result.Missing
        val logo = m.logo?.takeIf { it.isNotBlank() }
            ?: Artwork.logoFallbacks(imdb).firstOrNull()
        return Result.Ok(Loaded(m.name, logo, characters))
    }

    private suspend fun fetchText(url: String): Fetched {
        return try {
            val text = withTimeoutOrNull(8_500L) { Http.get(url, retries = 1) }
            if (text == null) Fetched.Failed else Fetched.Body(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e.message?.contains("HTTP 404") == true) Fetched.NotFound else Fetched.Failed
        }
    }

    private fun diskKey(imdb: String) = "c_$imdb"

    private fun diskRead(imdb: String): Loaded? {
        return try {
            val raw = prefs?.getString(diskKey(imdb), null) ?: return null
            val o = JSONObject(raw)
            val arr = o.optJSONArray("chars") ?: return null
            val characters = ArrayList<Character>()
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val url = c.optString("url")
                if (!url.startsWith("https://") && !url.startsWith("http://")) continue
                val actor = c.optString("actor").takeIf { it.isNotBlank() }
                characters += Character(
                    name = c.optString("name").ifBlank { actor ?: "Personagem" },
                    actor = actor,
                    url = url,
                )
            }
            if (characters.isEmpty()) return null
            Loaded(
                title = o.optString("title"),
                logo = o.optString("logo").takeIf { it.isNotBlank() },
                characters = characters,
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun diskWrite(imdb: String, loaded: Loaded) {
        runCatching {
            val arr = JSONArray()
            loaded.characters.forEach { c ->
                val o = JSONObject().put("name", c.name).put("url", c.url)
                c.actor?.takeIf { it.isNotBlank() }?.let { o.put("actor", it) }
                arr.put(o)
            }
            val o = JSONObject().put("title", loaded.title).put("chars", arr)
            loaded.logo?.takeIf { it.isNotBlank() }?.let { o.put("logo", it) }
            prefs?.edit()?.putString(diskKey(imdb), o.toString())?.apply()
        }
    }
}
