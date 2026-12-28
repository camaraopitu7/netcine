package com.lumen.app.cloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumen.app.AppPrefs
import com.lumen.app.PinResult
import com.lumen.app.ProfilePrefs
import com.lumen.app.UserData
import com.lumen.app.UserStore
import com.lumen.app.metaStateKey
import com.lumen.app.toMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

/**
 * Testes instrumentados da Fase 5 contra a stack local do Supabase (API em
 * `http://10.0.2.2:54321`). Cobrem os cenários de integração da migração consentida:
 * instalação nova (1), um perfil (2), vários perfis (3), PIN individual (5), UUID remoto
 * igual (7), divergência/exclusão remota (8), interrupção/retomada offline (9/10),
 * dois dispositivos e sync pós-migração (13/14), logout/exclusão preservando locais (16/17)
 * e dispositivo revogado sem migrar.
 *
 * Nunca usa projeto/credenciais reais: e-mails aleatórios em example.com e chaves
 * padrão da stack local (service_role só para inspecionar o estado nos asserts).
 */
@RunWith(AndroidJUnit4::class)
class CloudMigrationEmulatorTest {

    private lateinit var users: UserStore
    private lateinit var cloudStorage: AndroidCloudStorage
    private val clouds = ArrayList<CloudBackend>()
    private val managers = ArrayList<CloudManager>()
    private val scopes = ArrayList<CoroutineScope>()
    private val registered = HashSet<String>()
    @Volatile
    private var activeProfileId: String? = null
    private val email = CloudEmu.uniqueEmail("mig")
    private val password = CloudEmu.defaultPassword()

    @Before
    fun setUp() {
        users = CloudEmu.resetLocalState()
        cloudStorage = AndroidCloudStorage(CloudEmu.context())
        activeProfileId = null
        clouds.clear()
        managers.clear()
        scopes.clear()
        registered.clear()
    }

    @After
    fun tearDown() {
        val snapshot = managers.toList()
        CloudEmu.onMain {
            snapshot.forEach { runCatching { it.release() } }
            scopes.toList().forEach { runCatching { it.cancel() } }
        }
        managers.clear()
        scopes.clear()
        for (c in clouds) CloudEmu.closeCloud(c)
        clouds.clear()
        runCatching { ProfilePrefs.setSyncableChangedListener(null) }
        runCatching { CloudEmu.resetLocalState() }
    }

    // ------------------------------------------------------------ helpers

    private fun newCloud(tag: String): CloudBackend =
        CloudEmu.newCloud(tag).also { clouds += it }

    private fun newManager(cloud: CloudBackend): CloudManager {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scopes += scope
        val m = CloudEmu.onMain {
            CloudManager(
                context = CloudEmu.context(),
                users = users,
                scope = scope,
                currentProfileId = { activeProfileId },
                cloudProvider = { cloud },
            )
        }
        managers += m
        return m
    }

    private fun releaseManager(m: CloudManager) {
        CloudEmu.onMain { runCatching { m.release() } }
        managers.remove(m)
    }

    private fun createProfile(name: String): String {
        val created = requireNotNull(users.create(name)) { "não foi possível criar o perfil $name" }
        return created.profileId
    }

    private fun saveData(profileId: String, transform: (UserData) -> UserData): Boolean {
        val current = users.loadById(profileId) ?: return false
        return users.save(transform(current))
    }

    private fun ensureAccountRegistered(mail: String) {
        if (mail in registered) return
        val seedCloud = newCloud("seed")
        runBlocking { seedCloud.auth.register(mail, password) }
        CloudEmu.verifyAccount(requireNotNull(seedCloud.auth.currentSession()).uid)
        registered += mail
    }

    private fun registerOnExtraApp(mail: String): CloudBackend {
        val cloud = newCloud("extra")
        runBlocking { cloud.auth.register(mail, password) }
        CloudEmu.verifyAccount(requireNotNull(cloud.auth.currentSession()).uid)
        registered += mail
        return cloud
    }

    private fun signIn(m: CloudManager, mail: String = email, pass: String = password) {
        ensureAccountRegistered(mail)
        CloudEmu.onMain { m.signIn(mail, pass) }
        CloudEmu.awaitUntil("sessão da conta $mail", 30_000) {
            CloudEmu.onMain { m.session?.email == mail && !m.busy }
        }
    }

    private fun signOut(m: CloudManager) {
        CloudEmu.onMain { m.signOutAccount() }
        CloudEmu.awaitUntil("logout da conta", 20_000) {
            CloudEmu.onMain { m.session == null && !m.busy }
        }
    }

    private fun awaitOffer(m: CloudManager, count: Int, timeoutMs: Long = 30_000) {
        CloudEmu.awaitUntil("oferta de migração com $count candidato(s)", timeoutMs) {
            CloudEmu.onMain {
                !m.busy && !m.migrationLoading && !m.migrating &&
                    m.migrationCandidates.size == count
            }
        }
    }

    private fun awaitMigrationDone(m: CloudManager, profileIds: Set<String>, timeoutMs: Long = 60_000) {
        CloudEmu.awaitUntil("migração concluída de $profileIds", timeoutMs) {
            CloudEmu.onMain {
                !m.busy && !m.migrating && !m.migrationLoading &&
                    profileIds.all { pid ->
                        m.migrationState?.items?.firstOrNull { it.profileId == pid }?.status ==
                            CloudMigrationItemStatus.DONE
                    }
            }
        }
    }

    private fun awaitMigrationDone(m: CloudManager, profileId: String, timeoutMs: Long = 60_000) =
        awaitMigrationDone(m, setOf(profileId), timeoutMs)

    private fun awaitRemoteProfile(uid: String, profileId: String, timeoutMs: Long = 30_000) {
        CloudEmu.awaitUntil("perfil $profileId na nuvem", timeoutMs) {
            CloudEmu.ownerDocExists(uid, "profiles/$profileId")
        }
    }

    private fun awaitSyncIdle(m: CloudManager, timeoutMs: Long = 30_000) {
        CloudEmu.awaitUntil("sync ocioso", timeoutMs) {
            CloudEmu.onMain { !m.syncing }
        }
    }

    private fun authorize(m: CloudManager, profileId: String, pin: String): PinResult {
        val result = AtomicReference<PinResult?>(null)
        CloudEmu.onMain {
            m.authorizeMigrationProfile(profileId, pin) { r -> result.set(r) }
        }
        CloudEmu.awaitUntil("verificação de PIN do perfil $profileId", 25_000) {
            result.get() != null
        }
        return result.get()!!
    }

    private fun defaults(): Map<String, String> =
        CloudSchema.PREFERENCE_KEYS.associateWith { CloudSchema.defaultPreference(it) }

    private fun rawMigrationState(uid: String): String? =
        AppPrefs.open(CloudEmu.context(), AndroidCloudStorage.PREFS)
            .getString("migration|$uid", null)

    // ------------------------------------------------------------ cenários 1, 2 e 12

    @Test
    fun freshInstallHasNoExtraFlowAndSingleProfileNeedsConsent() {
        val cloudA = newCloud("devA")
        val m = newManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }

