package com.lumen.app.cloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.lumen.app.ProfileIdentity
import com.lumen.app.ProfilePrefs
import com.lumen.app.UserData
import com.lumen.app.UserStore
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Testes instrumentados de ponta a ponta da Fase 4 contra o Firebase Emulator Suite
 * (Auth 9099 e Firestore 8080 via `10.0.2.2`). Dois "aparelhos" no mesmo teste:
 * - Aparelho A: [CloudManager] real + [CloudProfileSyncService] + SharedPreferences locais.
 * - Aparelho B: segundo [FirebaseApp] (outra sessão Auth) + [FirebaseCloudGateway] real
 *   + [InMemoryCloudStores]/[DeviceB] para o estado local em memória.
 *
 * Nenhum projeto/credencial real é usado (`demo-netcine`, e-mails aleatórios em
 * `example.com`). O token `Bearer owner` só consulta o emulador para inspecionar o estado.
 */
@RunWith(AndroidJUnit4::class)
class CloudSyncEmulatorTest {

    private lateinit var users: UserStore
    private val apps = ArrayList<FirebaseApp>()
    private var manager: CloudManager? = null
    private var scopeA: CoroutineScope? = null
    @Volatile
    private var activeProfileId: String? = null
    private var accountReady = false

    private val email = CloudEmu.uniqueEmail("sync")
    private val password = CloudEmu.defaultPassword()

    @Before
    fun setUp() {
        users = CloudEmu.resetLocalState()
        activeProfileId = null
        accountReady = false
        manager = null
        scopeA = null
    }

    @After
    fun tearDown() {
        val m = manager
        val s = scopeA
        if (m != null || s != null) {
            CloudEmu.onMain {
                runCatching { m?.release() }
                runCatching { s?.cancel() }
            }
        }
        manager = null
        scopeA = null
        for (app in apps) CloudEmu.closeApp(app)
        apps.clear()
        runCatching { ProfilePrefs.setSyncableChangedListener(null) }
        runCatching { CloudEmu.resetLocalState() }
    }

    // ------------------------------------------------------------ helpers

    private fun newApp(tag: String): FirebaseApp = CloudEmu.newApp(tag).also { apps += it }

    private fun newCloud(tag: String): Pair<FirebaseApp, FirebaseCloud> {
        val app = newApp(tag)
        return app to CloudEmu.cloudFor(app)
    }

    private fun startManager(cloud: FirebaseCloud): CloudManager {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scopeA = scope
        val m = CloudEmu.onMain {
            CloudManager(
                context = CloudEmu.context(),
                users = users,
                scope = scope,
                currentProfileId = { activeProfileId },
                cloudProvider = { cloud },
            )
        }
        manager = m
        return m
    }

    private fun createProfile(name: String): String {
        val created = requireNotNull(users.create(name)) { "não foi possível criar o perfil $name" }
        return created.profileId
    }

    private fun saveData(profileId: String, transform: (UserData) -> UserData): Boolean {
        val current = users.loadById(profileId) ?: return false
        return users.save(transform(current))
    }

    /**
     * Cria a conta principal do teste (e-mail aleatório) no Auth Emulator por um FirebaseApp
     * próprio, sem misturar a sessão com o aparelho A. Sem isso o primeiro login falharia
     * com `user-not-found` porque o e-mail é novo em cada teste.
     */
    private fun ensureAccountRegistered() {
        if (accountReady) return
        val seed = newApp("seed")
        val seedCloud = CloudEmu.cloudFor(seed)
        runBlocking { seedCloud.auth.register(email, password) }
        CloudEmu.verifyAccount(requireNotNull(seedCloud.auth.currentSession()).uid)
        accountReady = true
    }

