package com.lumen.app.cloud

import com.lumen.app.SavedTitle
import com.lumen.app.UserData
import com.lumen.app.WatchEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes puros da máquina de estados de migração (Fase 5): consentimento, classificação,
 * PIN individual, conflito sem sobrescrita, offline/retomada, idempotência, cancelamento,
 * isolamento entre contas e preservação dos dados locais.
 */
class CloudMigrationEngineTest {

    private val uidA = "uid-conta-a"
    private val uidB = "uid-conta-b"
    private val uidC = "uid-conta-c"
    private val pidA = "11111111-1111-4111-8111-111111111111"
    private val pidB = "22222222-2222-4222-8222-222222222222"
    private val pidC = "33333333-3333-4333-8333-333333333333"
    private val pidD = "44444444-4444-4444-8444-444444444444"
    private val pidE = "55555555-5555-4555-8555-555555555555"

    // ---------------------------------------------------------------- fixtures

    private fun saved(id: String, name: String, type: String = "movie"): SavedTitle = SavedTitle(
        id = id,
        type = type,
        name = name,
        poster = "https://img.example/p.jpg",
        background = "https://img.example/b.jpg",
        genres = listOf("Drama"),
        releaseInfo = "2020",
        ageRating = "14",
    )

    private fun watch(
        key: String,
        id: String,
        name: String,
        pos: Long = 50_000L,
        t: Long = 1_000L,
        type: String = "movie",
        season: Int = 0,
        episode: Int = 0,
        epTitle: String = "",
    ): WatchEntry = WatchEntry(
        key = key,
        id = id,
        type = type,
        name = name,
        poster = "https://img.example/p.jpg",
        background = "https://img.example/b.jpg",
        genres = listOf("Drama"),
        season = season,
        episode = episode,
        epTitle = epTitle,
        pos = pos,
        dur = 100_000L,
        t = t,
        done = false,
        releaseInfo = "2020",
        ageRating = "14",
        videoId = "vid-$id",
        updatedAt = t,
        completedAt = null,
    )

    private fun snap(
        name: String,
        id: String,
        historyCount: Int = 1,
        savedCount: Int = 1,
        ratingCount: Int = 1,
        trailerCount: Int = 1,
        sub: String = "pt",
        extraPrefs: Map<String, String> = emptyMap(),
    ): LocalProfileSnapshot {
        val hist = LinkedHashMap<String, WatchEntry>()
        for (i in 1..historyCount) {
            val num = 1000000 + i
            hist["imdb:tt$num"] = watch("imdb:tt$num", "tt$num", "$name $i", pos = 10_000L * i, t = 100L + i)
        }
        val ratings = LinkedHashMap<String, Int>()
        for (i in 1..ratingCount) {
            val num = 2000000 + i
            ratings["tt$num"] = if (i % 2 == 0) 1 else 2
        }
        val prefMap = LinkedHashMap<String, String>()
        prefMap.putAll(extraPrefs)
        prefMap["sub"] = sub
        val ud = UserData(
            name = name,
            profileId = id,
            history = hist,
            list = (1..savedCount).map { saved("tt${3000000 + it}", "$name lista $it") },
            ratings = ratings,
            trailers = (1..trailerCount).map { saved("tt${4000000 + it}", "$name trailer $it") },
        ).canonicalized()
        return LocalProfileSnapshot(
            profileId = id,
            name = name,
            userData = ud,
            prefs = prefMap,
        )
    }

    // ---------------------------------------------------------------- fakes em memória

    private class FakeLocal : CloudMigrationLocalPort {
        val snapshots = LinkedHashMap<String, LocalProfileSnapshot>()
        val pins = HashSet<String>()
        val links = LinkedHashMap<String, LinkedHashSet<String>>()
        val backups = LinkedHashMap<String, LocalProfileSnapshot>()
        val states = LinkedHashMap<String, CloudMigrationState>()
        var failBackup = false
        var failStateSave = false
        var failUnlink = false
        var failLinkStorage = false
        var backupCalls = 0
        var saveStateCalls = 0

        fun add(snapshot: LocalProfileSnapshot, hasPin: Boolean = false) {
            snapshots[snapshot.profileId] = snapshot
            if (hasPin) pins += snapshot.profileId
        }

        fun linkedAccountsFor(profileId: String): Set<String> =
            links.filterValues { profileId in it }.keys.toSet()

        fun linkedProfiles(uid: String): Set<String> = links[uid]?.toSet() ?: emptySet()

        override suspend fun listProfiles(): List<CloudMigrationLocalProfile> =
            snapshots.values.map { snap ->
                CloudMigrationLocalProfile(
                    profileId = snap.profileId,
                    snapshot = snap,
                    hasPin = snap.profileId in pins,
                    linkedAccounts = linkedAccountsFor(snap.profileId),
                )
            }

        override suspend fun linkProfile(uid: String, profileId: String): CloudMigrationLinkResult {
            if (uid.isBlank() || !snapshots.containsKey(profileId)) {
                return CloudMigrationLinkResult.STORAGE_FAILED
            }
            if (failLinkStorage) return CloudMigrationLinkResult.STORAGE_FAILED
            for ((other, set) in links) {
                if (other != uid && profileId in set) return CloudMigrationLinkResult.OTHER_ACCOUNT
            }
            links.getOrPut(uid) { LinkedHashSet() }.add(profileId)
            return CloudMigrationLinkResult.LINKED
        }

        override suspend fun unlinkProfile(uid: String, profileId: String): Boolean {
            if (failUnlink) return false
            links[uid]?.remove(profileId)
            return true
        }

