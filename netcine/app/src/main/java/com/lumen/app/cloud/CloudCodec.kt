package com.lumen.app.cloud

import com.lumen.app.SavedTitle
import com.lumen.app.UserData
import com.lumen.app.WatchEntry
import com.lumen.app.canonicalHistoryKey
import com.lumen.app.canonicalStateKey
import com.lumen.app.canonicalSyncPreference
import com.lumen.app.normalizeStateKey

/**
 * Conversão pura entre os modelos locais (UserData/prefs) e os documentos versionados do
 * nuvem. Não usa Android nem ordem implícita de mapas: toda serialização canônica e todo
 * fingerprint são determinísticos entre dispositivos.
 */
object CloudCodec {

    // ---------------------------------------------------------------- normalização

    private fun clip(v: String?, max: Int): String? = v?.let { if (it.length > max) it.substring(0, max) else it }

    private val HTTP_URL_RE = Regex("^https?://[^\\s\"<>\\\\]+$", RegexOption.IGNORE_CASE)

    /** Arte só aceita http(s) (ou vazio); o servidor rejeita qualquer outro esquema. */
    private fun safeUrl(raw: String?, max: Int): String? {
        val v = clip(raw?.trim(), max) ?: return null
        if (v.isEmpty()) return v
        return v.takeIf { HTTP_URL_RE.matches(it) }
    }

    private fun normGenres(raw: List<String>?): List<String> =
        raw.orEmpty()
            .map { it.trim().take(CloudSchema.MAX_GENRE_LEN) }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .take(CloudSchema.MAX_GENRES)

    fun normalizeSaved(s: SavedTitle): SavedTitle = s.copy(
        id = clip(s.id, CloudSchema.MAX_TITLE_ID) ?: "",
        type = clip(s.type, 40)?.ifBlank { "movie" } ?: "movie",
        name = clip(s.name, CloudSchema.MAX_NAME_LEN) ?: "",
        poster = safeUrl(s.poster, CloudSchema.MAX_URL_LEN),
        background = safeUrl(s.background, CloudSchema.MAX_URL_LEN),
        genres = normGenres(s.genres),
        releaseInfo = clip(s.releaseInfo, CloudSchema.MAX_URL_LEN),
        ageRating = clip(s.ageRating, 40),
    )

    fun normalizeWatch(e: WatchEntry): WatchEntry {
        val upd = e.effectiveUpdatedAt()
        val done = e.done
        return e.copy(
            key = clip(e.key, CloudSchema.MAX_KEY_LEN) ?: "",
            id = clip(e.id, CloudSchema.MAX_TITLE_ID) ?: "",
            type = clip(e.type, 40)?.ifBlank { "movie" } ?: "movie",
            name = clip(e.name, CloudSchema.MAX_NAME_LEN) ?: "",
            poster = safeUrl(e.poster, CloudSchema.MAX_URL_LEN),
            background = safeUrl(e.background, CloudSchema.MAX_URL_LEN),
            genres = normGenres(e.genres),
            season = e.season.coerceAtLeast(0),
            episode = e.episode.coerceAtLeast(0),
            epTitle = clip(e.epTitle, CloudSchema.MAX_EP_TITLE) ?: "",
            pos = e.pos.coerceAtLeast(0L),
            dur = e.dur.coerceAtLeast(0L),
            done = done,
            releaseInfo = clip(e.releaseInfo, CloudSchema.MAX_URL_LEN),
            ageRating = clip(e.ageRating, 40),
            videoId = clip(e.videoId, CloudSchema.MAX_VIDEO_ID) ?: "",
            updatedAt = upd,
            completedAt = if (done) (e.completedAt?.takeIf { it > 0L } ?: upd) else null,
        )
    }

    fun normalize(payload: CloudPayload): CloudPayload = when (payload) {
        is CloudPayload.ProfileName -> CloudPayload.ProfileName(payload.name.take(20))
        is CloudPayload.History -> CloudPayload.History(normalizeWatch(payload.entry))
        is CloudPayload.Saved -> CloudPayload.Saved(normalizeSaved(payload.item))
        is CloudPayload.Rating -> CloudPayload.Rating(payload.value, normalizeSaved(payload.title))
        is CloudPayload.Trailer -> CloudPayload.Trailer(normalizeSaved(payload.item))
        is CloudPayload.Preference -> CloudPayload.Preference(payload.value.take(CloudSchema.LARGE_PREF_MAX))
    }