    private fun signIn(m: CloudManager, mail: String = email, pass: String = password) {
        if (mail == email) ensureAccountRegistered()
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

    private fun awaitRemoteProfile(uid: String, profileId: String, timeoutMs: Long = 30_000) {
        CloudEmu.awaitUntil("perfil $profileId na nuvem", timeoutMs) {
            CloudEmu.ownerDocExists(uid, "profiles/$profileId")
        }
    }

    private fun awaitRemoteContains(uid: String, profileId: String, text: String, timeoutMs: Long = 30_000) {
        CloudEmu.awaitUntil("nuvem contém '$text'", timeoutMs) {
            CloudEmu.ownerProfileDump(uid, profileId).contains(text)
        }
    }

    private fun requestSync(m: CloudManager) {
        CloudEmu.onMain { m.syncNow() }
    }

    private fun awaitSyncIdle(m: CloudManager, timeoutMs: Long = 30_000) {
        CloudEmu.awaitUntil("sync ocioso", timeoutMs) {
            CloudEmu.onMain { !m.syncing }
        }
    }

    /** Vincula o perfil ativo por consentimento explícito (linkCurrentProfile) e aguarda concluir. */
    private fun linkActiveProfile(m: CloudManager, profileId: String, timeoutMs: Long = 40_000) {
        // O login dispara a consulta da oferta de migração; o vínculo explícito só pode
        // começar quando essa carga inicial terminar (o manager recusa durante migrationLoading).
        CloudEmu.awaitUntil("consulta de migração ociosa", timeoutMs) {
            CloudEmu.onMain {
                !m.busy && !m.migrationLoading && !m.migrating && !m.migrationConfirming
            }
        }
        CloudEmu.onMain { m.linkCurrentProfile(profileId) }
        CloudEmu.awaitUntil("perfil $profileId vinculado à conta", timeoutMs) {
            CloudEmu.onMain {
                !m.busy && !m.migrating && !m.migrationLoading &&
                    m.isRemoteProfileLinked(profileId)
            }
        }
    }

    /** Aguarda a migração consentida concluir e o perfil aparecer como vinculado. */
    private fun awaitLinked(m: CloudManager, profileId: String, timeoutMs: Long = 40_000) {
        CloudEmu.awaitUntil("perfil $profileId migrado e vinculado", timeoutMs) {
            CloudEmu.onMain {
                !m.migrating && !m.migrationLoading && m.isRemoteProfileLinked(profileId)
            }
        }
    }

    private fun registerAccountOnExtraApp(mail: String, pass: String): FirebaseCloud {
        val (app, cloud) = newCloud("extra")
        runBlocking { cloud.auth.register(mail, pass) }
        CloudEmu.verifyAccount(requireNotNull(cloud.auth.currentSession()).uid)
        assertNotNull(app)
        return cloud
    }

    // ------------------------------------------------------------ testes

    @Test
    fun syncIsBidirectionalAndNeverUploadsPinAvatarOrSearches() {
        val pid = createProfile("Ana")
        activeProfileId = pid
        ProfilePrefs.setPin("Ana", "PinoSecreto42!")
        ProfilePrefs.setAvatar("Ana", "avatar-secreto-xyz")
        ProfilePrefs.setAudioLang("Ana", "en")
        ProfilePrefs.setParental("Ana", "12")
        val saved = CloudEmu.savedTitle(id = "tt-sync-001", name = "Filme Sincronizado")
        val entry = CloudEmu.watchEntry(
            key = "tt-sync-001",
            id = "tt-sync-001",
            name = "Filme Sincronizado",
            pos = 30_000L,
            dur = 100_000L,
            t = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L,
        )
        assertTrue(
            saveData(pid) {
                it.copy(
                    list = listOf(saved),
                    history = mapOf("tt-sync-001" to entry),
                    searches = listOf("busca-secreta-xyz"),
                    ts = 1_700_000_000_000L,
                )
            },
        )

        val (_, cloudA) = newCloud("devA")
        val m = startManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }

        // Fase 5: nenhum perfil é vinculado sem consentimento; o perfil ativo é migrado
        // explicitamente pelo caminho consentido (PIN do perfil ativo já desbloqueado na sessão).
        assertFalse("sem consentimento nada vai para a nuvem", CloudEmu.ownerDocExists(uid, "profiles/$pid"))
        linkActiveProfile(m, pid)

        awaitRemoteProfile(uid, pid)
        CloudEmu.awaitUntil("itens e preferências iniciais no servidor", 30_000) {
            CloudEmu.ownerDocumentCount(uid, "profiles/$pid/history") >= 1 &&
                CloudEmu.ownerDocumentCount(uid, "profiles/$pid/saved") >= 1 &&
                CloudEmu.ownerDocExists(uid, "profiles/$pid/preferences/parental") &&
                CloudEmu.ownerDocExists(uid, "profiles/$pid/preferences/audio")
        }
        awaitSyncIdle(m)

        val dump = CloudEmu.ownerProfileDump(uid, pid)
        assertTrue("título salvo deve chegar à nuvem", dump.contains("Filme Sincronizado"))
        assertTrue("histórico deve chegar à nuvem", dump.contains("tt-sync-001"))
        assertTrue(
            "preferência parental deve chegar à nuvem",
            CloudEmu.ownerGet("users/$uid/profiles/$pid/preferences/parental").second.contains("12"),
        )
        assertTrue(
            "preferência de áudio deve chegar à nuvem",
            CloudEmu.ownerGet("users/$uid/profiles/$pid/preferences/audio").second.contains("\"en\""),
        )

        // PIN/hash/salt, avatar, foto, buscas, e-mail/senha/token nunca saem do aparelho.
        val fields = CloudEmu.collectFieldNames(dump)
        for (forbidden in listOf("pin", "salt", "avatar", "photo", "searches", "password", "token", "email")) {
            assertFalse("campo proibido '$forbidden' encontrado na nuvem", fields.contains(forbidden))
        }
        for (secret in listOf("PinoSecreto42!", "avatar-secreto-xyz", "busca-secreta-xyz")) {
            assertFalse("segredo '$secret' encontrado na nuvem", dump.contains(secret))
        }

        // Segundo aparelho: outra sessão Auth na mesma conta, estado local em memória.
        val (_, cloudB) = newCloud("devB")
        runBlocking { cloudB.auth.signIn(email, password) }
        val uidB = cloudB.auth.currentSession()?.uid
        assertEquals("segundo aparelho deve ter a mesma conta", uid, uidB)

        val defaults = CloudSchema.PREFERENCE_KEYS.associateWith { CloudSchema.defaultPreference(it) }
        val devB = DeviceB(
            gateway = cloudB.gateway,
            snapshot = LocalProfileSnapshot(
                profileId = pid,
                name = "Ana",
                userData = UserData(name = "Ana", profileId = pid),
                prefs = defaults,
            ),
        )
        val pull = runBlocking { devB.sync(uid, source = "device-2") }
        assertFalse("perfil não foi excluído", pull.detached)
        val snapB = devB.snapshot
        assertTrue("B recebe lista de A", snapB.userData.list.any { it.id == "tt-sync-001" })
        assertTrue("B recebe histórico de A", snapB.userData.history.isNotEmpty())
        assertEquals("en", snapB.prefs["audio"])
        assertEquals("12", snapB.prefs["parental"])
        assertEquals("12", CloudCodec.effectivePrefs(snapB)["parental"])

        // B altera (conclui o filme), adiciona título e preferência, e envia.
        val entryDone = entry.copy(
            pos = 100_000L,
            t = 1_700_100_000_000L,
            done = true,
            updatedAt = 1_700_100_000_000L,
            completedAt = 1_700_100_000_000L,
        )
        val savedB = CloudEmu.savedTitle(id = "tt-device-b-002", name = "Da TV")
        val bData = snapB.userData
        devB.snapshot = snapB.copy(
            userData = bData.copy(
                list = bData.list + savedB,
                history = bData.history.mapValues { (_, e) -> if (e.id == "tt-sync-001") entryDone else e },
                searches = listOf("busca-device-b-nao-sincroniza"),
            ),
            prefs = snapB.prefs + ("sub" to "en"),
        )
        val pushed = runBlocking { devB.sync(uid, source = "device-2") }
        assertFalse(pushed.detached)
        val boolTrue = Regex("\"booleanValue\"\\s*:\\s*true")
        CloudEmu.awaitUntil("B envia itens para a nuvem", 30_000) {
            val d = CloudEmu.ownerProfileDump(uid, pid)
            d.contains("tt-device-b-002") && d.contains(boolTrue)
        }
        assertFalse(
            "buscas de B nunca vão para a nuvem",
            CloudEmu.ownerProfileDump(uid, pid).contains("busca-device-b-nao-sincroniza"),
        )

        // A sincroniza e aplica o que veio de B, preservando PIN/avatar/buscas locais.
        requestSync(m)
        CloudEmu.awaitUntil("A recebe alterações de B", 30_000) {
            val d = users.loadById(pid)
            d != null &&
                d.list.any { it.id == "tt-device-b-002" } &&
                d.history.values.any { it.id == "tt-sync-001" && it.done } &&
                ProfilePrefs.syncablePrefs(pid)["sub"] == "en"
        }
        val afterA = users.loadById(pid)!!
        assertTrue("PIN local permanece", ProfilePrefs.hasPin("Ana"))
        assertEquals("avatar-secreto-xyz", ProfilePrefs.avatar("Ana"))
        assertTrue("buscas locais de A permanecem", afterA.searches.contains("busca-secreta-xyz"))
    }