        // Conta nova sem perfis no aparelho: nenhum fluxo extra, vínculo ou estado.
        CloudEmu.awaitUntil("conta nova sem oferta nem estado", 20_000) {
            CloudEmu.onMain {
                m.session?.uid == uid && !m.busy && !m.migrationLoading && !m.migrating &&
                    m.migrationCandidates.isEmpty() && m.migrationState == null && m.migrationError == null
            }
        }
        assertTrue("sem perfis, nada é vinculado", cloudStorage.linkedProfiles(uid).isEmpty())
        assertNull(cloudStorage.loadMigrationState(uid))
        assertEquals(0, CloudEmu.ownerDocumentCount(uid, "profiles"))

        // Perfil local com dados que devem migrar e dados que nunca podem sair do aparelho.
        val pid = createProfile("Ana")
        activeProfileId = pid
        assertTrue(
            saveData(pid) { d ->
                d.copy(
                    list = listOf(CloudEmu.savedTitle("tt-mig-ana", "Filme Ana")),
                    history = mapOf(
                        "tt-mig-ana" to CloudEmu.watchEntry(
                            key = "tt-mig-ana",
                            id = "tt-mig-ana",
                            name = "Filme Ana",
                            pos = 40_000L,
                            dur = 100_000L,
                            t = 1_700_000_000_000L,
                            updatedAt = 1_700_000_000_000L,
                        ),
                    ),
                    ratings = mapOf("tt-mig-rating" to 2),
                    trailers = listOf(CloudEmu.savedTitle("tt-mig-trailer", "Trailer Ana")),
                    searches = listOf("busca-segredo-migracao"),
                    ts = 1_700_000_000_000L,
                )
            },
        )
        ProfilePrefs.setAvatar("Ana", "avatar-segredo-migracao")
        ProfilePrefs.setAudioLang("Ana", "en")
        ProfilePrefs.setParental("Ana", "12")

        CloudEmu.onMain { m.refreshMigrationOffer() }
        awaitOffer(m, 1)
        val cand = CloudEmu.onMain { m.migrationCandidates.single() }
        assertEquals(pid, cand.profileId)
        assertEquals("Ana", cand.name)
        assertEquals(CloudMigrationClass.NEW, cand.classification)
        assertTrue(cand.selectable)
        assertTrue(cand.unlocked)
        assertFalse(cand.hasPin)
        assertEquals(CloudMigrationSummary(1, 1, 1, 1), cand.summary)

        // A oferta não vincula, não envia e não persiste estado.
        assertTrue(cloudStorage.linkedProfiles(uid).isEmpty())
        assertFalse(CloudEmu.ownerDocExists(uid, "profiles/$pid"))
        assertNull(cloudStorage.loadMigrationState(uid))
        assertNull(CloudEmu.onMain { m.migrationState })

        // Consentimento explícito.
        CloudEmu.onMain { m.startMigration(setOf(pid)) }
        awaitMigrationDone(m, pid)

        assertTrue(CloudEmu.ownerDocExists(uid, "profiles/$pid"))
        assertTrue(pid in cloudStorage.linkedProfiles(uid))
        val after = users.loadById(pid)!!
        assertTrue(after.list.any { it.id == "tt-mig-ana" })
        assertTrue(after.history.values.any { it.id == "tt-mig-ana" })
        assertTrue(after.searches.contains("busca-segredo-migracao"))
        assertEquals("avatar-segredo-migracao", ProfilePrefs.avatar("Ana"))
        assertFalse(ProfilePrefs.hasPin("Ana"))
        assertTrue("backup local criado antes de enviar", cloudStorage.hasBackup(pid))

        val persisted = cloudStorage.loadMigrationState(uid)
        assertNotNull(persisted)
        assertEquals(CloudMigrationItemStatus.DONE, persisted!!.items.single().status)
        assertEquals(pid, persisted.items.single().profileId)

