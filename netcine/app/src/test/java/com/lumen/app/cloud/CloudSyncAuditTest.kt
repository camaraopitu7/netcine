package com.lumen.app.cloud

import com.lumen.app.SavedTitle
import com.lumen.app.UserData
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regressões da auditoria de sincronização (Fase 5), em JVM pura:
 * - metadado local corrompido/ilegível bloqueia o sync automático (não sobrescreve a nuvem);
 * - falha ao gravar metadados é reportada (`local_save_failed`) sem apagar dados;
 * - exclusão remota propaga tombstones mesmo sem metadados (ou com metadado corrompido) e é
 *   idempotente/retomável;
 * - preferências fora do contrato não envenenam push nem aplicação remota.
 */
class CloudSyncAuditTest {

    private val profileId = "11111111-1111-4111-8111-111111111111"
    private val uidA = "uid-conta-a"

    private fun saved(id: String, name: String): SavedTitle = SavedTitle(
        id = id,
        type = "movie",
        name = name,
        poster = null,
        background = null,
        genres = listOf("Drama"),
        releaseInfo = "2020",
        ageRating = "14",
    )

    private fun local(
        list: List<SavedTitle> = listOf(saved("tt-audit-001", "Auditoria")),
        prefs: Map<String, String> = mapOf("sub" to "pt"),
    ): LocalProfileSnapshot = LocalProfileSnapshot(
        profileId = profileId,
        name = "Ana",
        userData = UserData(name = "Ana", profileId = profileId, list = list),
        prefs = prefs,
    )

    private class FakeGateway : CloudGateway {
        private val stores = LinkedHashMap<String, LinkedHashMap<CloudItemRef, CloudRecord>>()
        private var clock = 1_000L
        var pushCalls = 0

        private fun store(uid: String, profileId: String): LinkedHashMap<CloudItemRef, CloudRecord> =
            stores.getOrPut("$uid|$profileId") { LinkedHashMap() }

        private fun nextTs(): Long {
            clock += 10L
            return clock
        }

        fun docs(uid: String, profileId: String): Map<CloudItemRef, CloudRecord> =
            stores["$uid|$profileId"]?.toMap() ?: emptyMap()

        override suspend fun listProfiles(uid: String): List<CloudRecord> {
            val prefix = "$uid|"
            val out = ArrayList<CloudRecord>()
            stores.filterKeys { it.startsWith(prefix) }.values.forEach { docs ->
                docs.values.filter { it.ref.kind == CloudItemKind.PROFILE }.forEach { out += it }
            }
            return out
        }

        override suspend fun pullProfile(uid: String, profileId: String): RemoteProfileSnapshot {
            val docs = stores["$uid|$profileId"] ?: return RemoteProfileSnapshot.EMPTY
            val profRef = CloudItemRef(CloudItemKind.PROFILE, profileId)
            val items = LinkedHashMap<CloudItemRef, CloudRecord>()
            for ((ref, rec) in docs) if (ref.kind != CloudItemKind.PROFILE) items[ref] = rec
            return RemoteProfileSnapshot(docs[profRef], items)
        }

        override suspend fun pushChanges(
            uid: String,
            profileId: String,
            changes: List<CloudLocalChange>,
            resolver: CloudConflictResolver,
        ): CloudPushResult {
            pushCalls++
            val docs = store(uid, profileId)
            val records = LinkedHashMap<CloudItemRef, CloudRecord>()
            val conflicts = ArrayList<CloudConflictInfo>()
            var written = 0
            for (change in changes) {
                val resolution = resolver.resolve(change, docs[change.ref])
                val decision = resolution.decision
                if (decision is CloudConflictDecision.WriteLocal) {
                    val record = CloudRecord(
                        ref = change.ref,
                        updatedAt = nextTs(),
                        deleted = decision.deleted,
                        payload = if (decision.deleted) null else decision.payload,
                    )
                    docs[change.ref] = record
                    records[change.ref] = record
                    written++
                }
                resolution.conflict?.let { conflicts += it }
            }
            return CloudPushResult(records = records, conflicts = conflicts, written = written)
        }

        override suspend fun deleteAccountData(uid: String) {
            stores.keys.filter { it.startsWith("$uid|") }.forEach { stores.remove(it) }
        }

        override suspend fun upsertDevice(uid: String, device: CloudDevice) = Unit
        override suspend fun listDevices(uid: String): List<CloudDevice> = emptyList()
        override suspend fun revokeDevice(uid: String, deviceId: String) = Unit
        override suspend fun removeDevice(uid: String, deviceId: String) = Unit
    }

    private class FakeMetaStore : CloudSyncMetaStore {
        val data = LinkedHashMap<String, ProfileSyncMeta>()
        val corrupt = HashSet<String>()
        var failSave = false
        var saves = 0
        var removes = 0

