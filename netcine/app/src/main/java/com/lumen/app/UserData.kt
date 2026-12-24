package com.lumen.app

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Um título guardado em "Minha lista". */
data class SavedTitle(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val background: String?,
    val genres: List<String>,
    val releaseInfo: String? = null,
)

/** Onde o usuário parou em um filme ou episódio. */
data class WatchEntry(
    val key: String,          // id do filme, ou id do episódio (ex.: tt123:2:5)
    val id: String,           // id do título
    val type: String,
    val name: String,
    val poster: String?,
    val background: String?,
    val genres: List<String>,
    val season: Int,
    val episode: Int,
    val epTitle: String,
    val pos: Long,            // milissegundos
    val dur: Long,
    val t: Long,              // quando foi assistido por último
    val done: Boolean,
    val releaseInfo: String? = null,
)

/** Tudo o que pertence a um nome de usuário. */
data class UserData(
    val name: String,
    val ts: Long = 0L,
    val list: List<SavedTitle> = emptyList(),
    val history: Map<String, WatchEntry> = emptyMap(),
    val searches: List<String> = emptyList(),
    /** Títulos/séries com audiodescrição ativada (chave canônica do título, não do episódio). */
    val adTitles: Set<String> = emptySet(),
    /** Títulos em que a pessoa desligou a audiodescrição mesmo com a opção global ligada. */
    val adOffTitles: Set<String> = emptySet(),
    /** Avaliação por título: -1 não gostei, 1 gostei, 2 amei. */
    val ratings: Map<String, Int> = emptyMap(),
    /** Títulos cujo trailer o usuário assistiu, do mais recente para o mais antigo. */
    val trailers: List<SavedTitle> = emptyList(),
    /** Dados básicos dos títulos avaliados, para recomendar mesmo sem histórico. */
    val ratedTitles: List<SavedTitle> = emptyList(),
) {
    /**
     * Junta títulos repetidos que ficaram salvos com ids diferentes (add-ons,
     * nomes em inglês/português) e migra as notas antigas para a chave canônica.
     * Roda ao carregar o perfil, sem depender da tela que abrir primeiro.
     */
    fun canonicalized(): UserData {
        fun normSaved(src: List<SavedTitle>): List<SavedTitle> =
            dedupeMetas(src.filter { !ContentFilter.isGame(it.id, it.name) }.map { it.toMeta() })
                .map { SavedTitle(it.id, it.type, it.name, it.poster, it.background, it.genres, it.releaseInfo) }

        val byOld = HashMap<String, Meta>()
        fun remember(key: String, m: Meta) {
            if (key.isNotBlank()) byOld[key] = m
            byOld[key.lowercase()] = m
        }
        (list + trailers + ratedTitles).forEach { remember(it.id, it.toMeta()) }
        history.values.forEach {
            val m = it.toMeta()
            remember(it.id, m)
            remember(it.key, m)
        }
        list.forEach { remember(it.id, it.toMeta()) }
        trailers.forEach { remember(it.id, it.toMeta()) }
        ratedTitles.forEach { remember(it.id, it.toMeta()) }

        val nextList = normSaved(list)
        val nextTrailers = normSaved(trailers)
        val nextRated = normSaved(ratedTitles)
        val nextRatings = LinkedHashMap<String, Int>()
        ratings.forEach { (rawKey, value) ->
            if (value == 0) return@forEach
            val key = (byOld[rawKey] ?: byOld[rawKey.lowercase()])?.let { metaStateKey(it) }
                ?: normalizeStateKey(rawKey)
            nextRatings[key] = value
        }
        // Junta o mesmo episódio/filme que entrou por add-ons diferentes e mantém
        // uma única chave canônica no histórico (o mais recente vence).
        val nextHist = LinkedHashMap<String, WatchEntry>()
        history.values.forEach { e ->
            if (ContentFilter.isGame(e.id, e.name)) return@forEach
            val k = e.canonicalHistoryKey()
            val cur = nextHist[k]
            if (cur == null || e.t >= cur.t) nextHist[k] = e.copy(key = k)
        }
        val nextAd = LinkedHashSet<String>()
        adTitles.forEach { raw ->
            if (raw.isBlank()) return@forEach
            val mapped = (byOld[raw] ?: byOld[raw.lowercase()])?.let { metaStateKey(it) }
            nextAd += mapped ?: normalizeStateKey(raw)
        }
        val nextAdOff = LinkedHashSet<String>()
        adOffTitles.forEach { raw ->
            if (raw.isBlank()) return@forEach
            val mapped = (byOld[raw] ?: byOld[raw.lowercase()])?.let { metaStateKey(it) }
            nextAdOff += mapped ?: normalizeStateKey(raw)
        }
        nextAd.removeAll(nextAdOff)
        return copy(
            list = nextList,
            trailers = nextTrailers,
            ratedTitles = nextRated,
            ratings = nextRatings,
            history = nextHist,
            adTitles = nextAd,
            adOffTitles = nextAdOff,
        )
    }

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("name", name)
        o.put("ts", ts)
        o.put("adTitles", JSONArray(adTitles.toList().sorted()))
        o.put("adOffTitles", JSONArray(adOffTitles.toList().sorted()))
        o.put("searches", JSONArray(searches))
        val rt = JSONObject()
        ratings.forEach { (k, v) -> rt.put(k, v) }
        o.put("ratings", rt)
        fun savedJson(src: List<SavedTitle>): JSONArray {
            val arr = JSONArray()
            src.forEach { s ->
                arr.put(
                    JSONObject().put("id", s.id).put("type", s.type).put("name", s.name)
                        .put("poster", s.poster ?: JSONObject.NULL).put("background", s.background ?: JSONObject.NULL)
                        .put("genres", JSONArray(s.genres)).put("releaseInfo", s.releaseInfo ?: JSONObject.NULL),
                )
            }
            return arr
        }
        o.put("list", savedJson(list))
        o.put("trailers", savedJson(trailers))
        o.put("ratedTitles", savedJson(ratedTitles))
        val h = JSONArray()
        history.values.forEach { e ->
            h.put(
                JSONObject().put("key", e.key).put("id", e.id).put("type", e.type).put("name", e.name)
                    .put("poster", e.poster ?: JSONObject.NULL).put("background", e.background ?: JSONObject.NULL)
                    .put("genres", JSONArray(e.genres)).put("season", e.season).put("episode", e.episode)
                    .put("epTitle", e.epTitle).put("pos", e.pos).put("dur", e.dur).put("t", e.t).put("done", e.done)
                    .put("releaseInfo", e.releaseInfo ?: JSONObject.NULL),
            )
        }
        o.put("history", h)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject, fallbackName: String): UserData {
            val list = ArrayList<SavedTitle>()
            val la = o.optJSONArray("list")
            if (la != null) for (i in 0 until la.length()) {
                val s = la.optJSONObject(i) ?: continue
                val id = s.str("id") ?: continue
                val nm = s.str("name") ?: id
                if (ContentFilter.isGame(id, nm)) continue
                list += SavedTitle(
                    id, s.str("type") ?: "movie", nm,
                    s.str("poster"), s.str("background"),
                    s.optJSONArray("genres")?.strList() ?: emptyList(),
                    s.str("releaseInfo"),
                )
            }
            val trailers = ArrayList<SavedTitle>()
            val ta = o.optJSONArray("trailers")
            if (ta != null) for (i in 0 until ta.length()) {
                val s = ta.optJSONObject(i) ?: continue
                val id = s.str("id") ?: continue
                val nm = s.str("name") ?: id
                if (ContentFilter.isGame(id, nm)) continue
                trailers += SavedTitle(
                    id, s.str("type") ?: "movie", nm,
                    s.str("poster"), s.str("background"),
                    s.optJSONArray("genres")?.strList() ?: emptyList(),
                    s.str("releaseInfo"),
                )
            }
            val ratedTitles = ArrayList<SavedTitle>()
            val ra = o.optJSONArray("ratedTitles")
            if (ra != null) for (i in 0 until ra.length()) {
                val s = ra.optJSONObject(i) ?: continue
                val id = s.str("id") ?: continue
                val nm = s.str("name") ?: id
                if (ContentFilter.isGame(id, nm)) continue
                ratedTitles += SavedTitle(
                    id, s.str("type") ?: "movie", nm,
                    s.str("poster"), s.str("background"),
                    s.optJSONArray("genres")?.strList() ?: emptyList(),
                    s.str("releaseInfo"),
                )
            }
            val hist = LinkedHashMap<String, WatchEntry>()
            val ha = o.optJSONArray("history")
            if (ha != null) for (i in 0 until ha.length()) {
                val e = ha.optJSONObject(i) ?: continue
                val key = e.str("key") ?: continue
                val titleId = e.str("id") ?: key
                val nm = e.str("name") ?: key
                if (ContentFilter.isGame(titleId, nm)) continue
                hist[key] = WatchEntry(
                    key = key,
                    id = titleId,
                    type = e.str("type") ?: "movie",
                    name = nm,
                    poster = e.str("poster"),
                    background = e.str("background"),
                    genres = e.optJSONArray("genres")?.strList() ?: emptyList(),
                    season = e.optInt("season", 0),
                    episode = e.optInt("episode", 0),
                    epTitle = e.optString("epTitle", ""),
                    pos = e.optLong("pos", 0L),
                    dur = e.optLong("dur", 0L),
                    t = e.optLong("t", 0L),
                    done = e.optBoolean("done", false),
                    releaseInfo = e.str("releaseInfo"),
                )
            }
            return UserData(
                name = o.str("name") ?: fallbackName,
                ts = o.optLong("ts", 0L),
                list = list,
                trailers = trailers,
                ratedTitles = ratedTitles,
                history = hist,
                searches = o.optJSONArray("searches")?.strList() ?: emptyList(),
                adTitles = o.optJSONArray("adTitles")?.strList()?.toSet() ?: emptySet(),
                adOffTitles = o.optJSONArray("adOffTitles")?.strList()?.toSet() ?: emptySet(),
                ratings = o.optJSONObject("ratings")?.let { r -> r.keys().asSequence().associateWith { k -> r.optInt(k, 0) }.filterValues { it != 0 } } ?: emptyMap(),
            ).canonicalized()
        }
    }
}