        override suspend fun backup(profileId: String, snapshot: LocalProfileSnapshot) {
            backupCalls++
            if (failBackup) throw IllegalStateException("disco cheio")
            if (!backups.containsKey(profileId)) backups[profileId] = snapshot
        }

        override suspend fun hasBackup(profileId: String): Boolean = backups.containsKey(profileId)

        override suspend fun loadState(uid: String): CloudMigrationState? = states[uid]

        override suspend fun saveState(uid: String, state: CloudMigrationState): Boolean {
            saveStateCalls++
            if (failStateSave) return false
            states[uid] = state
            return true
        }

        override suspend fun clearState(uid: String): Boolean {
            states.remove(uid)
            return true
        }
    }

    private class FakeGateway : CloudGateway {
        /** uid -> profileId -> ref -> record */
        val docs = LinkedHashMap<String, LinkedHashMap<String, LinkedHashMap<CloudItemRef, CloudRecord>>>()
        private var clock = 1_000L
        var pullCalls = 0
        var pushCalls = 0
        var pullFail: ((String, String) -> Throwable?)? = null

        private fun profileDocs(uid: String, profileId: String): LinkedHashMap<CloudItemRef, CloudRecord> =
            docs.getOrPut(uid) { LinkedHashMap() }.getOrPut(profileId) { LinkedHashMap() }

        fun seedFromSnapshot(uid: String, snapshot: LocalProfileSnapshot, updatedAt: Long = 500L) {
            val store = profileDocs(uid, snapshot.profileId)
            store.clear()
            var ts = updatedAt
            val profRef = CloudItemRef(CloudItemKind.PROFILE, snapshot.profileId)
            store[profRef] = CloudRecord(
                profRef,
                ts,
                false,
                CloudPayload.ProfileName(snapshot.name),
            )
            for ((ref, payload) in CloudCodec.localItems(snapshot)) {
                if (ref.kind == CloudItemKind.PROFILE) continue
                ts += 1
                store[ref] = CloudRecord(ref, ts, false, payload)
            }
        }

        fun seedRecord(
            uid: String,
            profileId: String,
            ref: CloudItemRef,
            deleted: Boolean = false,
            payload: CloudPayload? = null,
            updatedAt: Long = 900L,
        ) {
            clock = maxOf(clock, updatedAt)
            profileDocs(uid, profileId)[ref] = CloudRecord(ref, updatedAt, deleted, payload)
        }

        fun record(uid: String, profileId: String, ref: CloudItemRef): CloudRecord? =
            docs[uid]?.get(profileId)?.get(ref)

        override suspend fun listProfiles(uid: String): List<CloudRecord> {
            val out = ArrayList<CloudRecord>()
            docs[uid]?.values?.forEach { store ->
                store.values.filter { it.ref.kind == CloudItemKind.PROFILE }.forEach { out += it }
            }
            return out
        }

        override suspend fun pullProfile(uid: String, profileId: String): RemoteProfileSnapshot {
            pullCalls++
            pullFail?.invoke(uid, profileId)?.let { throw it }
            val store = docs[uid]?.get(profileId) ?: return RemoteProfileSnapshot.EMPTY
            val profileRef = CloudItemRef(CloudItemKind.PROFILE, profileId)
            val profile = store[profileRef]
            val items = LinkedHashMap<CloudItemRef, CloudRecord>()
            for ((ref, rec) in store) if (ref.kind != CloudItemKind.PROFILE) items[ref] = rec
            return RemoteProfileSnapshot(profile, items)
        }

        override suspend fun pushChanges(
            uid: String,
            profileId: String,
            changes: List<CloudLocalChange>,
            resolver: CloudConflictResolver,
        ): CloudPushResult {
            pushCalls++
            return CloudPushResult()
        }

        override suspend fun deleteAccountData(uid: String) {
            docs.remove(uid)
        }

        override suspend fun upsertDevice(uid: String, device: CloudDevice) = Unit
        override suspend fun listDevices(uid: String): List<CloudDevice> = emptyList()
        override suspend fun revokeDevice(uid: String, deviceId: String) = Unit
        override suspend fun removeDevice(uid: String, deviceId: String) = Unit
    }

    private inner class Harness {
        val local = FakeLocal()
        val gateway = FakeGateway()
        val syncCalls = ArrayList<String>()
        var now = 10_000L
        var syncBehavior: suspend (String, String) -> CloudMigrationSyncResult =
            { _, _ -> CloudMigrationSyncResult.Done(pushed = 1, pulled = 0) }

        private val syncLambda: suspend (String, String) -> CloudMigrationSyncResult = { uid, pid ->
            syncCalls += "$uid|$pid"
            syncBehavior(uid, pid)
        }

        val engine = CloudMigrationEngine(local, gateway, syncLambda, { now })
        fun freshEngine(): CloudMigrationEngine =
            CloudMigrationEngine(local, gateway, syncLambda, { now })
    }

    private fun accepted(result: CloudMigrationConfirmResult): CloudMigrationState {
        assertTrue("Esperava Accepted, veio $result", result is CloudMigrationConfirmResult.Accepted)
        return (result as CloudMigrationConfirmResult.Accepted).state
    }

    // ---------------------------------------------------------------- testes

    @Test
    fun freshInstallWithoutProfilesHasNoOfferAndNoState() = runBlocking {
        val h = Harness()
        val offer = h.engine.plan(uidA, emptySet())
        assertTrue(offer.candidates.isEmpty())
        assertNull(offer.state)
        assertTrue(h.local.links.isEmpty())
        assertTrue(h.syncCalls.isEmpty())
        assertTrue(h.gateway.docs.isEmpty())
    }

