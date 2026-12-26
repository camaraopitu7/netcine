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
 *
 * Se o esquema já é v2 (ou existem registros `p_<uuid>`), uma eventual corrupção do índice
 * `profiles` é reparada a partir dos registros existentes, sem gerar UUIDs novos.
 */
object ProfileMigration {
    const val SCHEMA_VERSION = 2
    const val KEY_SCHEMA = "schema"
    const val KEY_PROFILES = "profiles"
    const val KEY_LAST_ID = "last_id"
    const val KEY_SIGNED_OUT = "signed_out"
    const val PREFIX_PROFILE = "p_"
    const val SUFFIX_BACKUP = "_bak"
    const val SUFFIX_CORRUPT = "_corrupt"
    const val KEY_MIGRATION_BACKUP = "migration_v1_backup"
    const val KEY_MIGRATION_AT = "migration_v1_at"
    const val LEGACY_USERS = "users"
    const val LEGACY_LAST = "last"
    const val LEGACY_PROFILE_PREFIX = "u_"
    const val LEGACY_SIGNED_OUT = "signed_out"

    private val PROFILE_RECORD_RE =
        Regex("^p_([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$")

    data class ProfileRef(val id: String, val name: String)

    data class LegacyPlan(
        val profiles: List<ProfileRef>,
        /** Chaves `p_<id>` → JSON válido (campos preservados; profileId/name ajustados). */
        val records: Map<String, String>,
        /** Cópia do conteúdo original inválido em `p_<id>_corrupt` (nunca descartar em silêncio). */
        val corrupt: Map<String, String>,
        val lastId: String?,
        val backupJson: String,
        val signedOut: Boolean? = null,
        /** true quando apenas reconstrói índice/registros de um esquema já v2. */
        val repair: Boolean = false,
    )

    fun profileKey(id: String): String = PREFIX_PROFILE + id
    fun backupKey(id: String): String = PREFIX_PROFILE + id + SUFFIX_BACKUP
    fun corruptKey(id: String): String = PREFIX_PROFILE + id + SUFFIX_CORRUPT

    private fun schemaOf(all: Map<String, Any?>): Int = when (val raw = all[KEY_SCHEMA]) {
        is Number -> raw.toInt()
        is String -> raw.toIntOrNull() ?: 0
        else -> 0
    }

    private fun hasUuidRecords(all: Map<String, Any?>): Boolean =
        all.keys.any { PROFILE_RECORD_RE.matches(it) }

    private fun minimalRecord(id: String, name: String): String =
        JSONObject().put("name", name).put("profileId", id).toString()

    /** Já está no formato por UUID com índice legível e registros presentes? */
    fun alreadyMigrated(all: Map<String, Any?>): Boolean {
        if (schemaOf(all) < SCHEMA_VERSION) return false
        val refs = parseProfiles(all[KEY_PROFILES] as? String) ?: return false
        return refs.all { ref ->
            val raw = all[profileKey(ref.id)] as? String ?: return@all false
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@all false
            obj.optString("profileId") == ref.id && obj.optString("name").trim().isNotEmpty()
        }
    }

    /**
     * Monta o plano para migrar o formato legado ou reparar o índice v2. Devolve null quando
     * já migrado e íntegro. Lança IllegalStateException se a fábrica de IDs gerar IDs
     * inválidos/repetidos (somente na migração legada; o reparo nunca gera IDs novos).
     */
    fun planLegacyMigration(
        all: Map<String, Any?>,
        idFactory: () -> String = { ProfileIdentity.newId() },
    ): LegacyPlan? {
        if (alreadyMigrated(all)) return null
        return if (schemaOf(all) >= SCHEMA_VERSION || hasUuidRecords(all)) {
            planIndexRepair(all)
        } else {
            planFromLegacy(all, idFactory)
        }
    }