        private fun key(uid: String, profileId: String) = "$uid|$profileId"

        override fun load(uid: String, profileId: String): ProfileSyncMeta? {
            val k = key(uid, profileId)
            if (k in corrupt) return null
            return data[k]
        }

        override fun hasMeta(uid: String, profileId: String): Boolean {
            val k = key(uid, profileId)
            return k in corrupt || data.containsKey(k)
        }

        override fun save(uid: String, profileId: String, meta: ProfileSyncMeta): Boolean {
            saves++
            if (failSave) return false
            data[key(uid, profileId)] = meta
            return true
        }

        override fun remove(uid: String, profileId: String) {
            removes++
            val k = key(uid, profileId)
            data.remove(k)
            corrupt.remove(k)
        }
    }

    private class NoopBackup : CloudMigrationBackup {
        private val backups = HashSet<String>()
        override fun backupOnce(profileId: String, snapshot: LocalProfileSnapshot) {
            backups += profileId
        }
        override fun hasBackup(profileId: String): Boolean = profileId in backups
    }

    private class Archive : CloudConflictArchive {
        val items = ArrayList<CloudConflictInfo>()
        override fun archive(info: CloudConflictInfo, at: Long, uid: String) {
            items += info
        }
    }

    private class Device(
        val gateway: FakeGateway,
        val meta: FakeMetaStore = FakeMetaStore(),
        val archive: Archive = Archive(),
    ) {
        val engine = CloudSyncEngine(
            gateway = gateway,
            metaStore = meta,
            conflictArchive = archive,
            migrationBackup = NoopBackup(),
            now = { 5_000_000L },
        )

        fun sync(uid: String, snapshot: LocalProfileSnapshot, source: String = "phone"): CloudSyncOutcome =
            runBlocking { engine.syncProfile(uid, snapshot, source) }
    }

    // ---------------------------------------------------------------- metadados locais

    @Test
    fun corruptMetaBlocksAutomaticSyncWithoutOverwritingRemoteOrLocal() {
        val gateway = FakeGateway()
        val device = Device(gateway)
        val base = local()
        val first = device.sync(uidA, base)
        assertFalse(first.detached)
        val remoteBefore = gateway.docs(uidA, profileId)
        assertTrue(remoteBefore.isNotEmpty())
        val pushesBefore = gateway.pushCalls
        val savesBefore = device.meta.saves

        // Metadado existente porém ilegível (esquema desconhecido/JSON corrompido).
        val key = "$uidA|$profileId"
        device.meta.data.remove(key)
        device.meta.corrupt += key
        val changed = local(list = base.userData.list + saved("tt-audit-002", "Novo local"))
        val failure = runCatching { device.sync(uidA, changed) }.exceptionOrNull()
        assertTrue("deveria falhar com CloudException", failure is CloudException)
        assertEquals("meta_corrupt", (failure as CloudException).code)
        assertEquals("nada novo pode subir sem metadado legível", remoteBefore, gateway.docs(uidA, profileId))
        assertEquals("nenhum push novo", pushesBefore, gateway.pushCalls)
        assertEquals("metadado corrompido não é sobrescrito", savesBefore, device.meta.saves)
        assertTrue("conflitos não são inventados", device.archive.items.isEmpty())
    }

    @Test
    fun metaSaveFailureIsReportedAndRemoteDataIsNotLost() {
        val gateway = FakeGateway()
        val device = Device(gateway)
        val base = local()
        device.meta.failSave = true

        val failure = runCatching { device.sync(uidA, base) }.exceptionOrNull()
        assertTrue("deveria falhar com CloudException", failure is CloudException)
        assertEquals("local_save_failed", (failure as CloudException).code)
        assertNull("metadado não foi gravado", device.meta.load(uidA, profileId))
        val docs = gateway.docs(uidA, profileId)
        assertNotNull("perfil remoto criado antes da falha local", docs[CloudItemRef(CloudItemKind.PROFILE, profileId)])
        assertTrue(
            "itens enviados continuam na nuvem",
            docs.keys.any { it.kind == CloudItemKind.SAVED },
        )

        // Ao repetir com disco sadio, o sync converge e grava o metadado.
        device.meta.failSave = false
        val retry = device.sync(uidA, base)
        assertFalse(retry.detached)
        assertNotNull(device.meta.load(uidA, profileId))
        assertTrue(
            "nuvem continua com o item salvo",
            gateway.docs(uidA, profileId).keys.any { it.kind == CloudItemKind.SAVED },
        )
    }

    // ---------------------------------------------------------------- exclusão remota