    @Test
    fun singleProfileNeedsConfirmationAndPreservesUuidAndLocalData() = runBlocking {
        val h = Harness()
        val snap = snap("Ana", pidA)
        h.local.add(snap)

        val offer = h.engine.plan(uidA, emptySet())
        val candidate = offer.candidates.single()
        assertEquals(pidA, candidate.profileId)
        assertEquals("Ana", candidate.name)
        assertEquals(CloudMigrationClass.NEW, candidate.classification)
        assertTrue(candidate.selectable)
        assertEquals(CloudMigrationSummary(1, 1, 1, 1), candidate.summary)
        assertNull(offer.state)
        // Planejar não vincula, não faz backup e não sincroniza.
        assertTrue(h.local.links.isEmpty())
        assertTrue(h.local.backups.isEmpty())
        assertTrue(h.syncCalls.isEmpty())

        val state = accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        assertEquals(1, state.pending.size)
        assertEquals(CloudMigrationClass.NEW, state.pending.single().classification)
        // Confirmar só persiste o consentimento; ainda não vincula nem envia.
        assertTrue(h.local.links.isEmpty())
        assertTrue(h.syncCalls.isEmpty())
        assertNotNull(h.local.states[uidA])

        val run = h.engine.resume(uidA, emptySet())
        assertFalse(run.pausedOffline)
        val item = run.state!!.items.single()
        assertEquals(CloudMigrationItemStatus.DONE, item.status)
        assertNull(item.lastError)
        assertEquals(pidA, item.profileId)
        assertTrue(pidA in h.local.linkedProfiles(uidA))
        assertEquals(listOf("$uidA|$pidA"), h.syncCalls)
        assertTrue(h.local.backups.containsKey(pidA))
        // Dados locais e UUID intactos.
        assertEquals(snap, h.local.snapshots[pidA])
        assertTrue(h.local.states[uidA]!!.isFinished)

        // Repetir resume não duplica trabalho.
        h.engine.resume(uidA, emptySet())
        assertEquals(1, h.syncCalls.size)

        // Concluir só limpa o estado; vínculo, backup e local continuam.
        assertTrue(h.engine.dismiss(uidA))
        assertNull(h.local.states[uidA])
        assertTrue(pidA in h.local.linkedProfiles(uidA))
        assertTrue(h.local.backups.containsKey(pidA))
        assertNotNull(h.local.snapshots[pidA])
    }

    @Test
    fun multipleProfilesWithDifferentDataAndOnlySelectedAreMigrated() = runBlocking {
        val h = Harness()
        val snapA = snap("Ana", pidA, historyCount = 2, savedCount = 2, ratingCount = 2, trailerCount = 1, sub = "en")
        val snapB = snap("Bia", pidB, historyCount = 1, savedCount = 3, ratingCount = 1, trailerCount = 2, sub = "es")
        val snapC = snap("Carla", pidC, historyCount = 0, savedCount = 1, ratingCount = 0, trailerCount = 0, sub = "pt")
        h.local.add(snapA)
        h.local.add(snapB)
        h.local.add(snapC)

        val offer = h.engine.plan(uidA, emptySet())
        assertEquals(3, offer.candidates.size)
        assertEquals(CloudMigrationSummary(2, 2, 2, 1), offer.candidates.first { it.profileId == pidA }.summary)
        assertEquals(CloudMigrationSummary(1, 3, 1, 2), offer.candidates.first { it.profileId == pidB }.summary)
        assertEquals(CloudMigrationSummary(0, 1, 0, 0), offer.candidates.first { it.profileId == pidC }.summary)

        val state = accepted(h.engine.confirm(uidA, setOf(pidA, pidC), emptySet()))
        assertEquals(setOf(pidA, pidC), state.items.map { it.profileId }.toSet())

        val run = h.engine.resume(uidA, emptySet())
        assertEquals(2, run.state!!.items.count { it.status == CloudMigrationItemStatus.DONE })
        assertEquals(setOf(pidA, pidC), h.local.linkedProfiles(uidA))
        assertEquals(setOf("$uidA|$pidA", "$uidA|$pidC"), h.syncCalls.toSet())
        // Não selecionado continua local, sem vínculo, backup ou estado.
        assertFalse(pidB in h.local.linkedProfiles(uidA))
        assertFalse(h.local.backups.containsKey(pidB))
        assertFalse(h.syncCalls.any { it.endsWith("|$pidB") })
        assertEquals(snapB, h.local.snapshots[pidB])
        // Conteúdos não se misturam.
        assertEquals("Ana", h.local.snapshots[pidA]!!.name)
        assertEquals("Carla", h.local.snapshots[pidC]!!.name)
        assertEquals(2, h.local.snapshots[pidA]!!.userData.history.size)
        assertEquals(0, h.local.snapshots[pidC]!!.userData.history.size)
    }