    private fun planFromLegacy(
        all: Map<String, Any?>,
        idFactory: () -> String,
    ): LegacyPlan {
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
        // Conteúdo por nome normalizado em minúsculas. Ordem determinística: em colisão de
        // caixa (`u_Ana`/`u_ana`), vence a primeira chave em ordem lexicográfica.
        val rawByKey = HashMap<String, String>()
        val legacyStrings = java.util.TreeMap<String, String>()
        for (k in all.keys.sorted()) {
            val v = all[k]
            if (v is String) {
                when {
                    k == LEGACY_USERS || k == LEGACY_LAST -> legacyStrings[k] = v
                    k.startsWith(LEGACY_PROFILE_PREFIX) -> {
                        val suffix = k.removePrefix(LEGACY_PROFILE_PREFIX)
                        if (suffix.isBlank()) continue
                        legacyStrings[k] = v
                        rawByKey.putIfAbsent(suffix.lowercase(), v)
                        addName(suffix)
                    }
                }
            }
        }
        val signedOut = all[LEGACY_SIGNED_OUT] as? Boolean
        signedOut?.let { legacyStrings[LEGACY_SIGNED_OUT] = it.toString() }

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
                records[profileKey(id)] = minimalRecord(id, display)
            } else {
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                if (obj == null) {
                    // Mantém o bruto para diagnóstico/recuperação; o slot primário recebe um
                    // registro mínimo válido para o perfil continuar listado e recuperável.
                    corrupt[corruptKey(id)] = raw
                    records[profileKey(id)] = minimalRecord(id, display)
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
        val lastId = lastRaw?.let { last ->
            val key = ProfileIdentity.nameKey(last)
            refs.firstOrNull { ProfileIdentity.nameKey(it.name) == key }?.id
        }

        val backup = JSONObject()
        for ((k, v) in legacyStrings) backup.put(k, v)

        return LegacyPlan(
            profiles = refs,
            records = records,
            corrupt = corrupt,
            lastId = lastId,
            backupJson = backup.toString(),
            signedOut = signedOut,
            repair = false,
        )
    }

    /**
     * Repara índice/registros de um esquema v2 sem gerar UUIDs novos. Registros primários
     * inválidos vão para `p_<id>_corrupt` e são substituídos por um JSON mínimo válido quando
     * o nome é conhecido (pelo índice ou pelo próprio registro).
     */
    private fun planIndexRepair(all: Map<String, Any?>): LegacyPlan {
        val index = parseProfiles(all[KEY_PROFILES] as? String).orEmpty()
        val refs = ArrayList<ProfileRef>()
        val seenIds = HashSet<String>()
        val seenNames = HashSet<String>()
        val records = LinkedHashMap<String, String>()
        val corrupt = LinkedHashMap<String, String>()
        val handledRecords = HashSet<String>()

        fun addCorrupt(id: String, raw: String) {
            val ck = corruptKey(id)
            if (!all.containsKey(ck)) corrupt[ck] = raw
        }

        fun considerRecord(id: String, hintName: String?) {
            val key = profileKey(id)
            val raw = all[key] as? String
            val obj = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (raw != null && obj == null) addCorrupt(id, raw)
            val recordName = obj?.optString("name")?.trim().orEmpty()
            val name = ProfileIdentity.normalizeName(recordName.ifEmpty { hintName.orEmpty() })
            if (name.isEmpty()) return
            if (!seenIds.add(id)) return
            if (!seenNames.add(ProfileIdentity.nameKey(name))) return
            refs += ProfileRef(id, name)
            handledRecords += key
            when {
                raw == null || obj == null -> records[key] = minimalRecord(id, name)
                obj.optString("profileId") != id || obj.optString("name") != name -> {
                    obj.put("profileId", id)
                    obj.put("name", name)
                    records[key] = obj.toString()
                }
            }
        }

        for (ref in index) {
            if (ProfileIdentity.isValidId(ref.id)) considerRecord(ref.id, ref.name)
        }
        for (k in all.keys.sorted()) {
            val m = PROFILE_RECORD_RE.matchEntire(k) ?: continue
            if (k in handledRecords) continue
            val id = m.groupValues[1]
            if (id in seenIds) continue
            considerRecord(id, null)
        }

        val validIds = refs.map { it.id }.toSet()
        val existingLast = all[KEY_LAST_ID] as? String
        val legacyLast = all[LEGACY_LAST] as? String
        val lastId = existingLast?.takeIf { it in validIds }
            ?: legacyLast?.let { last ->
                val key = ProfileIdentity.nameKey(last)
                refs.firstOrNull { ProfileIdentity.nameKey(it.name) == key }?.id
            }
        val signedOut = all[LEGACY_SIGNED_OUT] as? Boolean

        return LegacyPlan(
            profiles = refs,
            records = records,
            corrupt = corrupt,
            lastId = lastId,
            backupJson = "",
            signedOut = signedOut,
            repair = true,
        )
    }

    /**
     * Valores a gravar no prefs em um único commit. `existing` permite preservar o snapshot
     * original e a data da primeira migração quando a operação é um reparo ou nova tentativa.
     */
    fun applyValues(
        plan: LegacyPlan,
        now: Long = System.currentTimeMillis(),
        existing: Map<String, Any?> = emptyMap(),
    ): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        out[KEY_SCHEMA] = SCHEMA_VERSION
        out[KEY_PROFILES] = encodeProfiles(plan.profiles)
        out.putAll(plan.records)
        out.putAll(plan.corrupt)
        if (plan.lastId != null) out[KEY_LAST_ID] = plan.lastId
        plan.signedOut?.let { out[LEGACY_SIGNED_OUT] = it }
        if (!plan.repair) {
            if (!existing.containsKey(KEY_MIGRATION_BACKUP)) {
                out[KEY_MIGRATION_BACKUP] = plan.backupJson
            }
            if (!existing.containsKey(KEY_MIGRATION_AT)) {
                out[KEY_MIGRATION_AT] = now
            }
        }
        return out
    }

