package com.lumen.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Migração idempotente dos dados de perfil guardados por nome (formato antigo) para
 * registros identificados por UUID (`schema = 2`).
 *
 * O plano é puro e testável na JVM. Quem aplica deve gravar todas as chaves em um único
 * `SharedPreferences.Editor.commit()`, para que uma interrupção não deixe estado parcial.
 * As chaves antigas nunca são apagadas: o snapshot `migration_v1_backup` e os próprios
 * registros legados servem de recuperação/rollback.
 */
object ProfileMigration {
    const val SCHEMA_VERSION = 2
    const val KEY_SCHEMA = "schema"
    const val KEY_PROFILES = "profiles"
    const val KEY_LAST_ID = "last_id"
    const val PREFIX_PROFILE = "p_"
    const val SUFFIX_BACKUP = "_bak"
    const val SUFFIX_CORRUPT = "_corrupt"
    const val KEY_MIGRATION_BACKUP = "migration_v1_backup"
    const val KEY_MIGRATION_AT = "migration_v1_at"
    const val LEGACY_USERS = "users"
    const val LEGACY_LAST = "last"
    const val LEGACY_PROFILE_PREFIX = "u_"

    data class ProfileRef(val id: String, val name: String)

    data class LegacyPlan(
        val profiles: List<ProfileRef>,
        /** Chaves `p_<id>` → JSON bruto (campos preservados; profileId/name ajustados). */
        val records: Map<String, String>,
        /** Cópia do conteúdo original inválido em `p_<id>_corrupt` (nunca descartar em silêncio). */
        val corrupt: Map<String, String>,
        val lastId: String?,
        val backupJson: String,
    )

    fun profileKey(id: String): String = PREFIX_PROFILE + id
    fun backupKey(id: String): String = PREFIX_PROFILE + id + SUFFIX_BACKUP
    fun corruptKey(id: String): String = PREFIX_PROFILE + id + SUFFIX_CORRUPT

    /** Já está no formato por UUID com índice legível? */
    fun alreadyMigrated(all: Map<String, Any?>): Boolean =
        (all[KEY_SCHEMA] as? Int ?: 0) >= SCHEMA_VERSION &&
            all[KEY_PROFILES] is String &&
            parseProfiles(all[KEY_PROFILES] as? String) != null

