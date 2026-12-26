package com.lumen.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Um título guardado em "Minha lista". */
data class SavedTitle(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val background: String?,
    val genres: List<String>,
    val releaseInfo: String? = null,
    /** Classificação indicativa, para o controle parental também filtrar listas e histórico. */
    val ageRating: String? = null,
)

/**
 * Onde o usuário parou em um filme ou episódio. Cada episódio tem sua própria
 * entrada/chave (nunca sobrescreve outro episódio da mesma série).
 *
 * Campos preparados para sincronização futura: [videoId] identifica o episódio
 * (ou o próprio título em filmes), [updatedAt] é o instante da última alteração
 * de progresso (usado como critério de conflito), [completedAt] registra quando
 * a reprodução foi concluída e [t] continua sendo o último instante assistido.
 */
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
    val ageRating: String? = null,
    /** Id estável do vídeo/episódio no add-on, quando conhecido. */
    val videoId: String = "",
    /** Última mudança de progresso (0 em registros antigos; usa [t] como reserva). */
    val updatedAt: Long = 0L,
    /** Instante em que foi concluído (null se ainda não concluiu). */
    val completedAt: Long? = null,
) {
    /** Instante efetivo de atualização, compatível com registros antigos. */
    fun effectiveUpdatedAt(): Long = if (updatedAt > 0L) updatedAt else t
}

/** Tudo o que pertence a um perfil (identificado por [profileId], nunca pelo nome exibido). */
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
    /** UUID estável do perfil; o nome pode mudar sem trocar a identidade. */
    val profileId: String = "",
) {
    /**
     * Junta títulos repetidos que ficaram salvos com ids diferentes (add-ons,
     * nomes em inglês/português) e migra as notas antigas para a chave canônica.
     * Roda ao carregar o perfil, sem depender da tela que abrir primeiro.
     */
    fun canonicalized(): UserData {
        fun normSaved(src: List<SavedTitle>): List<SavedTitle> =
            dedupeMetas(src.filter { !ContentFilter.isGame(it.id, it.name) }.map { it.toMeta() })
                .map { SavedTitle(it.id, it.type, it.name, it.poster, it.background, it.genres, it.releaseInfo, it.ageRating) }

        val byOld = HashMap<String, Meta>()
        fun remember(key: String, m: Meta) {
            if (key.isBlank()) return
            byOld[key] = m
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
        // uma única chave canônica no histórico. Em empate, o desempate é
        // determinístico (independente da ordem do mapa): atualização mais nova,
        // depois último acesso, depois chave/posição/duração.
        val nextHist = LinkedHashMap<String, WatchEntry>()
        history.values.forEach { e ->
            if (ContentFilter.isGame(e.id, e.name)) return@forEach
            val k = e.canonicalHistoryKey()
            val cur = nextHist[k]
            // Compara sempre com a chave canônica nos dois lados (o mapa pode vir em
            // qualquer ordem), senão o desempate dependeria da ordem de inserção.
            if (cur == null || laterWatch(e.copy(key = k), cur)) nextHist[k] = e.copy(key = k)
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
        if (profileId.isNotBlank()) o.put("profileId", profileId)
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
                        .put("genres", JSONArray(s.genres)).put("releaseInfo", s.releaseInfo ?: JSONObject.NULL)
                        .put("ageRating", s.ageRating ?: JSONObject.NULL),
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
                    .put("releaseInfo", e.releaseInfo ?: JSONObject.NULL)
                    .put("ageRating", e.ageRating ?: JSONObject.NULL)
                    .put("videoId", e.videoId)
                    .put("updatedAt", e.effectiveUpdatedAt())
                    .put("completedAt", e.completedAt?.let { it as Any } ?: JSONObject.NULL),
            )
        }
        o.put("history", h)
        return o
    }

    companion object {
        /** Comparação determinística entre dois registros do mesmo título/episódio. */
        internal fun laterWatch(a: WatchEntry, b: WatchEntry): Boolean {
            val c = compareValuesBy(
                a, b,
                { it.effectiveUpdatedAt() }, { it.t }, { it.key }, { it.pos }, { it.dur },
                { it.done }, { it.season }, { it.episode }, { it.videoId },
            )
            return c > 0
        }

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
                    s.str("ageRating"),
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
                    s.str("ageRating"),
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
                    s.str("ageRating"),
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
                val t = e.optLong("t", 0L)
                val done = e.optBoolean("done", false)
                val updatedAt = e.optLong("updatedAt", 0L).takeIf { it > 0L } ?: t
                val completedAt = when {
                    e.has("completedAt") && !e.isNull("completedAt") -> e.optLong("completedAt", t).takeIf { it > 0L } ?: t
                    done -> t
                    else -> null
                }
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
                    t = t,
                    done = done,
                    releaseInfo = e.str("releaseInfo"),
                    ageRating = e.str("ageRating"),
                    videoId = e.str("videoId") ?: "",
                    updatedAt = updatedAt,
                    completedAt = completedAt,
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
                profileId = o.str("profileId") ?: "",
            ).canonicalized()
        }
    }
}

