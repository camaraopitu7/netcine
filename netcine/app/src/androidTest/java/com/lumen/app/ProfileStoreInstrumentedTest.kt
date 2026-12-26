package com.lumen.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Testes instrumentados da persistência real (SharedPreferences + JSON, schema v2):
 * UUID estável, renomear sem mover dados, isolamento entre perfis, migração do
 * formato legado, backup e recuperação de registro corrompido.
 */
@RunWith(AndroidJUnit4::class)
class ProfileStoreInstrumentedTest {
    private lateinit var ctx: Context

    private fun usersPrefs() = AppPrefs.open(ctx, UserStore.USERS_PREFS)
    private fun profilePrefs() = AppPrefs.open(ctx, UserStore.PROFILE_PREFS)

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        usersPrefs().edit().clear().commit()
        profilePrefs().edit().clear().commit()
        ProfilePrefs.init(ctx)
        ProfilePrefs.bindDirectory(ProfileDirectory())
    }

    @After
    fun tearDown() {
        usersPrefs().edit().clear().commit()
        profilePrefs().edit().clear().commit()
        ProfilePrefs.bindDirectory(ProfileDirectory())
    }

    @Test
    fun createRenameKeepsUuidAndDataIsIsolatedPerProfile() {
        val store = UserStore(ctx)
        val ana = store.create("Ana")
        val bia = store.create("Bia")
        assertNotNull(ana)
        assertNotNull(bia)
        ana!!
        bia!!
        assertTrue(ProfileIdentity.isValidId(ana.profileId))
        assertTrue(ProfileIdentity.isValidId(bia.profileId))
        assertNotEquals(ana.profileId, bia.profileId)

        // Nome repetido (sem diferenciar maiúsculas) é recusado.
        assertNull(store.create("ana"))
        assertNull(store.create("BIA"))

        val anaI = ana.copy(
            list = listOf(SavedTitle("tt1234567", "movie", "Filme", "p", "b", listOf("Ação"), "2020", "12")),
            history = mapOf(
                "imdb:tt1234567" to WatchEntry(
                    "imdb:tt1234567", "tt1234567", "movie", "Filme", null, null, emptyList(), 0, 0, "",
                    10_000L, 100_000L, 55L, false, videoId = "v-tt1234567", updatedAt = 55L,
                ),
            ),
            ratings = mapOf("imdb:tt1234567" to 2),
        )
        assertTrue(store.save(anaI))
        val biaI = bia.copy(ratings = mapOf("tt7654321" to -1), searches = listOf("outro"))
        assertTrue(store.save(biaI))

        val idAna = ana.profileId
        assertTrue(store.rename("Ana", "Carla"))
        assertEquals(idAna, store.idFor("Carla"))
        assertNull(store.idFor("Ana"))
        assertNull(store.load("Ana"))

        val carla = store.load("Carla")!!
        assertEquals(idAna, carla.profileId)
        assertEquals("Carla", carla.name)
        assertEquals(1, carla.list.size)
        assertEquals(10_000L, carla.history.values.single().pos)
        assertEquals(2, carla.ratings["imdb:tt1234567"])

        // Os dados da Bia não foram misturados nem sobrescritos.
        val biaBack = store.loadById(bia.profileId)!!
        assertEquals(mapOf("imdb:tt7654321" to -1), biaBack.ratings)
        assertEquals(listOf("outro"), biaBack.searches)
        assertTrue(biaBack.list.isEmpty())
        assertTrue(biaBack.history.isEmpty())

        // Renomear para um nome já usado é recusado e não altera o índice.
        assertFalse(store.rename("Carla", "Bia"))
        assertNull(store.idFor("Bia")?.takeIf { it == idAna })
        assertEquals(bia.profileId, store.idFor("Bia"))

        store.delete("Bia")
        assertNull(store.loadById(bia.profileId))
        assertEquals(listOf("Carla"), store.knownUsers())
        assertNotNull(store.loadById(idAna))
    }

    @Test
    fun legacyStoreMigratesOncePreservingDataBackupAndCorruption() {
        val legacyAna = """
            {"name":"Ana","ts":123,"list":[{"id":"tt1234567","type":"movie","name":"Filme","poster":null,"background":null,"genres":[],"releaseInfo":"2020","ageRating":"12"}],"history":[{"key":"imdb:tt1234567","id":"tt1234567","type":"movie","name":"Filme","poster":null,"background":null,"genres":[],"season":0,"episode":0,"epTitle":"","pos":70000,"dur":100000,"t":10,"done":false,"releaseInfo":null,"ageRating":null}],"searches":["filme"],"adTitles":[],"adOffTitles":[],"ratings":{"imdb:tt1234567":1},"trailers":[],"ratedTitles":[],"campoDesconhecido":{"ok":true}}
        """.trimIndent()
        usersPrefs().edit()
            .putString("users", """["Ana","Beto"]""")
            .putString("last", "Ana")
            .putString("u_ana", legacyAna)
            .putString("u_beto", "isto-não-é-json")
            .putBoolean("signed_out", false)
            .commit()
        // Chaves legadas eram sempre normalizadas em minúsculas: <nome>|<campo>.
        profilePrefs().edit()
            .putString("ana|avatar", "p3")
            .putString("ana|parental", "12")
            .putBoolean("ana|autonext", false)
            .commit()

        val store = UserStore(ctx)
        store.prepare()
        assertEquals(listOf("Ana", "Beto"), store.knownUsers())
        val idAna = store.idFor("Ana")!!
        val idBeto = store.idFor("Beto")!!
        assertTrue(ProfileIdentity.isValidId(idAna))
        assertTrue(ProfileIdentity.isValidId(idBeto))
        assertNotEquals(idAna, idBeto)

        val ana = store.load("Ana")!!
        assertEquals(idAna, ana.profileId)
        assertEquals(123L, ana.ts)
        assertEquals(70_000L, ana.history.values.single().pos)
        assertEquals(1, ana.ratings["imdb:tt1234567"])
        assertEquals("Ana", store.lastUser)
        assertEquals(false, store.signedOut)

        // Backup e chaves legadas ficam preservados para rollback.
        val up = usersPrefs()
        assertEquals(2, up.getInt("schema", 0))
        assertTrue(up.contains("migration_v1_backup"))
        assertTrue(up.contains("migration_v1_at"))
        assertEquals(legacyAna, up.getString("u_ana", null))
        assertEquals("isto-não-é-json", up.getString("u_beto", null))
        val backup = ProfileMigration.parseBackup(up.getString("migration_v1_backup", null))
        assertEquals(legacyAna, backup["u_ana"])
        assertEquals("isto-não-é-json", backup["u_beto"])

        // Registro inválido no legado: mínimo válido + bruto preservado em _corrupt.
        assertEquals("isto-não-é-json", up.getString("p_${idBeto}_corrupt", null))
        val beto = store.load("Beto")!!
        assertEquals(idBeto, beto.profileId)
        assertEquals("Beto", beto.name)

        // Preferências por nome migradas para <uuid>|<campo>; legado fica inerte.
        val pp = profilePrefs()
        assertEquals(true, pp.getBoolean(ProfilePrefsMigration.KEY_MIGRATED, false))
        assertEquals("p3", pp.getString("$idAna|avatar", null))
        assertEquals("12", pp.getString("$idAna|parental", null))
        assertEquals(false, pp.getBoolean("$idAna|autonext", true))
        assertEquals("p3", pp.getString("ana|avatar", null))

        // Idempotente: nova instância não muda IDs nem dados.
        val again = UserStore(ctx)
        again.prepare()
        assertEquals(idAna, again.idFor("Ana"))
        assertEquals(idBeto, again.idFor("Beto"))
        assertEquals(70_000L, again.load("Ana")!!.history.values.single().pos)
    }

    @Test
    fun corruptedPrimaryRecoversFromBackupAndPreservesRawBytes() {
        val store = UserStore(ctx)
        val ana = store.create("Ana")!!
        val id = ana.profileId
        val v1 = ana.copy(ratings = mapOf("tt1234567" to 1))
        val v2 = ana.copy(ratings = mapOf("tt1234567" to 2), searches = listOf("novo"))
        assertTrue(store.save(v1))
        assertTrue(store.save(v2))
        assertEquals(mapOf("imdb:tt1234567" to 2), store.loadById(id)!!.ratings)
        // O backup guarda a versão anterior (v1) antes de v2 sobrescrever.
        val bak = usersPrefs().getString("p_${id}_bak", null)
        assertNotNull(bak)
        assertEquals(1, UserData.fromJson(JSONObject(bak!!), "Ana").ratings["imdb:tt1234567"])

        // Simula gravação corrompida do registro primário.
        usersPrefs().edit().putString("p_$id", "{corrompido").commit()
        val recovered = store.loadById(id)!!
        assertEquals(id, recovered.profileId)
        assertEquals("Ana", recovered.name)
        assertEquals(mapOf("imdb:tt1234567" to 1), recovered.ratings)
        assertTrue(recovered.searches.isEmpty())
        // Bruto inválido vai para _corrupt e o primário é restaurado do backup.
        val up = usersPrefs()
        assertEquals("{corrompido", up.getString("p_${id}_corrupt", null))
        assertEquals(bak, up.getString("p_$id", null))
    }

    @Test
    fun corruptedWithoutBackupKeepsCorruptCopyAndMinimalProfile() {
        val store = UserStore(ctx)
        val bia = store.create("Bia")!!
        val id = bia.profileId
        // Ainda não houve segunda gravação: não existe _bak.
        assertFalse(usersPrefs().contains("p_${id}_bak"))
        usersPrefs().edit().putString("p_$id", "lixo").commit()
        val out = store.loadById(id)!!
        assertEquals(id, out.profileId)
        assertEquals("Bia", out.name)
        val up = usersPrefs()
        assertEquals("lixo", up.getString("p_${id}_corrupt", null))
        // O primário volta a ser um JSON válido mesmo sem backup confiável.
        val raw = up.getString("p_$id", null)
        assertNotNull(raw)
        assertNotNull(runCatching { JSONObject(raw!!) }.getOrNull())
    }

    @Test
    fun deletedProfileCannotBeRecreatedByLateSave() {
        val store = UserStore(ctx)
        val ana = store.create("Ana")!!
        store.delete("Ana")
        assertEquals(emptyList<String>(), store.knownUsers())
        val late = ana.copy(ratings = mapOf("tt1234567" to 2))
        assertFalse(store.save(late))
        assertNull(store.idFor("Ana"))
        assertNull(store.load("Ana"))
        assertFalse(usersPrefs().contains("p_${ana.profileId}"))
    }

    @Test
    fun profilePrefsAreKeyedByUuidAndClearRemovesAllFields() {
        val store = UserStore(ctx)
        val ana = store.create("Ana")!!
        ProfilePrefs.bindDirectory(store.directory)
        ProfilePrefs.setPin("Ana", "1234")
        ProfilePrefs.setParental("Ana", "12")
        ProfilePrefs.setAutoNext("Ana", false)
        ProfilePrefs.setAvatar("Ana", "p4")
        val tmp = File(ctx.cacheDir, "avatar-${ana.profileId}.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        profilePrefs().edit().putString("${ana.profileId}|photo", tmp.path).commit()

        assertTrue(ProfilePrefs.hasPin("Ana"))
        assertEquals("12", ProfilePrefs.parental("Ana"))
        assertFalse(ProfilePrefs.autoNext("Ana"))
        assertEquals("p4", ProfilePrefs.avatar("Ana"))
        assertEquals(tmp.path, profilePrefs().getString("${ana.profileId}|photo", null))

        // Renomear não move nada: as chaves são pelo UUID.
        assertTrue(store.rename("Ana", "Carla"))
        ProfilePrefs.bindDirectory(store.directory)
        assertTrue(ProfilePrefs.hasPin("Carla"))
        assertEquals("12", ProfilePrefs.parental("Carla"))
        assertFalse(ProfilePrefs.autoNext("Carla"))

        ProfilePrefs.clear("Carla")
        assertFalse(ProfilePrefs.hasPin("Carla"))
        assertEquals("free", ProfilePrefs.parental("Carla"))
        assertTrue(ProfilePrefs.autoNext("Carla"))
        assertNull(ProfilePrefs.avatar("Carla"))
        assertFalse(tmp.exists())
        assertTrue(profilePrefs().all.keys.none { it.startsWith("${ana.profileId}|") })
    }
}
