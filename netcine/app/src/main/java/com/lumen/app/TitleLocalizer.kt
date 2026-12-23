package com.lumen.app

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Títulos oficiais de lançamento no Brasil (pt-BR) consultados no catálogo do
 * IMDb em lotes e guardados no aparelho.
 *
 * - Fonte primária: [fetch] consulta o IMDb pelo id `tt...` com país BR e
 *   idioma pt-BR (mesmo catálogo já usado para duração de episódios).
 * - Reserva instantânea/offline: dicionário curado em [Titles].
 * - O cache guarda também o título original em inglês para resolver chamadas
 *   antigas que só têm o nome; nomes ambíguos (obras homônimas) não viram
 *   atalho por nome, só o id IMDb resolve.
 */
object TitleLocalizer {
    data class Resolved(val title: String, val original: String?)

    private data class Entry(val raw: String, val original: String?, val local: String)

    private const val PREFS = "netcine_titles"
    private const val KEY = "entries"
    private const val MAX_ENTRIES = 1200

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private val byRaw = HashMap<String, String>()
    private var prefs: SharedPreferences? = null
    private var loaded = false

    /** Carrega o cache do aparelho uma vez, antes de qualquer tela consultar títulos. */
    fun init(ctx: Context) {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            prefs = runCatching { AppPrefs.open(ctx.applicationContext, PREFS) }.getOrNull()
            val raw = prefs?.getString(KEY, null) ?: return
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val row = arr.optJSONArray(i) ?: continue
                    val id = row.optString(0).trim().lowercase()
                    val r = row.optString(1).trim()
                    val o = row.optString(2).trim()
                    val l = row.optString(3).trim()
                    if (id.startsWith("tt") && l.isNotEmpty()) {
                        entries[id] = Entry(r, o.ifEmpty { null }, l)
                    }
                }
                while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
                rebuildLocked()
            }
        }
    }

    private fun rebuildLocked() {
        byRaw.clear()
        // Um nome bruto pode ser de obras diferentes (ex.: "Duna"); nesse caso
        // ele não vira atalho por nome e só o id IMDb resolve.
        val seen = HashMap<String, String?>()
        fun add(raw: String?, local: String) {
            val k = raw?.let { SearchRank.norm(it) }.orEmpty()
            if (k.isEmpty()) return
            if (!seen.containsKey(k)) seen[k] = local
            else if (seen[k] != local) seen[k] = null
        }
        for (e in entries.values) {
            add(e.raw, e.local)
            add(e.original, e.local)
        }
        for ((k, v) in seen) if (v != null) byRaw[k] = v
    }

    private fun persistLocked() {
        val p = prefs ?: return
        val arr = JSONArray()
        for ((id, e) in entries) {
            arr.put(JSONArray().put(id).put(e.raw).put(e.original ?: "").put(e.local))
        }
        runCatching { p.edit().putString(KEY, arr.toString()).apply() }
    }

    /** Já resolvido (mesmo que o título oficial no Brasil seja igual ao original)? */
    fun has(imdbId: String?): Boolean {
        val id = imdbId?.trim()?.lowercase() ?: return false
        synchronized(lock) { return entries.containsKey(id) }
    }

    fun localizeName(
        name: String?,
        id: String? = null,
        releaseInfo: String? = null,
        genres: List<String> = emptyList(),
    ): String {
        val clean = name?.trim().orEmpty()
        if (clean.isEmpty()) return clean
        val imdb = Artwork.imdbId(id)?.lowercase()
        synchronized(lock) {
            if (imdb != null) {
                entries[imdb]?.let { return it.local }
                // Id IMDb conhecido mas ainda não resolvido: não arrisca o nome
                // de outra obra homônima; usa a reserva curada até o lote chegar.
                return Titles.localizeName(clean, id, releaseInfo, genres)
            }
            val k = SearchRank.norm(clean)
            if (k.isNotEmpty()) byRaw[k]?.let { return it }
        }
        return Titles.localizeName(clean, id, releaseInfo, genres)
    }

    /** Consulta em lotes de até 25 ids no catálogo do IMDb com país BR e idioma pt-BR. */
    suspend fun fetch(batch: Map<String, String>): Map<String, Resolved> = withContext(Dispatchers.IO) {
        val ids = batch.keys.filter { it.startsWith("tt") && it.length > 2 }.take(25)
        if (ids.isEmpty()) return@withContext emptyMap()
        val q = StringBuilder("query { ")
        ids.forEachIndexed { i, id ->
            q.append("t").append(i)
                .append(": title(id:\"").append(id.replace("\"", ""))
                .append("\") { titleText { text } originalTitleText { text } } ")
        }
        q.append("}")
        val body = JSONObject().put("query", q.toString()).toString()
        val raw = withTimeoutOrNull(8_000L) {
            Http.postJson(
                "https://api.graphql.imdb.com/", body,
                mapOf(
                    "x-imdb-client-name" to "imdb-web-next",
                    "x-imdb-user-country" to "BR",
                    "x-imdb-user-language" to "pt-BR",
                ),
            )
        } ?: return@withContext emptyMap()
        val data = runCatching { JSONObject(raw).optJSONObject("data") }.getOrNull()
            ?: return@withContext emptyMap()
        val out = HashMap<String, Resolved>()
        ids.forEachIndexed { i, id ->
            val t = data.optJSONObject("t$i") ?: return@forEachIndexed
            val text = t.optJSONObject("titleText")?.optString("text")?.trim().orEmpty()
            if (text.isNotEmpty()) {
                val orig = t.optJSONObject("originalTitleText")?.optString("text")?.trim()?.ifEmpty { null }
                out[id] = Resolved(text, orig)
            }
        }
        out
    }

    /** Guarda os resultados e atualiza os índices em memória para a próxima composição. */
    fun remember(batch: Map<String, String>, resolved: Map<String, Resolved>) {
        if (resolved.isEmpty()) return
        synchronized(lock) {
            for ((id, res) in resolved) {
                val local = res.title.trim()
                if (local.isEmpty()) continue
                val raw = batch[id].orEmpty().trim()
                entries.remove(id)
                entries[id] = Entry(raw, res.original, local)
            }
            while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
            rebuildLocked()
            persistLocked()
        }
    }
}
