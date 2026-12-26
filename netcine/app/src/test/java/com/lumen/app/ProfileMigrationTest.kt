package com.lumen.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileMigrationTest {
    private fun uuid(n: Int): String =
        "00000000-0000-4000-8000-" + n.toString().padStart(12, '0')

    private val anaJson = """
        {
          "name":"Ana",
          "ts":123,
          "list":[{"id":"tt100","type":"movie","name":"Filme","poster":null,"background":null,"genres":["Ação"],"releaseInfo":"2020","ageRating":"14"}],
          "history":[{"key":"imdb:tt100","id":"tt100","type":"movie","name":"Filme","poster":null,"background":null,"genres":[],"season":0,"episode":0,"epTitle":"","pos":50000,"dur":100000,"t":111,"done":false,"releaseInfo":null,"ageRating":null}],
          "searches":["filme"],
          "adTitles":["imdb:tt100"],
          "adOffTitles":[],
          "ratings":{"imdb:tt100":2},
          "trailers":[],
          "ratedTitles":[],
          "campoDesconhecido":{"preservar":true}
        }
    """.trimIndent()

    @Test
    fun legacyProfilesMigrateToUuidPreservingRawFieldsAndBackup() {
        val legacy = mapOf<String, Any?>(
            "users" to """["Ana","Beto"]""",
            "last" to "ANA",
            "u_ana" to anaJson,
            "u_beto" to "isto-não-é-json",
            "u_orfa" to """{"name":"Órfã","ts":9}""",
            "signed_out" to false,
        )
        val ids = ArrayDeque(listOf(uuid(1), uuid(2), uuid(3)))
        val plan = ProfileMigration.planLegacyMigration(legacy) { ids.removeFirst() }
        assertNotNull(plan)
        plan!!

        assertEquals(listOf("Ana", "Beto", "Órfã"), plan.profiles.map { it.name })
        assertEquals(listOf(uuid(1), uuid(2), uuid(3)), plan.profiles.map { it.id })
        assertEquals(uuid(1), plan.lastId)
        assertEquals(false, plan.signedOut)

        val applied = ProfileMigration.applyValues(plan, now = 999L)
        assertEquals(2, applied[ProfileMigration.KEY_SCHEMA])
        assertEquals(999L, applied[ProfileMigration.KEY_MIGRATION_AT])
        assertEquals(uuid(1), applied[ProfileMigration.KEY_LAST_ID])
        assertEquals(false, applied["signed_out"])

        // Campos conhecidos e desconhecidos ficam intactos; identidade é acrescentada.
        val ana = JSONObject(applied["p_${uuid(1)}"] as String)
        assertEquals(uuid(1), ana.getString("profileId"))
        assertEquals("Ana", ana.getString("name"))
        assertEquals(123L, ana.getLong("ts"))
        assertTrue(ana.getJSONObject("campoDesconhecido").getBoolean("preservar"))
        assertEquals(50000L, ana.getJSONArray("history").getJSONObject(0).getLong("pos"))
        assertEquals(2, ana.getJSONObject("ratings").getInt("imdb:tt100"))
        assertEquals("Ana", JSONObject(legacy["u_ana"] as String).getString("name"))

        // JSON inválido não é descartado nem escondido: cópia bruta em _corrupt e o slot
        // primário recebe um registro mínimo VÁLIDO para o perfil continuar listado.
        assertEquals("isto-não-é-json", applied["p_${uuid(2)}_corrupt"])
        val beto = JSONObject(applied["p_${uuid(2)}"] as String)
        assertEquals("Beto", beto.getString("name"))
        assertEquals(uuid(2), beto.getString("profileId"))
        assertFalse(applied.containsKey("p_${uuid(3)}_corrupt"))

        // Snapshot de rollback guarda exatamente os textos legados, inclusive signed_out.
        val backup = ProfileMigration.parseBackup(applied[ProfileMigration.KEY_MIGRATION_BACKUP] as String)
        assertEquals("""["Ana","Beto"]""", backup["users"])
        assertEquals("ANA", backup["last"])
        assertEquals(anaJson, backup["u_ana"])
        assertEquals("isto-não-é-json", backup["u_beto"])
        assertEquals("""{"name":"Órfã","ts":9}""", backup["u_orfa"])
        assertEquals("false", backup["signed_out"])

        // Aplicado uma vez, a migração não roda de novo (idempotente).
        val migrated = HashMap<String, Any?>(legacy).apply { putAll(applied) }
        assertTrue(ProfileMigration.alreadyMigrated(migrated))
        assertNull(ProfileMigration.planLegacyMigration(migrated))
        // Dados legados continuam disponíveis como backup.
        assertEquals(anaJson, migrated["u_ana"])
    }

    @Test
    fun freshInstallHasEmptyPlanAndSchemaMarker() {
        val plan = ProfileMigration.planLegacyMigration(emptyMap())
        assertNotNull(plan)
        assertEquals(emptyList<ProfileMigration.ProfileRef>(), plan!!.profiles)
        assertTrue(plan.records.isEmpty())
        assertTrue(plan.corrupt.isEmpty())
        assertNull(plan.lastId)
        val applied = ProfileMigration.applyValues(plan, 1L)
        assertEquals(2, applied[ProfileMigration.KEY_SCHEMA])
        assertEquals("[]", applied[ProfileMigration.KEY_PROFILES])
        assertTrue(ProfileMigration.alreadyMigrated(applied))
    }

    @Test
    fun duplicateUsersAndCaseAreDeduplicatedAndOrphansKept() {
        val legacy = mapOf<String, Any?>(
            "users" to """["Ana","ana","  Beto  "]""",
            "u_ana" to """{"name":"Ana"}""",
            "u_beto" to """{"name":"Beto"}""",
            "u_carla" to """{"name":"Carla"}""",
        )
        val ids = ArrayDeque(listOf(uuid(10), uuid(11), uuid(12)))
        val plan = ProfileMigration.planLegacyMigration(legacy) { ids.removeFirst() }!!
        assertEquals(listOf("Ana", "Beto", "Carla"), plan.profiles.map { it.name })
        assertEquals(3, plan.profiles.map { it.id }.toSet().size)
    }

    @Test
    fun duplicateLegacyKeysWithDifferentCaseAreDeterministic() {
        val legacy = mapOf<String, Any?>(
            "users" to """["Ana"]""",
            "u_Ana" to """{"name":"Ana","ts":1}""",
            "u_ana" to """{"name":"Ana","ts":2}""",
        )
        val plan = ProfileMigration.planLegacyMigration(legacy) { uuid(1) }!!
        // Ordem lexicográfica: "u_Ana" vem antes de "u_ana".
        assertEquals(1L, JSONObject(plan.records["p_${uuid(1)}"] as String).getLong("ts"))
    }

    @Test
    fun invalidIdFactoryAbortsWithoutPartialPlan() {
        val legacy = mapOf<String, Any?>(
            "users" to """["Ana","Beto"]""",
            "u_ana" to """{"name":"Ana"}""",
            "u_beto" to """{"name":"Beto"}""",
        )
        val ids = ArrayDeque(listOf(uuid(1), "não-é-uuid"))
        val thrown = runCatching { ProfileMigration.planLegacyMigration(legacy) { ids.removeFirst() } }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
    }

    @Test
    fun lastIsMatchedWithNameNormalization() {
        val legacy = mapOf<String, Any?>(
            "users" to """["Ana","Beto"]""",
            "last" to "  aNA   MARIA ",
            "u_ana" to """{"name":"Ana Maria"}""",
            "u_beto" to """{"name":"Beto"}""",
        )
        val ids = ArrayDeque(listOf(uuid(1), uuid(2)))
        val plan = ProfileMigration.planLegacyMigration(legacy) { ids.removeFirst() }!!
        assertEquals(uuid(1), plan.lastId)
    }

    @Test
    fun corruptProfilesIndexReturnsNullWhileValidOneParses() {
        assertNull(ProfileMigration.parseProfiles("não é json"))
        assertNull(ProfileMigration.parseProfiles("""[{"id":"nome","name":"Ana"}]"""))
        assertNull(ProfileMigration.parseProfiles("""[{"id":"${uuid(1)}","name":"Ana"},{"id":"${uuid(1)}","name":"Beto"}]"""))
        val list = ProfileMigration.parseProfiles("""[{"id":"${uuid(1)}","name":"Ana"}]""")
        assertEquals(listOf(ProfileMigration.ProfileRef(uuid(1), "Ana")), list)
    }

    @Test
    fun alreadyMigratedAcceptsNumericSchemaAndRejectsMissingRecord() {
        val base = mapOf<String, Any?>(
            "schema" to 2L,
            "profiles" to """[{"id":"${uuid(1)}","name":"Ana"}]""",
            "p_${uuid(1)}" to """{"name":"Ana","profileId":"${uuid(1)}"}""",
        )
        assertTrue(ProfileMigration.alreadyMigrated(base))
        val missing = base - "p_${uuid(1)}"
        assertFalse(ProfileMigration.alreadyMigrated(missing))
    }

    @Test
    fun corruptIndexIsRebuiltFromRecordsWithoutNewUuids() {
        val legacy = mapOf<String, Any?>(
            "users" to """["Ana","Beto"]""",
            "last" to "Beto",
            "u_ana" to """{"name":"Ana","ts":123}""",
            "u_beto" to """{"name":"Beto","ts":9}""",
        )
        val ids = ArrayDeque(listOf(uuid(1), uuid(2)))
        val first = ProfileMigration.planLegacyMigration(legacy) { ids.removeFirst() }!!
        val migrated = HashMap<String, Any?>(legacy)
        migrated.putAll(ProfileMigration.applyValues(first, now = 999L))
        // Simula edição pós-migração em um registro e corrupção do índice.
        migrated["p_${uuid(1)}"] = """{"name":"Ana","profileId":"${uuid(1)}","ts":555}"""
        migrated["profiles"] = "corrompido"

        // A fábrica de IDs não pode ser chamada no reparo (preserva os UUIDs existentes).
        val repair = ProfileMigration.planLegacyMigration(migrated) {
            throw AssertionError("Não deve gerar UUID novo no reparo")
        }
        assertNotNull(repair)
        repair!!
        assertTrue(repair.repair)
        assertEquals(listOf("Ana", "Beto"), repair.profiles.map { it.name })
        assertEquals(listOf(uuid(1), uuid(2)), repair.profiles.map { it.id })
        assertEquals(uuid(2), repair.lastId)
        assertTrue(repair.corrupt.isEmpty())

        val applied = ProfileMigration.applyValues(repair, now = 12345L, existing = migrated)
        val after = HashMap<String, Any?>(migrated).apply { putAll(applied) }
        // Registro já válido não é reescrito; índice e versão são reparados.
        assertFalse(applied.containsKey("p_${uuid(1)}"))
        assertEquals(uuid(1), JSONObject(after["p_${uuid(1)}"] as String).getString("profileId"))
        assertEquals(555L, JSONObject(after["p_${uuid(1)}"] as String).getLong("ts"))
        // Snapshot original e instante da primeira migração são preservados.
        assertFalse(applied.containsKey(ProfileMigration.KEY_MIGRATION_BACKUP))
        assertFalse(applied.containsKey(ProfileMigration.KEY_MIGRATION_AT))
        assertEquals(999L, after[ProfileMigration.KEY_MIGRATION_AT])
        assertTrue(ProfileMigration.alreadyMigrated(after))
    }

    @Test
    fun repairMovesCorruptPrimaryToCorruptCopyAndWritesValidMinimum() {
        val all = mapOf<String, Any?>(
            "schema" to 2,
            "profiles" to """[{"id":"${uuid(1)}","name":"Ana"}]""",
            "last_id" to uuid(1),
            "p_${uuid(1)}" to "lixo-não-json",
        )
        val repair = ProfileMigration.planLegacyMigration(all) {
            throw AssertionError("Não deve gerar UUID novo no reparo")
        }!!
        assertEquals("lixo-não-json", repair.corrupt["p_${uuid(1)}_corrupt"])
        val minimal = JSONObject(repair.records["p_${uuid(1)}"] as String)
        assertEquals("Ana", minimal.getString("name"))
        assertEquals(uuid(1), minimal.getString("profileId"))
        val applied = ProfileMigration.applyValues(repair, existing = all)
        assertEquals("lixo-não-json", applied["p_${uuid(1)}_corrupt"])
        assertEquals("Ana", JSONObject(applied["p_${uuid(1)}"] as String).getString("name"))
        val after = HashMap<String, Any?>(all).apply { putAll(applied) }
        assertTrue(ProfileMigration.alreadyMigrated(after))
    }

    @Test
    fun repairCreatesMissingRecordFromIndexAndKeepsExistingCorruptCopy() {
        val all = mapOf<String, Any?>(
            "schema" to 2,
            "profiles" to """[{"id":"${uuid(1)}","name":"Ana"},{"id":"${uuid(2)}","name":"Beto"}]""",
            "p_${uuid(2)}" to "lixo",
            "p_${uuid(2)}_corrupt" to "cópia-original",
        )
        val repair = ProfileMigration.planLegacyMigration(all) {
            throw AssertionError("Não deve gerar UUID novo no reparo")
        }!!
        assertEquals(listOf(uuid(1), uuid(2)), repair.profiles.map { it.id })
        assertNotNull(repair.records["p_${uuid(1)}"])
        // Cópia já existente em _corrupt não é sobrescrita.
        assertFalse(repair.corrupt.containsKey("p_${uuid(2)}_corrupt"))
        val applied = ProfileMigration.applyValues(repair, existing = all)
        assertEquals("cópia-original", all["p_${uuid(2)}_corrupt"])
        assertFalse(applied.containsKey("p_${uuid(2)}_corrupt"))
    }

    @Test
    fun applyValuesNeverOverwritesExistingSnapshot() {
        val plan = ProfileMigration.planLegacyMigration(
            mapOf("users" to """["Ana"]""", "u_ana" to """{"name":"Ana"}"""),
        ) { uuid(1) }!!
        val existing = mapOf<String, Any?>(
            ProfileMigration.KEY_MIGRATION_BACKUP to "snapshot-original",
            ProfileMigration.KEY_MIGRATION_AT to 1L,
        )
        val applied = ProfileMigration.applyValues(plan, now = 2L, existing = existing)
        assertFalse(applied.containsKey(ProfileMigration.KEY_MIGRATION_BACKUP))
        assertFalse(applied.containsKey(ProfileMigration.KEY_MIGRATION_AT))
    }

    @Test
    fun profilePrefsMigrationCopiesByUuidKeepingTypesAndBackup() {
        val idAna = uuid(1)
        val idBeto = uuid(2)
        val all = mapOf<String, Any?>(
            "ana|avatar" to "p3",
            "ana|pin" to "pbkdf2-sha256\$120000\$abc",
            "ana|autonext" to false,
            "ana|subsize" to "large",
            "ana|audio" to "pt",
            "beto|parental" to "14",
            "anabela|avatar" to "p9",
            "compartilhado|avatar" to "p1",
            "$idAna|audio" to "en",
        )
        val out = ProfilePrefsMigration.plan(all, mapOf("Ana" to idAna, "Beto" to idBeto))!!
        assertEquals("p3", out["$idAna|avatar"])
        assertEquals("pbkdf2-sha256\$120000\$abc", out["$idAna|pin"])
        assertEquals(false, out["$idAna|autonext"])
        assertEquals("large", out["$idAna|subsize"])
        assertEquals("14", out["$idBeto|parental"])
        assertEquals(true, out[ProfilePrefsMigration.KEY_MIGRATED])
        // Prefixo de nome não vaza; valor já existente no destino não é sobrescrito.
        assertFalse(out.containsKey("$idAna|audio"))
        assertFalse(out.containsKey("$idBeto|avatar"))
        assertFalse(out.keys.any { it.contains("anabela") || it.contains("compartilhado") })

        val migrated = HashMap<String, Any?>(all).apply { putAll(out) }
        assertNull(ProfilePrefsMigration.plan(migrated, mapOf("Ana" to idAna, "Beto" to idBeto)))
        assertEquals("p9", migrated["anabela|avatar"])
    }

    @Test
    fun profilePrefsMigrationDoesNotMarkWithoutReliableIndex() {
        val all = mapOf<String, Any?>("ana|avatar" to "p3")
        // Sem mapeamento (índice inválido/ausente) e com chave legada pendente: não marca.
        assertNull(ProfilePrefsMigration.plan(all, emptyMap()))
        // Mapeamento com ID inválido: aborta sem marcar.
        assertNull(ProfilePrefsMigration.plan(all, mapOf("Ana" to "inválido")))
        // Depois de migrado, chave legada não é mais considerada pendente.
        val migrated = HashMap<String, Any?>(all)
        migrated.putAll(ProfilePrefsMigration.plan(all, mapOf("Ana" to uuid(1)))!!)
        assertNull(ProfilePrefsMigration.plan(migrated, mapOf("Ana" to uuid(1))))
        // Instalação nova sem chaves legadas pode marcar mesmo sem perfis.
        val fresh = ProfilePrefsMigration.plan(emptyMap(), emptyMap())!!
        assertEquals(true, fresh[ProfilePrefsMigration.KEY_MIGRATED])
    }
}