    @Test
    fun offlineEditsStayLocalAndRetryUploadsAfterReconnect() {
        val pid = createProfile("Ana")
        activeProfileId = pid
        val (_, cloudA) = newCloud("devA")
        val flaky = FlakyGateway(cloudA.gateway)
        val m = startManager(cloudA.copy(gateway = flaky))
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }
        linkActiveProfile(m, pid)
        awaitRemoteProfile(uid, pid)
        awaitSyncIdle(m)

        // Simula falta de rede: o gateway real lança CloudException("network").
        flaky.offline = true
        val offlineTitle = CloudEmu.savedTitle(id = "tt-offline-001", name = "Offline")
        assertTrue(saveData(pid) { it.copy(list = it.list + offlineTitle) })
        requestSync(m)
        CloudEmu.awaitUntil("estado offline após falha de rede", 25_000) {
            CloudEmu.onMain {
                !m.syncing && (m.errorMessage?.contains("Sem conexão") == true ||
                    m.statusMessage?.contains("Sem conexão") == true)
            }
        }
        assertFalse("nada do item offline subiu sem rede", CloudEmu.ownerProfileDump(uid, pid).contains("tt-offline-001"))
        assertTrue("dado offline continua salvo localmente", users.loadById(pid)!!.list.any { it.id == "tt-offline-001" })