    @Test
    fun deleteRemoteProfileTombstonesEvenWithoutMetaAndIsIdempotent() {
        val gateway = FakeGateway()
        val device = Device(gateway)
        val base = local()
        device.sync(uidA, base)
        val liveRefs = gateway.docs(uidA, profileId).keys.toSet()
        assertTrue(liveRefs.isNotEmpty())

        // Metadados ausentes (perdidos/corrompidos): a exclusão ainda propaga tombstones.
        device.meta.data.clear()
        val removed = runBlocking { device.engine.deleteRemoteProfile(uidA, profileId, "phone") }
        assertTrue(removed)
        val docs = gateway.docs(uidA, profileId)
        for (ref in liveRefs) {
            val rec = docs[ref]
            assertNotNull("doc deveria existir como tombstone: ${ref.storageKey}", rec)
            assertTrue("deveria ser tombstone: ${ref.storageKey}", rec!!.deleted)
            assertNull(rec.payload)
        }
        assertTrue(device.archive.items.isEmpty())

        // Idempotente: nada vivo e sem meta => false, sem novos pushes.
        val pushes = gateway.pushCalls
        val removes = device.meta.removes
        assertFalse(runBlocking { device.engine.deleteRemoteProfile(uidA, profileId, "phone") })
        assertEquals(pushes, gateway.pushCalls)
        assertEquals(removes, device.meta.removes)
    }

    @Test
    fun deleteRemoteProfileWorksWithCorruptMetaAndClearsIt() {
        val gateway = FakeGateway()
        val device = Device(gateway)
        val base = local()
        device.sync(uidA, base)
        val key = "$uidA|$profileId"
        device.meta.data.remove(key)
        device.meta.corrupt += key

        val removed = runBlocking { device.engine.deleteRemoteProfile(uidA, profileId, "phone") }
        assertTrue(removed)
        assertFalse("marcador corrompido limpo junto", key in device.meta.corrupt)
        assertTrue(gateway.docs(uidA, profileId).values.all { it.deleted && it.payload == null })
        assertFalse(
            "perfil já tombstoned não é reenviado",
            runBlocking { device.engine.deleteRemoteProfile(uidA, profileId, "phone") },
        )
    }

    // ---------------------------------------------------------------- preferências (allowlist)

    @Test
    fun invalidLocalPreferencesFallBackToDefaultsOnPush() {
        val snapshot = local(
            prefs = mapOf(
                "sub" to "valor-invalido",
                "parental" to "999",
                "autonext" to "talvez",
                "subsize" to "gigante",
                "gameid" to "id-valido",
            ),
        )
        val items = CloudCodec.localItems(snapshot)
        val sub = (items[CloudItemRef(CloudItemKind.PREFERENCE, "sub")] as CloudPayload.Preference).value
        val parental = (items[CloudItemRef(CloudItemKind.PREFERENCE, "parental")] as CloudPayload.Preference).value
        val autonext = (items[CloudItemRef(CloudItemKind.PREFERENCE, "autonext")] as CloudPayload.Preference).value
        val subsize = (items[CloudItemRef(CloudItemKind.PREFERENCE, "subsize")] as CloudPayload.Preference).value
        assertEquals(CloudSchema.defaultPreference("sub"), sub)
        assertEquals(CloudSchema.defaultPreference("parental"), parental)
        assertEquals(CloudSchema.defaultPreference("autonext"), autonext)
        assertEquals(CloudSchema.defaultPreference("subsize"), subsize)
        assertEquals("id-valido", (items[CloudItemRef(CloudItemKind.PREFERENCE, "gameid")] as CloudPayload.Preference).value)
        // Nenhum campo fora da allowlist (PIN/avatar etc.) entra no estado lógico.
        assertFalse(items.keys.any { it.kind == CloudItemKind.PREFERENCE && !CloudSchema.isPreferenceKey(it.key) })
    }

    @Test
    fun invalidRemotePreferencesAreIgnoredAndDoNotPoisonLocalState() {
        val base = local(prefs = mapOf("sub" to "en", "parental" to "12"))
        val badSub = CloudRecord(
            ref = CloudItemRef(CloudItemKind.PREFERENCE, "sub"),
            updatedAt = 9_000L,
            deleted = false,
            payload = CloudPayload.Preference("valor-malicioso"),
        )
        val afterBadSub = CloudCodec.applyRemoteItem(base, badSub)
        assertEquals("en", afterBadSub.prefs["sub"])

        val badParental = CloudRecord(
            ref = CloudItemRef(CloudItemKind.PREFERENCE, "parental"),
            updatedAt = 9_100L,
            deleted = false,
            payload = CloudPayload.Preference("999"),
        )
        assertEquals(base, CloudCodec.applyRemoteItem(base, badParental))

        val goodSub = CloudRecord(
            ref = CloudItemRef(CloudItemKind.PREFERENCE, "sub"),
            updatedAt = 9_200L,
            deleted = false,
            payload = CloudPayload.Preference("es"),
        )
        assertEquals("es", CloudCodec.applyRemoteItem(base, goodSub).prefs["sub"])
    }
}