    // ---------------------------------------------------------------- mapa da nuvem

    private fun savedToMap(s: SavedTitle): Map<String, Any?> = linkedMapOf(
        "id" to s.id,
        "type" to s.type,
        "name" to s.name,
        "poster" to s.poster,
        "background" to s.background,
        "genres" to s.genres,
        "releaseInfo" to s.releaseInfo,
        "ageRating" to s.ageRating,
    )

    private fun watchToMap(e: WatchEntry): Map<String, Any?> = linkedMapOf(
        "id" to e.id,
        "type" to e.type,
        "name" to e.name,
        "poster" to e.poster,
        "background" to e.background,
        "genres" to e.genres,
        "season" to e.season,
        "episode" to e.episode,
        "epTitle" to e.epTitle,
        "pos" to e.pos,
        "dur" to e.dur,
        "t" to e.t,
        "done" to e.done,
        "releaseInfo" to e.releaseInfo,
        "ageRating" to e.ageRating,
        "videoId" to e.videoId,
        "updatedAt" to e.effectiveUpdatedAt(),
        "completedAt" to e.completedAt,
    )

    @Suppress("UNCHECKED_CAST")
    private fun anyMap(v: Any?): Map<String, Any?>? = (v as? Map<*, *>)?.let { m ->
        val out = LinkedHashMap<String, Any?>(m.size)
        m.forEach { (k, x) -> if (k is String) out[k] = x }
        out
    }

    private fun anyList(v: Any?): List<Any?>? = v as? List<*>

    private fun str(m: Map<String, Any?>, key: String): String? = m[key] as? String

    private fun long(m: Map<String, Any?>, key: String): Long? = when (val v = m[key]) {
        is Number -> v.toLong()
        else -> null
    }

    private fun int(m: Map<String, Any?>, key: String): Int? = when (val v = m[key]) {
        is Number -> v.toInt()
        else -> null
    }

    private fun bool(m: Map<String, Any?>, key: String): Boolean? = m[key] as? Boolean

    private fun strings(v: Any?): List<String> = anyList(v).orEmpty().mapNotNull { it as? String }

    private fun savedFromMap(m: Map<String, Any?>): SavedTitle? {
        val id = str(m, "id") ?: return null
        val type = str(m, "type") ?: "movie"
        val name = str(m, "name") ?: id
        return normalizeSaved(
            SavedTitle(
                id = id,
                type = type,
                name = name,
                poster = str(m, "poster"),
                background = str(m, "background"),
                genres = strings(m["genres"]),
                releaseInfo = str(m, "releaseInfo"),
                ageRating = str(m, "ageRating"),
            ),
        )
    }

    private fun watchFromMap(m: Map<String, Any?>, key: String): WatchEntry? {
        val id = str(m, "id") ?: return null
        val type = str(m, "type") ?: "movie"
        val name = str(m, "name") ?: id
        val t = long(m, "t") ?: 0L
        val updatedAt = (long(m, "updatedAt") ?: 0L).takeIf { it > 0L } ?: t
        val done = bool(m, "done") ?: false
        val completedAt = long(m, "completedAt")
        return normalizeWatch(
            WatchEntry(
                key = key,
                id = id,
                type = type,
                name = name,
                poster = str(m, "poster"),
                background = str(m, "background"),
                genres = strings(m["genres"]),
                season = int(m, "season") ?: 0,
                episode = int(m, "episode") ?: 0,
                epTitle = str(m, "epTitle") ?: "",
                pos = long(m, "pos") ?: 0L,
                dur = long(m, "dur") ?: 0L,
                t = t,
                done = done,
                releaseInfo = str(m, "releaseInfo"),
                ageRating = str(m, "ageRating"),
                videoId = str(m, "videoId") ?: "",
                updatedAt = updatedAt,
                completedAt = completedAt,
            ),
        )
    }

    /** Campos de payload de um documento (sem `key`, `deleted`, `schemaVersion` e `updatedAt`). */
    fun encodePayload(payload: CloudPayload): Map<String, Any?> {
        val p = normalize(payload)
        return when (p) {
            is CloudPayload.ProfileName -> linkedMapOf("name" to p.name)
            is CloudPayload.History -> watchToMap(p.entry)
            is CloudPayload.Saved -> savedToMap(p.item)
            is CloudPayload.Rating -> linkedMapOf("value" to p.value, "title" to savedToMap(p.title))
            is CloudPayload.Trailer -> savedToMap(p.item)
            is CloudPayload.Preference -> linkedMapOf("value" to p.value)
        }
    }