        // Conteúdo remoto correto e sem PIN/avatar/buscas.
        awaitRemoteProfile(uid, pid)
        CloudEmu.awaitUntil("itens e preferências na nuvem", 30_000) {
            CloudEmu.ownerDocumentCount(uid, "profiles/$pid/history") >= 1 &&
                CloudEmu.ownerDocumentCount(uid, "profiles/$pid/saved") >= 1 &&
                CloudEmu.ownerDocumentCount(uid, "profiles/$pid/trailers") >= 1 &&
                CloudEmu.ownerDocExists(uid, "profiles/$pid/preferences/audio") &&
                CloudEmu.ownerDocExists(uid, "profiles/$pid/preferences/parental")
        }
        val dump = CloudEmu.ownerProfileDump(uid, pid)
        assertTrue(dump.contains("Filme Ana"))
        assertTrue(CloudEmu.ownerGet("users/$uid/profiles/$pid/preferences/audio").second.contains("\"en\""))
        assertTrue(CloudEmu.ownerGet("users/$uid/profiles/$pid/preferences/parental").second.contains("12"))
        val fields = CloudEmu.collectFieldNames(dump)
        for (forbidden in listOf("pin", "salt", "avatar", "photo", "searches", "password", "token", "email")) {
            assertFalse("campo proibido '$forbidden' na nuvem", fields.contains(forbidden))
        }
        for (secret in listOf("busca-segredo-migracao", "avatar-segredo-migracao")) {
            assertFalse("segredo '$secret' na nuvem", dump.contains(secret))
        }
        // Backup local também não guarda buscas/avatar/PIN.
        val backup = cloudStorage.backupJson(pid)!!
        assertTrue(backup.toString().contains("Filme Ana"))
        assertFalse(backup.toString().contains("busca-segredo-migracao"))
        assertFalse(backup.toString().contains("avatar-segredo-migracao"))
        assertFalse(backup.toString().contains("searches"))
    }

    // ------------------------------------------------------------ cenários 3 e 4

    @Test
    fun multipleProfilesOnlySelectedAreMigratedWithDistinctData() {
        val ana = createProfile("Ana")
        val bia = createProfile("Bia")
        val carla = createProfile("Carla")
        activeProfileId = ana
        assertTrue(
            saveData(ana) { d ->
                d.copy(
                    list = listOf(CloudEmu.savedTitle("tt-ana-1", "Filme Ana")),
                    history = mapOf(
                        "tt-ana-1" to CloudEmu.watchEntry(
                            "tt-ana-1", "tt-ana-1", "Filme Ana", 10_000L, 100_000L, 1_700_000_000_000L,
                        ),
                    ),
                    ts = 1_700_000_000_000L,
                )
            },
        )
        assertTrue(
            saveData(bia) { d ->
                d.copy(
                    list = listOf(CloudEmu.savedTitle("tt-bia-1", "Filme Bia")),
                    history = mapOf(
                        "tt-bia-1" to CloudEmu.watchEntry(
                            "tt-bia-1", "tt-bia-1", "Filme Bia", 20_000L, 100_000L, 1_700_000_000_000L,
                        ),
                    ),
                    ts = 1_700_000_000_000L,
                )
            },
        )
        assertTrue(
            saveData(carla) { d ->
                d.copy(
                    list = listOf(CloudEmu.savedTitle("tt-carla-1", "Filme Carla")),
                    ts = 1_700_000_000_000L,
                )
            },
        )
        ProfilePrefs.setAudioLang("Ana", "en")
        ProfilePrefs.setAudioLang("Bia", "es")
        ProfilePrefs.setAudioLang("Carla", "pt")

        val cloudA = newCloud("devA")
        val m = newManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }
        CloudEmu.onMain { m.refreshMigrationOffer() }
        awaitOffer(m, 3)
        assertTrue(cloudStorage.linkedProfiles(uid).isEmpty())
        assertFalse(CloudEmu.ownerDocExists(uid, "profiles/$ana"))
        assertFalse(CloudEmu.ownerDocExists(uid, "profiles/$bia"))
        assertFalse(CloudEmu.ownerDocExists(uid, "profiles/$carla"))

        // Seleciona só Ana e Bia; Carla fica local.
        CloudEmu.onMain { m.startMigration(setOf(ana, bia)) }
        awaitMigrationDone(m, setOf(ana, bia))

        assertTrue(CloudEmu.ownerDocExists(uid, "profiles/$ana"))
        assertTrue(CloudEmu.ownerDocExists(uid, "profiles/$bia"))
        assertFalse(CloudEmu.ownerDocExists(uid, "profiles/$carla"))
        assertEquals(setOf(ana, bia), cloudStorage.linkedProfiles(uid))
        assertEquals(setOf(ana, bia), CloudEmu.onMain { m.migrationState!!.items.map { it.profileId }.toSet() })

        val dumpAna = CloudEmu.ownerProfileDump(uid, ana)
        val dumpBia = CloudEmu.ownerProfileDump(uid, bia)
        assertTrue(dumpAna.contains("Filme Ana"))
        assertFalse("dados de Bia não vazam para Ana", dumpAna.contains("Filme Bia"))
        assertFalse(dumpAna.contains("Filme Carla"))
        assertTrue(dumpBia.contains("Filme Bia"))
        assertFalse("dados de Ana não vazam para Bia", dumpBia.contains("Filme Ana"))
        assertTrue(CloudEmu.ownerGet("users/$uid/profiles/$ana/preferences/audio").second.contains("\"en\""))
        assertTrue(CloudEmu.ownerGet("users/$uid/profiles/$bia/preferences/audio").second.contains("\"es\""))
        assertTrue(cloudStorage.hasBackup(ana))
        assertTrue(cloudStorage.hasBackup(bia))
        assertFalse(cloudStorage.hasBackup(carla))

        // Perfil não selecionado continua local e não sincroniza nem por alteração/debounce.
        val carlaData = users.loadById(carla)!!
        assertTrue(carlaData.list.any { it.id == "tt-carla-1" })
        assertTrue(
            saveData(carla) { d ->
                d.copy(list = d.list + CloudEmu.savedTitle("tt-carla-2", "Carla Local 2"))
            },
        )
        CloudEmu.onMain { m.onLocalDataChanged(carla) }
        Thread.sleep(1_200)
        assertFalse("perfil não selecionado não vai para a nuvem", CloudEmu.ownerDocExists(uid, "profiles/$carla"))
        assertTrue(cloudStorage.linkedProfiles(uid).none { it == carla })
        assertTrue(users.loadById(carla)!!.list.any { it.id == "tt-carla-2" })
    }

    // ------------------------------------------------------------ cenário 5 (PIN individual)

    @Test
    fun pinProtectedProfileRequiresIndividualAuthorizationAndLockoutIsReported() {
        val ana = createProfile("Ana")
        val bia = createProfile("Bia")
        val carla = createProfile("Carla")
        ProfilePrefs.setPin("Bia", "9876")
        ProfilePrefs.setPin("Carla", "1357")
        activeProfileId = ana
        assertTrue(
            saveData(bia) { d ->
                d.copy(list = listOf(CloudEmu.savedTitle("tt-bia-pin", "Filme com PIN")))
            },
        )

        val cloudA = newCloud("devA")
        val m = newManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }
        CloudEmu.onMain { m.refreshMigrationOffer() }
        awaitOffer(m, 3)

        val before = CloudEmu.onMain { m.migrationCandidates.associateBy { it.profileId } }
        assertTrue(before[ana]!!.unlocked && before[ana]!!.selectable && !before[ana]!!.hasPin)
        for (pid in listOf(bia, carla)) {
            assertTrue(before[pid]!!.hasPin)
            assertFalse("perfil $pid bloqueado não está desbloqueado", before[pid]!!.unlocked)
            assertFalse("perfil $pid bloqueado não é selecionável", before[pid]!!.selectable)
        }

        // PIN errado não desbloqueia nem autoriza outro perfil.
        assertTrue(authorize(m, bia, "0000") is PinResult.Wrong)
        assertTrue(CloudEmu.onMain { m.migrationUnlockedIds.isEmpty() })
        assertFalse(CloudEmu.onMain { m.migrationCandidates.first { it.profileId == bia }.unlocked })

        // PIN correto de Bia libera só Bia; Carla continua bloqueada.
        assertTrue(authorize(m, bia, "9876") is PinResult.Ok)
        CloudEmu.awaitUntil("somente Bia desbloqueada", 15_000) {
            CloudEmu.onMain {
                m.migrationUnlockedIds == setOf(bia) &&
                    m.migrationCandidates.first { it.profileId == bia }.unlocked &&
                    m.migrationCandidates.first { it.profileId == bia }.selectable &&
                    !m.migrationCandidates.first { it.profileId == carla }.unlocked &&
                    !m.migrationCandidates.first { it.profileId == carla }.selectable
            }
        }
        // Desbloquear não vincula nem envia automaticamente.
        assertTrue(cloudStorage.linkedProfiles(uid).isEmpty())
        assertFalse(CloudEmu.ownerDocExists(uid, "profiles/$bia"))

        // Tentar migrar Carla bloqueada é recusado sem persistir estado.
        CloudEmu.onMain { m.startMigration(setOf(carla)) }
        CloudEmu.awaitUntil("seleção com PIN bloqueado recusada", 25_000) {
            CloudEmu.onMain {
                !m.migrationLoading && !m.migrating && m.migrationError?.contains("PIN") == true
            }
        }
        assertNull(CloudEmu.onMain { m.migrationState })
        assertNull(cloudStorage.loadMigrationState(uid))
        assertFalse(CloudEmu.ownerDocExists(uid, "profiles/$carla"))
        assertFalse(carla in cloudStorage.linkedProfiles(uid))

        // Bloqueio progressivo: 5 tentativas erradas bloqueiam Carla (mesmo com PIN certo depois).
        var locked: PinResult.Locked? = null
        for (i in 1..5) {
            when (val r = authorize(m, carla, "0000")) {
                is PinResult.Wrong -> Unit
                is PinResult.Locked -> {
                    locked = r
                    break
                }
                else -> fail("PIN errado não pode autorizar (tentativa $i)")
            }
        }
        assertNotNull("5 tentativas erradas devem bloquear Carla", locked)
        assertTrue(locked!!.remainingMs > 0)
        val duringLock = authorize(m, carla, "1357")
        assertTrue("PIN correto durante bloqueio continua bloqueado", duringLock is PinResult.Locked)
        assertFalse(CloudEmu.onMain { carla in m.migrationUnlockedIds })

        // Trocar/sair de perfil local limpa autorizações de PIN e o plano em memória.
        CloudEmu.onMain { m.onActiveProfileChanged() }
        assertTrue(CloudEmu.onMain { m.migrationUnlockedIds.isEmpty() })
        assertTrue(CloudEmu.onMain { m.migrationCandidates.isEmpty() })
        assertTrue("Bia precisa de novo PIN após troca de perfil", authorize(m, bia, "9876") is PinResult.Ok)
        CloudEmu.awaitUntil("Bia reautorizada após troca de perfil", 15_000) {
            CloudEmu.onMain { m.migrationUnlockedIds == setOf(bia) }
        }

        // Bia (já autorizada) migra normalmente; PIN nunca sai do aparelho.
        CloudEmu.onMain { m.startMigration(setOf(bia)) }
        awaitMigrationDone(m, bia)
        awaitRemoteProfile(uid, bia)
        assertTrue(cloudStorage.linkedProfiles(uid).contains(bia))
        assertFalse(bia in cloudStorage.linkedProfiles(uid) && carla in cloudStorage.linkedProfiles(uid))
        assertFalse(CloudEmu.ownerDocExists(uid, "profiles/$carla"))
        assertTrue(users.loadById(bia)!!.list.any { it.id == "tt-bia-pin" })
        assertTrue("PIN local permanece", ProfilePrefs.hasPin("Bia"))
        assertTrue("Carla local preservada", users.loadById(carla) != null)

        val dumpBia = CloudEmu.ownerProfileDump(uid, bia)
        assertTrue(dumpBia.contains("Filme com PIN"))
        assertFalse(dumpBia.contains("9876"))
        val fields = CloudEmu.collectFieldNames(dumpBia)
        for (forbidden in listOf("pin", "salt", "pinHash", "avatar", "photo")) {
            assertFalse("campo '$forbidden' não deve ir para a nuvem", fields.contains(forbidden))
        }
        val rawState = rawMigrationState(uid)
        assertNotNull(rawState)
        assertFalse(rawState!!.contains("9876"))
        assertFalse(rawState.contains("pin"))
        val rawBackup = cloudStorage.backupJson(bia).toString()
        assertFalse(rawBackup.contains("9876"))
        val backupFields = CloudEmu.collectFieldNames(rawBackup)
        for (forbidden in listOf("pin", "pinHash", "pinSalt", "salt", "avatar", "photo", "searches")) {
            assertFalse("campo '$forbidden' não deve ir para o backup local", backupFields.contains(forbidden))
        }
    }

    // ------------------------------------------------------------ cenário 7 (UUID remoto igual)

    @Test
    fun sameUuidRemoteEqualToLocalIsLinkedWithoutOverwrite() {
        val pid = createProfile("Ana")
        activeProfileId = pid
        assertTrue(
            saveData(pid) { d ->
                d.copy(
                    list = listOf(CloudEmu.savedTitle("tt-same-1", "Filme Igual")),
                    history = mapOf(
                        "tt-same-1" to CloudEmu.watchEntry(
                            "tt-same-1", "tt-same-1", "Filme Igual", 30_000L, 100_000L, 1_700_000_000_000L,
                        ),
                    ),
                    ts = 1_700_000_000_000L,
                )
            },
        )
        ProfilePrefs.setAudioLang("Ana", "en")

        val cloudA = newCloud("devA")
        val m = newManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }

        // Outro dispositivo cria exatamente o mesmo perfil lógico (mesmo UUID).
        val localSnap = requireNotNull(CloudProfileSyncService(users, cloudStorage).snapshot(pid))
        val cloudB = newCloud("devB")
        runBlocking { cloudB.auth.signIn(email, password) }
        assertEquals(uid, cloudB.auth.currentSession()?.uid)
        val devB = DeviceB(gateway = cloudB.gateway, snapshot = localSnap)
        val seeded = runBlocking { devB.sync(uid, source = "device-2") }
        assertFalse(seeded.detached)
        awaitRemoteProfile(uid, pid)
        val remoteBefore = CloudEmu.ownerGet("users/$uid/profiles/$pid").second

        CloudEmu.onMain { m.refreshMigrationOffer() }
        CloudEmu.awaitUntil("classificação SAME do perfil", 30_000) {
            CloudEmu.onMain {
                !m.busy && !m.migrationLoading && !m.migrating &&
                    m.migrationCandidates.singleOrNull()?.classification == CloudMigrationClass.SAME
            }
        }
        val cand = CloudEmu.onMain { m.migrationCandidates.single() }
        assertTrue(cand.selectable)
        assertFalse(cand.hasPin)
        assertTrue(cloudStorage.linkedProfiles(uid).isEmpty())

        CloudEmu.onMain { m.startMigration(setOf(pid)) }
        awaitMigrationDone(m, pid)
        awaitSyncIdle(m)

        assertTrue(pid in cloudStorage.linkedProfiles(uid))
        assertEquals(
            "perfil remoto não pode ser reescrito quando é logicamente igual",
            remoteBefore,
            CloudEmu.ownerGet("users/$uid/profiles/$pid").second,
        )
        assertEquals(1, CloudEmu.ownerDocumentCount(uid, "profiles"))
        assertTrue(cloudStorage.hasBackup(pid))
        val after = users.loadById(pid)!!
        assertTrue(after.list.any { it.id == "tt-same-1" })
        assertTrue(after.history.values.any { it.id == "tt-same-1" })
        assertEquals("en", ProfilePrefs.syncablePrefs(pid)["audio"])
    }

    // ------------------------------------------------------------ cenário 8 (divergência/exclusão)

    @Test
    fun conflictAndRemoteDeletedAreRejectedWithoutOverwriteOrResurrection() {
        val bia = createProfile("Bia")
        val duda = createProfile("Duda")
        activeProfileId = bia
        assertTrue(
            saveData(bia) { d ->
                d.copy(
                    list = listOf(CloudEmu.savedTitle("tt-bia-local", "Filme Bia Local")),
                    ts = 1_700_000_000_000L,
                )
            },
        )
        assertTrue(
            saveData(duda) { d ->
                d.copy(
                    list = listOf(CloudEmu.savedTitle("tt-duda-local", "Filme Duda Local")),
                    ts = 1_700_000_000_000L,
                )
            },
        )

        val cloudA = newCloud("devA")
        val m = newManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }

        // Outro dispositivo publica os mesmos UUIDs com conteúdo divergente e um tombstone.
        val cloudB = newCloud("devB")
        runBlocking { cloudB.auth.signIn(email, password) }
        val remoteBia = DeviceB(
            gateway = cloudB.gateway,
            snapshot = LocalProfileSnapshot(
                profileId = bia,
                name = "Bia Remota",
                userData = UserData(
                    name = "Bia Remota",
                    profileId = bia,
                    list = listOf(CloudEmu.savedTitle("tt-bia-remoto", "Remoto Bia")),
                ),
                prefs = defaults(),
            ),
        )
        val remoteDuda = DeviceB(
            gateway = cloudB.gateway,
            snapshot = LocalProfileSnapshot(
                profileId = duda,
                name = "Duda Remota",
                userData = UserData(
                    name = "Duda Remota",
                    profileId = duda,
                    list = listOf(CloudEmu.savedTitle("tt-duda-remoto", "Remoto Duda")),
                ),
                prefs = defaults(),
            ),
        )
        assertFalse(runBlocking { remoteBia.sync(uid, "device-2") }.detached)
        assertFalse(runBlocking { remoteDuda.sync(uid, "device-2") }.detached)
        awaitRemoteProfile(uid, bia)
        awaitRemoteProfile(uid, duda)
        assertTrue(runBlocking { remoteDuda.deleteRemoteProfile(uid) })
        assertTrue(CloudEmu.ownerProfileDeleted(uid, duda))
        val biaRemoteBefore = CloudEmu.ownerGet("users/$uid/profiles/$bia").second

        CloudEmu.onMain { m.refreshMigrationOffer() }
        CloudEmu.awaitUntil("classificação de conflito e exclusão", 30_000) {
            CloudEmu.onMain {
                !m.busy && !m.migrationLoading && !m.migrating && m.migrationCandidates.size == 2
            }
        }
        val byId = CloudEmu.onMain { m.migrationCandidates.associateBy { it.profileId } }
        assertEquals(CloudMigrationClass.CONFLICT, byId[bia]!!.classification)
        assertFalse(byId[bia]!!.selectable)
        assertEquals("Bia Remota", byId[bia]!!.remoteName)
        assertEquals(CloudMigrationClass.REMOTE_DELETED, byId[duda]!!.classification)
        assertFalse(byId[duda]!!.selectable)

        // Conflito: recusa sem persistir estado, sem vínculo e sem tocar no remoto/local.
        CloudEmu.onMain { m.startMigration(setOf(bia)) }
        CloudEmu.awaitUntil("conflito recusado", 25_000) {
            CloudEmu.onMain {
                !m.migrationLoading && !m.migrating && m.migrationError?.contains("diferentes") == true
            }
        }
        assertNull(CloudEmu.onMain { m.migrationState })
        assertNull(cloudStorage.loadMigrationState(uid))
        assertFalse(bia in cloudStorage.linkedProfiles(uid))
        assertEquals("perfil remoto de conflito intacto", biaRemoteBefore, CloudEmu.ownerGet("users/$uid/profiles/$bia").second)
        assertEquals("Bia", users.nameFor(bia))
        assertTrue(users.loadById(bia)!!.list.any { it.id == "tt-bia-local" })

        // Excluído na nuvem: não ressuscita e não vincula.
        CloudEmu.onMain { m.startMigration(setOf(duda)) }
        CloudEmu.awaitUntil("exclusão remota recusada", 25_000) {
            CloudEmu.onMain {
                !m.migrationLoading && !m.migrating && m.migrationError?.contains("excluído na nuvem") == true
            }
        }
        assertNull(CloudEmu.onMain { m.migrationState })
        assertNull(cloudStorage.loadMigrationState(uid))
        assertFalse(duda in cloudStorage.linkedProfiles(uid))
        assertTrue("tombstone remoto preservado", CloudEmu.ownerProfileDeleted(uid, duda))
        assertEquals("Duda", users.nameFor(duda))
        assertTrue(users.loadById(duda)!!.list.any { it.id == "tt-duda-local" })
    }

    // ------------------------------------------------------------ cenários 9, 10 e 16

    @Test
    fun offlinePendingSurvivesRestartLogoutAndNewAccountIsolationThenResumesWithPin() {
        val ana = createProfile("Ana")
        ProfilePrefs.setPin("Ana", "2468")
        activeProfileId = ana
        assertTrue(
            saveData(ana) { d ->
                d.copy(
                    list = listOf(CloudEmu.savedTitle("tt-off-1", "Filme Offline")),
                    history = mapOf(
                        "tt-off-1" to CloudEmu.watchEntry(
                            "tt-off-1", "tt-off-1", "Filme Offline", 50_000L, 100_000L, 1_700_000_000_000L,
                        ),
                    ),
                    ts = 1_700_000_000_000L,
                )
            },
        )

        val cloudA = newCloud("devA")
        val flaky = PushFailGateway(cloudA.gateway)
        val m = newManager(cloudA.copy(gateway = flaky))
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }
        CloudEmu.onMain { m.refreshMigrationOffer() }
        awaitOffer(m, 1)
        assertFalse(CloudEmu.onMain { m.migrationCandidates.single().unlocked })

        assertTrue(authorize(m, ana, "2468") is PinResult.Ok)
        CloudEmu.awaitUntil("Ana autorizada para migrar", 15_000) {
            CloudEmu.onMain { m.migrationUnlockedIds == setOf(ana) }
        }

        // Confirmar funciona (pull OK); o envio falha por rede => PENDING/offline persistido.
        flaky.failPush = true
        CloudEmu.onMain { m.startMigration(setOf(ana)) }
        CloudEmu.awaitUntil("migração pausada por falta de conexão", 45_000) {
            CloudEmu.onMain {
                !m.busy && !m.migrating && !m.migrationLoading &&
                    m.migrationState?.items?.firstOrNull { it.profileId == ana }?.status ==
                    CloudMigrationItemStatus.PENDING &&
                    m.migrationState?.items?.firstOrNull { it.profileId == ana }?.lastError == "offline"
            }
        }
        val diskPending = cloudStorage.loadMigrationState(uid)
        assertNotNull("estado pendente persistido antes do sync", diskPending)
        assertEquals(CloudMigrationItemStatus.PENDING, diskPending!!.pending.single().status)
        assertEquals("offline", diskPending.pending.single().lastError)
        assertTrue(cloudStorage.hasBackup(ana))
        assertNotNull(users.loadById(ana))
        assertFalse("nada subiu sem rede", CloudEmu.ownerDocExists(uid, "profiles/$ana"))
        assertTrue("vínculo criado antes do sync permanece", ana in cloudStorage.linkedProfiles(uid))

        // "Reabre o app": nova instância do CloudManager com a mesma sessão persiste o estado.
        releaseManager(m)
        val m2 = newManager(cloudA.copy(gateway = flaky))
        CloudEmu.awaitUntil("nova instância carrega pendência aguardando PIN", 40_000) {
            CloudEmu.onMain {
                m2.session?.uid == uid && !m2.busy && !m2.migrationLoading && !m2.migrating &&
                    m2.migrationState?.items?.firstOrNull { it.profileId == ana }?.status ==
                    CloudMigrationItemStatus.PENDING &&
                    m2.migrationState?.items?.firstOrNull { it.profileId == ana }?.lastError == "pin_required"
            }
        }
        assertTrue("autorização de PIN não é persistida entre instâncias", CloudEmu.onMain { m2.migrationUnlockedIds.isEmpty() })
        assertFalse(CloudEmu.ownerDocExists(uid, "profiles/$ana"))

        // Logout preserva estado e dados locais; outra conta não vê a pendência de A.
        signOut(m2)
        assertNull(CloudEmu.onMain { m2.migrationState })
        assertNotNull("pendência sobrevive ao logout", cloudStorage.loadMigrationState(uid)?.pending?.single())
        val emailB = CloudEmu.uniqueEmail("contab")
        registerOnExtraApp(emailB)
        signIn(m2, emailB, password)
        val uidB = CloudEmu.onMain { m2.session!!.uid }
        assertTrue(uidB != uid)
        CloudEmu.awaitUntil("conta B sem pendência nem oferta", 30_000) {
            CloudEmu.onMain {
                !m2.busy && !m2.migrationLoading && !m2.migrating &&
                    m2.migrationState == null && m2.migrationCandidates.isEmpty()
            }
        }
        assertNull("estado de A não aparece para B", cloudStorage.loadMigrationState(uidB))
        assertTrue(cloudStorage.linkedProfiles(uidB).isEmpty())
        assertTrue("vínculo de A preservado", ana in cloudStorage.linkedProfiles(uid))
        assertNull(m2.migrationError)
        signOut(m2)

        // Volta à conta A: pendência restaurada; PIN precisa ser digitado de novo.
        signIn(m2)
        CloudEmu.awaitUntil("pendência de A restaurada aguardando PIN", 40_000) {
            CloudEmu.onMain {
                m2.session?.uid == uid && !m2.busy && !m2.migrationLoading && !m2.migrating &&
                    m2.migrationState?.items?.firstOrNull { it.profileId == ana }?.status ==
                    CloudMigrationItemStatus.PENDING &&
                    m2.migrationState?.items?.firstOrNull { it.profileId == ana }?.lastError == "pin_required"
            }
        }
        assertTrue(CloudEmu.onMain { m2.migrationUnlockedIds.isEmpty() })
        assertFalse(CloudEmu.ownerDocExists(uid, "profiles/$ana"))
        assertNotNull("dados locais preservados", users.loadById(ana))

        // Reconecta e desbloqueia: a pendência retoma e conclui sozinha.
        flaky.failPush = false
        assertTrue(authorize(m2, ana, "2468") is PinResult.Ok)
        awaitMigrationDone(m2, ana)
        awaitRemoteProfile(uid, ana)
        assertTrue(cloudStorage.hasBackup(ana))
        assertNotNull(users.loadById(ana))
        assertNull(CloudEmu.onMain { m2.migrationState!!.items.single().lastError })
        assertTrue(CloudEmu.ownerProfileDump(uid, ana).contains("Filme Offline"))
    }

    // ------------------------------------------------------------ cenários 13 e 14 (dois dispositivos)

    @Test
    fun postMigrationSyncConvergesWithSecondDeviceKeepingUuid() {
        val ana = createProfile("Ana")
        activeProfileId = ana
        assertTrue(
            saveData(ana) { d ->
                d.copy(
                    list = listOf(CloudEmu.savedTitle("tt-mig-inicial", "Filme Inicial")),
                    history = mapOf(
                        "tt-mig-inicial" to CloudEmu.watchEntry(
                            "tt-mig-inicial", "tt-mig-inicial", "Filme Inicial", 20_000L, 100_000L,
                            1_700_000_000_000L, updatedAt = 1_700_000_000_000L,
                        ),
                    ),
                    ts = 1_700_000_000_000L,
                )
            },
        )
        ProfilePrefs.setAudioLang("Ana", "en")
        ProfilePrefs.setSubLang("Ana", "es")

        val cloudA = newCloud("devA")
        val m = newManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }
        CloudEmu.onMain { m.refreshMigrationOffer() }
        awaitOffer(m, 1)
        CloudEmu.onMain { m.startMigration(setOf(ana)) }
        awaitMigrationDone(m, ana)
        awaitRemoteProfile(uid, ana)
        assertTrue(cloudStorage.hasBackup(ana))

        // Segundo dispositivo (outra sessão Auth na mesma conta) importa/puxa o perfil migrado.
        val cloudB = newCloud("devB")
        runBlocking { cloudB.auth.signIn(email, password) }
        assertEquals(uid, cloudB.auth.currentSession()?.uid)
        val devB = DeviceB(
            gateway = cloudB.gateway,
            snapshot = LocalProfileSnapshot(
                profileId = ana,
                name = "Ana",
                userData = UserData(name = "Ana", profileId = ana),
                prefs = defaults(),
            ),
        )
        val pull = runBlocking { devB.sync(uid, source = "device-2") }
        assertFalse(pull.detached)
        assertTrue("B recebe a lista migrada", devB.snapshot.userData.list.any { it.id == "tt-mig-inicial" })
        assertTrue("B recebe o histórico migrado", devB.snapshot.userData.history.isNotEmpty())
        assertEquals("en", devB.snapshot.prefs["audio"])

        // B altera (nova lista + preferência) e envia.
        val bData = devB.snapshot.userData
        devB.snapshot = devB.snapshot.copy(
            userData = bData.copy(list = bData.list + CloudEmu.savedTitle("tt-mig-b", "Do Segundo Aparelho")),
            prefs = devB.snapshot.prefs + ("sub" to "pt"),
        )
        val pushB = runBlocking { devB.sync(uid, source = "device-2") }
        assertFalse(pushB.detached)

        // A (phone/TV no mesmo motor) sincroniza e aplica as alterações de B.
        CloudEmu.onMain { m.syncNow() }
        CloudEmu.awaitUntil("A recebe alterações do segundo dispositivo", 30_000) {
            val d = users.loadById(ana)
            d != null && d.list.any { it.id == "tt-mig-b" } &&
                ProfilePrefs.syncablePrefs(ana)["sub"] == "pt"
        }
        awaitSyncIdle(m)
        assertTrue(ProfilePrefs.syncablePrefs(ana)["audio"] == "en")
        assertNotNull("dados locais continuam", users.loadById(ana))
        assertTrue("backup preservado", cloudStorage.hasBackup(ana))
        assertTrue(CloudEmu.ownerProfileDump(uid, ana).contains("Do Segundo Aparelho"))
        assertEquals(1, CloudEmu.ownerDocumentCount(uid, "profiles"))
    }

    // ------------------------------------------------------------ dispositivo revogado não migra

    @Test
    fun revokedDeviceSignsOutAndDoesNotMigrateRemainingProfiles() {
        val ana = createProfile("Ana")
        val bia = createProfile("Bia")
        activeProfileId = ana
        assertTrue(
            saveData(bia) { d ->
                d.copy(list = listOf(CloudEmu.savedTitle("tt-bia-rev", "Bia Revogada")))
            },
        )

        val cloudA = newCloud("devA")
        val m = newManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }
        CloudEmu.onMain { m.refreshMigrationOffer() }
        awaitOffer(m, 2)
        CloudEmu.onMain { m.startMigration(setOf(ana)) }
        awaitMigrationDone(m, ana)
        awaitRemoteProfile(uid, ana)
        CloudEmu.awaitUntil("dispositivo A registrado", 30_000) {
            val id = CloudEmu.onMain { m.localDeviceId }
            id.isNotBlank() && CloudEmu.ownerDocExists(uid, "devices/$id")
        }
        val deviceA = CloudEmu.onMain { m.localDeviceId }

        // Conclui o resultado e atualiza a oferta (Bia segue local e não vinculada).
        CloudEmu.onMain { m.dismissMigrationResult() }
        CloudEmu.awaitUntil("oferta restante após concluir", 25_000) {
            CloudEmu.onMain {
                !m.busy && !m.migrationLoading && !m.migrating &&
                    m.migrationState == null &&
                    m.migrationCandidates.singleOrNull()?.profileId == bia
            }
        }

        // Outro aparelho da mesma conta revoga o aparelho A.
        val cloudB = newCloud("devB")
        runBlocking { cloudB.auth.signIn(email, password) }
        runBlocking { cloudB.gateway.revokeDevice(uid, deviceA) }
        CloudEmu.awaitUntil("aparelho A marcado como revogado", 20_000) {
            Regex("\"revoked\"\\s*:\\s*true")
                .containsMatchIn(CloudEmu.ownerGet("users/$uid/devices/$deviceA").second)
        }

        // Tentar migrar Bia no aparelho revogado desloga sem enviar nem vincular.
        CloudEmu.onMain { m.startMigration(setOf(bia)) }
        CloudEmu.awaitUntil("revogação detectada ao migrar", 30_000) {
            CloudEmu.onMain { m.session == null && m.errorMessage == CloudManager.REVOKED_MESSAGE }
        }
        assertFalse("Bia não pode subir de aparelho revogado", CloudEmu.ownerDocExists(uid, "profiles/$bia"))
        assertFalse("Bia não pode ser vinculada por aparelho revogado", bia in cloudStorage.linkedProfiles(uid))
        assertNotNull("Bia continua local", users.loadById(bia))
        assertTrue(CloudEmu.ownerDocExists(uid, "profiles/$ana"))
    }

    // ------------------------------------------------------------ cenário 17 (exclusão de conta)

    @Test
    fun deleteAccountPreservesLocalProfilesAndBackupsAndNewAccountMigratesSameUuid() {
        val ana = createProfile("Ana")
        activeProfileId = ana
        assertTrue(
            saveData(ana) { d ->
                d.copy(
                    list = listOf(CloudEmu.savedTitle("tt-del-local", "Filme Local")),
                    history = mapOf(
                        "tt-del-local" to CloudEmu.watchEntry(
                            "tt-del-local", "tt-del-local", "Filme Local", 30_000L, 100_000L,
                            1_700_000_000_000L, updatedAt = 1_700_000_000_000L,
                        ),
                    ),
                    searches = listOf("busca-local-del"),
                    ts = 1_700_000_000_000L,
                )
            },
        )

        val cloudA = newCloud("devA")
        val m = newManager(cloudA)
        signIn(m)
        val uidA = CloudEmu.onMain { m.session!!.uid }
        CloudEmu.onMain { m.refreshMigrationOffer() }
        awaitOffer(m, 1)
        CloudEmu.onMain { m.startMigration(setOf(ana)) }
        awaitMigrationDone(m, ana)
        awaitRemoteProfile(uidA, ana)
        assertTrue(cloudStorage.hasBackup(ana))
        assertTrue(cloudStorage.linkedProfiles(uidA).contains(ana))
        assertNotNull(cloudStorage.loadMigrationState(uidA))

        // Exclusão da conta: remove remoto, vínculos, metadados e migration|uid.
        CloudEmu.onMain { m.deleteAccount(password) }
        CloudEmu.awaitUntil("conta excluída", 45_000) {
            CloudEmu.onMain {
                m.session == null && !m.busy && m.statusMessage?.contains("excluída") == true
            }
        }
        val local = users.loadById(ana)
        assertNotNull("perfil local preservado na exclusão", local)
        assertTrue(local!!.list.any { it.id == "tt-del-local" })
        assertTrue("buscas locais preservadas", local.searches.contains("busca-local-del"))
        assertTrue("backup local preservado na exclusão", cloudStorage.hasBackup(ana))
        assertTrue("vínculos removidos", cloudStorage.linkedProfiles(uidA).isEmpty())
        assertNull("estado de migração removido", cloudStorage.loadMigrationState(uidA))
        assertNull(rawMigrationState(uidA))
        assertNull(CloudEmu.onMain { m.migrationState })
        assertEquals(404, CloudEmu.ownerGet("users/$uidA/profiles/$ana").first)

        // Nova conta pode migrar o mesmo perfil local preservando UUID.
        val emailC = CloudEmu.uniqueEmail("novaconta")
        registerOnExtraApp(emailC)
        signIn(m, emailC, password)
        val uidC = CloudEmu.onMain { m.session!!.uid }
        assertTrue(uidC != uidA)
        CloudEmu.onMain { m.refreshMigrationOffer() }
        awaitOffer(m, 1)
        val cand = CloudEmu.onMain { m.migrationCandidates.single() }
        assertEquals(ana, cand.profileId)
        assertEquals(CloudMigrationClass.NEW, cand.classification)
        assertTrue(cand.selectable)

        CloudEmu.onMain { m.startMigration(setOf(ana)) }
        awaitMigrationDone(m, ana)
        awaitRemoteProfile(uidC, ana)
        assertTrue(CloudEmu.ownerProfileDump(uidC, ana).contains("Filme Local"))
        assertEquals(setOf(ana), cloudStorage.linkedProfiles(uidC))
        assertTrue(users.loadById(ana)!!.list.any { it.id == "tt-del-local" })
        assertEquals("conta antiga continua sem dados remotos", 404, CloudEmu.ownerGet("users/$uidA/profiles/$ana").first)
        assertNull(cloudStorage.loadMigrationState(uidA))
    }

    // ------------------------------------------------------------ instalação limpa com perfis na nuvem

    @Test
    fun freshInstallRestoresCloudProfilesIndividuallyAndAllWithData() {
        val cloudA = newCloud("devA")
        val mA = newManager(cloudA)
        signIn(mA)
        val uid = CloudEmu.onMain { mA.session!!.uid }

        val ana = createProfile("Ana")
        val bia = createProfile("Bia")
        activeProfileId = ana
        val tituloAna = CloudEmu.savedTitle("tt-rest-ana", "Filme Ana Restaurado")
        val chaveRatingAna = metaStateKey(tituloAna.toMeta())
        assertTrue(
            saveData(ana) { d ->
                d.copy(
                    list = listOf(tituloAna),
                    history = mapOf(
                        "tt-rest-ana" to CloudEmu.watchEntry(
                            "tt-rest-ana", "tt-rest-ana", "Filme Ana Restaurado",
                            40_000L, 100_000L, 1_700_000_000_000L,
                        ),
                    ),
                    ratings = mapOf(chaveRatingAna to 2),
                    ratedTitles = listOf(tituloAna),
                    trailers = listOf(CloudEmu.savedTitle("tt-rest-trailer", "Trailer Ana")),
                    searches = listOf("busca-local-ana-restore"),
                    ts = 1_700_000_000_000L,
                )
            },
        )
        assertTrue(
            saveData(bia) { d ->
                d.copy(
                    list = listOf(CloudEmu.savedTitle("tt-rest-bia", "Filme Bia Restaurado")),
                    history = mapOf(
                        "tt-rest-bia" to CloudEmu.watchEntry(
                            "tt-rest-bia", "tt-rest-bia", "Filme Bia Restaurado",
                            60_000L, 100_000L, 1_700_000_000_000L,
                        ),
                    ),
                    ts = 1_700_000_000_000L,
                )
            },
        )
        ProfilePrefs.setAudioLang("Ana", "en")
        ProfilePrefs.setParental("Ana", "12")
        ProfilePrefs.setAvatar("Ana", "avatar-local-ana-restore")
        ProfilePrefs.setAudioLang("Bia", "es")
        ProfilePrefs.setParental("Bia", "16")

        CloudEmu.onMain { mA.refreshMigrationOffer() }
        awaitOffer(mA, 2)
        CloudEmu.onMain { mA.startMigration(setOf(ana, bia)) }
        awaitMigrationDone(mA, setOf(ana, bia))
        CloudEmu.awaitUntil("conteúdo dos dois perfis na nuvem", 30_000) {
            CloudEmu.ownerDocExists(uid, "profiles/$ana/preferences/audio") &&
                CloudEmu.ownerDocExists(uid, "profiles/$bia/preferences/audio") &&
                CloudEmu.ownerDocumentCount(uid, "profiles/$ana/history") >= 1 &&
                CloudEmu.ownerDocumentCount(uid, "profiles/$bia/history") >= 1 &&
                CloudEmu.ownerDocumentCount(uid, "profiles/$ana/ratings") >= 1
        }
        val dumpA = CloudEmu.ownerProfileDump(uid, ana)
        assertTrue(dumpA.contains("Filme Ana Restaurado"))
        assertFalse(dumpA.contains("busca-local-ana-restore"))
        assertFalse(dumpA.contains("avatar-local-ana-restore"))

        // Fecha o aparelho e limpa todos os dados locais: simula instalação limpa.
        releaseManager(mA)
        CloudEmu.closeCloud(cloudA)
        clouds.remove(cloudA)
        users = CloudEmu.resetLocalState()
        cloudStorage = AndroidCloudStorage(CloudEmu.context())
        activeProfileId = null
        assertTrue("nenhum perfil local após limpar os dados", users.knownIds().isEmpty())
        assertTrue("nenhum vínculo local após limpar os dados", cloudStorage.linkedProfiles(uid).isEmpty())

        val cloudB = newCloud("devB")
        val mB = newManager(cloudB)
        signIn(mB)
        assertEquals(uid, CloudEmu.onMain { mB.session!!.uid })

        CloudEmu.onMain { mB.loadRestoreProfiles() }
        CloudEmu.awaitUntil("lista de restauração carregada", 30_000) {
            CloudEmu.onMain { mB.restoreLoadedUid == uid && !mB.restoreLoading && !mB.restoring }
        }
        val candidates = CloudEmu.onMain { mB.restoreCandidates }
        assertEquals(
            setOf(ana to "Ana", bia to "Bia"),
            candidates.map { it.profileId to it.name }.toSet(),
        )
        assertEquals(2, candidates.size)
        assertNull(CloudEmu.onMain { mB.restoreError })
        assertTrue("consulta não cria perfis locais", users.knownIds().isEmpty())
        assertTrue("consulta não vincula nada", cloudStorage.linkedProfiles(uid).isEmpty())

        // Restaura só Ana: Bia continua disponível para restaurar depois.
        CloudEmu.onMain { mB.restoreCloudProfiles(listOf(ana)) }
        CloudEmu.awaitUntil("Ana restaurada da nuvem", 60_000) {
            CloudEmu.onMain {
                !mB.busy && !mB.restoring &&
                    mB.restoreCandidates.map { it.profileId } == listOf(bia)
            }
        }
        assertNull(CloudEmu.onMain { mB.restoreError })
        assertNotNull(CloudEmu.onMain { mB.restoreNotice })
        assertEquals("Ana", users.nameFor(ana))
        assertNull("Bia não foi restaurada ainda", users.nameFor(bia))
        assertEquals(setOf(ana), cloudStorage.linkedProfiles(uid))

        val restoredAna = users.loadById(ana)!!
        assertTrue("lista restaurada", restoredAna.list.any { it.id == "tt-rest-ana" })
        assertTrue("histórico restaurado", restoredAna.history.values.any { it.id == "tt-rest-ana" })
        assertEquals("avaliação restaurada", 2, restoredAna.ratings[chaveRatingAna])
        assertTrue("título avaliado restaurado", restoredAna.ratedTitles.any { it.id == "tt-rest-ana" })
        assertTrue("trailer restaurado", restoredAna.trailers.any { it.id == "tt-rest-trailer" })
        assertEquals("en", ProfilePrefs.syncablePrefs(ana)["audio"])
        assertEquals("12", ProfilePrefs.syncablePrefs(ana)["parental"])
        assertFalse("PIN não vem da nuvem", ProfilePrefs.hasPin("Ana"))
        assertTrue("buscas locais do aparelho antigo não são restauradas", restoredAna.searches.isEmpty())
        assertNull("avatar local não é restaurado", ProfilePrefs.avatar("Ana"))

        // Restaura o restante (Bia) mantendo dados distintos e vínculo da conta.
        CloudEmu.onMain { mB.restoreCloudProfiles() }
        CloudEmu.awaitUntil("Bia restaurada da nuvem", 60_000) {
            CloudEmu.onMain {
                !mB.busy && !mB.restoring && mB.restoreCandidates.isEmpty()
            }
        }
        assertNull(CloudEmu.onMain { mB.restoreError })
        assertEquals("Bia", users.nameFor(bia))
        assertEquals(setOf(ana, bia), cloudStorage.linkedProfiles(uid))
        val restoredBia = users.loadById(bia)!!
        assertTrue("lista de Bia restaurada", restoredBia.list.any { it.id == "tt-rest-bia" })
        assertTrue("histórico de Bia restaurado", restoredBia.history.values.any { it.id == "tt-rest-bia" })
        assertEquals("es", ProfilePrefs.syncablePrefs(bia)["audio"])
        assertEquals("16", ProfilePrefs.syncablePrefs(bia)["parental"])
        assertFalse("PIN não vem da nuvem", ProfilePrefs.hasPin("Bia"))

        // Sincronização posterior continua funcionando no aparelho restaurado.
        assertTrue(
            saveData(bia) { d ->
                d.copy(list = d.list + CloudEmu.savedTitle("tt-rest-bia-2", "Novo no aparelho novo"))
            },
        )
        CloudEmu.onMain { mB.syncNow() }
        CloudEmu.awaitUntil("alteração do aparelho novo chega à nuvem", 30_000) {
            CloudEmu.ownerProfileDump(uid, bia).contains("tt-rest-bia-2")
        }
    }

    @Test
    fun freshInstallAccountWithoutProfilesLoadsEmptyRestoreList() {
        val cloud = newCloud("vazio")
        val m = newManager(cloud)
        val mail = CloudEmu.uniqueEmail("vazio")
        signIn(m, mail, password)
        val uid = CloudEmu.onMain { m.session!!.uid }
        CloudEmu.onMain { m.loadRestoreProfiles() }
        CloudEmu.awaitUntil("consulta de restauração vazia", 30_000) {
            CloudEmu.onMain { m.restoreLoadedUid == uid && !m.restoreLoading && !m.restoring }
        }
        assertTrue(CloudEmu.onMain { m.restoreCandidates.isEmpty() })
        assertNull(CloudEmu.onMain { m.restoreError })
        assertTrue("consulta não cria perfis locais", users.knownIds().isEmpty())
    }
}