        // Reconecta sem clicar em nada: a retentativa agendada (backoff inicial de 15 s) sobe.
        flaky.offline = false
        CloudEmu.awaitUntil("retry automático envia o item offline", 45_000) {
            CloudEmu.ownerProfileDump(uid, pid).contains("tt-offline-001")
        }
        awaitSyncIdle(m)
    }

    @Test
    fun concurrentHistoryConflictIsDeterministicAndKeepsDoneWinner() {
        val pid = createProfile("Ana")
        activeProfileId = pid
        val baseEntry = CloudEmu.watchEntry(
            key = "tt-conf-001",
            id = "tt-conf-001",
            name = "Conflito",
            pos = 10_000L,
            dur = 100_000L,
            t = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L,
        )
        assertTrue(saveData(pid) { it.copy(history = mapOf("tt-conf-001" to baseEntry)) })

        val (_, cloudA) = newCloud("devA")
        val m = startManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }
        linkActiveProfile(m, pid)
        awaitRemoteProfile(uid, pid)
        CloudEmu.awaitUntil("histórico base sincronizado", 30_000) {
            CloudEmu.ownerDocumentCount(uid, "profiles/$pid/history") >= 1
        }
        awaitSyncIdle(m)

        // Aparelho B puxa o estado base e conclui o filme.
        val (_, cloudB) = newCloud("devB")
        runBlocking { cloudB.auth.signIn(email, password) }
        val defaults = CloudSchema.PREFERENCE_KEYS.associateWith { CloudSchema.defaultPreference(it) }
        val devB = DeviceB(
            gateway = cloudB.gateway,
            snapshot = LocalProfileSnapshot(
                profileId = pid,
                name = "Ana",
                userData = UserData(name = "Ana", profileId = pid),
                prefs = defaults,
            ),
        )
        runBlocking { devB.sync(uid, source = "device-2") }
        val bHistory = devB.snapshot.userData.history
        assertTrue("B precisa ter recebido o histórico base", bHistory.isNotEmpty())
        val doneEntry = baseEntry.copy(
            pos = 100_000L,
            t = 1_700_200_000_000L,
            done = true,
            updatedAt = 1_700_200_000_000L,
            completedAt = 1_700_200_000_000L,
        )
        devB.snapshot = devB.snapshot.copy(
            userData = devB.snapshot.userData.copy(
                history = bHistory.mapValues { (_, e) -> if (e.id == "tt-conf-001") doneEntry else e },
            ),
        )
        runBlocking { devB.sync(uid, source = "device-2") }
        val boolTrue = Regex("\"booleanValue\"\\s*:\\s*true")
        CloudEmu.awaitUntil("B grava o filme concluído", 30_000) {
            CloudEmu.ownerProfileDump(uid, pid).contains(boolTrue)
        }

        // A (sem ter puxado a alteração de B) avança o progresso e tenta enviar.
        val progressEntry = baseEntry.copy(
            pos = 55_000L,
            t = 1_700_200_000_000L + 5_000L,
            done = false,
            updatedAt = 1_700_200_005_000L,
            completedAt = null,
        )
        assertTrue(
            saveData(pid) { d ->
                d.copy(history = d.history.mapValues { (_, e) -> if (e.id == "tt-conf-001") progressEntry else e })
            },
        )
        requestSync(m)
        CloudEmu.awaitUntil("conflito resolvido com concluído vencendo", 30_000) {
            val d = users.loadById(pid)
            val e = d?.history?.values?.firstOrNull { it.id == "tt-conf-001" }
            e?.done == true && e.completedAt != null
        }
        CloudEmu.awaitUntil("conflito arquivado localmente", 20_000) {
            CloudEmu.onMain { m.conflictCount > 0 }
        }
        awaitSyncIdle(m)
    }

    @Test
    fun migrationRequiresConsentAndPinProfileStaysLocalAndImportRequiresActiveProfile() {
        val anaId = createProfile("Ana")
        val biaId = createProfile("Bia")
        ProfilePrefs.setPin("Bia", "9876")
        activeProfileId = anaId

        val (_, cloudA) = newCloud("devA")
        val m = startManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }

        // Nenhum vínculo automático: a oferta espera consentimento explícito.
        CloudEmu.awaitUntil("oferta de migração pronta", 30_000) {
            CloudEmu.onMain { !m.migrationLoading && !m.migrating && m.migrationCandidates.size == 2 }
        }
        assertFalse("Ana não pode ser vinculada sem consentimento", CloudEmu.ownerDocExists(uid, "profiles/$anaId"))
        assertFalse("Bia não pode ir para a nuvem sem consentimento", CloudEmu.ownerDocExists(uid, "profiles/$biaId"))

        // PIN bloqueado: não selecionável, sem classificação/resumo expostos.
        val biaCandidate = CloudEmu.onMain { m.migrationCandidates.first { it.profileId == biaId } }
        assertTrue("Bia aparece protegida por PIN", biaCandidate.hasPin)
        assertFalse("Bia bloqueada não está desbloqueada", biaCandidate.unlocked)
        assertFalse("Bia bloqueada não é selecionável", biaCandidate.selectable)

        // Consentimento explícito de Ana (perfil ativo, já desbloqueado na sessão).
        CloudEmu.onMain { m.startMigration(setOf(anaId)) }
        awaitLinked(m, anaId)
        assertTrue(CloudEmu.ownerDocExists(uid, "profiles/$anaId"))
        awaitRemoteProfile(uid, anaId)
        assertFalse("Bia continua só local", CloudEmu.ownerDocExists(uid, "profiles/$biaId"))
        assertFalse(CloudEmu.ownerProfileDump(uid, anaId).contains("Bia"))
        assertEquals(
            "UUID preservado",
            anaId,
            CloudEmu.onMain { m.migrationState?.items?.firstOrNull { it.profileId == anaId }?.profileId },
        )

        // Autorizar Bia (PIN correto) não autoriza nem vincula outro perfil.
        CloudEmu.onMain { m.authorizeMigrationProfile(biaId, "0000") { _ -> } }
        CloudEmu.awaitUntil("PIN errado não desbloqueia Bia", 15_000) {
            CloudEmu.onMain { m.migrationCandidates.firstOrNull { it.profileId == biaId }?.unlocked == false }
        }
        CloudEmu.onMain { m.authorizeMigrationProfile(biaId, "9876") { _ -> } }
        CloudEmu.awaitUntil("PIN correto desbloqueia só Bia", 15_000) {
            CloudEmu.onMain {
                m.migrationCandidates.firstOrNull { it.profileId == biaId }?.unlocked == true &&
                    m.migrationUnlockedIds == setOf(biaId)
            }
        }
        assertFalse("desbloquear Bia não vincula automaticamente", CloudEmu.ownerDocExists(uid, "profiles/$biaId"))

        // Vincular Bia exige que Bia seja o perfil ativo/desbloqueado.
        CloudEmu.onMain { m.linkCurrentProfile(biaId) }
        CloudEmu.awaitUntil("vínculo de perfil não ativo recusado", 15_000) {
            CloudEmu.onMain { !m.busy && m.errorMessage?.contains("desbloque") == true }
        }
        assertFalse(CloudEmu.ownerDocExists(uid, "profiles/$biaId"))

        // Importar perfil remoto que corresponde a um perfil local com PIN, estando em outro
        // perfil, é recusado antes de qualquer sync.
        val (_, cloudB) = newCloud("devB")
        runBlocking { cloudB.auth.signIn(email, password) }
        val remoteBia = DeviceB(
            gateway = cloudB.gateway,
            snapshot = LocalProfileSnapshot(
                profileId = biaId,
                name = "Bia",
                userData = UserData(name = "Bia", profileId = biaId),
                prefs = CloudSchema.PREFERENCE_KEYS.associateWith { CloudSchema.defaultPreference(it) },
            ),
        )
        runBlocking { remoteBia.sync(uid, source = "device-2") }
        awaitRemoteProfile(uid, biaId)
        CloudEmu.onMain { m.importProfile(biaId) }
        CloudEmu.awaitUntil("import em perfil com PIN bloqueado", 15_000) {
            CloudEmu.onMain { !m.busy && m.errorMessage?.contains("Desbloqueie") == true }
        }
        assertTrue("Bia continua local", users.nameFor(biaId) == "Bia")

        // Um perfil remoto novo (sem correspondente local) é importado mantendo o UUID.
        val carlaId = ProfileIdentity.newId()
        val remoteCarla = DeviceB(
            gateway = cloudB.gateway,
            snapshot = LocalProfileSnapshot(
                profileId = carlaId,
                name = "Carla",
                userData = UserData(name = "Carla", profileId = carlaId),
                prefs = CloudSchema.PREFERENCE_KEYS.associateWith { CloudSchema.defaultPreference(it) },
            ),
        )
        runBlocking { remoteCarla.sync(uid, source = "device-2") }
        awaitRemoteProfile(uid, carlaId)
        CloudEmu.onMain { m.importProfile(carlaId) }
        CloudEmu.awaitUntil("perfil Carla importado", 30_000) {
            runCatching { users.nameFor(carlaId) == "Carla" }.getOrDefault(false)
        }
        CloudEmu.awaitUntil("importação concluída", 20_000) { CloudEmu.onMain { !m.busy } }
        assertNull("importação válida não deve deixar erro", CloudEmu.onMain { m.errorMessage })
    }

    @Test
    fun secondAccountDoesNotInheritProfilesAndCannotReadOtherAccount() {
        val anaId = createProfile("Ana")
        activeProfileId = anaId
        val (_, cloudA) = newCloud("devA")
        val m = startManager(cloudA)
        signIn(m)
        val uidA = CloudEmu.onMain { m.session!!.uid }
        linkActiveProfile(m, anaId)
        awaitRemoteProfile(uidA, anaId)
        awaitSyncIdle(m)

        // Cria a conta B em outro FirebaseApp, mas não mistura os dados.
        val emailB = CloudEmu.uniqueEmail("contab")
        val cloudB = registerAccountOnExtraApp(emailB, password)
        val uidB = cloudB.auth.currentSession()!!.uid
        assertTrue(uidA != uidB)

        signOut(m)
        signIn(m, emailB, password)
        CloudEmu.awaitUntil("conta B ativa", 20_000) {
            CloudEmu.onMain {
                m.session?.uid == uidB && !m.migrationLoading && !m.migrating && !m.migrationConfirming
            }
        }
        awaitSyncIdle(m)

        val linkedB = AndroidCloudStorage(CloudEmu.context()).linkedProfiles(uidB)
        assertTrue("conta B não herda vínculos da conta A", linkedB.isEmpty())
        assertFalse("conta B não recebe perfil da conta A", CloudEmu.ownerDocExists(uidB, "profiles/$anaId"))
        assertTrue("conta A preserva o perfil remoto", CloudEmu.ownerDocExists(uidA, "profiles/$anaId"))

        // O perfil local já vinculado a A não pode ser sequestrado por B.
        CloudEmu.onMain { m.linkCurrentProfile(anaId) }
        CloudEmu.awaitUntil("vínculo com outra conta recusado", 15_000) {
            CloudEmu.onMain { !m.busy && m.errorMessage?.contains("outra conta") == true }
        }
        assertTrue("vínculo com A permanece", anaId in AndroidCloudStorage(CloudEmu.context()).linkedProfiles(uidA))

        // Regras negam leitura cruzada entre contas (mesmo com Auth real do emulador).
        val err = CloudEmu.expectCloudError { cloudB.gateway.pullProfile(uidA, anaId) }
        assertEquals("permission_denied", err.code)
    }

    @Test
    fun deleteAccountReauthenticatesAndRemovesRemoteDataAndAuthUser() {
        val pid = createProfile("Ana")
        activeProfileId = pid
        val (_, cloudA) = newCloud("devA")
        val m = startManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }
        linkActiveProfile(m, pid)
        awaitSyncIdle(m)
        assertTrue(saveData(pid) { it.copy(list = listOf(CloudEmu.savedTitle("tt-del-001", "Excluir"))) })
        requestSync(m)
        awaitRemoteProfile(uid, pid)
        CloudEmu.awaitUntil("item remoto antes da exclusão", 30_000) {
            CloudEmu.ownerDocumentCount(uid, "profiles/$pid/saved") >= 1
        }
        awaitSyncIdle(m)

        // Senha errada: reautenticação falha, sessão e dados remotos permanecem.
        CloudEmu.onMain { m.deleteAccount("SenhaErrada!123") }
        CloudEmu.awaitUntil("falha de reautenticação", 20_000) {
            CloudEmu.onMain { !m.busy && m.errorMessage != null }
        }
        assertNotNull("sessão mantida em senha errada", CloudEmu.onMain { m.session })
        assertTrue(CloudEmu.ownerDocExists(uid, "profiles/$pid"))
        assertFalse(
            "mensagem de erro nunca contém a senha",
            CloudEmu.onMain { m.errorMessage.orEmpty() }.contains("SenhaErrada!123"),
        )

        // Senha correta: apaga dados remotos em lotes, apaga Auth e preserva dados locais.
        CloudEmu.onMain { m.deleteAccount(password) }
        CloudEmu.awaitUntil("conta excluída", 40_000) {
            CloudEmu.onMain { m.session == null && !m.busy && m.statusMessage?.contains("excluída") == true }
        }
        assertTrue("perfil local preservado", users.loadById(pid) != null)
        assertEquals("doc do perfil removido", 404, CloudEmu.ownerGet("users/$uid/profiles/$pid").first)
        assertEquals(
            "subcoleção de itens removida",
            0,
            CloudEmu.ownerDocumentCount(uid, "profiles/$pid/saved"),
        )
        val loginAfterDelete = CloudEmu.expectCloudError { cloudA.auth.signIn(email, password) }
        assertEquals("invalid_credentials", loginAfterDelete.code)
    }

    @Test
    fun revokedDeviceIsSignedOutEvenOnDebouncedSync() {
        val pid = createProfile("Ana")
        activeProfileId = pid
        val (_, cloudA) = newCloud("devA")
        val m = startManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }
        linkActiveProfile(m, pid)
        awaitRemoteProfile(uid, pid)
        CloudEmu.awaitUntil("dispositivo A registrado", 30_000) {
            val id = CloudEmu.onMain { m.localDeviceId }
            id.isNotBlank() && CloudEmu.ownerDocExists(uid, "devices/$id")
        }
        awaitSyncIdle(m)
        val deviceA = CloudEmu.onMain { m.localDeviceId }
        assertTrue(deviceA.isNotBlank())

        // Outro dispositivo da mesma conta revoga o aparelho A.
        val (_, cloudB) = newCloud("devB")
        runBlocking { cloudB.auth.signIn(email, password) }
        runBlocking { cloudB.gateway.revokeDevice(uid, deviceA) }
        CloudEmu.awaitUntil("revoked=true no Firestore", 20_000) {
            val body = CloudEmu.ownerGet("users/$uid/devices/$deviceA").second
            Regex("\"revoked\"\\s*:\\s*\\{\\s*\"booleanValue\"\\s*:\\s*true").containsMatchIn(body)
        }

        // Uma edição local dispara o sync incremental (debounce de 4 s), que checa a
        // revogação e encerra a sessão com aviso próprio.
        assertTrue(saveData(pid) { it.copy(list = it.list + CloudEmu.savedTitle("tt-rev-001", "Revogado")) })
        CloudEmu.onMain { m.onLocalDataChanged(pid) }
        CloudEmu.awaitUntil("aparelho revogado deslogado ao sincronizar", 25_000) {
            CloudEmu.onMain { m.session == null && m.errorMessage == CloudManager.REVOKED_MESSAGE }
        }
        assertFalse(
            "aparelho revogado não deve enviar a alteração local",
            CloudEmu.ownerProfileDump(uid, pid).contains("tt-rev-001"),
        )
        assertTrue("dados locais permanecem após revogação", users.loadById(pid) != null)
    }

    @Test
    fun rulesRejectPinFieldAndUnknownFieldsFromAuthenticatedClient() {
        val pid = createProfile("Ana")
        activeProfileId = pid
        val (appA, cloudA) = newCloud("devA")
        val m = startManager(cloudA)
        signIn(m)
        val uid = CloudEmu.onMain { m.session!!.uid }
        linkActiveProfile(m, pid)
        awaitRemoteProfile(uid, pid)
        awaitSyncIdle(m)

        val db: FirebaseFirestore = CloudEmu.firestoreFor(appA)
        val ref = db.collection("users").document(uid)
            .collection("profiles").document("11111111-2222-4333-8444-555555555555")
        val withPin = hashMapOf<String, Any?>(
            "schemaVersion" to 1L,
            "key" to "11111111-2222-4333-8444-555555555555",
            "deleted" to false,
            "updatedAt" to FieldValue.serverTimestamp(),
            "name" to "Intruso",
            "pin" to "1234",
            "salt" to "abc",
        )
        val pinError = runCatching { runBlocking { CloudEmu.awaitTask(ref.set(withPin)) } }.exceptionOrNull()
        assertTrue(
            "PIN deve ser rejeitado pelas regras (erro=$pinError)",
            pinError is FirebaseFirestoreException &&
                pinError.code == FirebaseFirestoreException.Code.PERMISSION_DENIED,
        )

        val withExtra = hashMapOf<String, Any?>(
            "schemaVersion" to 1L,
            "key" to "11111111-2222-4333-8444-555555555555",
            "deleted" to false,
            "updatedAt" to FieldValue.serverTimestamp(),
            "name" to "Intruso",
            "extra" to true,
        )
        val extraError = runCatching { runBlocking { CloudEmu.awaitTask(ref.set(withExtra)) } }.exceptionOrNull()
        assertTrue(
            "campo extra deve ser rejeitado pelas regras (erro=$extraError)",
            extraError is FirebaseFirestoreException &&
                extraError.code == FirebaseFirestoreException.Code.PERMISSION_DENIED,
        )
        assertFalse("nada inválido foi gravado", CloudEmu.ownerDocExists(uid, "profiles/11111111-2222-4333-8444-555555555555"))
    }
}