    fun decodePayload(kind: CloudItemKind, key: String, data: Map<String, Any?>): CloudPayload? = when (kind) {
        CloudItemKind.PROFILE -> str(data, "name")?.let { CloudPayload.ProfileName(it.take(20)) }
        CloudItemKind.HISTORY -> watchFromMap(data, key)?.let { CloudPayload.History(it) }
        CloudItemKind.SAVED -> savedFromMap(data)?.let { CloudPayload.Saved(it) }
        CloudItemKind.RATING -> {
            val v = int(data, "value")
            val title = anyMap(data["title"])?.let { savedFromMap(it) }
            if (v == null || v !in setOf(-1, 1, 2) || title == null) null
            else CloudPayload.Rating(v, title)
        }
        CloudItemKind.TRAILER -> savedFromMap(data)?.let { CloudPayload.Trailer(it) }
        CloudItemKind.PREFERENCE -> str(data, "value")?.let { CloudPayload.Preference(it) }
    }

    /** Converte um documento remoto; retorna null se esquema desconhecido ou chave divergente. */
    fun decodeRecord(
        kind: CloudItemKind,
        expectedKey: String,
        data: Map<String, Any?>,
        updatedAt: Long,
    ): CloudRecord? {
        val version = long(data, "schemaVersion") ?: return null
        if (version != CloudSchema.VERSION) return null
        val key = str(data, "key") ?: return null
        if (key != expectedKey) return null
        val deleted = bool(data, "deleted") ?: false
        val payload = if (deleted) null else decodePayload(kind, key, data) ?: return null
        return CloudRecord(
            ref = CloudItemRef(kind, key),
            updatedAt = updatedAt,
            deleted = deleted,
            payload = payload,
        )
    }

    // ---------------------------------------------------------------- fingerprint

    private fun addStr(sb: StringBuilder, s: String?) {
        if (s == null) sb.append("N;") else sb.append(s.length).append(':').append(s).append(';')
    }

    private fun addLong(sb: StringBuilder, v: Long?) {
        if (v == null) sb.append("N;") else sb.append('L').append(v).append(';')
    }

    private fun addInt(sb: StringBuilder, v: Int?) {
        if (v == null) sb.append("N;") else sb.append('I').append(v).append(';')
    }

    private fun addBool(sb: StringBuilder, v: Boolean?) {
        if (v == null) sb.append("N;") else sb.append(if (v) "T;" else "F;")
    }

    private fun addList(sb: StringBuilder, list: List<String>?) {
        if (list == null) {
            sb.append("N;")
            return
        }
        sb.append('[').append(list.size).append(']')
        list.forEach { addStr(sb, it) }
        sb.append(']')
    }

    private fun addSaved(sb: StringBuilder, s: SavedTitle) {
        addStr(sb, s.id)
        addStr(sb, s.type)
        addStr(sb, s.name)
        addStr(sb, s.poster)
        addStr(sb, s.background)
        addList(sb, s.genres)
        addStr(sb, s.releaseInfo)
        addStr(sb, s.ageRating)
    }

    private fun addWatch(sb: StringBuilder, e: WatchEntry) {
        addStr(sb, e.key)
        addStr(sb, e.id)
        addStr(sb, e.type)
        addStr(sb, e.name)
        addStr(sb, e.poster)
        addStr(sb, e.background)
        addList(sb, e.genres)
        addInt(sb, e.season)
        addInt(sb, e.episode)
        addStr(sb, e.epTitle)
        addLong(sb, e.pos)
        addLong(sb, e.dur)
        addLong(sb, e.t)
        addBool(sb, e.done)
        addStr(sb, e.releaseInfo)
        addStr(sb, e.ageRating)
        addStr(sb, e.videoId)
        addLong(sb, e.updatedAt)
        addLong(sb, e.completedAt)
    }

