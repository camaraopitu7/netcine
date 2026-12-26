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

        val applied = ProfileMigration.applyValues(plan, now = 999L)
        assertEquals(2, applied[ProfileMigration.KEY_SCHEMA])
        assertEquals(999L, applied[ProfileMigration.KEY_MIGRATION_AT])
        assertEquals(uuid(1), applied[ProfileMigration.KEY_LAST_ID])

        // Campos conhecidos e desconhecidos ficam intactos; identidade é acrescentada.
        val ana = JSONObject(applied["p_${uuid(1)}"] as String)
        assertEquals(uuid(1), ana.getString("profileId"))
        assertEquals("Ana", ana.getString("name"))
        assertEquals(123L, ana.getLong("ts"))
        assertTrue(ana.getJSONObject("campoDesconhecido").getBoolean("preservar"))
        assertEquals(50000L, ana.getJSONArray("history").getJSONObject(0).getLong("pos"))
        assertEquals(2, ana.getJSONObject("ratings").getInt("imdb:tt100"))
        assertEquals("Ana", JSONObject(legacy["u_ana"] as String).getString("name"))

        // JSON inválido não é descartado nem escondido: cópia bruta em _corrupt.
        assertEquals("isto-não-é-json", applied["p_${uuid(2)}_corrupt"])
        assertFalse(applied.containsKey("p_${uuid(2)}_corrupt") && applied.containsKey("p_${uuid(3)}_corrupt"))

        // Snapshot de rollback guarda exatamente os textos legados.
        val backup = ProfileMigration.parseBackup(applied[ProfileMigration.KEY_MIGRATION_BACKUP] as String)
        assertEquals("""["Ana","Beto"]""", backup["users"])
        assertEquals("ANA", backup["last"])
        assertEquals(anaJson, backup["u_ana"])
        assertEquals("isto-não-é-json", backup["u_beto"])
        assertEquals("""{"name":"Órfã","ts":9}""", backup["u_orfa"])
        assertFalse(backup.containsKey("signed_out"))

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
    fun corruptProfilesIndexReturnsNullWhileValidOneParses() {
        assertNull(ProfileMigration.parseProfiles("não é json"))
        assertNull(ProfileMigration.parseProfiles("""[{"id":"nome","name":"Ana"}]"""))
        val list = ProfileMigration.parseProfiles("""[{"id":"${uuid(1)}","name":"Ana"}]""")
        assertEquals(listOf(ProfileMigration.ProfileRef(uuid(1), "Ana")), list)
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
}