/** Guarda os dados de cada usuário neste aparelho. */
class UserStore(context: Context) {
    private val prefs = AppPrefs.open(context, "netcine_users")

    var lastUser: String?
        get() = prefs.getString("last", null)
        set(v) { prefs.edit().putString("last", v).apply() }

    /** Fica ligado quando o usuário toca em "Sair": na próxima abertura aparece a escolha de perfis. */
    var signedOut: Boolean
        get() = prefs.getBoolean("signed_out", false)
        set(v) { prefs.edit().putBoolean("signed_out", v).apply() }

    fun knownUsers(): List<String> =
        try { JSONArray(prefs.getString("users", "[]")).strList() } catch (e: Exception) { emptyList() }

    /** Renomeia um perfil sem perder lista, histórico e preferências. */
    fun rename(oldName: String, newName: String): Boolean {
        val data = load(oldName) ?: return false
        val sameKey = oldName.equals(newName, true)
        if (!sameKey && load(newName) != null) return false
        val users = knownUsers().map { if (it.equals(oldName, true)) newName else it }
        val e = prefs.edit()
            .putString("u_" + newName.lowercase(), data.copy(name = newName).toJson().toString())
            .putString("users", JSONArray(users).toString())
        // Nomes diferentes que viram a mesma chave (só maiúsculas/minúsculas) não podem apagar o perfil.
        if (!sameKey) e.remove("u_" + oldName.lowercase())
        e.apply()
        return true
    }