    fun encodeProfiles(profiles: List<ProfileRef>): String {
        val arr = JSONArray()
        profiles.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", ProfileIdentity.normalizeName(it.name)),
            )
        }
        return arr.toString()
    }

    /** Índice id→nome; null se o JSON estiver ausente/inválido (para permitir reconstrução). */
    fun parseProfiles(raw: String?): List<ProfileRef>? {
        if (raw.isNullOrBlank()) return null
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return null
        val out = ArrayList<ProfileRef>()
        val seenIds = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: return null
            val id = o.optString("id")
            val name = ProfileIdentity.normalizeName(o.optString("name"))
            if (!ProfileIdentity.isValidId(id) || name.isEmpty()) return null
            if (!seenIds.add(id)) return null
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
 * Depois de marcada (`migrated_v2=true`), nenhuma leitura deve cair nas chaves por nome.
 */
object ProfilePrefsMigration {
    const val KEY_MIGRATED = "migrated_v2"

    private fun hasUuidPrefix(key: String): Boolean {
        val prefix = key.substringBefore('|', "")
        return key.contains('|') && ProfileIdentity.isValidId(prefix)
    }

    /**
     * Devolve o mapa a gravar ou null quando já migrado / sem índice confiável.
     * Não marca `migrated_v2` com mapeamento vazio se ainda existirem chaves no formato
     * legado `<nome>|<campo>`; mapeamentos com ID inválido também abortam o plano.
     */
    fun plan(all: Map<String, Any?>, idByName: Map<String, String>): Map<String, Any?>? {
        if ((all[KEY_MIGRATED] as? Boolean) == true) return null
        if (idByName.values.any { !ProfileIdentity.isValidId(it) }) return null
        val hasLegacyShape = all.keys.any { k -> k.contains('|') && k != KEY_MIGRATED && !hasUuidPrefix(k) }
        if (idByName.isEmpty() && hasLegacyShape) return null

        val out = LinkedHashMap<String, Any>()
        for ((name, id) in idByName) {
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