    @Test
    fun pinProtectedProfileRequiresIndividualAuthorizationAndNeverLeaksPin() = runBlocking {
        val h = Harness()
        val snapA = snap("Ana", pidA, extraPrefs = mapOf("pin" to "hash-segredo", "salt" to "salt-segredo"))
        val snapB = snap("Bia", pidB, extraPrefs = mapOf("pin" to "outro-hash"))
        h.local.add(snapA, hasPin = true)
        h.local.add(snapB, hasPin = true)

        // Bloqueados não são selecionáveis.
        val locked = h.engine.plan(uidA, emptySet()).candidates
        assertTrue(locked.all { it.hasPin && !it.unlocked && !it.selectable })

        // Autorizar A não libera B.
        val partial = h.engine.plan(uidA, setOf(pidA)).candidates.associateBy { it.profileId }
        assertTrue(partial[pidA]!!.unlocked)
        assertTrue(partial[pidA]!!.selectable)
        assertFalse(partial[pidB]!!.unlocked)
        assertFalse(partial[pidB]!!.selectable)

        val denied = h.engine.confirm(uidA, setOf(pidB), setOf(pidA))
        assertTrue(denied is CloudMigrationConfirmResult.Rejected)
        assertEquals("pin_required", (denied as CloudMigrationConfirmResult.Rejected).rejections.single().code)
        assertNull(h.local.states[uidA])
        assertTrue(h.local.links.isEmpty())
        assertTrue(h.syncCalls.isEmpty())

        accepted(h.engine.confirm(uidA, setOf(pidA, pidB), setOf(pidA, pidB)))

        // Sessão perdeu a autorização de B antes da execução: A conclui, B fica pendente.
        val run1 = h.engine.resume(uidA, setOf(pidA))
        val state1 = run1.state!!
        assertEquals(CloudMigrationItemStatus.DONE, state1.items.first { it.profileId == pidA }.status)
        val pendingB = state1.items.first { it.profileId == pidB }
        assertEquals(CloudMigrationItemStatus.PENDING, pendingB.status)
        assertEquals("pin_required", pendingB.lastError)
        assertEquals(listOf("$uidA|$pidA"), h.syncCalls)
        assertFalse(pidB in h.local.linkedProfiles(uidA))
        assertFalse(h.local.backups.containsKey(pidB))

        // PIN/hash/salt nunca aparecem no estado persistido.
        val serialized = h.local.states[uidA].toString()
        assertFalse(serialized.contains("segredo"))
        assertFalse(serialized.contains("outro-hash"))

        // Autorizar individualmente B conclui a pendência; A não é reenviado.
        val run2 = h.engine.resume(uidA, setOf(pidA, pidB))
        assertEquals(CloudMigrationItemStatus.DONE, run2.state!!.items.first { it.profileId == pidB }.status)
        assertEquals(2, h.syncCalls.size)
        assertTrue(pidA in h.local.linkedProfiles(uidA))
        assertTrue(pidB in h.local.linkedProfiles(uidA))
    }

    @Test
    fun existingAccountClassifiesAllStatesAndNeverOverwritesConflicts() = runBlocking {
        val h = Harness()
        val snapA = snap("Ana", pidA)
        val snapB = snap("Bia", pidB)
        val snapC = snap("Carla", pidC)
        val snapD = snap("Duda", pidD)
        val snapE = snap("Eva", pidE)
        listOf(snapA, snapB, snapC, snapD, snapE).forEach { h.local.add(it) }
        // A: igual à nuvem.
        h.gateway.seedFromSnapshot(uidA, snapA)
        // B: mesmo UUID, nome divergente.
        h.gateway.seedFromSnapshot(uidA, snapB)
        h.gateway.seedRecord(
            uidA,
            pidB,
            CloudItemRef(CloudItemKind.PROFILE, pidB),
            payload = CloudPayload.ProfileName("Bia Remota"),
            updatedAt = 7_000L,
        )
        // C: excluído na nuvem (tombstone do perfil).
        h.gateway.seedRecord(
            uidA,
            pidC,
            CloudItemRef(CloudItemKind.PROFILE, pidC),
            deleted = true,
            payload = null,
            updatedAt = 7_100L,
        )
        // D: novo.
        // E: vinculado a outra conta neste aparelho.
        h.local.links[uidB] = linkedSetOf(pidE)

        val offer = h.engine.plan(uidA, emptySet())
        val byId = offer.candidates.associateBy { it.profileId }
        assertEquals(4, offer.candidates.size)
        assertFalse(byId.containsKey(pidE))
        assertEquals(CloudMigrationClass.SAME, byId[pidA]!!.classification)
        assertTrue(byId[pidA]!!.selectable)
        assertEquals("Ana", byId[pidA]!!.remoteName)
        assertEquals(CloudMigrationClass.CONFLICT, byId[pidB]!!.classification)
        assertFalse(byId[pidB]!!.selectable)
        assertEquals("Bia Remota", byId[pidB]!!.remoteName)
        assertEquals(CloudMigrationClass.REMOTE_DELETED, byId[pidC]!!.classification)
        assertFalse(byId[pidC]!!.selectable)
        assertEquals(CloudMigrationClass.NEW, byId[pidD]!!.classification)
        assertTrue(byId[pidD]!!.selectable)

        // Qualquer selecionado inelegível aborta tudo sem persistir estado.
        val conflictResult = h.engine.confirm(uidA, setOf(pidA, pidB), emptySet())
        assertTrue(conflictResult is CloudMigrationConfirmResult.Rejected)
        assertEquals("conflict", (conflictResult as CloudMigrationConfirmResult.Rejected).rejections.single().code)
        assertNull(h.local.states[uidA])
        assertTrue(h.local.links[uidA].isNullOrEmpty())
        assertTrue(h.syncCalls.isEmpty())

        val deletedResult = h.engine.confirm(uidA, setOf(pidA, pidC), emptySet())
        assertTrue(deletedResult is CloudMigrationConfirmResult.Rejected)
        assertEquals(
            "remote_deleted",
            (deletedResult as CloudMigrationConfirmResult.Rejected).rejections.single().code,
        )

        // Perfil vinculado a outra conta é recusado mesmo se chamado explicitamente.
        val otherResult = h.engine.confirm(uidA, setOf(pidE), emptySet())
        assertTrue(otherResult is CloudMigrationConfirmResult.Rejected)
        assertEquals(
            "other_account",
            (otherResult as CloudMigrationConfirmResult.Rejected).rejections.single().code,
        )

        // SAME prossegue e não sobrescreve o remoto divergente de B.
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        val run = h.engine.resume(uidA, emptySet())
        val item = run.state!!.items.single()
        assertEquals(CloudMigrationItemStatus.DONE, item.status)
        assertEquals(CloudMigrationClass.SAME, item.classification)
        assertEquals(listOf("$uidA|$pidA"), h.syncCalls)
        assertEquals(
            "Bia Remota",
            (h.gateway.record(uidA, pidB, CloudItemRef(CloudItemKind.PROFILE, pidB))!!.payload as CloudPayload.ProfileName).name,
        )

        // Enquanto há estado, novo confirm é bloqueado; depois de concluir, B segue conflito.
        val again = h.engine.confirm(uidA, setOf(pidD), emptySet())
        assertTrue(again is CloudMigrationConfirmResult.Rejected)
        assertEquals("already_active", (again as CloudMigrationConfirmResult.Rejected).rejections.single().code)
        assertTrue(h.engine.dismiss(uidA))
        val retryB = h.engine.confirm(uidA, setOf(pidB), emptySet())
        assertTrue(retryB is CloudMigrationConfirmResult.Rejected)
        assertEquals("conflict", (retryB as CloudMigrationConfirmResult.Rejected).rejections.single().code)
    }

