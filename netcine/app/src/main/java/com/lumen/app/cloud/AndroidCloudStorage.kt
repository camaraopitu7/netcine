package com.lumen.app.cloud

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.lumen.app.AppPrefs
import com.lumen.app.BuildConfig
import com.lumen.app.ProfileIdentity
import com.lumen.app.UserData
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class LinkProfileOutcome { LINKED, OTHER_ACCOUNT, STORAGE_FAILED }

/**
 * Armazenamento Android dos metadados da conta/nuvem em SharedPreferences própria
 * (`netcine_cloud_sync`, nunca misturada com dados de perfil). Guarda JSON versionado com
 * `commit()` atômico e tolera conteúdo corrompido (trata como ausente, sem apagar dados
 * locais do usuário). Nunca guarda PIN, senha, token, avatar/foto, buscas ou mídia.
 */
class AndroidCloudStorage(context: Context) :
    CloudSyncMetaStore,
    CloudConflictArchive,
    CloudMigrationBackup,
    CloudMigrationStateStore {

    private val prefs: SharedPreferences =
        AppPrefs.open(context.applicationContext ?: context, PREFS)

    private val lock = Any()

    // ---------------------------------------------------------------- chaves

    private fun metaKey(uid: String, profileId: String) = "meta|$uid|$profileId"
    private fun linksKey(uid: String) = "links|$uid"
    private fun pendingKey(uid: String) = "pending|$uid"
    private fun migrationKey(uid: String) = "migration|$uid"
    private val KEY_ACCOUNTS = "accounts"
    private val KEY_EVER_LINKED = "ever_linked"
    private val KEY_CONFLICTS = "conflicts"
    private val KEY_DEVICE_ID = "device_id"
    private val KEY_DEVICE_LABEL = "device_label"
    private val MAX_CONFLICTS = 50

    private fun backupKey(profileId: String) = "migration_backup_$profileId"

    // ---------------------------------------------------------------- metadados de sync

    override fun load(uid: String, profileId: String): ProfileSyncMeta? {
        val raw = prefs.getString(metaKey(uid, profileId), null) ?: return null
        if (raw.isBlank()) return null
        return runCatching { metaFromJson(JSONObject(raw), profileId) }.getOrNull()
    }

    /** true se existe metadado bruto para o par (mesmo corrompido/esquema desconhecido). */
    override fun hasMeta(uid: String, profileId: String): Boolean =
        !prefs.getString(metaKey(uid, profileId), null).isNullOrBlank()

    override fun save(uid: String, profileId: String, meta: ProfileSyncMeta): Boolean {
        return runCatching {
            val clean = meta.copy(schemaVersion = CloudSchema.VERSION.toInt())
            prefs.edit().putString(metaKey(uid, profileId), metaToJson(clean).toString()).commit()
        }.getOrDefault(false)
    }

    override fun remove(uid: String, profileId: String) {
        runCatching { prefs.edit().remove(metaKey(uid, profileId)).commit() }
    }

    private fun metaToJson(m: ProfileSyncMeta): JSONObject {
        val o = JSONObject()
        o.put("schemaVersion", m.schemaVersion)
        o.put("profileId", m.profileId)
        o.put("profileBaseVersion", m.profileBaseVersion)
        o.put("syncedName", m.syncedName)
        o.put("lastSyncAt", m.lastSyncAt)
        val items = JSONObject()
        for ((key, item) in m.items) {
            items.put(
                key,
                JSONObject()
                    .put("baseVersion", item.baseVersion)
                    .put("syncedFingerprint", item.syncedFingerprint),
            )
        }
        o.put("items", items)
        return o
    }

    private fun metaFromJson(o: JSONObject, expectedProfileId: String): ProfileSyncMeta? {
        val version = o.optInt("schemaVersion", 0)
        if (version !in 1..CloudSchema.VERSION.toInt()) return null
        val pid = o.optString("profileId", "")
        if (pid != expectedProfileId) return null
        val itemsObj = o.optJSONObject("items") ?: JSONObject()
        val items = LinkedHashMap<String, ItemSyncMeta>()
        val keys = itemsObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = itemsObj.optJSONObject(k) ?: continue
            items[k] = ItemSyncMeta(
                baseVersion = v.optLong("baseVersion", 0L),
                syncedFingerprint = v.optString("syncedFingerprint", ""),
            )
        }
        return ProfileSyncMeta(
            profileId = pid,
            profileBaseVersion = o.optLong("profileBaseVersion", 0L),
            syncedName = o.optString("syncedName", ""),
            items = items,
            lastSyncAt = o.optLong("lastSyncAt", 0L),
            schemaVersion = version,
        )
    }

    // ---------------------------------------------------------------- conflitos (locais)

    override fun archive(info: CloudConflictInfo, at: Long, uid: String) {
        synchronized(lock) {
            runCatching {
                val arr = conflictsArray()
                val next = conflictToJson(info, at, uid)
                // Retomada/retry pode reencontrar o mesmo conflito: não duplica o registro.
                var duplicate = false
                for (i in 0 until arr.length()) {
                    val old = arr.optJSONObject(i) ?: continue
                    if (old.optString("profileId") == next.optString("profileId") &&
                        old.optString("kind") == next.optString("kind") &&
                        old.optString("key") == next.optString("key") &&
                        old.optString("source") == next.optString("source") &&
                        old.optJSONObject("winner")?.toString() == next.optJSONObject("winner")?.toString() &&
                        old.opt("loser")?.toString() == next.opt("loser")?.toString()
                    ) {
                        duplicate = true
                        break
                    }
                }
                if (duplicate) return
                arr.put(next)
                while (arr.length() > MAX_CONFLICTS) arr.remove(0)
                prefs.edit().putString(KEY_CONFLICTS, arr.toString()).commit()
            }
        }
    }

    private fun conflictsArray(): JSONArray {
        val raw = prefs.getString(KEY_CONFLICTS, null) ?: return JSONArray()
        return runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
    }

    /**
     * Conta conflitos arquivados. Com [uid], considera apenas conflitos daquela conta
     * (isolamento: conflitos de outra conta no mesmo aparelho não aparecem na UI).
     */
    fun conflictCount(uid: String? = null): Int {
        val arr = conflictsArray()
        if (uid == null) return arr.length()
        var count = 0
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("uid") == uid) count++
        }
        return count
    }

    /**
     * Conflitos arquivados de um perfil/conta em formato sanitizado para a UI.
     * Nunca inclui PIN, avatar, buscas ou dados de outras contas/perfis.
     */
    fun conflictViews(profileId: String, uid: String): List<CloudConflictView> {
        if (!ProfileIdentity.isValidId(profileId) || uid.isBlank()) return emptyList()
        val arr = conflictsArray()
        val out = ArrayList<CloudConflictView>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("profileId") != profileId) continue
            if (item.optString("uid") != uid) continue
            val kind = runCatching { CloudItemKind.valueOf(item.optString("kind")) }.getOrNull() ?: continue
            val winnerObj = item.optJSONObject("winner")
            val loserObj = item.optJSONObject("loser")
            out += CloudConflictView(
                profileId = profileId,
                kind = kind,
                key = item.optString("key").take(300),
                source = item.optString("source").take(40),
                at = item.optLong("at", 0L),
                kept = conflictVersionSummary(kind, winnerObj),
                other = loserObj?.let { conflictVersionSummary(kind, it) },
            )
        }
        return out.sortedByDescending { it.at }
    }

    private fun conflictVersionSummary(kind: CloudItemKind, version: JSONObject?): String {
        if (version == null) return "Versão não disponível"
        if (version.optBoolean("deleted", false)) return "Versão excluída"
        val p = version.optJSONObject("payload") ?: return "Versão sem conteúdo"
        fun nameOrId(): String = p.optString("name").trim().take(60)
            .ifEmpty { p.optString("id").trim().take(60) }
            .ifEmpty { "Título" }
        return when (kind) {
            CloudItemKind.PROFILE -> {
                val n = p.optString("name").trim().take(20)
                if (n.isEmpty()) "Nome do perfil" else "Nome “$n”"
            }
            CloudItemKind.HISTORY -> {
                val s = p.optInt("season", 0)
                val e = p.optInt("episode", 0)
                val ep = if (s > 0 && e > 0) " (T${s}E$e)" else ""
                val done = if (p.optBoolean("done", false)) " · concluído" else ""
                "Progresso: ${nameOrId()}$ep$done"
            }
            CloudItemKind.SAVED -> "Minha lista: ${nameOrId()}"
            CloudItemKind.RATING -> {
                val title = p.optJSONObject("title")?.optString("name")?.trim()?.take(60)
                    ?.ifEmpty { "Título" } ?: "Título"
                "Avaliação ${p.optInt("value", 0)} · $title"
            }
            CloudItemKind.TRAILER -> "Trailer: ${nameOrId()}"
            CloudItemKind.PREFERENCE -> "Preferência alterada"
        }
    }

    /** Cópia bruta (sem PIN/avatar) para a exportação de dados. */
    fun conflictsJson(): JSONArray = runCatching { JSONArray(conflictsArray().toString()) }.getOrDefault(JSONArray())

    /**
     * Conflitos arquivados de um único perfil (para a exportação do perfil ativo).
     * Nunca inclui conflitos de outros perfis/contas no mesmo aparelho.
     */
    fun conflictsJson(profileId: String, uid: String? = null): JSONArray {
        if (!ProfileIdentity.isValidId(profileId)) return JSONArray()
        val source = conflictsArray()
        val out = JSONArray()
        for (i in 0 until source.length()) {
            val item = source.optJSONObject(i) ?: continue
            if (item.optString("profileId") != profileId) continue
            val entryUid = item.optString("uid")
            if (!uid.isNullOrBlank() && entryUid != uid) continue
            out.put(item)
        }
        return out
    }

    private fun conflictToJson(info: CloudConflictInfo, at: Long, uid: String = ""): JSONObject {
        val o = JSONObject()
        o.put("profileId", info.profileId)
        if (uid.isNotBlank()) o.put("uid", uid)
        o.put("kind", info.ref.kind.name)
        o.put("key", info.ref.key)
        o.put("source", info.source)
        o.put("at", at)
        o.put("winner", versionToJson(info.winner))
        o.put("loser", info.loser?.let { versionToJson(it) } ?: JSONObject.NULL)
        return o
    }

    private fun versionToJson(v: ConflictVersion): JSONObject {
        val o = JSONObject()
        o.put("deleted", v.deleted)
        val p = v.payload
        o.put("payload", if (v.deleted || p == null) JSONObject.NULL else payloadJson(p))
        return o
    }

    // ---------------------------------------------------------------- estado de migração (por UID)

    override fun loadMigrationState(uid: String): CloudMigrationState? {
        if (uid.isBlank() || uid.length > MAX_UID_LEN) return null
        val raw = prefs.getString(migrationKey(uid), null) ?: return null
        if (raw.isBlank() || raw.length > MAX_MIGRATION_STATE_CHARS) return null
        return runCatching { migrationStateFromJson(JSONObject(raw), uid) }.getOrNull()
    }

    override fun saveMigrationState(uid: String, state: CloudMigrationState): Boolean {
        if (uid.isBlank() || uid.length > MAX_UID_LEN) return false
        if (state.uid != uid) return false
        if (state.schemaVersion != MIGRATION_STATE_VERSION) return false
        if (state.items.size > MAX_MIGRATION_ITEMS) return false
        if (state.items.any { !ProfileIdentity.isValidId(it.profileId) }) return false
        if (state.items.map { it.profileId }.distinct().size != state.items.size) return false
        return runCatching {
            val json = migrationStateToJson(state).toString()
            if (json.length > MAX_MIGRATION_STATE_CHARS) return false
            prefs.edit().putString(migrationKey(uid), json).commit()
        }.getOrDefault(false)
    }

    override fun clearMigrationState(uid: String): Boolean {
        if (uid.isBlank()) return false
        return runCatching { prefs.edit().remove(migrationKey(uid)).commit() }.getOrDefault(false)
    }

    private fun migrationStateToJson(state: CloudMigrationState): JSONObject {
        val items = JSONArray()
        for (item in state.items) {
            val o = JSONObject()
            o.put("profileId", item.profileId)
            o.put("name", item.name.take(CloudSchema.MAX_NAME_LEN))
            o.put("classification", item.classification.name)
            o.put("status", item.status.name)
            if (item.lastError != null) o.put("lastError", CloudMigrationPlanner.sanitizeError(item.lastError) ?: "sync_failed")
            o.put("updatedAt", item.updatedAt)
            items.put(o)
        }
        return JSONObject()
            .put("schemaVersion", state.schemaVersion)
            .put("uid", state.uid)
            .put("createdAt", state.createdAt)
            .put("updatedAt", state.updatedAt)
            .put("items", items)
    }

    private fun migrationStateFromJson(o: JSONObject, expectedUid: String): CloudMigrationState? {
        if (o.optInt("schemaVersion", 0) != MIGRATION_STATE_VERSION) return null
        if (o.optString("uid", "") != expectedUid) return null
        val arr = o.optJSONArray("items") ?: return null
        if (arr.length() > MAX_MIGRATION_ITEMS) return null
        val items = ArrayList<CloudMigrationItem>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: return null
            val pid = item.optString("profileId", "")
            if (!ProfileIdentity.isValidId(pid) || !seen.add(pid)) return null
            val classification = runCatching {
                CloudMigrationClass.valueOf(item.optString("classification", ""))
            }.getOrNull() ?: return null
            val status = runCatching {
                CloudMigrationItemStatus.valueOf(item.optString("status", ""))
            }.getOrNull() ?: return null
            val rawName = item.optString("name", "").replace(Regex("[\\p{Cntrl}]"), " ").trim()
            val name = rawName.take(60)
            if (name.isEmpty()) return null
            val lastError = if (item.has("lastError") && !item.isNull("lastError")) {
                CloudMigrationPlanner.sanitizeError(item.optString("lastError", ""))
                    ?: "sync_failed"
            } else {
                null
            }
            items += CloudMigrationItem(
                profileId = pid,
                name = name,
                classification = classification,
                status = status,
                lastError = lastError,
                updatedAt = item.optLong("updatedAt", 0L).coerceAtLeast(0L),
            )
        }
        return CloudMigrationState(
            uid = expectedUid,
            items = items,
            createdAt = o.optLong("createdAt", 0L).coerceAtLeast(0L),
            updatedAt = o.optLong("updatedAt", 0L).coerceAtLeast(0L),
            schemaVersion = MIGRATION_STATE_VERSION,
        )
    }

    // ---------------------------------------------------------------- backup de migração

    override fun backupOnce(profileId: String, snapshot: LocalProfileSnapshot) {
        if (!ProfileIdentity.isValidId(profileId)) return
        synchronized(lock) {
            if (backupJson(profileId) != null) return
            runCatching {
                // Buscas são locais por definição e não entram no snapshot/backup.
                val ud = snapshot.userData.copy(profileId = profileId, searches = emptyList())
                val o = JSONObject()
                o.put("schemaVersion", CloudSchema.VERSION)
                o.put("profileId", profileId)
                o.put("name", snapshot.name)
                o.put("savedAt", System.currentTimeMillis())
                val udJson = ud.toJson().apply { remove("searches") }
                o.put("userData", udJson)
                val prefsObj = JSONObject()
                for (key in CloudSchema.PREFERENCE_KEYS) {
                    if (key in CloudSchema.LARGE_PREFERENCE_KEYS) continue
                    val v = snapshot.prefs[key] ?: CloudSchema.defaultPreference(key)
                    prefsObj.put(key, v.take(CloudSchema.preferenceMax(key)))
                }
                o.put("prefs", prefsObj)
                prefs.edit().putString(backupKey(profileId), o.toString()).commit()
            }
        }
    }

    override fun hasBackup(profileId: String): Boolean = backupJson(profileId) != null

    fun backupJson(profileId: String): JSONObject? {
        val raw = prefs.getString(backupKey(profileId), null) ?: return null
        if (raw.isBlank()) return null
        return runCatching {
            val o = JSONObject(raw)
            val v = o.optInt("schemaVersion", 0)
            if (v !in 1..CloudSchema.VERSION.toInt()) return null
            if (o.optString("profileId", "") != profileId) return null
            o
        }.getOrNull()
    }

    fun removeBackup(profileId: String) {
        if (!ProfileIdentity.isValidId(profileId)) return
        runCatching { prefs.edit().remove(backupKey(profileId)).commit() }
    }

    // ---------------------------------------------------------------- vínculos conta ↔ perfil

    private fun stringSet(key: String): LinkedHashSet<String> {
        val raw = prefs.getString(key, null) ?: return LinkedHashSet()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return LinkedHashSet()
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "")
            if (s.isNotBlank()) out += s
        }
        return out
    }

    private fun putStringSet(key: String, values: Set<String>): Boolean {
        val arr = JSONArray()
        values.forEach { arr.put(it) }
        return prefs.edit().putString(key, arr.toString()).commit()
    }

    fun knownAccounts(): Set<String> = synchronized(lock) { stringSet(KEY_ACCOUNTS) }

    /** true se algum perfil local já foi vinculado a alguma conta neste aparelho. */
    fun everLinked(): Boolean = prefs.getBoolean(KEY_EVER_LINKED, false)

    fun markAccountSeen(uid: String) {
        synchronized(lock) {
            val acc = stringSet(KEY_ACCOUNTS)
            if (acc.add(uid)) putStringSet(KEY_ACCOUNTS, acc)
        }
    }

    fun linkedProfiles(uid: String): Set<String> = synchronized(lock) { stringSet(linksKey(uid)) }

    /** UIDs (contas) aos quais este perfil local está vinculado no aparelho. */
    fun linkedAccountsForProfile(profileId: String): Set<String> {
        val out = LinkedHashSet<String>()
        for (uid in knownAccounts()) if (profileId in linkedProfiles(uid)) out += uid
        return out
    }

    /**
     * Vincula um perfil local a uma conta. Recusa se o perfil já estiver vinculado a outra
     * conta no aparelho (isolamento entre contas). Vínculo inexistente é idempotente.
     */
    fun linkProfile(uid: String, profileId: String): Boolean =
        linkProfileOutcome(uid, profileId) == LinkProfileOutcome.LINKED

    fun linkProfileOutcome(uid: String, profileId: String): LinkProfileOutcome {
        if (!ProfileIdentity.isValidId(profileId)) return LinkProfileOutcome.STORAGE_FAILED
        synchronized(lock) {
            for (other in stringSet(KEY_ACCOUNTS)) {
                if (other == uid) continue
                if (profileId in stringSet(linksKey(other))) return LinkProfileOutcome.OTHER_ACCOUNT
            }
            val links = stringSet(linksKey(uid))
            val acc = stringSet(KEY_ACCOUNTS)
            val accChanged = acc.add(uid)
            if (profileId in links && !accChanged) return LinkProfileOutcome.LINKED
            links.add(profileId)
            val okLinks = putStringSet(linksKey(uid), links)
            val okAcc = if (accChanged) putStringSet(KEY_ACCOUNTS, acc) else true
            if (!okLinks || !okAcc) return LinkProfileOutcome.STORAGE_FAILED
            if (!prefs.getBoolean(KEY_EVER_LINKED, false)) {
                prefs.edit().putBoolean(KEY_EVER_LINKED, true).commit()
            }
            return LinkProfileOutcome.LINKED
        }
    }

    /** true se o vínculo não existe mais (idempotente); false se a escrita falhou. */
    fun unlinkProfile(uid: String, profileId: String): Boolean {
        synchronized(lock) {
            val links = stringSet(linksKey(uid))
            if (!links.remove(profileId)) return true
            return putStringSet(linksKey(uid), links)
        }
    }

    // ---------------------------------------------------------------- exclusões remotas pendentes

    fun pendingDeletions(uid: String): Set<String> = synchronized(lock) { stringSet(pendingKey(uid)) }

    fun addPendingDeletion(uid: String, profileId: String): Boolean {
        if (!ProfileIdentity.isValidId(profileId)) return false
        synchronized(lock) {
            val set = stringSet(pendingKey(uid))
            if (!set.add(profileId)) return true
            return putStringSet(pendingKey(uid), set)
        }
    }

    fun removePendingDeletion(uid: String, profileId: String) {
        synchronized(lock) {
            val set = stringSet(pendingKey(uid))
            if (set.remove(profileId)) putStringSet(pendingKey(uid), set)
        }
    }

    /** Perfil local excluído: retira o vínculo e enfileira a exclusão remota nas contas ligadas a ele. */
    fun onLocalProfileDeleted(profileId: String) {
        if (!ProfileIdentity.isValidId(profileId)) return
        synchronized(lock) {
            for (uid in stringSet(KEY_ACCOUNTS)) {
                val links = stringSet(linksKey(uid))
                if (!links.remove(profileId)) continue
                putStringSet(linksKey(uid), links)
                val pend = stringSet(pendingKey(uid))
                if (pend.add(profileId)) putStringSet(pendingKey(uid), pend)
            }
        }
    }

    // ---------------------------------------------------------------- dados da conta (exclusão)

    /** Remove vínculos, pendências e metadados do UID. Não toca nos dados locais dos perfis. */
    fun purgeAccount(uid: String) {
        synchronized(lock) {
            val e = prefs.edit()
            val metaPrefix = "meta|$uid|"
            for (k in prefs.all.keys) {
                if (k.startsWith(metaPrefix)) e.remove(k)
            }
            val linked = stringSet(linksKey(uid))
            e.remove(linksKey(uid))
            e.remove(pendingKey(uid))
            e.remove(migrationKey(uid))
            val acc = stringSet(KEY_ACCOUNTS)
            acc.remove(uid)
            val arr = JSONArray()
            acc.forEach { arr.put(it) }
            e.putString(KEY_ACCOUNTS, arr.toString())
            // Remove conflitos arquivados desta conta (UID explícito ou perfil que era vinculado a ela).
            val conflicts = conflictsArray()
            val kept = JSONArray()
            var changed = false
            for (i in 0 until conflicts.length()) {
                val item = conflicts.optJSONObject(i) ?: continue
                val entryUid = item.optString("uid")
                val remove = entryUid == uid ||
                    (entryUid.isEmpty() && item.optString("profileId") in linked)
                if (remove) {
                    changed = true
                } else {
                    kept.put(item)
                }
            }
            if (changed) e.putString(KEY_CONFLICTS, kept.toString())
            e.commit()
        }
    }

    // ---------------------------------------------------------------- dispositivo

    fun deviceId(): String {
        prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }?.let { return it }
        synchronized(lock) {
            prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }?.let { return it }
            val id = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_ID, id).commit()
            return id
        }
    }

    fun deviceLabel(): String = sanitizeDeviceLabel(prefs.getString(KEY_DEVICE_LABEL, null) ?: Build.MODEL)

    fun platform(): String = if (BuildConfig.TV) "tv" else "phone"

    companion object {
        const val PREFS = "netcine_cloud_sync"
        const val FALLBACK_DEVICE_LABEL = "Dispositivo"
        const val MIGRATION_STATE_VERSION = 1
        const val MAX_MIGRATION_ITEMS = 10
        private const val MAX_UID_LEN = 128
        private const val MAX_MIGRATION_STATE_CHARS = 32_000

        /** Limpa o rótulo do aparelho para 1..60 caracteres, sem controle/segredos. */
        fun sanitizeDeviceLabel(raw: String?): String {
            val clean = raw.orEmpty()
                .replace(Regex("[\\p{Cntrl}]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(CloudSchema.MAX_DEVICE_LABEL)
            return clean.ifBlank { FALLBACK_DEVICE_LABEL }
        }

        /** Serializa o snapshot (sem buscas) para o snapshot de exportação. */
        fun userDataForExport(u: UserData): UserData = u.copy(searches = emptyList())

        /** Converte o mapa de [CloudCodec.encodePayload] em JSON válido (mapas/listas aninhados). */
        fun payloadJson(payload: CloudPayload): JSONObject {
            val o = JSONObject()
            for ((k, v) in CloudCodec.encodePayload(payload)) o.put(k, jsonValue(v))
            return o
        }

        private fun jsonValue(v: Any?): Any = when (v) {
            null -> JSONObject.NULL
            is Map<*, *> -> JSONObject().also { o ->
                for ((k, x) in v) o.put(k.toString(), jsonValue(x))
            }
            is Iterable<*> -> JSONArray().also { a ->
                for (x in v) a.put(jsonValue(x))
            }
            is Array<*> -> JSONArray().also { a ->
                for (x in v) a.put(jsonValue(x))
            }
            is String, is Number, is Boolean -> v
            else -> v.toString()
        }
    }
}
