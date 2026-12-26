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

/**
 * Armazenamento Android dos metadados da conta/nuvem em SharedPreferences própria
 * (`netcine_cloud_sync`, nunca misturada com dados de perfil). Guarda JSON versionado com
 * `commit()` atômico e tolera conteúdo corrompido (trata como ausente, sem apagar dados
 * locais do usuário). Nunca guarda PIN, senha, token, avatar/foto, buscas ou mídia.
 */
class AndroidCloudStorage(context: Context) :
    CloudSyncMetaStore,
    CloudConflictArchive,
    CloudMigrationBackup {

    private val prefs: SharedPreferences =
        AppPrefs.open(context.applicationContext ?: context, PREFS)

    private val lock = Any()

    // ---------------------------------------------------------------- chaves

    private fun metaKey(uid: String, profileId: String) = "meta|$uid|$profileId"
    private fun linksKey(uid: String) = "links|$uid"
    private fun pendingKey(uid: String) = "pending|$uid"
    private const val KEY_ACCOUNTS = "accounts"
    private const val KEY_EVER_LINKED = "ever_linked"
    private const val KEY_CONFLICTS = "conflicts"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_DEVICE_LABEL = "device_label"
    private const val MAX_CONFLICTS = 50

    private fun backupKey(profileId: String) = "migration_backup_$profileId"

    // ---------------------------------------------------------------- metadados de sync

    override fun load(uid: String, profileId: String): ProfileSyncMeta? {
        val raw = prefs.getString(metaKey(uid, profileId), null) ?: return null
        if (raw.isBlank()) return null
        return runCatching { metaFromJson(JSONObject(raw), profileId) }.getOrNull()
    }

    override fun save(uid: String, profileId: String, meta: ProfileSyncMeta) {
        runCatching {
            val clean = meta.copy(schemaVersion = CloudSchema.VERSION.toInt())
            prefs.edit().putString(metaKey(uid, profileId), metaToJson(clean).toString()).commit()
        }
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

    override fun archive(info: CloudConflictInfo, at: Long) {
        synchronized(lock) {
            runCatching {
                val arr = conflictsArray()
                arr.put(conflictToJson(info, at))
                while (arr.length() > MAX_CONFLICTS) arr.remove(0)
                prefs.edit().putString(KEY_CONFLICTS, arr.toString()).commit()
            }
        }
    }

    private fun conflictsArray(): JSONArray {
        val raw = prefs.getString(KEY_CONFLICTS, null) ?: return JSONArray()
        return runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
    }

    fun conflictCount(): Int = conflictsArray().length()

    /** Cópia bruta (sem PIN/avatar) para a exportação de dados. */
    fun conflictsJson(): JSONArray = runCatching { JSONArray(conflictsArray().toString()) }.getOrDefault(JSONArray())

    private fun conflictToJson(info: CloudConflictInfo, at: Long): JSONObject {
        val o = JSONObject()
        o.put("profileId", info.profileId)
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
                o.put("userData", ud.toJson())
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
    fun linkProfile(uid: String, profileId: String): Boolean {
        if (!ProfileIdentity.isValidId(profileId)) return false
        synchronized(lock) {
            for (other in stringSet(KEY_ACCOUNTS)) {
                if (other == uid) continue
                if (profileId in stringSet(linksKey(other))) return false
            }
            val links = stringSet(linksKey(uid))
            val acc = stringSet(KEY_ACCOUNTS)
            val accChanged = acc.add(uid)
            if (profileId in links && !accChanged) return true
            links.add(profileId)
            val okLinks = putStringSet(linksKey(uid), links)
            if (accChanged) putStringSet(KEY_ACCOUNTS, acc)
            if (okLinks && !prefs.getBoolean(KEY_EVER_LINKED, false)) {
                prefs.edit().putBoolean(KEY_EVER_LINKED, true).commit()
            }
            return okLinks
        }
    }

    fun unlinkProfile(uid: String, profileId: String) {
        synchronized(lock) {
            val links = stringSet(linksKey(uid))
            if (links.remove(profileId)) putStringSet(linksKey(uid), links)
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
            e.remove(linksKey(uid))
            e.remove(pendingKey(uid))
            val acc = stringSet(KEY_ACCOUNTS)
            acc.remove(uid)
            val arr = JSONArray()
            acc.forEach { arr.put(it) }
            e.putString(KEY_ACCOUNTS, arr.toString())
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