    /**
     * Monta o plano para migrar o formato legado. Devolve null quando já migrado.
     * Lança IllegalStateException se a fábrica de IDs gerar IDs inválidos/repetidos.
     */
    fun planLegacyMigration(
        all: Map<String, Any?>,
        idFactory: () -> String = { ProfileIdentity.newId() },
    ): LegacyPlan? {
        if (alreadyMigrated(all)) return null

        // Ordem original de `users`; chaves `u_*` órfãs entram depois para não sumirem.
        val names = ArrayList<String>()
        val seenNames = HashSet<String>()
        fun addName(raw: String?) {
            if (raw == null) return
            val n = ProfileIdentity.normalizeName(raw)
            if (n.isEmpty()) return
            val key = ProfileIdentity.nameKey(n)
            if (seenNames.add(key)) names += n
        }
        val usersRaw = all[LEGACY_USERS] as? String
        if (usersRaw != null) {
            val arr = runCatching { JSONArray(usersRaw) }.getOrNull()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    if (arr.isNull(i)) continue
                    addName(arr.optString(i))
                }
            }
        }
        // Conteúdo por nome normalizado em minúsculas. Guarda também os valores brutos para o snapshot.
        val rawByKey = HashMap<String, String>()
        val legacyStrings = java.util.TreeMap<String, String>()
        for ((k, v) in all) {
            if (v !is String) continue
            when {
                k == LEGACY_USERS || k == LEGACY_LAST -> legacyStrings[k] = v
                k.startsWith(LEGACY_PROFILE_PREFIX) -> {
                    val suffix = k.removePrefix(LEGACY_PROFILE_PREFIX)
                    if (suffix.isBlank()) continue
                    legacyStrings[k] = v
                    rawByKey[suffix.lowercase()] = v
                    addName(suffix)
                }
            }
        }

        val refs = ArrayList<ProfileRef>()
        val records = LinkedHashMap<String, String>()
        val corrupt = LinkedHashMap<String, String>()
        val usedIds = HashSet<String>()
        for (name in names) {
            val id = idFactory()
            check(ProfileIdentity.isValidId(id)) { "ID de perfil inválido gerado na migração: $id" }
            check(usedIds.add(id)) { "ID de perfil repetido gerado na migração: $id" }

            val raw = rawByKey[ProfileIdentity.nameKey(name)]
            var display = name
            if (raw == null) {
                val json = JSONObject().put("name", display).put("profileId", id)
                records[profileKey(id)] = json.toString()
            } else {
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                if (obj == null) {
                    // Mantém o bruto para diagnóstico/recuperação; o índice continua listando o perfil.
                    corrupt[corruptKey(id)] = raw
                    records[profileKey(id)] = raw
                } else {
                    val fromJson = obj.optString("name").trim()
                    if (fromJson.isNotEmpty()) display = fromJson
                    obj.put("profileId", id)
                    obj.put("name", display)
                    records[profileKey(id)] = obj.toString()
                }
            }
            refs += ProfileRef(id, display)
        }

        val lastRaw = all[LEGACY_LAST] as? String
        val lastId = lastRaw?.trim()?.takeIf { it.isNotEmpty() }?.let { last ->
            refs.firstOrNull { it.name.equals(last, ignoreCase = true) }?.id
        }

        val backup = JSONObject()
        for ((k, v) in legacyStrings) backup.put(k, v)

        return LegacyPlan(
            profiles = refs,
            records = records,
            corrupt = corrupt,
            lastId = lastId,
            backupJson = backup.toString(),
        )
    }

    /** Valores a gravar no prefs em um único commit. */
    fun applyValues(plan: LegacyPlan, now: Long = System.currentTimeMillis()): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        out[KEY_SCHEMA] = SCHEMA_VERSION
        out[KEY_PROFILES] = encodeProfiles(plan.profiles)
        out.putAll(plan.records)
        out.putAll(plan.corrupt)
        if (plan.lastId != null) out[KEY_LAST_ID] = plan.lastId
        out[KEY_MIGRATION_BACKUP] = plan.backupJson
        out[KEY_MIGRATION_AT] = now
        return out
    }

    fun encodeProfiles(profiles: List<ProfileRef>): String {
        val arr = JSONArray()
        profiles.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name)) }
        return arr.toString()
    }

    /** Índice id→nome; null se o JSON estiver ausente/inválido (para permitir reconstrução). */
    fun parseProfiles(raw: String?): List<ProfileRef>? {
        if (raw.isNullOrBlank()) return null
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return null
        val out = ArrayList<ProfileRef>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: return null
            val id = o.optString("id")
            val name = o.optString("name")
            if (!ProfileIdentity.isValidId(id) || ProfileIdentity.normalizeName(name).isEmpty()) return null
            out += ProfileRef(id, name)
        }
        return out
    }

    /** Conteúdo do snapshot de rollback (mapa chave legada → texto original). */
    fun parseBackup(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (!obj.isNull(k)) out[k] = obj.optString(k)
        }
        return out
    }
}

/**
 * Migração idempotente das preferências de perfil de `<nome>|<campo>` para `<uuid>|<campo>`.
 * As chaves antigas são mantidas como backup; valores já existentes no destino vencem.
 */
object ProfilePrefsMigration {
    const val KEY_MIGRATED = "migrated_v2"

    fun plan(all: Map<String, Any?>, idByName: Map<String, String>): Map<String, Any>? {
        if ((all[KEY_MIGRATED] as? Boolean) == true) return null
        val out = LinkedHashMap<String, Any>()
        for ((name, id) in idByName) {
            if (!ProfileIdentity.isValidId(id)) continue
            val prefix = ProfileIdentity.nameKey(name) + "|"
            for ((k, v) in all) {
                if (!k.startsWith(prefix) || v == null || v is Set<*>) continue
                val field = k.removePrefix(prefix)
                if (field.isEmpty()) continue
                val nk = ProfileIdentity.fieldKey(id, field)
                if (!all.containsKey(nk) && !out.containsKey(nk)) out[nk] = v
            }
        }
        out[KEY_MIGRATED] = true
        return out
    }
}
