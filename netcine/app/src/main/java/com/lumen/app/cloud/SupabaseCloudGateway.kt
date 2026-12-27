package com.lumen.app.cloud

import com.lumen.app.ProfileIdentity
import com.lumen.app.SavedTitle
import com.lumen.app.WatchEntry
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gateway Supabase (PostgREST + RPCs SQL) do contrato [CloudGateway].
 *
 * - Leituras usam `GET /rest/v1/cloud_items` e `cloud_devices`; a RLS do servidor
 *   restringe cada conta às próprias linhas e o gateway também recusa UID diferente
 *   da sessão autenticada.
 * - Leituras decodificam com [CloudCodec]; documento existente com esquema
 *   desconhecido/inválido lança `remote_schema` em [pullProfile] e é ignorado
 *   (KeepRemote) em [pushChanges], sem nunca sobrescrever.
 * - [pushChanges] relê o snapshot do perfil, decide com [CloudConflictResolver] e
 *   envia os vencedores para a RPC `cloud_push_changes`, que aplica compare-and-set
 *   por `updated_at` em transação. Se outro aparelho gravou no meio, a RPC devolve
 *   conflitos, nada é gravado e o lote é relido/reaplicado (até 5 tentativas).
 * - Escritas diretas nas tabelas são revogadas; toda mutação passa pelas RPCs
 *   `security definer` que validam o contrato completo e usam `auth.uid()`.
 */