/**
 * Guarda os dados de cada perfil neste aparelho, identificados por UUID estável (schema v2).
 *
 * - O índice `profiles` mapeia id→nome; o nome pode mudar sem mover dados.
 * - Cada perfil fica em `p_<uuid>`; antes de sobrescrever, o conteúdo anterior vai para
 *   `p_<uuid>_bak`; conteúdo inválido é preservado em `p_<uuid>_corrupt` e nunca
 *   descartado em silêncio.
 * - A migração do formato antigo (`u_<nome>`, `users`, `last`) roda uma única vez, em
 *   um único commit, preservando o snapshot `migration_v1_backup` e as chaves antigas.
 * - Toda gravação usa `commit()` e deve rodar fora da thread principal (fila de I/O).
 */
class UserStore(context: Context) {
    private val appContext = context.applicationContext ?: context
    private val prefs = AppPrefs.open(appContext, USERS_PREFS)
    val directory = ProfileDirectory()

    @Volatile
    private var prepared = false
    private val prepLock = Any()

    /** Carrega/migra o armazenamento uma única vez. Seguro chamar de thread de I/O. */
    fun prepare() {
        if (prepared) return
        synchronized(prepLock) {
            if (prepared) return
            runCatching { migrateUsersIfNeeded() }
            reloadDirectory()
            runCatching { migrateProfilePrefs() }
            prepared = true
        }
    }

    fun isPrepared(): Boolean = prepared

    private fun ensurePrepared() {
        if (!prepared) prepare()
    }

    private fun migrateUsersIfNeeded() {
        val all: Map<String, Any?> = prefs.all
        val plan = ProfileMigration.planLegacyMigration(all) ?: return
        val values = ProfileMigration.applyValues(plan, now = System.currentTimeMillis(), existing = all)
        val e = prefs.edit()
        for ((k, v) in values) putValue(e, k, v)
        e.commit()
    }

    private fun reloadDirectory() {
        val refs = ProfileMigration.parseProfiles(prefs.getString(ProfileMigration.KEY_PROFILES, null)).orEmpty()
        directory.clear()
        for (ref in refs) directory.add(ref.id, ref.name)
    }

    private fun migrateProfilePrefs() {
        val pp = AppPrefs.open(appContext, PROFILE_PREFS)
        val idByName = HashMap<String, String>()
        for (name in directory.names()) directory.idFor(name)?.let { idByName[name] = it }
        val all: Map<String, Any?> = pp.all
        val plan = ProfilePrefsMigration.plan(all, idByName) ?: return
        val e = pp.edit()
        for ((k, v) in plan) putValue(e, k, v)
        e.commit()
    }

    private fun putValue(e: SharedPreferences.Editor, k: String, v: Any?) {
        when (v) {
            null -> e.remove(k)
            is Boolean -> e.putBoolean(k, v)
            is Int -> e.putInt(k, v)
            is Long -> e.putLong(k, v)
            is Float -> e.putFloat(k, v)
            is String -> e.putString(k, v)
        }
    }

    private fun recordKey(id: String) = ProfileMigration.profileKey(id)
    private fun bakKey(id: String) = ProfileMigration.backupKey(id)
    private fun corruptKey(id: String) = ProfileMigration.corruptKey(id)