    @Test
    fun confirmRechecksRemoteAndAbortsIfDivergedAfterPlan() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        assertEquals(CloudMigrationClass.NEW, h.engine.plan(uidA, emptySet()).candidates.single().classification)

        // Outro aparelho cria o mesmo UUID com dados diferentes entre o plano e a confirmação.
        h.gateway.seedRecord(
            uidA,
            pidA,
            CloudItemRef(CloudItemKind.PROFILE, pidA),
            payload = CloudPayload.ProfileName("Ana Nuvem"),
            updatedAt = 8_000L,
        )
        val result = h.engine.confirm(uidA, setOf(pidA), emptySet())
        assertTrue(result is CloudMigrationConfirmResult.Rejected)
        assertEquals("conflict", (result as CloudMigrationConfirmResult.Rejected).rejections.single().code)
        assertNull(h.local.states[uidA])
        assertTrue(h.local.links.isEmpty())
        assertTrue(h.syncCalls.isEmpty())
        assertEquals("Ana Nuvem", (h.gateway.record(uidA, pidA, CloudItemRef(CloudItemKind.PROFILE, pidA))!!.payload as CloudPayload.ProfileName).name)
    }

    @Test
    fun resumeRechecksConflictAndRemoteDeletionWithoutLinkingOrSyncing() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        h.local.add(snap("Bia", pidB))
        accepted(h.engine.confirm(uidA, setOf(pidA, pidB), emptySet()))

        // A divergiu depois da confirmação; B foi excluído na nuvem.
        h.gateway.seedFromSnapshot(uidA, snap("Ana", pidA))
        h.gateway.seedRecord(
            uidA,
            pidA,
            CloudItemRef(CloudItemKind.PROFILE, pidA),
            payload = CloudPayload.ProfileName("Ana Alterada"),
            updatedAt = 9_000L,
        )
        h.gateway.seedRecord(
            uidA,
            pidB,
            CloudItemRef(CloudItemKind.PROFILE, pidB),
            deleted = true,
            payload = null,
            updatedAt = 9_100L,
        )

        val run = h.engine.resume(uidA, emptySet())
        val byId = run.state!!.items.associateBy { it.profileId }
        assertEquals(CloudMigrationItemStatus.CONFLICT, byId[pidA]!!.status)
        assertEquals("conflict", byId[pidA]!!.lastError)
        assertEquals(CloudMigrationItemStatus.FAILED, byId[pidB]!!.status)
        assertEquals("remote_deleted", byId[pidB]!!.lastError)
        assertTrue(h.local.links.isEmpty())
        assertTrue(h.syncCalls.isEmpty())
        // Remoto e local intactos.
        assertEquals(
            "Ana Alterada",
            (h.gateway.record(uidA, pidA, CloudItemRef(CloudItemKind.PROFILE, pidA))!!.payload as CloudPayload.ProfileName).name,
        )
        assertNull(h.gateway.record(uidA, pidB, CloudItemRef(CloudItemKind.PROFILE, pidB))!!.payload)
        assertEquals("Ana", h.local.snapshots[pidA]!!.name)
    }

    @Test
    fun backupFailureBlocksLinkAndSync() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        h.local.failBackup = true

        val run = h.engine.resume(uidA, emptySet())
        val item = run.state!!.items.single()
        assertEquals(CloudMigrationItemStatus.FAILED, item.status)
        assertEquals("backup_failed", item.lastError)
        assertTrue(h.local.links.isEmpty())
        assertTrue(h.syncCalls.isEmpty())
        assertFalse(h.local.backups.containsKey(pidA))
        assertNotNull(h.local.snapshots[pidA])
    }

    @Test
    fun offlineDuringPullPausesAndResumesFromPersistedState() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        h.gateway.pullFail = { _, pid ->
            if (pid == pidA) CloudException("network", "Sem conexão simulada") else null
        }

        val offline = h.engine.resume(uidA, emptySet())
        assertTrue(offline.pausedOffline)
        assertEquals("offline", offline.lastError)
        val pending = offline.state!!.pending.single()
        assertEquals("offline", pending.lastError)
        assertEquals(CloudMigrationItemStatus.PENDING, pending.status)
        assertTrue(h.local.links.isEmpty())
        assertTrue(h.syncCalls.isEmpty())
        assertTrue(h.local.backups.containsKey(pidA))
        assertTrue(h.local.states[uidA]!!.hasPending)

        // Reconectou: uma nova instância do motor retoma do estado persistido.
        h.gateway.pullFail = null
        val resumed = h.freshEngine().resume(uidA, emptySet())
        assertFalse(resumed.pausedOffline)
        assertEquals(CloudMigrationItemStatus.DONE, resumed.state!!.items.single().status)
        assertTrue(pidA in h.local.linkedProfiles(uidA))
        assertEquals(1, h.syncCalls.size)
    }

    @Test
    fun offlineDuringSyncPausesAndResumeIsIdempotentAfterLink() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        var fail = true
        h.syncBehavior = { _, _ ->
            if (fail) throw CloudException("unavailable", "Serviço indisponível")
            CloudMigrationSyncResult.Done(2, 1)
        }

        val first = h.engine.resume(uidA, emptySet())
        assertTrue(first.pausedOffline)
        assertEquals(CloudMigrationItemStatus.PENDING, first.state!!.items.single().status)
        assertEquals("offline", first.state!!.items.single().lastError)
        // Vínculo e backup já persistidos antes do sync; interrupção não desfaz nada.
        assertTrue(pidA in h.local.linkedProfiles(uidA))
        assertTrue(h.local.backups.containsKey(pidA))
        assertEquals(1, h.syncCalls.size)

        fail = false
        val second = h.freshEngine().resume(uidA, emptySet())
        assertFalse(second.pausedOffline)
        assertEquals(CloudMigrationItemStatus.DONE, second.state!!.items.single().status)
        assertNull(second.state!!.items.single().lastError)
        assertEquals(2, h.syncCalls.size)
        assertEquals(1, (h.local.links[uidA] ?: emptySet()).count { it == pidA })
    }

    @Test
    fun interruptedAfterLinkDoesNotReclassifyOrPullAgain() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        // Simula queda depois de gravar o vínculo e antes do sync concluir.
        assertEquals(
            CloudMigrationLinkResult.LINKED,
            h.local.linkProfile(uidA, pidA),
        )
        // Outro aparelho diverge o remoto nesse meio-tempo.
        h.gateway.seedRecord(
            uidA,
            pidA,
            CloudItemRef(CloudItemKind.PROFILE, pidA),
            payload = CloudPayload.ProfileName("Ana Outra"),
            updatedAt = 9_500L,
        )
        val pullsBefore = h.gateway.pullCalls
        val run = h.freshEngine().resume(uidA, emptySet())
        val item = run.state!!.items.single()
        assertEquals(CloudMigrationItemStatus.DONE, item.status)
        assertEquals(CloudMigrationClass.NEW, item.classification)
        assertEquals(pullsBefore, h.gateway.pullCalls)
        assertEquals(1, h.syncCalls.size)
        // Sync real cuidaria do merge de três vias; aqui o vínculo não é duplicado.
        assertTrue(pidA in h.local.linkedProfiles(uidA))
    }

    @Test
    fun permanentSyncFailureDoesNotOverwriteAndContinuesOtherItems() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        h.local.add(snap("Bia", pidB))
        accepted(h.engine.confirm(uidA, setOf(pidA, pidB), emptySet()))
        h.syncBehavior = { _, pid ->
            if (pid == pidA) throw CloudException("permission_denied", "Negado")
            CloudMigrationSyncResult.Done(1, 0)
        }

        val run = h.engine.resume(uidA, emptySet())
        val byId = run.state!!.items.associateBy { it.profileId }
        assertEquals(CloudMigrationItemStatus.FAILED, byId[pidA]!!.status)
        assertEquals("sync_failed", byId[pidA]!!.lastError)
        assertEquals(CloudMigrationItemStatus.DONE, byId[pidB]!!.status)
        assertEquals(2, h.syncCalls.size)
        assertEquals("Ana", h.local.snapshots[pidA]!!.name)
        assertEquals("Bia", h.local.snapshots[pidB]!!.name)
    }

    @Test
    fun detachedAndLocalMissingSyncResultsAreHandledSafely() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        h.local.add(snap("Bia", pidB))
        h.local.add(snap("Carla", pidC))
        accepted(h.engine.confirm(uidA, setOf(pidA, pidB), emptySet()))
        h.syncBehavior = { _, pid ->
            when (pid) {
                pidA -> CloudMigrationSyncResult.Detached
                else -> CloudMigrationSyncResult.LocalMissing
            }
        }
        val run = h.engine.resume(uidA, emptySet())
        val byId = run.state!!.items.associateBy { it.profileId }
        assertEquals(CloudMigrationItemStatus.FAILED, byId[pidA]!!.status)
        assertEquals("remote_deleted", byId[pidA]!!.lastError)
        assertEquals(CloudMigrationClass.REMOTE_DELETED, byId[pidA]!!.classification)
        assertFalse(pidA in h.local.linkedProfiles(uidA))
        assertEquals(CloudMigrationItemStatus.FAILED, byId[pidB]!!.status)
        assertEquals("local_missing", byId[pidB]!!.lastError)
        // Dados locais continuam.
        assertNotNull(h.local.snapshots[pidA])
        assertNotNull(h.local.snapshots[pidB])
    }

    @Test
    fun localProfileDeletedDuringMigrationBecomesFailedLocalMissing() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        h.local.snapshots.remove(pidA)

        val run = h.engine.resume(uidA, emptySet())
        val item = run.state!!.items.single()
        assertEquals(CloudMigrationItemStatus.FAILED, item.status)
        assertEquals("local_missing", item.lastError)
        assertTrue(h.local.links.isEmpty())
        assertTrue(h.syncCalls.isEmpty())
    }

    @Test
    fun repeatConfirmIsIdempotentAndDifferentSelectionIsBlocked() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        h.local.add(snap("Bia", pidB))
        val first = accepted(h.engine.confirm(uidA, setOf(pidA, pidB), emptySet()))
        val saves = h.local.saveStateCalls
        val second = accepted(h.engine.confirm(uidA, setOf(pidA, pidB), emptySet()))
        assertEquals(first, second)
        assertEquals(saves, h.local.saveStateCalls)

        val other = h.engine.confirm(uidA, setOf(pidA), emptySet())
        assertTrue(other is CloudMigrationConfirmResult.Rejected)
        assertEquals("already_active", (other as CloudMigrationConfirmResult.Rejected).rejections.single().code)
        assertTrue(h.local.links.isEmpty())
        assertTrue(h.syncCalls.isEmpty())
    }

    @Test
    fun cancelPendingUnlinksOnlyPendingAndPreservesDoneAndBackups() = runBlocking {
        val h = Harness()
        val snapA = snap("Ana", pidA)
        val snapB = snap("Bia", pidB)
        h.local.add(snapA)
        h.local.add(snapB)
        accepted(h.engine.confirm(uidA, setOf(pidA, pidB), emptySet()))
        h.syncBehavior = { _, pid ->
            if (pid == pidA) CloudMigrationSyncResult.Done(1, 0)
            else throw CloudException("network", "Sem conexão")
        }

        val run = h.engine.resume(uidA, emptySet())
        assertTrue(run.pausedOffline)
        assertTrue(pidA in h.local.linkedProfiles(uidA))
        assertTrue(pidB in h.local.linkedProfiles(uidA))
        assertFalse(h.engine.dismiss(uidA))
        assertNotNull(h.local.states[uidA])

        val cancelled = h.engine.cancelPending(uidA, at = 20_000L)!!
        val byId = cancelled.items.associateBy { it.profileId }
        assertEquals(CloudMigrationItemStatus.DONE, byId[pidA]!!.status)
        assertEquals(CloudMigrationItemStatus.CANCELLED, byId[pidB]!!.status)
        assertNull(byId[pidB]!!.lastError)
        // Concluído permanece vinculado; pendência cancelada é desvinculada.
        assertTrue(pidA in h.local.linkedProfiles(uidA))
        assertFalse(pidB in h.local.linkedProfiles(uidA))
        // Backups e dados locais preservados.
        assertTrue(h.local.backups.containsKey(pidA))
        assertTrue(h.local.backups.containsKey(pidB))
        assertEquals(snapA, h.local.snapshots[pidA])
        assertEquals(snapB, h.local.snapshots[pidB])

        assertTrue(h.engine.dismiss(uidA))
        assertNull(h.local.states[uidA])
        assertTrue(pidA in h.local.linkedProfiles(uidA))
        assertEquals(snapA, h.local.snapshots[pidA])
    }

    @Test
    fun logoutKeepsPendingStateAndAccountIsolationPreventsSharing() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        h.local.add(snap("Bia", pidB))
        // A é migrado e vinculado à conta A.
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        h.engine.resume(uidA, emptySet())
        assertTrue(h.engine.dismiss(uidA))
        // B fica pendente (logout antes de executar).
        accepted(h.engine.confirm(uidA, setOf(pidB), emptySet()))
        assertTrue(h.local.states[uidA]!!.hasPending)

        // Conta B não vê estado pendente nem o perfil já vinculado à conta A.
        assertNull(h.local.states[uidB])
        val offerB = h.engine.plan(uidB, emptySet())
        assertFalse(offerB.candidates.any { it.profileId == pidA })
        assertTrue(offerB.candidates.any { it.profileId == pidB })
        val stolen = h.engine.confirm(uidB, setOf(pidA), emptySet())
        assertTrue(stolen is CloudMigrationConfirmResult.Rejected)
        assertEquals("other_account", (stolen as CloudMigrationConfirmResult.Rejected).rejections.single().code)
        assertNull(h.local.states[uidB])
        assertFalse(pidA in h.local.linkedProfiles(uidB))

        // Ao entrar de novo na conta A, o estado e a pendência continuam e retomam.
        val reopened = h.freshEngine()
        val offerA = reopened.plan(uidA, emptySet())
        assertEquals(setOf(pidB), offerA.state!!.pending.map { it.profileId }.toSet())
        val resumed = reopened.resume(uidA, emptySet())
        assertEquals(CloudMigrationItemStatus.DONE, resumed.state!!.items.first { it.profileId == pidB }.status)
        assertTrue(pidB in h.local.linkedProfiles(uidA))
        assertFalse(pidB in h.local.linkedProfiles(uidB))
    }

    @Test
    fun accountDeletionPurgePreservesLocalProfilesAndBackupsForNewAccount() = runBlocking {
        val h = Harness()
        val snapA = snap("Ana", pidA)
        h.local.add(snapA)
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        h.engine.resume(uidA, emptySet())
        val originalBackup = h.local.backups[pidA]
        assertEquals(snapA, h.local.snapshots[pidA])

        // Simula exclusão da conta A: apaga remoto e metadados/vínculos/estado do UID A.
        h.gateway.deleteAccountData(uidA)
        h.local.links.remove(uidA)
        h.local.states.remove(uidA)

        assertEquals(snapA, h.local.snapshots[pidA])
        assertEquals(originalBackup, h.local.backups[pidA])
        assertNull(h.local.states[uidA])

        // Nova conta pode migrar o mesmo perfil preservando UUID e backup original.
        val offer = h.engine.plan(uidC, emptySet())
        val candidate = offer.candidates.single()
        assertEquals(pidA, candidate.profileId)
        assertEquals(CloudMigrationClass.NEW, candidate.classification)
        assertTrue(candidate.selectable)
        accepted(h.engine.confirm(uidC, setOf(pidA), emptySet()))
        val run = h.engine.resume(uidC, emptySet())
        assertEquals(CloudMigrationItemStatus.DONE, run.state!!.items.single().status)
        assertTrue(pidA in h.local.linkedProfiles(uidC))
        assertEquals(snapA, h.local.snapshots[pidA])
        assertEquals(originalBackup, h.local.backups[pidA])
    }

    @Test
    fun planCapsOfferAtFiveProfilesAndIgnoresBlankUid() = runBlocking {
        val h = Harness()
        for (i in 1..6) {
            val id = "00000000-0000-4000-8000-${i.toString().padStart(12, '0')}"
            h.local.add(snap("Perfil $i", id, historyCount = 0, savedCount = 0, ratingCount = 0, trailerCount = 0))
        }
        assertEquals(5, h.engine.plan(uidA, emptySet()).candidates.size)
        assertTrue(h.engine.plan("", emptySet()).candidates.isEmpty())
        assertNull(h.engine.plan("", emptySet()).state)
    }

    @Test
    fun stateSaveFailureOnConfirmDoesNotLeavePhantomState() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        h.local.failStateSave = true
        val result = h.engine.confirm(uidA, setOf(pidA), emptySet())
        assertEquals(CloudMigrationConfirmResult.PersistenceFailed, result)
        assertNull(h.local.states[uidA])
        assertTrue(h.local.links.isEmpty())
        assertTrue(h.syncCalls.isEmpty())
    }

    @Test
    fun cancelPendingWithUnlinkFailureKeepsPendingAndReportSaveFailure() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        h.local.failUnlink = true
        val failed = h.engine.cancelPending(uidA, at = 20_000L)!!
        val pending = failed.items.single()
        assertEquals(CloudMigrationItemStatus.PENDING, pending.status)
        assertEquals("sync_failed", pending.lastError)
        // Sem desvínculo confirmado o perfil continua bloqueado para o sync normal.
        h.local.failUnlink = false
        // Falha ao persistir o cancelamento não pode reportar sucesso.
        h.local.failStateSave = true
        assertNull(h.engine.cancelPending(uidA, at = 21_000L))
        assertEquals(CloudMigrationItemStatus.PENDING, h.local.states[uidA]!!.items.single().status)
        // Quando o disco volta, o cancelamento idempotente desvincula e persiste.
        h.local.failStateSave = false
        val done = h.engine.cancelPending(uidA, at = 22_000L)!!
        assertEquals(CloudMigrationItemStatus.CANCELLED, done.items.single().status)
        assertTrue(h.local.linkedProfiles(uidA).isEmpty())
    }

    @Test
    fun resumeStateSaveFailureDoesNotLeaveDoneOnDiskOrMarkLocalMissing() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        h.local.failStateSave = true
        val attempt = runCatching { h.engine.resume(uidA, emptySet()) }
        assertTrue(attempt.isFailure)
        // O estado persistido continua PENDING; o retry idempotente conclui depois.
        assertEquals(CloudMigrationItemStatus.PENDING, h.local.states[uidA]!!.items.single().status)
        assertNull(h.engine.markLocalMissing(uidA, pidA))
        h.local.failStateSave = false
        val retry = h.engine.resume(uidA, emptySet())
        assertEquals(CloudMigrationItemStatus.DONE, retry.state!!.items.single().status)
    }

    @Test
    fun linkStorageFailureIsSyncFailureNotOtherAccount() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        h.local.failLinkStorage = true
        val run = h.engine.resume(uidA, emptySet())
        val item = run.state!!.items.single()
        assertEquals(CloudMigrationItemStatus.FAILED, item.status)
        assertEquals("sync_failed", item.lastError)
        assertEquals(CloudMigrationClass.NEW, item.classification)
        assertTrue(h.local.linkedProfiles(uidA).isEmpty())
        assertTrue(h.syncCalls.isEmpty())
    }

    @Test
    fun statePreservesCodesOnlyAndSanitizesUnknownErrors() = runBlocking {
        val h = Harness()
        h.local.add(snap("Ana", pidA))
        accepted(h.engine.confirm(uidA, setOf(pidA), emptySet()))
        h.syncBehavior = { _, _ -> throw CloudException("network", "detalhe interno token=segredo") }
        val run = h.engine.resume(uidA, emptySet())
        assertEquals("offline", run.state!!.items.single().lastError)
        assertEquals("offline", run.lastError)
        assertFalse(h.local.states[uidA].toString().contains("segredo"))
        assertNull(CloudMigrationPlanner.sanitizeError("token=segredo"))
    }
}