internal class SupabaseCloudGateway(
    private val http: SupabaseHttpClient,
    private val auth: SupabaseAuthRepository,
) : CloudGateway {

    override suspend fun listProfiles(uid: String): List<CloudRecord> {
        requireOwnUid(uid)
        val rows = fetchItems(uid, profileId = null, kind = CloudItemKind.PROFILE)
        return rows.mapNotNull { row ->
            val profileId = row.optString("profile_id", "")
            if (!ProfileIdentity.isValidId(profileId)) return@mapNotNull null
            if (row.optString("doc_id", "") != profileId || row.optString("key", "") != profileId) {
                return@mapNotNull null
            }
            decodeRow(CloudItemKind.PROFILE, profileId, row)
        }.sortedWith(compareBy<CloudRecord> { it.ref.key }.thenBy { it.updatedAt })
    }

    override suspend fun pullProfile(uid: String, profileId: String): RemoteProfileSnapshot {
        requireOwnUid(uid)
        requireProfileId(profileId)
        val rows = fetchItems(uid, profileId = profileId, kind = null)
        var profile: CloudRecord? = null
        val items = LinkedHashMap<CloudItemRef, CloudRecord>()
        for (row in rows) {
            val kind = runCatching { CloudItemKind.valueOf(row.optString("kind", "")) }.getOrNull()
                ?: throw unknownSchema()
            if (kind == CloudItemKind.PROFILE) {
                if (row.optString("doc_id", "") != profileId || row.optString("key", "") != profileId) {
                    throw unknownSchema()
                }
                val record = decodeRow(kind, profileId, row) ?: throw unknownSchema()
                profile = record
            } else {
                val key = row.optString("key", "")
                val docId = row.optString("doc_id", "")
                val expectedDoc = expectedDocId(kind, key)
                if (key.isEmpty() || key.length > CloudSchema.MAX_KEY_LEN || docId != expectedDoc) {
                    throw unknownSchema()
                }
                if (kind == CloudItemKind.PREFERENCE && !CloudSchema.isPreferenceKey(key)) {
                    throw unknownSchema()
                }
                val record = decodeRow(kind, key, row) ?: throw unknownSchema()
                items[record.ref] = record
            }
        }
        return RemoteProfileSnapshot(profile = profile, items = items)
    }

    override suspend fun pushChanges(
        uid: String,
        profileId: String,
        changes: List<CloudLocalChange>,
        resolver: CloudConflictResolver,
    ): CloudPushResult {
        requireOwnUid(uid)
        requireProfileId(profileId)
        if (changes.isEmpty()) return CloudPushResult()
        val conflicts = ArrayList<CloudConflictInfo>()
        var written = 0
        for (chunk in changes.chunked(MAX_BATCH)) {
            val result = pushChunk(uid, profileId, chunk, resolver)
            conflicts.addAll(result.conflicts)
            written += result.written
        }
        return CloudPushResult(records = emptyMap(), conflicts = conflicts, written = written)
    }

    private suspend fun pushChunk(
        uid: String,
        profileId: String,
        chunk: List<CloudLocalChange>,
        resolver: CloudConflictResolver,
    ): CloudPushResult {
        for (attempt in 0 until MAX_CAS_ATTEMPTS) {
            val rows = fetchPushState(profileId, chunk)
            val state = decodePushState(rows, profileId)
            // Conflitos são calculados contra o snapshot consistente desta tentativa; se o
            // CAS da RPC falhar, o estado mudou e tudo é relido/reaplicado do zero.
            val conflicts = ArrayList<CloudConflictInfo>()
            val pending = ArrayList<PendingWrite>()

            for (change in chunk) {
                val ref = change.ref
                if (ref.kind == CloudItemKind.PROFILE) {
                    if (ref.key != profileId) throw invalidData()
                    // Esquema desconhecido: nunca sobrescreve.
                    if (state.profileInvalid) continue
                    val resolution = resolver.resolve(change, state.profile)
                    resolution.conflict?.let { conflicts += it }
                    val decision = resolution.decision
                    if (decision is CloudConflictDecision.WriteLocal) {
                        pending += PendingWrite(
                            kind = ref.kind,
                            docId = profileId,
                            key = profileId,
                            deleted = decision.deleted,
                            payload = decision.payload,
                            baseVersion = state.profile?.updatedAt ?: 0L,
                        )
                    }
                    continue
                }
                // Perfil remoto apagado (tombstone) ou desconhecido: itens ficam como estão.
                if (state.blockItemWrites) continue
                if (ref.kind == CloudItemKind.PREFERENCE && !CloudSchema.isPreferenceKey(ref.key)) {
                    throw invalidData()
                }
                if (ref.key.isEmpty() || ref.key.length > CloudSchema.MAX_KEY_LEN) throw invalidData()
                val docId = expectedDocId(ref.kind, ref.key)
                val remote = state.items[itemKey(ref.kind, docId)]
                if (remote != null) {
                    // Linha existente que não decodifica (esquema futuro/adulterado): KeepRemote.
                    if (remote.optString("key", "") != ref.key) continue
                    val decoded = decodeRow(ref.kind, ref.key, remote)
                    if (decoded == null) continue
                    val resolution = resolver.resolve(change, decoded)
                    resolution.conflict?.let { conflicts += it }
                    val decision = resolution.decision
                    if (decision is CloudConflictDecision.WriteLocal) {
                        pending += PendingWrite(
                            kind = ref.kind,
                            docId = docId,
                            key = ref.key,
                            deleted = decision.deleted,
                            payload = decision.payload,
                            baseVersion = decoded.updatedAt,
                        )
                    }
                } else {
                    val resolution = resolver.resolve(change, null)
                    resolution.conflict?.let { conflicts += it }
                    val decision = resolution.decision
                    if (decision is CloudConflictDecision.WriteLocal) {
                        pending += PendingWrite(
                            kind = ref.kind,
                            docId = docId,
                            key = ref.key,
                            deleted = decision.deleted,
                            payload = decision.payload,
                            baseVersion = 0L,
                        )
                    }
                }
            }

            if (pending.isEmpty()) {
                return CloudPushResult(conflicts = conflicts, written = 0)
            }

            val rpcChanges = JSONArray()
            for (write in pending) {
                rpcChanges.put(
                    JSONObject()
                        .put("kind", write.kind.name)
                        .put("doc_id", write.docId)
                        .put("key", write.key)
                        .put("base_version", write.baseVersion)
                        .put("schema_version", CloudSchema.VERSION)
                        .put("deleted", write.deleted)
                        .put(
                            "payload",
                            if (write.deleted) JSONObject.NULL
                            else encodePayloadJson(write.kind, write.key, write.payload),
                        ),
                )
            }
            val res = rpc(
                "cloud_push_changes",
                JSONObject().put("p_profile_id", profileId).put("p_changes", rpcChanges),
            )
            requireOk(res)
            val body = res.json() ?: throw serverError()
            val serverConflicts = body.optJSONArray("conflicts")
            if (serverConflicts != null && serverConflicts.length() > 0) {
                // Compare-and-set falhou: outro aparelho gravou entre a leitura e a RPC.
                // Nada foi aplicado; relê o estado e reaplica a política (tentativa seguinte).
                continue
            }
            val applied = body.optJSONArray("applied")?.length() ?: 0
            return CloudPushResult(conflicts = conflicts, written = applied)
        }
        throw CloudException(
            "unavailable",
            "Muitas alterações simultâneas neste perfil. Tente novamente em instantes.",
        )
    }

    override suspend fun deleteAccountData(uid: String) {
        requireOwnUid(uid)
        val res = rpc("cloud_delete_account_data", JSONObject())
        requireOk(res)
    }

    override suspend fun upsertDevice(uid: String, device: CloudDevice) {
        requireOwnUid(uid)
        validateDevice(device)
        val res = rpc(
            "cloud_upsert_device",
            JSONObject()
                .put("p_device_id", device.deviceId)
                .put("p_label", device.label)
                .put("p_platform", device.platform),
        )
        requireOk(res)
    }

    override suspend fun listDevices(uid: String): List<CloudDevice> {
        requireOwnUid(uid)
        val out = ArrayList<CloudDevice>()
        var offset = 0
        var pages = 0
        while (true) {
            if (++pages > MAX_PAGES) throw serverError()
            val res = restGet(
                "rest/v1/cloud_devices",
                listOf(
                    "user_id" to "eq.$uid",
                    "select" to "device_id,label,platform,schema_version,created_at,updated_at,revoked",
                    "order" to "device_id.asc",
                    "limit" to PAGE_SIZE.toString(),
                    "offset" to offset.toString(),
                ),
            )
            requireOk(res)
            val arr = res.jsonArray() ?: break
            if (arr.length() == 0) break
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                decodeDevice(row)?.let { out += it }
            }
            offset += arr.length()
        }
        return out.sortedBy { it.deviceId }
    }

    override suspend fun revokeDevice(uid: String, deviceId: String) {
        requireOwnUid(uid)
        requireDeviceId(deviceId)
        val res = rpc("cloud_revoke_device", JSONObject().put("p_device_id", deviceId))
        requireOk(res)
    }

    override suspend fun removeDevice(uid: String, deviceId: String) {
        requireOwnUid(uid)
        requireDeviceId(deviceId)
        val res = rpc("cloud_remove_device", JSONObject().put("p_device_id", deviceId))
        requireOk(res)
    }

    // ---------------------------------------------------------------- HTTP

    /**
     * Lê o perfil + apenas os documentos do lote atual via RPC (não baixa o perfil
     * inteiro a cada push). O perfil vem primeiro na lista, como no contrato antigo.
     */
    private suspend fun fetchPushState(profileId: String, chunk: List<CloudLocalChange>): List<JSONObject> {
        val refs = JSONArray()
        refs.put(JSONObject().put("kind", CloudItemKind.PROFILE.name).put("doc_id", profileId))
        val seen = HashSet<String>()
        seen += CloudItemKind.PROFILE.name + "|" + profileId
        for (change in chunk) {
            val ref = change.ref
            if (ref.kind == CloudItemKind.PROFILE) continue
            // Refs inválidas são tratadas depois (ou ignoradas se o perfil remoto é tombstone).
            if (ref.key.isEmpty() || ref.key.length > CloudSchema.MAX_KEY_LEN) continue
            if (ref.kind == CloudItemKind.PREFERENCE && !CloudSchema.isPreferenceKey(ref.key)) continue
            val docId = expectedDocId(ref.kind, ref.key)
            if (seen.add(ref.kind.name + "|" + docId)) {
                refs.put(JSONObject().put("kind", ref.kind.name).put("doc_id", docId))
            }
        }
        val res = rpc(
            "cloud_push_state",
            JSONObject().put("p_profile_id", profileId).put("p_refs", refs),
        )
        requireOk(res)
        val body = res.json() ?: throw serverError()
        val out = ArrayList<JSONObject>(refs.length())
        body.optJSONObject("profile")?.let { out += it }
        val arr = body.optJSONArray("items")
        if (arr != null) {
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out += it }
        }
        return out
    }

    /**
     * Lê todas as linhas do filtro, paginando com limit/offset. O PostgREST limita
     * cada resposta (max_rows, 1000 por padrão); sem paginar, perfis grandes seriam
     * truncados silenciosamente.
     */
    private suspend fun fetchItems(uid: String, profileId: String?, kind: CloudItemKind?): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var offset = 0
        var pages = 0
        while (true) {
            if (++pages > MAX_PAGES) throw serverError()
            val query = ArrayList<Pair<String, String>>()
            query += "user_id" to "eq.$uid"
            if (profileId != null) query += "profile_id" to "eq.$profileId"
            if (kind != null) query += "kind" to "eq.${kind.name}"
            query += "select" to "profile_id,kind,doc_id,key,schema_version,deleted,payload,updated_at"
            query += "order" to "kind.asc,doc_id.asc"
            query += "limit" to PAGE_SIZE.toString()
            query += "offset" to offset.toString()
            val res = restGet("rest/v1/cloud_items", query)
            requireOk(res)
            val arr = res.jsonArray() ?: break
            if (arr.length() == 0) break
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out += it }
            offset += arr.length()
        }
        return out
    }

    private suspend fun restGet(path: String, query: List<Pair<String, String>>): HttpResult =
        auth.authorizedRequest { token ->
            http.restRequest("GET", path, accessToken = token, query = query)
        }

    private suspend fun rpc(name: String, body: JSONObject): HttpResult =
        auth.authorizedRequest { token ->
            http.restRequest(
                "POST",
                "rest/v1/rpc/$name",
                accessToken = token,
                json = body,
                hasBody = true,
            )
        }

    private fun requireOk(res: HttpResult) {
        if (!res.ok) throw mapRestError(res)
    }

    private fun mapRestError(res: HttpResult): CloudException {
        val json = res.json()
        val message = json?.optString("message", "").orEmpty()
        val code = json?.optString("code", "").orEmpty()
        return when {
            res.code == 429 -> CloudException("too_many_requests", MSG_TOO_MANY)
            message == "permission_denied" || code == "42501" || res.code == 403 ->
                CloudException("permission_denied", MSG_PERMISSION_DENIED)
            message == "invalid_data" -> invalidData()
            message == "remote_schema" -> unknownSchema()
            message == "invalid_profile" -> CloudException("invalid_profile", "Perfil inválido.")
            message == "invalid_device" -> CloudException("invalid_device", MSG_INVALID_DEVICE)
            res.code == 401 -> CloudException("session_expired", MSG_SESSION_EXPIRED)
            else -> serverError()
        }
    }

    // ---------------------------------------------------------------- leitura

    private class PushState(
        val profile: CloudRecord?,
        val profileInvalid: Boolean,
        val blockItemWrites: Boolean,
        val items: Map<String, JSONObject>,
    )

    private fun decodePushState(rows: List<JSONObject>, profileId: String): PushState {
        var profile: CloudRecord? = null
        var profileInvalid = false
        val items = HashMap<String, JSONObject>()
        for (row in rows) {
            val kind = runCatching { CloudItemKind.valueOf(row.optString("kind", "")) }.getOrNull()
                ?: continue
            if (kind == CloudItemKind.PROFILE) {
                if (row.optString("doc_id", "") != profileId || row.optString("key", "") != profileId) {
                    profileInvalid = true
                    continue
                }
                val decoded = decodeRow(kind, profileId, row)
                if (decoded == null) profileInvalid = true else profile = decoded
            } else {
                val docId = row.optString("doc_id", "")
                items[itemKey(kind, docId)] = row
            }
        }
        return PushState(
            profile = profile,
            profileInvalid = profileInvalid,
            blockItemWrites = profileInvalid || profile?.deleted == true,
            items = items,
        )
    }

    private fun decodeRow(kind: CloudItemKind, expectedKey: String, row: JSONObject): CloudRecord? {
        val updatedAt = if (row.isNull("updated_at")) 0L else row.optLong("updated_at", 0L)
        if (updatedAt <= 0L) return null
        val data = HashMap<String, Any?>()
        data["schemaVersion"] = if (row.isNull("schema_version")) null else row.optLong("schema_version")
        data["key"] = if (row.isNull("key")) null else row.optString("key")
        data["deleted"] = if (row.isNull("deleted")) null else row.optBoolean("deleted")
        val payload = if (row.isNull("payload")) null else row.optJSONObject("payload")
        if (payload != null) {
            for ((name, value) in payload.toMap()) data[name] = value
            if (kind == CloudItemKind.HISTORY) {
                val entryUpdated = payload.opt("entryUpdatedAt") as? Number
                if (entryUpdated != null) {
                    data["updatedAt"] = entryUpdated.toLong()
                    data.remove("entryUpdatedAt")
                }
            }
        }
        return CloudCodec.decodeRecord(kind, expectedKey, data, updatedAt)
    }

    private fun decodeDevice(row: JSONObject): CloudDevice? {
        val deviceId = row.optString("device_id", "")
        if (deviceId.isEmpty() || deviceId.length > MAX_DEVICE_ID_LEN) return null
        val label = row.optString("label", "")
        if (label.isEmpty() || label.length > CloudSchema.MAX_DEVICE_LABEL) return null
        val platform = row.optString("platform", "")
        if (platform != "phone" && platform != "tv") return null
        val version = if (row.isNull("schema_version")) null else row.optLong("schema_version")
        if (version != CloudSchema.VERSION) return null
        if (row.isNull("revoked")) return null
        val revoked = row.optBoolean("revoked")
        val created = if (row.isNull("created_at")) 0L else row.optLong("created_at", 0L)
        val updated = if (row.isNull("updated_at")) 0L else row.optLong("updated_at", 0L)
        if (created <= 0L || updated <= 0L) return null
        return CloudDevice(
            deviceId = deviceId,
            label = label,
            platform = platform,
            createdAt = created,
            updatedAt = updated,
            revoked = revoked,
        )
    }

    // ---------------------------------------------------------------- escrita

    private data class PendingWrite(
        val kind: CloudItemKind,
        val docId: String,
        val key: String,
        val deleted: Boolean,
        val payload: CloudPayload?,
        val baseVersion: Long,
    )

    private fun encodePayloadJson(kind: CloudItemKind, key: String, payload: CloudPayload?): JSONObject {
        if (payload == null || payload.kind() != kind) throw invalidData()
        val normalized = CloudCodec.normalize(payload)
        if (!isPayloadValid(kind, key, normalized)) throw invalidData()
        val encoded = CloudCodec.encodePayload(normalized)
        val out = JSONObject()
        for ((name, value) in encoded) {
            if (value == null) continue
            // WatchEntry.updatedAt é o instante do progresso (payload), mas o contrato
            // reserva "updatedAt" para o timestamp do servidor; grava em "entryUpdatedAt".
            val outName = if (kind == CloudItemKind.HISTORY && name == "updatedAt") "entryUpdatedAt" else name
            out.put(outName, toJsonValue(value))
        }
        return out
    }

    private fun toJsonValue(value: Any): Any = when (value) {
        is List<*> -> JSONArray().also { arr -> value.forEach { arr.put(it) } }
        is Map<*, *> -> JSONObject().also { obj ->
            for ((k, v) in value) {
                if (k is String && v != null) obj.put(k, toJsonValue(v))
            }
        }
        else -> value
    }

    private fun isPayloadValid(kind: CloudItemKind, key: String, payload: CloudPayload): Boolean = when (payload) {
        is CloudPayload.ProfileName ->
            kind == CloudItemKind.PROFILE && payload.name.length in 1..20
        is CloudPayload.History ->
            kind == CloudItemKind.HISTORY && validHistoryForWrite(payload.entry)
        is CloudPayload.Saved ->
            kind == CloudItemKind.SAVED && validSavedForWrite(payload.item)
        is CloudPayload.Trailer ->
            kind == CloudItemKind.TRAILER && validSavedForWrite(payload.item)
        is CloudPayload.Rating ->
            kind == CloudItemKind.RATING && payload.value in RATING_VALUES && validSavedForWrite(payload.title)
        is CloudPayload.Preference ->
            kind == CloudItemKind.PREFERENCE &&
                CloudSchema.isPreferenceKey(key) &&
                CloudSchema.isValidPreferenceValue(key, payload.value)
    }

    private fun validHistoryForWrite(e: WatchEntry): Boolean =
        e.key.isNotEmpty() && e.key.length <= CloudSchema.MAX_KEY_LEN &&
            e.id.length in 1..CloudSchema.MAX_TITLE_ID &&
            e.type.length in 1..40 &&
            e.name.length in 1..CloudSchema.MAX_NAME_LEN &&
            fits(e.poster, CloudSchema.MAX_URL_LEN) &&
            fits(e.background, CloudSchema.MAX_URL_LEN) &&
            fits(e.releaseInfo, CloudSchema.MAX_URL_LEN) &&
            fits(e.ageRating, 40) &&
            e.genres.size <= CloudSchema.MAX_GENRES &&
            e.genres.all { it.isNotEmpty() && it.length <= CloudSchema.MAX_GENRE_LEN } &&
            e.season in 0..10000 &&
            e.episode in 0..10000 &&
            e.epTitle.length <= CloudSchema.MAX_EP_TITLE &&
            e.pos >= 0L && e.dur >= 0L && e.t >= 0L &&
            e.effectiveUpdatedAt() >= 0L &&
            e.videoId.length <= CloudSchema.MAX_VIDEO_ID &&
            (e.completedAt ?: 0L) >= 0L

    private fun validSavedForWrite(s: SavedTitle): Boolean =
        s.id.length in 1..CloudSchema.MAX_TITLE_ID &&
            s.type.length in 1..40 &&
            s.name.length in 1..CloudSchema.MAX_NAME_LEN &&
            fits(s.poster, CloudSchema.MAX_URL_LEN) &&
            fits(s.background, CloudSchema.MAX_URL_LEN) &&
            fits(s.releaseInfo, CloudSchema.MAX_URL_LEN) &&
            fits(s.ageRating, 40) &&
            s.genres.size <= CloudSchema.MAX_GENRES &&
            s.genres.all { it.isNotEmpty() && it.length <= CloudSchema.MAX_GENRE_LEN }

    private fun fits(value: String?, max: Int): Boolean = value == null || value.length <= max

    // ---------------------------------------------------------------- validações

    private fun requireOwnUid(uid: String) {
        if (uid.isBlank() || uid.contains('/')) {
            throw CloudException("invalid_user", "Conta inválida.")
        }
        val session = auth.currentSession()
            ?: throw CloudException("session_expired", MSG_SESSION_EXPIRED)
        if (session.uid != uid) {
            throw CloudException("permission_denied", MSG_PERMISSION_DENIED)
        }
    }

    private fun requireProfileId(profileId: String) {
        if (!ProfileIdentity.isValidId(profileId)) throw invalidProfile()
    }

    private fun requireDeviceId(deviceId: String) {
        if (deviceId.isBlank() || deviceId.length > MAX_DEVICE_ID_LEN) throw invalidDevice()
    }

    private fun validateDevice(device: CloudDevice) {
        requireDeviceId(device.deviceId)
        if (device.label.isEmpty() || device.label.length > CloudSchema.MAX_DEVICE_LABEL) throw invalidDevice()
        if (device.platform != "phone" && device.platform != "tv") throw invalidDevice()
    }

    private fun expectedDocId(kind: CloudItemKind, key: String): String =
        if (kind == CloudItemKind.PREFERENCE) key else CloudSchema.docIdFor(key)

    private fun itemKey(kind: CloudItemKind, docId: String): String = kind.name + "|" + docId

    private fun invalidProfile(): CloudException = CloudException("invalid_profile", "Perfil inválido.")

    private fun invalidDevice(): CloudException = CloudException("invalid_device", MSG_INVALID_DEVICE)

    private fun invalidData(): CloudException = CloudException("invalid_data", MSG_INVALID_DATA)

    private fun unknownSchema(): CloudException = CloudException("remote_schema", MSG_UNKNOWN_SCHEMA)

    private fun serverError(): CloudException = CloudException("server_error", MSG_GENERIC)

    private fun JSONObject.toMap(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>(length())
        val names = keys()
        while (names.hasNext()) {
            val name = names.next()
            out[name] = convertJson(get(name))
        }
        return out
    }

    private fun convertJson(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject -> value.toMap()
        is JSONArray -> (0 until value.length()).map { convertJson(value.opt(it)) }
        else -> value
    }

    private companion object {
        const val MAX_BATCH = 80
        const val MAX_CAS_ATTEMPTS = 5
        const val MAX_DEVICE_ID_LEN = 200
        const val PAGE_SIZE = 500
        const val MAX_PAGES = 400

        val RATING_VALUES = setOf(-1, 1, 2)

        const val MSG_PERMISSION_DENIED = "Sem permissão para acessar os dados desta conta."
        const val MSG_SESSION_EXPIRED = "Sua sessão expirou. Entre novamente para continuar."
        const val MSG_UNKNOWN_SCHEMA =
            "Há dados da conta em um formato mais novo ou inválido. Atualize o app; nada foi sobrescrito."
        const val MSG_GENERIC = "Não foi possível acessar os dados da conta. Tente novamente."
        const val MSG_INVALID_DATA = "Dados locais inválidos para sincronizar."
        const val MSG_INVALID_DEVICE = "Dados do dispositivo inválidos."
        const val MSG_TOO_MANY = "Muitas tentativas. Aguarde alguns minutos e tente novamente."
    }
}