    private fun writeIndex(e: SharedPreferences.Editor) {
        e.putString(ProfileMigration.KEY_PROFILES, ProfileMigration.encodeProfiles(directory.snapshot()))
    }

    // ---------------------------------------------------------------- identidade

    fun idFor(name: String): String? {
        ensurePrepared()
        return directory.idFor(name)
    }

    fun nameFor(id: String): String? {
        ensurePrepared()
        return directory.nameFor(id)
    }

    fun knownIds(): List<String> {
        ensurePrepared()
        return directory.snapshot().map { it.id }
    }

    /** Nomes dos perfis na ordem de criação (índice confiável). */
    fun knownUsers(): List<String> {
        ensurePrepared()
        return directory.names()
    }

    var lastUser: String?
        get() {
            ensurePrepared()
            val id = prefs.getString(ProfileMigration.KEY_LAST_ID, null) ?: return null
            return directory.nameFor(id)
        }
        set(v) {
            ensurePrepared()
            val e = prefs.edit()
            val id = v?.let { directory.idFor(it) }
            if (id == null) e.remove(ProfileMigration.KEY_LAST_ID) else e.putString(ProfileMigration.KEY_LAST_ID, id)
            e.apply()
        }

    /** Fica ligado quando o usuário toca em "Sair": na próxima abertura aparece a escolha de perfis. */
    var signedOut: Boolean
        get() = prefs.getBoolean(ProfileMigration.KEY_SIGNED_OUT, false)
        set(v) { prefs.edit().putBoolean(ProfileMigration.KEY_SIGNED_OUT, v).apply() }

    // ---------------------------------------------------------------- leitura

    /** Lê o perfil pelo UUID; recupera de `_bak` ou reconstrói o mínimo se o primário corromper. */
    fun loadById(id: String): UserData? {
        ensurePrepared()
        if (!ProfileIdentity.isValidId(id)) return null
        val name = directory.nameFor(id) ?: return null
        val raw = prefs.getString(recordKey(id), null)
        val parsed = raw?.let { parseRecord(it, name) }
        if (parsed != null) return parsed.copy(profileId = id, name = name)

        val bak = prefs.getString(bakKey(id), null)
        val fromBak = bak?.let { parseRecord(it, name) }
        if (fromBak != null) {
            val e = prefs.edit()
            if (raw != null && !prefs.contains(corruptKey(id))) e.putString(corruptKey(id), raw)
            e.putString(recordKey(id), bak)
            e.apply()
            return fromBak.copy(profileId = id, name = name)
        }

        if (raw == null && bak == null) return null
        // Nada legível: preserva o bruto e grava um registro mínimo válido para o
        // perfil continuar acessível (nome vem do índice confiável).
        val e = prefs.edit()
        if (raw != null && !prefs.contains(corruptKey(id))) e.putString(corruptKey(id), raw)
        val minimal = UserData(name = name, profileId = id).toJson().toString()
        e.putString(recordKey(id), minimal)
        e.apply()
        return UserData.fromJson(JSONObject(minimal), name)
    }

    private fun parseRecord(raw: String, fallbackName: String): UserData? =
        runCatching { UserData.fromJson(JSONObject(raw), fallbackName) }.getOrNull()

    /** Lê pelo nome atual (compatibilidade); internamente resolve para o UUID. */
    fun load(name: String): UserData? {
        ensurePrepared()
        val id = directory.idFor(name) ?: return null
        return loadById(id)
    }

    // ---------------------------------------------------------------- escrita

    private fun writeRecord(id: String, name: String, u: UserData, commit: Boolean): Boolean {
        val record = u.copy(profileId = id, name = name)
        val json = record.toJson().toString()
        val prev = prefs.getString(recordKey(id), null)
        val e = prefs.edit()
        if (prev != null && prev != json) e.putString(bakKey(id), prev)
        e.putString(recordKey(id), json)
        writeIndex(e)
        return if (commit) e.commit() else { e.apply(); true }
    }