    fun delete(name: String) {
        val rest = knownUsers().filter { !it.equals(name, true) }
        val e = prefs.edit().remove("u_" + name.lowercase()).putString("users", JSONArray(rest).toString())
        if (lastUser.equals(name, true)) e.remove("last")
        e.apply()
    }

    fun load(name: String): UserData? {
        val raw = prefs.getString("u_" + name.lowercase(), null) ?: return null
        return try { UserData.fromJson(JSONObject(raw), name) } catch (e: Exception) { null }
    }

    /**
     * Grava os dados do perfil. Em uso normal o perfil já está em [knownUsers]; só
     * cria o registro na lista quando [addToKnown] é true (criação/migração). Assim
     * uma gravação atrasada de um perfil excluído ou renomeado não o recria.
     */
    fun save(u: UserData, addToKnown: Boolean = false): Boolean {
        val users = knownUsers().toMutableList()
        val exists = users.any { it.equals(u.name, true) }
        if (!exists && !addToKnown) return false
        if (!exists) users += u.name
        val e = prefs.edit().putString("u_" + u.name.lowercase(), u.toJson().toString())
        if (!exists) e.putString("users", JSONArray(users).toString())
        e.apply()
        return true
    }

    // ---- servidor de sincronização (Supabase), opcional
    var serverUrl: String
        get() = prefs.getString("srv_url", "") ?: ""
        set(v) { prefs.edit().putString("srv_url", v.trim().trimEnd('/')).apply() }

    var serverKey: String
        get() = prefs.getString("srv_key", "") ?: ""
        set(v) { prefs.edit().putString("srv_key", v.trim()).apply() }

    val syncConfigured: Boolean get() = serverUrl.startsWith("http") && serverKey.length > 20
}

/** Sincronização com uma tabela `netcine_users` no Supabase (ver README). */
class Sync(private val store: UserStore) {
    private fun req(path: String) = Request.Builder()
        .url(store.serverUrl + "/rest/v1/" + path)
        .header("apikey", store.serverKey)
        .header("Authorization", "Bearer " + store.serverKey)

    /** null = esse nome ainda não existe no servidor. Lança exceção se não conseguir falar com o servidor. */
    fun fetch(name: String): UserData? {
        val r = req("netcine_users?username=eq.${android.net.Uri.encode(name.lowercase())}&select=data").get().build()
        Http.client.newCall(r).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Servidor respondeu ${resp.code}")
            val arr = JSONArray(resp.body?.string() ?: "[]")
            val data = arr.optJSONObject(0)?.optJSONObject("data") ?: return null
            return UserData.fromJson(data, name)
        }
    }

    fun push(u: UserData) {
        val body = JSONObject().put("username", u.name.lowercase()).put("data", u.toJson()).toString()
        val r = req("netcine_users?on_conflict=username")
            .header("Prefer", "resolution=merge-duplicates,return=minimal")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        Http.client.newCall(r).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Servidor respondeu ${resp.code}")
        }
    }
}