/** Gateway que simula falha de rede só no envio (push), mantendo leitura/confirm/dispositivos. */
internal class PushFailGateway(private val delegate: CloudGateway) : CloudGateway {
    @Volatile
    var failPush: Boolean = false

    override suspend fun listProfiles(uid: String): List<CloudRecord> = delegate.listProfiles(uid)

    override suspend fun pullProfile(uid: String, profileId: String): RemoteProfileSnapshot =
        delegate.pullProfile(uid, profileId)

    override suspend fun pushChanges(
        uid: String,
        profileId: String,
        changes: List<CloudLocalChange>,
        resolver: CloudConflictResolver,
    ): CloudPushResult {
        if (failPush) throw CloudException("network", "Sem conexão com a internet. Tente novamente.")
        return delegate.pushChanges(uid, profileId, changes, resolver)
    }

    override suspend fun deleteAccountData(uid: String) = delegate.deleteAccountData(uid)

    override suspend fun upsertDevice(uid: String, device: CloudDevice) = delegate.upsertDevice(uid, device)

    override suspend fun listDevices(uid: String): List<CloudDevice> = delegate.listDevices(uid)

    override suspend fun revokeDevice(uid: String, deviceId: String) = delegate.revokeDevice(uid, deviceId)

    override suspend fun removeDevice(uid: String, deviceId: String) = delegate.removeDevice(uid, deviceId)
}