    /** Cria um perfil novo com UUID; devolve os dados gravados ou null se inválido/limite. */
    fun create(name: String): UserData? {
        ensurePrepared()
        val clean = ProfileIdentity.normalizeName(name)
        if (ProfileIdentity.nameError(clean) != null) return null
        if (directory.containsName(clean) || directory.size() >= MAX_PROFILES) return null
        val id = ProfileIdentity.newId()
        if (!directory.add(id, clean)) return null
        val u = UserData(name = clean, profileId = id, ts = System.currentTimeMillis())
        if (!writeRecord(id, clean, u, commit = true)) {
            directory.remove(id)
            return null
        }
        return u
    }

    /**
     * Importa um perfil vindo da nuvem mantendo o UUID remoto. Nunca sobrescreve um
     * perfil existente nem colide com nome/limite; preserva as garantias v2 (commit,
     * backup `_bak`, índice por UUID e relatório em caso de falha).
     */
    fun importProfile(profileId: String, name: String, data: UserData): Boolean {
        ensurePrepared()
        if (!ProfileIdentity.isValidId(profileId)) return false
        if (directory.containsId(profileId)) return false
        val clean = ProfileIdentity.normalizeName(name)
        if (ProfileIdentity.nameError(clean) != null) return false
        if (directory.containsName(clean)) return false
        if (directory.size() >= MAX_PROFILES) return false
        if (!directory.add(profileId, clean)) return false
        val record = data.copy(profileId = profileId, name = clean)
        if (!writeRecord(profileId, clean, record, commit = true)) {
            directory.remove(profileId)
            return false
        }
        return true
    }

    /**
     * Grava os dados do perfil. Em uso normal o perfil já está no índice; [addToKnown]
     * permite criar o registro a partir de um nome ainda não indexado (testes/legado).
     * Um perfil excluído (UUID fora do índice) nunca é recriado por gravação atrasada.
     */
    fun save(u: UserData, addToKnown: Boolean = false): Boolean {
        ensurePrepared()
        val id: String
        val declared = u.profileId
        if (declared.isNotBlank()) {
            if (!ProfileIdentity.isValidId(declared) || !directory.containsId(declared)) return false
            id = declared
        } else {
            val byName = directory.idFor(u.name)
            if (byName != null) {
                id = byName
            } else {
                if (!addToKnown) return false
                val created = create(u.name) ?: return false
                return writeRecord(created.profileId, created.name, u.copy(profileId = created.profileId), commit = true)
            }
        }
        val name = directory.nameFor(id) ?: return false
        return writeRecord(id, name, u, commit = true)
    }

    /** Renomeia o perfil sem mudar o UUID nem mover os dados. */
    fun rename(oldName: String, newName: String): Boolean {
        ensurePrepared()
        val id = directory.idFor(oldName) ?: return false
        val clean = ProfileIdentity.normalizeName(newName)
        if (ProfileIdentity.nameError(clean) != null) return false
        if (!directory.rename(id, clean)) return false
        val e = prefs.edit()
        writeIndex(e)
        val raw = prefs.getString(recordKey(id), null)
        val obj = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (raw != null && obj != null) {
            obj.put("name", clean).put("profileId", id)
            val next = obj.toString()
            if (next != raw) {
                e.putString(bakKey(id), raw)
                e.putString(recordKey(id), next)
            }
        }
        val ok = e.commit()
        if (!ok) reloadDirectory()
        return ok
    }

    /** Remove o perfil e todos os registros ligados ao UUID (o backup da migração fica). */
    fun delete(name: String) {
        ensurePrepared()
        val id = directory.idFor(name) ?: return
        directory.remove(id)
        val e = prefs.edit()
        e.remove(recordKey(id)).remove(bakKey(id)).remove(corruptKey(id))
        writeIndex(e)
        if (prefs.getString(ProfileMigration.KEY_LAST_ID, null) == id) e.remove(ProfileMigration.KEY_LAST_ID)
        val ok = e.commit()
        if (!ok) reloadDirectory()
    }

    companion object {
        const val MAX_PROFILES = 5
        const val USERS_PREFS = "netcine_users"
        const val PROFILE_PREFS = "netcine_profile_prefs"
    }
}