    /** Impressão canônica do payload (inclui o tipo lógico). Nunca inclui timestamp do servidor. */
    fun fingerprint(kind: CloudItemKind, deleted: Boolean, payload: CloudPayload?): String {
        if (deleted || payload == null) return CloudSchema.FINGERPRINT_TOMBSTONE
        val sb = StringBuilder()
        sb.append(kind.name).append('#')
        when (val p = normalize(payload)) {
            is CloudPayload.ProfileName -> addStr(sb, p.name)
            is CloudPayload.History -> addWatch(sb, p.entry)
            is CloudPayload.Saved -> addSaved(sb, p.item)
            is CloudPayload.Rating -> {
                addInt(sb, p.value)
                addSaved(sb, p.title)
            }
            is CloudPayload.Trailer -> addSaved(sb, p.item)
            is CloudPayload.Preference -> addStr(sb, p.value)
        }
        return CloudSchema.sha256Hex(sb.toString())
    }

    fun fingerprint(record: CloudRecord): String =
        if (record.deleted || record.payload == null) CloudSchema.FINGERPRINT_TOMBSTONE
        else fingerprint(record.ref.kind, false, record.payload)

    // ---------------------------------------------------------------- snapshot local

    /** Preferências efetivas: allowlist do ProfilePrefs + listas derivadas do UserData. */
    fun effectivePrefs(snapshot: LocalProfileSnapshot): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (key in CloudSchema.PREFERENCE_KEYS) {
            out[key] = when (key) {
                "adtitles" -> truncateTitleLines(
                    snapshot.userData.adTitles.filter { it.isNotBlank() }.sorted().joinToString("\n"),
                    CloudSchema.LARGE_PREF_MAX,
                )
                "adofftitles" -> truncateTitleLines(
                    snapshot.userData.adOffTitles.filter { it.isNotBlank() }.sorted().joinToString("\n"),
                    CloudSchema.LARGE_PREF_MAX,
                )
                else -> {
                    val raw = snapshot.prefs[key] ?: CloudSchema.defaultPreference(key)
                    // Normaliza códigos legados (pt-BR, Portuguese, off) e nunca deixa
                    // valor corrompido/fora do contrato envenenar o push.
                    val canonical = canonicalSyncPreference(key, raw)
                    if (canonical != null && CloudSchema.isValidPreferenceValue(key, canonical)) canonical
                    else CloudSchema.defaultPreference(key)
                }
            }
        }
        return out
    }

    /**
     * Corta listas de títulos em fronteira de linha (nunca no meio de um título) para caber
     * no limite do documento. Se nem a primeira linha couber, ela é limitada ao tamanho máximo.
     */
    private fun truncateTitleLines(value: String, max: Int): String {
        if (value.length <= max) return value
        val sb = StringBuilder()
        for (line in value.split('\n')) {
            if (line.isEmpty()) continue
            val needed = if (sb.isEmpty()) line.length else line.length + 1
            if (sb.length + needed > max) break
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(line)
        }
        return if (sb.isEmpty()) value.take(max) else sb.toString()
    }

    fun parseTitleList(value: String): Set<String> =
        value.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun savedKey(s: SavedTitle): String = s.canonicalStateKey()

    private fun bestOf(current: CloudPayload?, candidate: CloudPayload?): CloudPayload? {
        if (current == null) return candidate
        if (candidate == null) return current
        val a = fingerprint(candidate.kind(), false, candidate)
        val b = fingerprint(current.kind(), false, current)
        return if (a > b) candidate else current
    }

    /**
     * Estado lógico local completo (perfil, histórico, lista, avaliações, trailers e
     * preferências allowlist). PIN, avatar/foto, buscas, downloads e caches nunca entram.
     */
    fun localItems(snapshot: LocalProfileSnapshot): Map<CloudItemRef, CloudPayload> {
        val out = LinkedHashMap<CloudItemRef, CloudPayload>()
        val profileRef = CloudItemRef(CloudItemKind.PROFILE, snapshot.profileId)
        out[profileRef] = CloudPayload.ProfileName(snapshot.name)

        val ud = snapshot.userData
        for (raw in ud.history.values) {
            val e = normalizeWatch(raw)
            val key = e.copy(key = "").canonicalHistoryKey().take(CloudSchema.MAX_KEY_LEN)
            val entry = e.copy(key = key)
            val ref = CloudItemRef(CloudItemKind.HISTORY, key)
            val next = bestOf(out[ref], CloudPayload.History(entry))
            if (next != null) out[ref] = next
        }
        for (raw in ud.list) {
            val s = normalizeSaved(raw)
            val key = savedKey(s).take(CloudSchema.MAX_KEY_LEN)
            val ref = CloudItemRef(CloudItemKind.SAVED, key)
            val next = bestOf(out[ref], CloudPayload.Saved(s))
            if (next != null) out[ref] = next
        }
        for (raw in ud.trailers) {
            val s = normalizeSaved(raw)
            val key = savedKey(s).take(CloudSchema.MAX_KEY_LEN)
            val ref = CloudItemRef(CloudItemKind.TRAILER, key)
            val next = bestOf(out[ref], CloudPayload.Trailer(s))
            if (next != null) out[ref] = next
        }
        val titles = HashMap<String, SavedTitle>()
        (ud.ratedTitles + ud.list + ud.trailers).forEach { s ->
            val n = normalizeSaved(s)
            titles[n.canonicalStateKey()] = n
        }
        for ((rawKey, value) in ud.ratings) {
            if (value !in setOf(-1, 1, 2)) continue
            val key = normalizeStateKey(rawKey).take(CloudSchema.MAX_KEY_LEN)
            val title = titles[key] ?: normalizeSaved(
                SavedTitle(id = rawKey, type = "movie", name = rawKey, poster = null, background = null, genres = emptyList()),
            )
            val ref = CloudItemRef(CloudItemKind.RATING, key)
            val next = bestOf(out[ref], CloudPayload.Rating(value, title))
            if (next != null) out[ref] = next
        }
        val prefs = effectivePrefs(snapshot)
        for (key in CloudSchema.PREFERENCE_KEYS) {
            val value = (prefs[key] ?: CloudSchema.defaultPreference(key)).take(CloudSchema.preferenceMax(key))
            val ref = CloudItemRef(CloudItemKind.PREFERENCE, key)
            out[ref] = CloudPayload.Preference(value)
        }
        return out
    }

    // ---------------------------------------------------------------- aplicação remota

    private fun replaceSaved(list: List<SavedTitle>, item: SavedTitle): List<SavedTitle> {
        val key = item.canonicalStateKey()
        val out = list.filterNot { it.canonicalStateKey() == key }.toMutableList()
        out += item
        return out.sortedBy { it.canonicalStateKey() }
    }

    private fun removeSaved(list: List<SavedTitle>, key: String): List<SavedTitle> =
        list.filterNot { it.canonicalStateKey() == key }

    /** Aplica um item remoto ao snapshot local; tombstones removem o item local. */
    fun applyRemoteItem(snapshot: LocalProfileSnapshot, record: CloudRecord): LocalProfileSnapshot {
        val ref = record.ref
        val payload = record.payload
        if (ref.kind == CloudItemKind.PROFILE) {
            if (!record.deleted && payload is CloudPayload.ProfileName) {
                val name = payload.name
                return snapshot.copy(name = name, userData = snapshot.userData.copy(name = name))
            }
            return snapshot
        }
        val ud = snapshot.userData
        when (ref.kind) {
            CloudItemKind.HISTORY -> {
                val hist = LinkedHashMap(ud.history)
                // Casa tanto pela chave exata quanto pela chave canônica: históricos
                // legados podem estar salvos com chave antiga (ex.: "tt1234567").
                fun equivalent(v: WatchEntry): Boolean =
                    v.key == ref.key || v.copy(key = "").canonicalHistoryKey() == ref.key
                if (record.deleted) {
                    ud.history.keys.filter { k -> k == ref.key || ud.history[k]?.let(::equivalent) == true }
                        .forEach { hist.remove(it) }
                    return snapshot.copy(userData = ud.copy(history = hist))
                }
                val p = payload as? CloudPayload.History ?: return snapshot
                val entry = p.entry.copy(key = ref.key)
                ud.history.keys.filter { k -> k == ref.key || ud.history[k]?.let(::equivalent) == true }
                    .forEach { hist.remove(it) }
                hist[ref.key] = entry
                return snapshot.copy(userData = ud.copy(history = hist))
            }
            CloudItemKind.SAVED -> {
                val list = if (record.deleted) removeSaved(ud.list, ref.key)
                else (payload as? CloudPayload.Saved)?.let { replaceSaved(ud.list, it.item) } ?: return snapshot
                return snapshot.copy(userData = ud.copy(list = list))
            }
            CloudItemKind.TRAILER -> {
                val list = if (record.deleted) removeSaved(ud.trailers, ref.key)
                else (payload as? CloudPayload.Trailer)?.let { replaceSaved(ud.trailers, it.item) } ?: return snapshot
                return snapshot.copy(userData = ud.copy(trailers = list))
            }
            CloudItemKind.RATING -> {
                val ratings = LinkedHashMap(ud.ratings)
                var rated = ud.ratedTitles
                if (record.deleted) {
                    ratings.keys.filter { normalizeStateKey(it) == ref.key || it == ref.key }.forEach { ratings.remove(it) }
                    rated = removeSaved(rated, ref.key)
                } else {
                    val p = payload as? CloudPayload.Rating ?: return snapshot
                    ratings.keys.filter { normalizeStateKey(it) == ref.key || it == ref.key }.forEach { ratings.remove(it) }
                    ratings[ref.key] = p.value
                    rated = replaceSaved(rated, p.title)
                }
                return snapshot.copy(userData = ud.copy(ratings = ratings, ratedTitles = rated.sortedBy { it.canonicalStateKey() }))
            }
            CloudItemKind.PREFERENCE -> {
                val key = ref.key
                if (!CloudSchema.isPreferenceKey(key)) return snapshot
                val prefs = LinkedHashMap(snapshot.prefs)
                when (key) {
                    "adtitles" -> {
                        val set = if (record.deleted) {
                            emptySet()
                        } else {
                            val value = (payload as? CloudPayload.Preference)?.value ?: return snapshot
                            if (!CloudSchema.isValidPreferenceValue(key, value)) return snapshot
                            parseTitleList(value)
                        }
                        val off = ud.adOffTitles
                        return snapshot.copy(userData = ud.copy(adTitles = set.filterNot { it in off }.toSet()))
                    }
                    "adofftitles" -> {
                        val set = if (record.deleted) {
                            emptySet()
                        } else {
                            val value = (payload as? CloudPayload.Preference)?.value ?: return snapshot
                            if (!CloudSchema.isValidPreferenceValue(key, value)) return snapshot
                            parseTitleList(value)
                        }
                        return snapshot.copy(
                            userData = ud.copy(
                                adOffTitles = set,
                                adTitles = ud.adTitles.filterNot { it in set }.toSet(),
                            ),
                        )
                    }
                    else -> {
                        if (record.deleted) {
                            prefs.remove(key)
                        } else {
                            val value = (payload as? CloudPayload.Preference)?.value ?: return snapshot
                            if (!CloudSchema.isValidPreferenceValue(key, value)) return snapshot
                            prefs[key] = value.take(CloudSchema.preferenceMax(key))
                        }
                        return snapshot.copy(prefs = prefs)
                    }
                }
            }
            CloudItemKind.PROFILE -> return snapshot
        }
        return snapshot
    }

    /** Valor padrão lógico de uma preferência (usado após tombstone remoto). */
    fun defaultPreferencePayload(key: String): CloudPayload =
        CloudPayload.Preference(if (key in CloudSchema.LARGE_PREFERENCE_KEYS) "" else CloudSchema.defaultPreference(key))

    /** Aplica todos os itens remotos; preserva ordem determinística nas listas. */
    fun applyRemoteSnapshot(snapshot: LocalProfileSnapshot, remote: RemoteProfileSnapshot): LocalProfileSnapshot {
        var cur = snapshot
        for (record in remote.items.values.sortedBy { it.ref.storageKey }) {
            cur = applyRemoteItem(cur, record)
        }
        val profile = remote.profile
        if (profile != null && !profile.deleted) cur = applyRemoteItem(cur, profile)
        return cur
    }

    /** Nome de exibição vindo do snapshot remoto, ou null se o perfil remoto não existe/foi apagado. */
    fun remoteProfileName(remote: RemoteProfileSnapshot): String? {
        val p = remote.profile ?: return null
        if (p.deleted) return null
        return (p.payload as? CloudPayload.ProfileName)?.name
    }

    /** Perfil remoto foi apagado (tombstone). */
    fun remoteProfileDeleted(remote: RemoteProfileSnapshot): Boolean = remote.profile?.deleted == true

    /** Snapshot local é equivalente ao remoto para fins de diagnóstico/testes. */
    fun isSameLogicalState(a: LocalProfileSnapshot, b: LocalProfileSnapshot): Boolean {
        val ia = localItems(a)
        val ib = localItems(b)
        if (ia.keys != ib.keys) return false
        for ((ref, pa) in ia) {
            val pb = ib[ref] ?: return false
            if (fingerprint(ref.kind, false, pa) != fingerprint(ref.kind, false, pb)) return false
        }
        return true
    }
}