/** Gateway que simula falta de rede sob demanda, delegando ao gateway Firestore real. */
internal class FlakyGateway(private val delegate: CloudGateway) : CloudGateway {
    @Volatile
    var offline: Boolean = false

    private fun checkOnline() {
        if (offline) throw CloudException("network", "Sem conexão com a internet. Tente novamente.")
    }

    override suspend fun listProfiles(uid: String): List<CloudRecord> {
        checkOnline()
        return delegate.listProfiles(uid)
    }

    override suspend fun pullProfile(uid: String, profileId: String): RemoteProfileSnapshot {
        checkOnline()
        return delegate.pullProfile(uid, profileId)
    }

    override suspend fun pushChanges(
        uid: String,
        profileId: String,
        changes: List<CloudLocalChange>,
        resolver: CloudConflictResolver,
    ): CloudPushResult {
        checkOnline()
        return delegate.pushChanges(uid, profileId, changes, resolver)
    }

    override suspend fun deleteAccountData(uid: String) {
        checkOnline()
        delegate.deleteAccountData(uid)
    }

    override suspend fun upsertDevice(uid: String, device: CloudDevice) {
        checkOnline()
        delegate.upsertDevice(uid, device)
    }

    override suspend fun listDevices(uid: String): List<CloudDevice> {
        checkOnline()
        return delegate.listDevices(uid)
    }

    override suspend fun revokeDevice(uid: String, deviceId: String) {
        checkOnline()
        delegate.revokeDevice(uid, deviceId)
    }

    override suspend fun removeDevice(uid: String, deviceId: String) {
        checkOnline()
        delegate.removeDevice(uid, deviceId)
    }
}
