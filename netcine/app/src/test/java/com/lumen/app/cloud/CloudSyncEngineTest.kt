package com.lumen.app.cloud

import com.lumen.app.SavedTitle
import com.lumen.app.UserData
import com.lumen.app.WatchEntry
import com.lumen.app.canonicalHistoryKey
import com.lumen.app.canonicalStateKey
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes determinísticos do motor de sync (Fase 4) com gateway e stores em memória.
 * Toda versão de servidor vem de um relógio lógico do fake; `now` do engine é injetado.
 */
class CloudSyncEngineTest {

    private val profileId = "11111111-1111-4111-8111-111111111111"
    private val uidA = "uid-conta-a"
    private val uidB = "uid-conta-b"
    private val fixedNow = 5_000_000L

    // ---------------------------------------------------------------- fixtures

    private fun saved(
        id: String,
        name: String,
        type: String = "movie",
        releaseInfo: String? = "2020",
    ): SavedTitle = SavedTitle(
        id = id,
        type = type,
        name = name,
        poster = "https://img.example/p.jpg",
        background = "https://img.example/b.jpg",
        genres = listOf("Drama"),
        releaseInfo = releaseInfo,
        ageRating = "14",
    )

    private fun watch(
        key: String,
        id: String,
        name: String,
        type: String = "movie",
        season: Int = 0,
        episode: Int = 0,
        epTitle: String = "",
        pos: Long = 50_000L,
        dur: Long = 100_000L,
        t: Long = 1_000L,
        done: Boolean = false,
        videoId: String = "vid",
        updatedAt: Long = t,
        completedAt: Long? = if (done) updatedAt else null,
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
        dur = dur,
        t = t,
        done = done,
        releaseInfo = "2020",
        ageRating = "14",
        videoId = videoId,
        updatedAt = updatedAt,
        completedAt = completedAt,
    )

    private fun emptyLocal(name: String = "Ana", id: String = profileId): LocalProfileSnapshot =
        LocalProfileSnapshot(
            profileId = id,
            name = name,
            userData = UserData(name = name, profileId = id).canonicalized(),
            prefs = emptyMap(),
        )

    private fun fullLocal(name: String = "Ana", id: String = profileId): LocalProfileSnapshot {
        val movie = watch(
            key = "imdb:tt1234567", id = "tt1234567", name = "Filme",
            pos = 50_000L, dur = 100_000L, t = 2_000L, updatedAt = 2_000L, videoId = "vid-movie",
        )
        val ep1 = watch(
            key = "imdb:tt7654321|s1|e1", id = "tt7654321", name = "Série", type = "series",
            season = 1, episode = 1, epTitle = "Ep 1", pos = 10_000L, dur = 60_000L,
            t = 3_000L, updatedAt = 3_000L, videoId = "vid-s1e1",
        )
        val ep2 = watch(
            key = "imdb:tt7654321|s1|e2", id = "tt7654321", name = "Série", type = "series",
            season = 1, episode = 2, epTitle = "Ep 2", pos = 60_000L, dur = 60_000L,
            t = 4_000L, done = true, updatedAt = 4_000L, completedAt = 3_900L, videoId = "vid-s1e2",
        )
        val ttlSaved = saved("addon:serie-ttl", "Série TTL", type = "series", releaseInfo = "2021")
        val userData = UserData(
            name = name,
            profileId = id,
            list = listOf(saved("tt1234567", "Filme"), ttlSaved),
            history = linkedMapOf(movie.key to movie, ep1.key to ep1, ep2.key to ep2),
            searches = listOf("busca-secreta"),
            adTitles = linkedSetOf("imdb:tt1234567"),
            adOffTitles = linkedSetOf("imdb:tt4444444"),
            ratings = linkedMapOf("tt1234567" to 2, "tt2222222" to -1),
            trailers = listOf(saved("tt3333333", "Trailer")),
            ratedTitles = listOf(saved("tt1234567", "Filme"), saved("tt2222222", "Outro")),
        ).canonicalized()
        return LocalProfileSnapshot(
            profileId = id,
            name = name,
            userData = userData,
            prefs = linkedMapOf(
                "autonext" to "true",
                "autopreview" to "true",
                "audio" to "en",
                "sub" to "en",
                "subsize" to "medium",
                "substyle" to "yellow",
                "gameid" to "Player100",
                "parental" to "14",
                "displang" to "pt",
                "pin" to "hash-super-secreto",
                "salt" to "salt-super-secreto",
                "avatar" to "p1",
                "photo" to "/data/foto.jpg",
                "history" to "[]",
                "email" to "ana@example.com",
                "token" to "tok-secreto",
            ),
        )
    }

    private fun concurrentInitial(id: String = profileId): LocalProfileSnapshot {
        val movie = watch(
            key = "imdb:tt1234567", id = "tt1234567", name = "Filme",
            pos = 50_000L, dur = 100_000L, t = 2_000L, updatedAt = 2_000L, videoId = "vid-movie",
        )
        val userData = UserData(
            name = "Ana",
            profileId = id,
            history = linkedMapOf(movie.key to movie),
            ratings = linkedMapOf("tt1234567" to -1),
            ratedTitles = listOf(saved("tt1234567", "Filme")),
        ).canonicalized()
        return LocalProfileSnapshot(
            profileId = id,
            name = "Ana",
            userData = userData,
            prefs = linkedMapOf("parental" to "12"),
        )
    }

    private fun localWithHistory(count: Int, id: String = profileId): LocalProfileSnapshot {
        val hist = LinkedHashMap<String, WatchEntry>()
        for (i in 1..count) {
            val num = 7000000 + i
            val key = "imdb:tt$num"
            hist[key] = watch(
                key = key, id = "tt$num", name = "Filme $i",
                pos = 1_000L * i, dur = 100_000L, t = 100L + i, updatedAt = 100L + i,
                videoId = "vid-$i",
            )
        }
        val ud = UserData(name = "Ana", profileId = id, history = hist).canonicalized()
        return LocalProfileSnapshot(profileId = id, name = "Ana", userData = ud, prefs = emptyMap())
    }

    // ---------------------------------------------------------------- fakes em memória

    private class InMemoryCloudGateway : CloudGateway {
        private val accounts = LinkedHashMap<String, LinkedHashMap<String, LinkedHashMap<CloudItemRef, CloudRecord>>>()
        private val deviceStore = LinkedHashMap<String, LinkedHashMap<String, CloudDevice>>()
        private var clock = 1_000L

        var pushCalls = 0
        var writtenTotal = 0
        var failOnPushCall: Int? = null
        var failAfterTotalWrites: Int? = null
        var beforePush: (() -> Unit)? = null
        val writtenRefs = ArrayList<CloudItemRef>()

        private fun store(uid: String, profileId: String): LinkedHashMap<CloudItemRef, CloudRecord> =
            accounts.getOrPut(uid) { LinkedHashMap() }
                .getOrPut(profileId) { LinkedHashMap() }

        private fun nextTs(): Long {
            clock += 10L
            return clock
        }

        fun docsOf(uid: String, profileId: String): Map<CloudItemRef, CloudRecord> =
            accounts[uid]?.get(profileId)?.toMap() ?: emptyMap()

        fun seed(
            uid: String,
            profileId: String,
            ref: CloudItemRef,
            updatedAt: Long = 500L,
            deleted: Boolean = false,
            payload: CloudPayload? = null,
        ) {
            val rec = CloudRecord(ref, updatedAt, deleted, payload)
            store(uid, profileId)[ref] = rec
            if (updatedAt > clock) clock = updatedAt
        }

        override suspend fun listProfiles(uid: String): List<CloudRecord> {
            val out = ArrayList<CloudRecord>()
            accounts[uid]?.values?.forEach { docs ->
                docs.values.filter { it.ref.kind == CloudItemKind.PROFILE }.forEach { out += it }
            }
            return out.sortedBy { it.ref.key }
        }

        override suspend fun pullProfile(uid: String, profileId: String): RemoteProfileSnapshot {
            val docs = accounts[uid]?.get(profileId) ?: return RemoteProfileSnapshot.EMPTY
            val profileRef = CloudItemRef(CloudItemKind.PROFILE, profileId)
            val profile = docs[profileRef]
            val items = LinkedHashMap<CloudItemRef, CloudRecord>()
            for ((ref, rec) in docs) if (ref.kind != CloudItemKind.PROFILE) items[ref] = rec
            return RemoteProfileSnapshot(profile, items)
        }

        override suspend fun pushChanges(
            uid: String,
            profileId: String,
            changes: List<CloudLocalChange>,
            resolver: CloudConflictResolver,
        ): CloudPushResult {
            pushCalls++
            val call = pushCalls
            beforePush?.invoke()
            val failCall = failOnPushCall
            if (failCall != null && call >= failCall) {
                failOnPushCall = null
                throw CloudException("network", "Falha de rede simulada")
            }
            val docs = store(uid, profileId)
            val writtenRecords = LinkedHashMap<CloudItemRef, CloudRecord>()
            val conflicts = ArrayList<CloudConflictInfo>()
            var written = 0
            for (change in changes) {
                val remote = docs[change.ref]
                val resolution = resolver.resolve(change, remote)
                val decision = resolution.decision
                if (decision is CloudConflictDecision.WriteLocal) {
                    val record = CloudRecord(
                        ref = change.ref,
                        updatedAt = nextTs(),
                        deleted = decision.deleted,
                        payload = if (decision.deleted) null else decision.payload,
                    )
                    docs[change.ref] = record
                    writtenRecords[change.ref] = record
                    written++
                    writtenTotal++
                    writtenRefs += change.ref
                    val failAfter = failAfterTotalWrites
                    if (failAfter != null && writtenTotal >= failAfter) {
                        failAfterTotalWrites = null
                        throw CloudException("network", "Falha de rede simulada após escrita parcial")
                    }
                }
                resolution.conflict?.let { conflicts += it }
            }
            return CloudPushResult(records = writtenRecords, conflicts = conflicts, written = written)
        }

        override suspend fun deleteAccountData(uid: String) {
            accounts.remove(uid)
            deviceStore.remove(uid)
        }

        override suspend fun upsertDevice(uid: String, device: CloudDevice) {
            deviceStore.getOrPut(uid) { LinkedHashMap() }[device.deviceId] = device
        }

        override suspend fun listDevices(uid: String): List<CloudDevice> =
            deviceStore[uid]?.values?.toList() ?: emptyList()

        override suspend fun revokeDevice(uid: String, deviceId: String) {
            val map = deviceStore[uid]
            val d = map?.get(deviceId)
            if (map != null && d != null) map[deviceId] = d.copy(revoked = true)
        }

        override suspend fun removeDevice(uid: String, deviceId: String) {
            deviceStore[uid]?.remove(deviceId)
        }
    }

    private class InMemoryMetaStore : CloudSyncMetaStore {
        val data = LinkedHashMap<String, ProfileSyncMeta>()
        var saves = 0
        var removes = 0
        private fun key(uid: String, profileId: String) = "$uid|$profileId"
        override fun load(uid: String, profileId: String): ProfileSyncMeta? = data[key(uid, profileId)]
        override fun save(uid: String, profileId: String, meta: ProfileSyncMeta): Boolean {
            saves++
            data[key(uid, profileId)] = meta
            return true
        }
        override fun remove(uid: String, profileId: String) {
            removes++
            data.remove(key(uid, profileId))
        }
    }

    private class InMemoryBackup : CloudMigrationBackup {
        val backups = LinkedHashMap<String, LocalProfileSnapshot>()
        var backupCalls = 0
        override fun backupOnce(profileId: String, snapshot: LocalProfileSnapshot) {
            backupCalls++
            if (!backups.containsKey(profileId)) backups[profileId] = snapshot
        }
        override fun hasBackup(profileId: String): Boolean = backups.containsKey(profileId)
    }

    private class InMemoryArchive : CloudConflictArchive {
        val archived = ArrayList<CloudConflictInfo>()
        override fun archive(info: CloudConflictInfo, at: Long, uid: String) {
            archived += info
        }
    }

    private class Device(
        val gateway: InMemoryCloudGateway,
        val meta: InMemoryMetaStore = InMemoryMetaStore(),
        val backup: InMemoryBackup = InMemoryBackup(),
        val archive: InMemoryArchive = InMemoryArchive(),
        val now: Long = 5_000_000L,
    ) {
        val engine: CloudSyncEngine = CloudSyncEngine(
            gateway = gateway,
            metaStore = meta,
            conflictArchive = archive,
            migrationBackup = backup,
            now = { now },
        )

        fun sync(uid: String, local: LocalProfileSnapshot, source: String = "device"): CloudSyncOutcome =
            runBlocking { engine.syncProfile(uid, local, source) }
    }

    private data class SyncedPair(
        val a: Device,
        val b: Device,
        val outA: CloudSyncOutcome,
        val outB: CloudSyncOutcome,
    )

    private fun syncedPair(initial: LocalProfileSnapshot, uid: String = uidA): SyncedPair {
        val gateway = InMemoryCloudGateway()
        val a = Device(gateway, now = fixedNow)
        val firstA = a.sync(uid, initial)
        val b = Device(gateway, now = fixedNow)
        val firstB = b.sync(uid, firstA.local ?: initial)
        return SyncedPair(a, b, firstA, firstB)
    }

    // ---------------------------------------------------------------- testes

    @Test
    fun firstSyncBacksUpBeforePushAndSecondSyncIsIdempotent() {
        val gateway = InMemoryCloudGateway()
        val d = Device(gateway, now = fixedNow)
        val local = fullLocal()
        val expectedItems = CloudCodec.localItems(local)
        val backupAtPush = ArrayList<Boolean>()
        gateway.beforePush = { backupAtPush += d.backup.hasBackup(profileId) }

        val out = d.sync(uidA, local)

        assertFalse(out.detached)
        assertEquals(0, out.conflicts.size)
        assertEquals(expectedItems.size, out.pushed)

        // Backup completo criado ANTES do primeiro upload (inclusive antes do push).
        assertEquals(1, d.backup.backupCalls)
        assertTrue(d.backup.hasBackup(profileId))
        assertEquals(local, d.backup.backups[profileId])
        assertTrue(backupAtPush.isNotEmpty())
        assertTrue(backupAtPush.all { it })

        // Todos os itens lógicos (perfil, histórico, lista, ratings, trailers e 11 prefs).
        val docs = gateway.docsOf(uidA, profileId)
        assertEquals(expectedItems.keys, docs.keys)
        val profileRec = docs.getValue(CloudItemRef(CloudItemKind.PROFILE, profileId))
        assertFalse(profileRec.deleted)
        assertEquals(CloudPayload.ProfileName("Ana"), profileRec.payload)

        // Meta gravada com versões/fingerprints do servidor e syncedName.
        assertEquals(profileRec.updatedAt, out.meta.profileBaseVersion)
        assertEquals(
            CloudCodec.fingerprint(CloudItemKind.PROFILE, false, CloudPayload.ProfileName("Ana")),
            out.meta.syncedName,
        )
        assertEquals(CloudSchema.VERSION.toInt(), out.meta.schemaVersion)
        assertEquals(fixedNow, out.meta.lastSyncAt)
        assertEquals(profileId, out.meta.profileId)
        assertEquals(expectedItems.size - 1, out.meta.items.size)
        for ((ref, payload) in expectedItems) {
            if (ref.kind == CloudItemKind.PROFILE) continue
            val sm = out.meta.items[ref.storageKey]
            assertNotNull("meta ausente para ${ref.storageKey}", sm)
            val rec = docs.getValue(ref)
            assertEquals(rec.updatedAt, sm!!.baseVersion)
            assertEquals(CloudCodec.fingerprint(ref.kind, false, payload), sm.syncedFingerprint)
        }
        assertEquals(out.meta, d.meta.load(uidA, profileId))
        assertTrue(CloudCodec.isSameLogicalState(local, out.local!!))

        // Segundo sync sem alterações: nenhum write, metadados/estado estáveis.
        gateway.beforePush = null
        val pushesBefore = gateway.pushCalls
        val writesBefore = gateway.writtenTotal
        val savesBefore = d.meta.saves
        val out2 = d.sync(uidA, out.local!!)
        assertEquals(0, out2.pushed)
        assertEquals(0, out2.pulled)
        assertEquals(0, out2.conflicts.size)
        assertFalse(out2.detached)
        assertEquals(pushesBefore, gateway.pushCalls)
        assertEquals(writesBefore, gateway.writtenTotal)
        assertEquals(1, d.backup.backupCalls)
        assertEquals(out.meta, out2.meta)
        assertEquals(out.meta, d.meta.load(uidA, profileId))
        assertEquals(savesBefore + 1, d.meta.saves)
        assertTrue(CloudCodec.isSameLogicalState(out.local!!, out2.local!!))
        assertEquals(docs, gateway.docsOf(uidA, profileId))
    }

    @Test
    fun twoDevicesSyncConvergeAndKeepIndependentPreferences() {
        val gateway = InMemoryCloudGateway()
        val a = Device(gateway, now = fixedNow)
        val b = Device(gateway, now = fixedNow)
        val localA = fullLocal()

        val outA = a.sync(uidA, localA)
        assertTrue(outA.conflicts.isEmpty())

        // B começa vazio (prefs default) e sincroniza contra a nuvem já existente.
        val outB = b.sync(uidA, emptyLocal())
        assertFalse(outB.detached)
        assertEquals(0, outB.pushed)
        assertTrue(outB.conflicts.isNotEmpty())
        val subConflictB = outB.conflicts.first { it.ref == CloudItemRef(CloudItemKind.PREFERENCE, "sub") }
        assertEquals("en", (subConflictB.winner.payload as CloudPayload.Preference).value)
        assertEquals("pt", (subConflictB.loser!!.payload as CloudPayload.Preference).value)

        val bLocal = outB.local!!
        assertEquals("Ana", bLocal.name)
        assertEquals(
            setOf("imdb:tt1234567", "imdb:tt7654321|s1|e1", "imdb:tt7654321|s1|e2"),
            bLocal.userData.history.keys,
        )
        assertEquals(50_000L, bLocal.userData.history.getValue("imdb:tt1234567").pos)
        assertEquals("vid-s1e2", bLocal.userData.history.getValue("imdb:tt7654321|s1|e2").videoId)
        assertTrue(bLocal.userData.history.getValue("imdb:tt7654321|s1|e2").done)
        assertTrue(bLocal.userData.list.any { it.id == "tt1234567" })
        assertTrue(bLocal.userData.list.any { it.id == "addon:serie-ttl" })
        assertEquals(2, bLocal.userData.ratings["imdb:tt1234567"])
        assertEquals(-1, bLocal.userData.ratings["imdb:tt2222222"])
        assertTrue(bLocal.userData.trailers.any { it.id == "tt3333333" })
        assertEquals(setOf("imdb:tt1234567"), bLocal.userData.adTitles)
        assertEquals(setOf("imdb:tt4444444"), bLocal.userData.adOffTitles)

        val prefsB = CloudCodec.effectivePrefs(bLocal)
        assertEquals("en", prefsB["sub"])
        assertEquals("en", prefsB["audio"])
        assertEquals("14", prefsB["parental"])
        assertEquals("yellow", prefsB["substyle"])
        assertEquals("Player100", prefsB["gameid"])
        assertEquals("imdb:tt1234567", prefsB["adtitles"])
        assertEquals("imdb:tt4444444", prefsB["adofftitles"])
        assertTrue(CloudCodec.isSameLogicalState(outA.local!!, bLocal))

        // B altera progresso do filme e uma preferência; A recebe ao sincronizar.
        val bMovie = bLocal.userData.history.getValue("imdb:tt1234567")
        val bEdited = bLocal.copy(
            userData = bLocal.userData.copy(
                history = bLocal.userData.history + (
                    "imdb:tt1234567" to bMovie.copy(pos = 90_000L, t = 7_000L, updatedAt = 7_000L)
                    ),
            ),
            prefs = bLocal.prefs + ("sub" to "pt"),
        )
        val outB2 = b.sync(uidA, bEdited)
        assertTrue(outB2.conflicts.isEmpty())
        assertEquals(2, outB2.pushed)

        val outA2 = a.sync(uidA, outA.local!!)
        assertTrue(outA2.conflicts.isEmpty())
        val aLocal2 = outA2.local!!
        assertEquals(90_000L, aLocal2.userData.history.getValue("imdb:tt1234567").pos)
        assertEquals("pt", CloudCodec.effectivePrefs(aLocal2)["sub"])
        assertTrue(CloudCodec.isSameLogicalState(aLocal2, outB2.local!!))

        // A altera outra preferência (parental); B recebe sem sobrescrever "sub".
        val aEdited = aLocal2.copy(prefs = aLocal2.prefs + ("parental" to "16"))
        val outA3 = a.sync(uidA, aEdited)
        assertTrue(outA3.conflicts.isEmpty())
        assertEquals(1, outA3.pushed)

        val outB3 = b.sync(uidA, outB2.local!!)
        assertTrue(outB3.conflicts.isEmpty())
        val bLocal3 = outB3.local!!
        val prefsB3 = CloudCodec.effectivePrefs(bLocal3)
        assertEquals("pt", prefsB3["sub"])
        assertEquals("16", prefsB3["parental"])
        assertEquals("en", prefsB3["audio"])
        assertTrue(CloudCodec.isSameLogicalState(outA3.local!!, bLocal3))
        // Episódios diferentes continuam coexistindo nos dois dispositivos.
        assertEquals(
            setOf("imdb:tt1234567", "imdb:tt7654321|s1|e1", "imdb:tt7654321|s1|e2"),
            outA3.local!!.userData.history.keys,
        )
        assertEquals(
            setOf("imdb:tt1234567", "imdb:tt7654321|s1|e1", "imdb:tt7654321|s1|e2"),
            bLocal3.userData.history.keys,
        )
    }

    @Test
    fun concurrentLiveEditsConvergeToPolicyWinnerAndArchiveLoser() {
        val pair = syncedPair(concurrentInitial())
        assertTrue(pair.outB.conflicts.isEmpty())
        val baseA = pair.outA.local!!
        val baseB = pair.outB.local!!

        // A: progresso 10%, nota 1, parental free.
        val aMovie = baseA.userData.history.getValue("imdb:tt1234567")
        val aLocal = baseA.copy(
            userData = baseA.userData.copy(
                history = baseA.userData.history + (
                    "imdb:tt1234567" to aMovie.copy(pos = 10_000L, t = 9_000L, updatedAt = 9_000L)
                    ),
                ratings = baseA.userData.ratings + ("imdb:tt1234567" to 1),
            ),
            prefs = baseA.prefs + ("parental" to "free"),
        )
        // B: progresso 80%, nota 2, parental 14 (updatedAt local menor: política ignora relógio local).
        val bMovie = baseB.userData.history.getValue("imdb:tt1234567")
        val bLocal = baseB.copy(
            userData = baseB.userData.copy(
                history = baseB.userData.history + (
                    "imdb:tt1234567" to bMovie.copy(pos = 80_000L, t = 7_000L, updatedAt = 7_000L)
                    ),
                ratings = baseB.userData.ratings + ("imdb:tt1234567" to 2),
            ),
            prefs = baseB.prefs + ("parental" to "14"),
        )

        val outA = pair.a.sync(uidA, aLocal)
        assertTrue(outA.conflicts.isEmpty())
        assertEquals(3, outA.pushed)

        val outB = pair.b.sync(uidA, bLocal)
        assertEquals(3, outB.pushed)
        assertEquals(3, outB.conflicts.size)
        assertTrue(pair.a.archive.archived.isEmpty())
        val archived = pair.b.archive.archived
        assertEquals(3, archived.size)

        val histConflict = archived.first { it.ref == CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567") }
        assertFalse(histConflict.winner.deleted)
        assertEquals(80_000L, (histConflict.winner.payload as CloudPayload.History).entry.pos)
        assertEquals(10_000L, (histConflict.loser!!.payload as CloudPayload.History).entry.pos)
        assertFalse(histConflict.loser!!.deleted)

        val ratingConflict = archived.first { it.ref == CloudItemRef(CloudItemKind.RATING, "imdb:tt1234567") }
        assertEquals(2, (ratingConflict.winner.payload as CloudPayload.Rating).value)
        assertEquals(1, (ratingConflict.loser!!.payload as CloudPayload.Rating).value)

        val parentalConflict = archived.first { it.ref == CloudItemRef(CloudItemKind.PREFERENCE, "parental") }
        assertEquals("14", (parentalConflict.winner.payload as CloudPayload.Preference).value)
        assertEquals("free", (parentalConflict.loser!!.payload as CloudPayload.Preference).value)

        // A sincroniza de novo e converge para os vencedores.
        val outAFinal = pair.a.sync(uidA, outA.local!!)
        assertTrue(outAFinal.conflicts.isEmpty())
        assertTrue(CloudCodec.isSameLogicalState(outAFinal.local!!, outB.local!!))
        val finalLocal = outAFinal.local!!
        assertEquals(80_000L, finalLocal.userData.history.getValue("imdb:tt1234567").pos)
        assertEquals(2, finalLocal.userData.ratings["imdb:tt1234567"])
        assertEquals("14", CloudCodec.effectivePrefs(finalLocal)["parental"])
        assertEquals(80_000L, outB.local!!.userData.history.getValue("imdb:tt1234567").pos)
        assertEquals(2, outB.local!!.userData.ratings["imdb:tt1234567"])
        assertEquals("14", CloudCodec.effectivePrefs(outB.local!!)["parental"])
    }

    @Test
    fun firstSyncAgainstExistingCloudConflictsAndArchivesBothVersions() {
        val gateway = InMemoryCloudGateway()
        val a = Device(gateway, now = fixedNow)
        val cloudInitial = fullLocal().let { snap ->
            val movie = snap.userData.history.getValue("imdb:tt1234567").copy(
                pos = 80_000L, t = 8_000L, updatedAt = 8_000L,
            )
            snap.copy(
                userData = snap.userData.copy(
                    history = snap.userData.history + ("imdb:tt1234567" to movie),
                ),
            )
        }
        val cloudOut = a.sync(uidA, cloudInitial)
        assertTrue(cloudOut.conflicts.isEmpty())
        val writtenBefore = gateway.writtenTotal

        // Dispositivo C com estado local divergente e sem metadados (primeiro sync).
        val cMovie = watch(
            "imdb:tt1234567", "tt1234567", "Filme",
            pos = 10_000L, dur = 100_000L, t = 9_000L, updatedAt = 9_000L, videoId = "c-vid",
        )
        val cUd = UserData(
            name = "Ana",
            profileId = profileId,
            history = linkedMapOf(cMovie.key to cMovie),
            ratings = linkedMapOf("tt1234567" to 1),
            ratedTitles = listOf(saved("tt1234567", "Filme")),
        ).canonicalized()
        val cLocal = LocalProfileSnapshot(profileId, "Ana", cUd, emptyMap())
        val c = Device(gateway, now = fixedNow)
        val cOut = c.sync(uidA, cLocal)

        assertEquals(0, cOut.pushed)
        assertEquals(writtenBefore, gateway.writtenTotal)
        assertFalse(cOut.detached)
        assertTrue(c.archive.archived.isNotEmpty())

        val histConflict = c.archive.archived.first { it.ref == CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567") }
        assertEquals(80_000L, (histConflict.winner.payload as CloudPayload.History).entry.pos)
        assertEquals(10_000L, (histConflict.loser!!.payload as CloudPayload.History).entry.pos)
        val ratingConflict = c.archive.archived.first { it.ref == CloudItemRef(CloudItemKind.RATING, "imdb:tt1234567") }
        assertEquals(2, (ratingConflict.winner.payload as CloudPayload.Rating).value)
        assertEquals(1, (ratingConflict.loser!!.payload as CloudPayload.Rating).value)
        val parentalConflict = c.archive.archived.first { it.ref == CloudItemRef(CloudItemKind.PREFERENCE, "parental") }
        assertEquals("14", (parentalConflict.winner.payload as CloudPayload.Preference).value)
        assertEquals("free", (parentalConflict.loser!!.payload as CloudPayload.Preference).value)

        // Backup guarda o estado local original (as duas versões ficam preservadas).
        assertTrue(c.backup.hasBackup(profileId))
        assertEquals(cLocal, c.backup.backups[profileId])

        // C converge para o estado da nuvem, sem sobrescrever o remoto.
        assertTrue(CloudCodec.isSameLogicalState(cOut.local!!, cloudOut.local!!))
        val cFinal = cOut.local!!
        assertEquals(80_000L, cFinal.userData.history.getValue("imdb:tt1234567").pos)
        assertEquals(2, cFinal.userData.ratings["imdb:tt1234567"])
        assertEquals("14", CloudCodec.effectivePrefs(cFinal)["parental"])
        assertTrue(cFinal.userData.list.any { it.id == "addon:serie-ttl" })
        assertTrue(cFinal.userData.trailers.any { it.id == "tt3333333" })
    }

    @Test
    fun offlineFailurePropagatesAndKeepsMetaAbsentThenRetrySucceeds() {
        val gateway = InMemoryCloudGateway()
        val d = Device(gateway, now = fixedNow)
        val local = fullLocal()
        val expectedItems = CloudCodec.localItems(local)
        gateway.failOnPushCall = 1

        val failed = runBlocking { runCatching { d.engine.syncProfile(uidA, local) } }

        assertTrue(failed.isFailure)
        val error = failed.exceptionOrNull()
        assertTrue(error is CloudException)
        assertEquals("network", (error as CloudException).code)
        assertNull(d.meta.load(uidA, profileId))
        assertEquals(0, d.meta.saves)
        assertEquals(0, d.meta.removes)
        assertTrue(gateway.docsOf(uidA, profileId).isEmpty())
        assertTrue(d.backup.hasBackup(profileId))
        assertEquals(local, d.backup.backups[profileId])
        assertEquals(1, d.backup.backupCalls)

        // Nova tentativa com rede ok conclui sem duplicar e preserva o backup original.
        val out = d.sync(uidA, local)
        assertFalse(out.detached)
        assertEquals(expectedItems.size, out.pushed)
        assertEquals(0, out.conflicts.size)
        assertNotNull(d.meta.load(uidA, profileId))
        assertEquals(1, d.backup.backupCalls)
        assertEquals(local, d.backup.backups[profileId])
        assertEquals(expectedItems.keys, gateway.docsOf(uidA, profileId).keys)
        assertEquals(expectedItems.size, gateway.docsOf(uidA, profileId).size)
        assertTrue(CloudCodec.isSameLogicalState(local, out.local!!))
        assertTrue(d.archive.archived.isEmpty())
    }

    @Test
    fun partialFailureAcrossMultipleBatchesRetriesWithoutDuplicates() {
        val local = localWithHistory(75)
        val items = CloudCodec.localItems(local)
        assertTrue(items.size > CloudSyncEngine.MAX_BATCH)
        val gateway = InMemoryCloudGateway()
        val d = Device(gateway, now = fixedNow)
        gateway.failAfterTotalWrites = 85

        val failed = runBlocking { runCatching { d.engine.syncProfile(uidA, local) } }

        assertTrue(failed.isFailure)
        assertEquals("network", (failed.exceptionOrNull() as CloudException).code)
        assertNull(d.meta.load(uidA, profileId))
        assertEquals(0, d.meta.saves)
        assertEquals(85, gateway.docsOf(uidA, profileId).size)
        assertEquals(85, gateway.writtenTotal)
        assertEquals(1, d.backup.backupCalls)

        // Retomada: o que já estava igual no remoto não é reescrito nem duplicado.
        val out = d.sync(uidA, local)
        assertFalse(out.detached)
        assertTrue(out.conflicts.isEmpty())
        assertTrue(d.archive.archived.isEmpty())
        assertTrue(out.pushed in 1..(items.size - CloudSyncEngine.MAX_BATCH))
        assertEquals(items.size, gateway.docsOf(uidA, profileId).size)
        assertEquals(items.keys, gateway.docsOf(uidA, profileId).keys)
        assertEquals(items.size - 1, out.meta.items.size)
        assertEquals(out.meta, d.meta.load(uidA, profileId))
        assertTrue(CloudCodec.isSameLogicalState(local, out.local!!))
        assertEquals(1, d.backup.backupCalls)
        assertEquals(local, d.backup.backups[profileId])

        // Convergido: novo sync não faz writes.
        val pushesBefore = gateway.pushCalls
        val out2 = d.sync(uidA, out.local!!)
        assertEquals(0, out2.pushed)
        assertEquals(pushesBefore, gateway.pushCalls)
        assertTrue(CloudCodec.isSameLogicalState(out.local!!, out2.local!!))
    }

    @Test
    fun localDeletesBecomeRemoteTombstonesAndAreRemovedOnOtherDevice() {
        val pair = syncedPair(fullLocal())
        val aLocal = pair.outA.local!!
        val u = aLocal.userData
        val deleted = aLocal.copy(
            userData = u.copy(
                history = u.history.filterKeys { it != "imdb:tt1234567" },
                list = u.list.filterNot { it.canonicalStateKey() == "imdb:tt1234567" },
                ratings = u.ratings.filterKeys { it != "imdb:tt1234567" },
                ratedTitles = u.ratedTitles.filterNot { it.canonicalStateKey() == "imdb:tt1234567" },
                trailers = u.trailers.filterNot { it.canonicalStateKey() == "imdb:tt3333333" },
            ),
        )

        val outA2 = pair.a.sync(uidA, deleted)
        assertTrue(outA2.conflicts.isEmpty())
        val expectedTombRefs = listOf(
            CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567"),
            CloudItemRef(CloudItemKind.SAVED, "imdb:tt1234567"),
            CloudItemRef(CloudItemKind.RATING, "imdb:tt1234567"),
            CloudItemRef(CloudItemKind.TRAILER, "imdb:tt3333333"),
        )
        val docsA = pair.a.gateway.docsOf(uidA, profileId)
        for (ref in expectedTombRefs) {
            val rec = docsA[ref]
            assertNotNull("tombstone remoto ausente para ${ref.storageKey}", rec)
            assertTrue(rec!!.deleted)
            assertNull(rec.payload)
            assertEquals("TOMBSTONE", outA2.meta.items[ref.storageKey]?.syncedFingerprint)
        }
        assertTrue(docsA.containsKey(CloudItemRef(CloudItemKind.HISTORY, "imdb:tt7654321|s1|e1")))
        assertTrue(docsA.containsKey(CloudItemRef(CloudItemKind.HISTORY, "imdb:tt7654321|s1|e2")))

        // B (sem alterações) recebe os tombstones e remove os itens locais.
        val outB2 = pair.b.sync(uidA, pair.outB.local!!)
        assertTrue(outB2.conflicts.isEmpty())
        val bLocal2 = outB2.local!!
        assertFalse(bLocal2.userData.history.containsKey("imdb:tt1234567"))
        assertTrue(bLocal2.userData.history.containsKey("imdb:tt7654321|s1|e1"))
        assertFalse(bLocal2.userData.list.any { it.id == "tt1234567" })
        assertTrue(bLocal2.userData.list.any { it.id == "addon:serie-ttl" })
        assertFalse(bLocal2.userData.ratings.containsKey("imdb:tt1234567"))
        assertTrue(bLocal2.userData.ratings.containsKey("imdb:tt2222222"))
        assertFalse(bLocal2.userData.trailers.any { it.id == "tt3333333" })
        assertTrue(CloudCodec.isSameLogicalState(outA2.local!!, bLocal2))
    }

    @Test
    fun remoteTombstoneWinsOverStaleDeviceEditAndCanBeRecreatedAfterKnown() {
        val initialMovie = watch("imdb:tt1234567", "tt1234567", "Filme")
        val initial = LocalProfileSnapshot(
            profileId = profileId,
            name = "Ana",
            userData = UserData(
                name = "Ana",
                profileId = profileId,
                history = linkedMapOf(initialMovie.key to initialMovie),
                list = listOf(saved("tt1234567", "Filme")),
            ).canonicalized(),
            prefs = emptyMap(),
        )
        val pair = syncedPair(initial)
        val histRef = CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567")
        val savedRef = CloudItemRef(CloudItemKind.SAVED, "imdb:tt1234567")

        // A exclui os itens e sincroniza (tombstones remotos).
        val aLocal = pair.outA.local!!
        val aDeleted = aLocal.copy(
            userData = aLocal.userData.copy(history = emptyMap(), list = emptyList()),
        )
        val outA2 = pair.a.sync(uidA, aDeleted)
        assertTrue(outA2.conflicts.isEmpty())
        val docsAfterDelete = pair.a.gateway.docsOf(uidA, profileId)
        val histTombTs = docsAfterDelete.getValue(histRef).updatedAt
        val savedTombTs = docsAfterDelete.getValue(savedRef).updatedAt
        assertTrue(docsAfterDelete.getValue(histRef).deleted)
        assertTrue(docsAfterDelete.getValue(savedRef).deleted)

        // B atrasado edita itens que A excluiu e tenta sincronizar sobre base antiga.
        val bLocal = pair.outB.local!!
        val bEditedHist = bLocal.userData.history.getValue("imdb:tt1234567").copy(
            pos = 90_000L, t = 8_000L, updatedAt = 8_000L,
        )
        val bEditedSaved = saved("tt1234567", "Filme Editado")
        val bEdited = bLocal.copy(
            userData = bLocal.userData.copy(
                history = bLocal.userData.history + ("imdb:tt1234567" to bEditedHist),
                list = bLocal.userData.list.map {
                    if (it.canonicalStateKey() == "imdb:tt1234567") bEditedSaved else it
                },
            ),
        )
        val outB2 = pair.b.sync(uidA, bEdited)
        assertEquals(0, outB2.pushed)
        assertEquals(2, outB2.conflicts.size)

        val histConflict = outB2.conflicts.first { it.ref == histRef }
        assertEquals(ConflictVersion(true, null), histConflict.winner)
        assertNotNull(histConflict.loser)
        assertFalse(histConflict.loser!!.deleted)
        assertEquals(90_000L, (histConflict.loser!!.payload as CloudPayload.History).entry.pos)
        val savedConflict = outB2.conflicts.first { it.ref == savedRef }
        assertEquals(ConflictVersion(true, null), savedConflict.winner)
        assertEquals("Filme Editado", (savedConflict.loser!!.payload as CloudPayload.Saved).item.name)

        // Remoto não ressuscita.
        val docsAfterB = pair.a.gateway.docsOf(uidA, profileId)
        assertTrue(docsAfterB.getValue(histRef).deleted)
        assertEquals(histTombTs, docsAfterB.getValue(histRef).updatedAt)
        assertTrue(docsAfterB.getValue(savedRef).deleted)
        assertEquals(savedTombTs, docsAfterB.getValue(savedRef).updatedAt)
        assertFalse(outB2.local!!.userData.history.containsKey("imdb:tt1234567"))
        assertFalse(outB2.local!!.userData.list.any { it.id == "tt1234567" })

        // Nova visualização depois do tombstone conhecido (base == tombstone) recria.
        val bRecreatedHist = watch(
            "imdb:tt1234567", "tt1234567", "Filme",
            pos = 30_000L, dur = 100_000L, t = 9_500L, updatedAt = 9_500L, videoId = "novo-vid",
        )
        val bRecreatedSaved = saved("tt1234567", "Filme de Novo")
        val bAfterTomb = outB2.local!!
        val bRecreated = bAfterTomb.copy(
            userData = bAfterTomb.userData.copy(
                history = bAfterTomb.userData.history + ("imdb:tt1234567" to bRecreatedHist),
                list = bAfterTomb.userData.list + bRecreatedSaved,
            ),
        )
        val outB3 = pair.b.sync(uidA, bRecreated)
        assertTrue(outB3.conflicts.isEmpty())
        assertEquals(2, outB3.pushed)
        val docsRecreated = pair.a.gateway.docsOf(uidA, profileId)
        assertFalse(docsRecreated.getValue(histRef).deleted)
        assertEquals(
            30_000L,
            (docsRecreated.getValue(histRef).payload as CloudPayload.History).entry.pos,
        )
        assertFalse(docsRecreated.getValue(savedRef).deleted)
        assertEquals(
            "Filme de Novo",
            (docsRecreated.getValue(savedRef).payload as CloudPayload.Saved).item.name,
        )

        // A sincroniza e recebe a recriação.
        val outA3 = pair.a.sync(uidA, outA2.local!!)
        assertTrue(outA3.conflicts.isEmpty())
        assertEquals(30_000L, outA3.local!!.userData.history.getValue("imdb:tt1234567").pos)
        assertTrue(outA3.local!!.userData.list.any { it.id == "tt1234567" && it.name == "Filme de Novo" })
        assertTrue(CloudCodec.isSameLogicalState(outA3.local!!, outB3.local!!))
    }

    @Test
    fun localDeleteWinsOverConcurrentRemoteEditAndConverges() {
        val pair = syncedPair(concurrentInitial())
        val aLocal = pair.outA.local!!
        val bLocal = pair.outB.local!!

        // B edita o progresso e sincroniza primeiro.
        val bMovie = bLocal.userData.history.getValue("imdb:tt1234567")
        val bEdited = bLocal.copy(
            userData = bLocal.userData.copy(
                history = bLocal.userData.history + (
                    "imdb:tt1234567" to bMovie.copy(pos = 90_000L, t = 8_000L, updatedAt = 8_000L)
                    ),
            ),
        )
        val outB2 = pair.b.sync(uidA, bEdited)
        assertTrue(outB2.conflicts.isEmpty())
        assertEquals(1, outB2.pushed)

        // A exclui localmente e sincroniza sobre base antiga: tombstone local vence a edição remota.
        val aDeleted = aLocal.copy(userData = aLocal.userData.copy(history = emptyMap()))
        val outA2 = pair.a.sync(uidA, aDeleted)
        assertEquals(1, outA2.conflicts.size)
        val conflict = outA2.conflicts.single()
        assertEquals(CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567"), conflict.ref)
        assertEquals(ConflictVersion(true, null), conflict.winner)
        assertEquals(90_000L, (conflict.loser!!.payload as CloudPayload.History).entry.pos)
        assertTrue(
            pair.a.gateway.docsOf(uidA, profileId)
                .getValue(CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567")).deleted,
        )

        // B recebe o tombstone e remove o item.
        val outB3 = pair.b.sync(uidA, outB2.local!!)
        assertTrue(outB3.conflicts.isEmpty())
        assertFalse(outB3.local!!.userData.history.containsKey("imdb:tt1234567"))
        assertTrue(CloudCodec.isSameLogicalState(outA2.local!!, outB3.local!!))
    }

    @Test
    fun remoteProfileTombstoneDetachesWithoutDeletingLocalDataOrMeta() {
        val pair = syncedPair(fullLocal())
        val b = pair.b
        val localBefore = pair.outB.local!!
        val metaBefore = b.meta.load(uidA, profileId)
        assertNotNull(metaBefore)
        val savesBefore = b.meta.saves
        val pushesBefore = b.gateway.pushCalls

        b.gateway.seed(
            uidA, profileId, CloudItemRef(CloudItemKind.PROFILE, profileId),
            updatedAt = 99_000L, deleted = true, payload = null,
        )

        val out = b.sync(uidA, localBefore)
        assertTrue(out.detached)
        assertEquals(localBefore, out.local)
        assertEquals(profileId, out.profileId)
        assertEquals(metaBefore, out.meta)
        assertEquals(0, out.pushed)
        assertEquals(0, out.pulled)
        assertTrue(out.conflicts.isEmpty())
        // Dados locais intactos e NENHUM metadado de exclusão gravado.
        assertTrue(localBefore.userData.history.isNotEmpty())
        assertTrue(localBefore.userData.list.isNotEmpty())
        assertTrue(localBefore.userData.trailers.isNotEmpty())
        assertEquals(metaBefore, b.meta.load(uidA, profileId))
        assertEquals(savesBefore, b.meta.saves)
        assertEquals(0, b.meta.removes)
        assertEquals(pushesBefore, b.gateway.pushCalls)
        assertTrue(b.archive.archived.isEmpty())

        // Dispositivo sem metadados também apenas desvincula, sem criar meta.
        val c = Device(b.gateway, now = fixedNow)
        val cLocal = fullLocal(name = "Outro")
        val outC = c.sync(uidA, cLocal)
        assertTrue(outC.detached)
        assertEquals(cLocal, outC.local)
        assertTrue(cLocal.userData.history.isNotEmpty())
        assertNull(c.meta.load(uidA, profileId))
        assertEquals(0, c.meta.saves)
        assertEquals(0, c.meta.removes)
        assertTrue(c.archive.archived.isEmpty())
    }

    @Test
    fun deleteRemoteProfileWritesTombstonesAndRemovesMeta() {
        val gateway = InMemoryCloudGateway()
        val d = Device(gateway, now = fixedNow)
        val local = fullLocal()
        val out = d.sync(uidA, local)
        val itemsBefore = CloudCodec.localItems(local)
        assertEquals(0, out.conflicts.size)

        val deleted = runBlocking { d.engine.deleteRemoteProfile(uidA, profileId, source = "phone") }
        assertTrue(deleted)
        assertNull(d.meta.load(uidA, profileId))
        assertEquals(1, d.meta.removes)

        val docs = gateway.docsOf(uidA, profileId)
        assertEquals(itemsBefore.keys, docs.keys)
        for (ref in itemsBefore.keys) {
            val rec = docs[ref]
            assertNotNull("doc ausente após exclusão: ${ref.storageKey}", rec)
            assertTrue("deveria ser tombstone: ${ref.storageKey}", rec!!.deleted)
            assertNull(rec.payload)
        }
        assertTrue(d.archive.archived.isEmpty())

        // Idempotente: sem meta, não há novo push nem remoção repetida.
        val pushesBefore = gateway.pushCalls
        val again = runBlocking { d.engine.deleteRemoteProfile(uidA, profileId, source = "phone") }
        assertFalse(again)
        assertEquals(pushesBefore, gateway.pushCalls)
        assertEquals(1, d.meta.removes)
    }

    @Test
    fun deleteRemoteProfileIsRetryableAfterPartialFailure() {
        val gateway = InMemoryCloudGateway()
        val d = Device(gateway, now = fixedNow)
        val local = fullLocal()
        d.sync(uidA, local)
        val metaBefore = d.meta.load(uidA, profileId)
        assertNotNull(metaBefore)
        val target = gateway.writtenTotal + 3
        gateway.failAfterTotalWrites = target

        val failed = runBlocking {
            runCatching { d.engine.deleteRemoteProfile(uidA, profileId, source = "phone") }
        }

        assertTrue(failed.isFailure)
        assertEquals("network", (failed.exceptionOrNull() as CloudException).code)
        assertNotNull(d.meta.load(uidA, profileId))
        assertEquals(0, d.meta.removes)
        assertEquals(target, gateway.writtenTotal)

        // Retomada com rede ok termina a exclusão sem conflitos e remove os metadados.
        val ok = runBlocking { d.engine.deleteRemoteProfile(uidA, profileId, source = "phone") }
        assertTrue(ok)
        assertNull(d.meta.load(uidA, profileId))
        assertEquals(1, d.meta.removes)
        val docs = gateway.docsOf(uidA, profileId)
        for (storageKey in metaBefore!!.items.keys) {
            val ref = CloudItemRef.fromStorageKey(storageKey)
            assertNotNull(ref)
            val rec = docs[ref!!]
            assertNotNull("doc ausente após retomada: $storageKey", rec)
            assertTrue(rec!!.deleted)
            assertNull(rec.payload)
        }
        assertTrue(docs.getValue(CloudItemRef(CloudItemKind.PROFILE, profileId)).deleted)
        assertTrue(d.archive.archived.isEmpty())
    }

    @Test
    fun twoAccountsAreIsolatedAndLocalItemsNeverLeakSecrets() {
        val gateway = InMemoryCloudGateway()
        val sharedMeta = InMemoryMetaStore()
        val engineA = CloudSyncEngine(
            gateway = gateway, metaStore = sharedMeta,
            conflictArchive = InMemoryArchive(), migrationBackup = InMemoryBackup(),
            now = { fixedNow },
        )
        val engineB = CloudSyncEngine(
            gateway = gateway, metaStore = sharedMeta,
            conflictArchive = InMemoryArchive(), migrationBackup = InMemoryBackup(),
            now = { fixedNow },
        )
        val localA = fullLocal("Ana")
        val localB = emptyLocal("Beto")

        val outA = runBlocking { engineA.syncProfile(uidA, localA) }
        assertTrue(outA.conflicts.isEmpty())
        val outB = runBlocking { engineB.syncProfile(uidB, localB) }
        assertTrue(outB.conflicts.isEmpty())

        val metaA = sharedMeta.load(uidA, profileId)
        val metaB = sharedMeta.load(uidB, profileId)
        assertNotNull(metaA)
        assertNotNull(metaB)
        val aNameFp = CloudCodec.fingerprint(
            CloudItemKind.PROFILE, false, CloudPayload.ProfileName("Ana"),
        )
        val bNameFp = CloudCodec.fingerprint(
            CloudItemKind.PROFILE, false, CloudPayload.ProfileName("Beto"),
        )
        assertEquals(aNameFp, metaA!!.syncedName)
        assertEquals(bNameFp, metaB!!.syncedName)
        assertFalse(metaA.syncedName == metaB.syncedName)

        val bLocal = outB.local!!
        assertEquals("Beto", bLocal.name)
        assertTrue(bLocal.userData.history.isEmpty())
        assertTrue(bLocal.userData.list.isEmpty())
        assertTrue(bLocal.userData.ratings.isEmpty())
        assertTrue(bLocal.userData.trailers.isEmpty())
        assertTrue(bLocal.userData.adTitles.isEmpty())
        assertTrue(bLocal.userData.adOffTitles.isEmpty())
        val prefsB = CloudCodec.effectivePrefs(bLocal)
        assertEquals("pt", prefsB["sub"])
        assertEquals("free", prefsB["parental"])
        assertEquals("", prefsB["adtitles"])
        assertEquals("", prefsB["adofftitles"])

        val pullA = runBlocking { gateway.pullProfile(uidA, profileId) }
        val pullB = runBlocking { gateway.pullProfile(uidB, profileId) }
        assertEquals("Ana", CloudCodec.remoteProfileName(pullA))
        assertEquals("Beto", CloudCodec.remoteProfileName(pullB))
        assertTrue(pullA.items.containsKey(CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567")))
        assertFalse(pullB.items.containsKey(CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567")))
        assertFalse(pullB.items.containsKey(CloudItemRef(CloudItemKind.SAVED, "imdb:tt1234567")))
        assertFalse(pullB.items.containsKey(CloudItemRef(CloudItemKind.RATING, "imdb:tt1234567")))
        assertFalse(pullB.items.containsKey(CloudItemRef(CloudItemKind.TRAILER, "imdb:tt3333333")))
        assertTrue(pullB.items.keys.any { it.kind == CloudItemKind.PREFERENCE })
        assertFalse(pullA.items.values.any { it.payload.toString().contains("Beto") })

        // PIN/salt/avatar/foto/histórico de ícones/e-mail/token/buscas nunca saem.
        val remoteAString = pullA.profile.toString() + pullA.items.values.toString()
        val localItemsAString = CloudCodec.localItems(localA).toString()
        for (secret in listOf(
            "hash-super-secreto", "salt-super-secreto", "/data/foto.jpg",
            "ana@example.com", "tok-secreto", "busca-secreta",
        )) {
            assertFalse("segredo vazou para o remoto: $secret", remoteAString.contains(secret))
            assertFalse("segredo vazou nos itens locais: $secret", localItemsAString.contains(secret))
        }
        assertFalse(
            pullA.items.keys.any {
                it.kind == CloudItemKind.PREFERENCE &&
                    it.key in setOf("pin", "salt", "avatar", "photo", "history", "email", "token")
            },
        )

        // Excluir a conta A não toca os dados da conta B.
        runBlocking { gateway.deleteAccountData(uidA) }
        val pullAAfter = runBlocking { gateway.pullProfile(uidA, profileId) }
        assertEquals(RemoteProfileSnapshot.EMPTY, pullAAfter)
        val pullBAfter = runBlocking { gateway.pullProfile(uidB, profileId) }
        assertEquals("Beto", CloudCodec.remoteProfileName(pullBAfter))
        assertTrue(pullBAfter.items.isNotEmpty())
        val outB2 = runBlocking { engineB.syncProfile(uidB, bLocal) }
        assertFalse(outB2.detached)
        assertEquals("Beto", outB2.local!!.name)
    }

    @Test
    fun localJsonHistoryCanonicalizedBeforeSyncUsesStableImdbAndTtlKeys() {
        val raw = """
            {
              "name":"Ana",
              "profileId":"$profileId",
              "ts":10,
              "list":[
                {"id":"addon:serie-ttl","type":"series","name":"Série TTL","poster":null,"background":null,"genres":[],"releaseInfo":"2021","ageRating":"12"}
              ],
              "history":[
                {"key":"tt1234567","id":"tt1234567","type":"movie","name":"Filme","poster":null,"background":null,"genres":[],"season":0,"episode":0,"epTitle":"","pos":10000,"dur":100000,"t":100,"done":false,"updatedAt":100,"videoId":"old"},
                {"key":"imdb:tt1234567","id":"tt1234567","type":"movie","name":"Filme","poster":null,"background":null,"genres":[],"season":0,"episode":0,"epTitle":"","pos":50000,"dur":100000,"t":200,"done":false,"updatedAt":200,"videoId":"new"},
                {"key":"tt7654321|s1|e1","id":"tt7654321","type":"series","name":"Série","poster":null,"background":null,"genres":[],"season":1,"episode":1,"epTitle":"Ep 1","pos":10000,"dur":60000,"t":300,"done":false,"updatedAt":300,"videoId":"v1"},
                {"key":"tt7654321|s1|e2","id":"tt7654321","type":"series","name":"Série","poster":null,"background":null,"genres":[],"season":1,"episode":2,"epTitle":"Ep 2","pos":60000,"dur":60000,"t":400,"done":true,"updatedAt":400,"completedAt":400,"videoId":"v2"},
                {"key":"addon:serie-ttl","id":"addon:serie-ttl","type":"series","name":"Série TTL","poster":null,"background":null,"genres":[],"season":2,"episode":3,"epTitle":"Ep 3","pos":1000,"dur":60000,"t":500,"done":false,"releaseInfo":"2021","updatedAt":500,"videoId":"v3"}
              ],
              "ratings":{"tt1234567":2,"addon:serie-ttl":-1},
              "ratedTitles":[
                {"id":"tt1234567","type":"movie","name":"Filme","poster":null,"background":null,"genres":[],"releaseInfo":null,"ageRating":null},
                {"id":"addon:serie-ttl","type":"series","name":"Série TTL","poster":null,"background":null,"genres":[],"releaseInfo":"2021","ageRating":"12"}
              ],
              "searches":["busca-secreta"]
            }
        """.trimIndent()
        val parsed = UserData.fromJson(JSONObject(raw), "fallback")
        val ttlHistKey = parsed.history.values.first { it.id == "addon:serie-ttl" }.canonicalHistoryKey()
        val expectedHistoryKeys = setOf(
            "imdb:tt1234567",
            "imdb:tt7654321|s1|e1",
            "imdb:tt7654321|s1|e2",
            ttlHistKey,
        )
        assertEquals(expectedHistoryKeys, parsed.history.keys)
        assertTrue(ttlHistKey.startsWith("ttl:"))
        assertTrue(ttlHistKey.endsWith("|s2|e3"))
        assertEquals(50_000L, parsed.history.getValue("imdb:tt1234567").pos)
        assertEquals("new", parsed.history.getValue("imdb:tt1234567").videoId)
        val ttlSavedKey = parsed.list.first { it.id == "addon:serie-ttl" }.canonicalStateKey()
        assertTrue(ttlSavedKey.startsWith("ttl:"))
        assertEquals(setOf("imdb:tt1234567", ttlSavedKey), parsed.ratings.keys)
        assertEquals(2, parsed.ratings["imdb:tt1234567"])
        assertEquals(-1, parsed.ratings[ttlSavedKey])

        val snap = LocalProfileSnapshot(profileId, "Ana", parsed, emptyMap())
        val gateway = InMemoryCloudGateway()
        val a = Device(gateway, now = fixedNow)
        val outA = a.sync(uidA, snap)
        assertTrue(outA.conflicts.isEmpty())
        val docs = gateway.docsOf(uidA, profileId)
        val histRefs = docs.keys.filter { it.kind == CloudItemKind.HISTORY }.map { it.key }.toSet()
        assertEquals(expectedHistoryKeys, histRefs)
        assertTrue(docs.containsKey(CloudItemRef(CloudItemKind.HISTORY, ttlHistKey)))
        assertTrue(docs.containsKey(CloudItemRef(CloudItemKind.SAVED, ttlSavedKey)))
        assertTrue(docs.containsKey(CloudItemRef(CloudItemKind.RATING, ttlSavedKey)))
        assertFalse(docs.keys.any { it.kind == CloudItemKind.HISTORY && it.key == "tt1234567" })
        assertFalse(docs.keys.any { it.key == "addon:serie-ttl" })

        // Outro dispositivo recebe as mesmas chaves canônicas e converge.
        val b = Device(gateway, now = fixedNow)
        val outB = b.sync(uidA, emptyLocal())
        assertTrue(outB.conflicts.isEmpty())
        assertEquals(0, outB.pushed)
        assertEquals(expectedHistoryKeys, outB.local!!.userData.history.keys)
        assertEquals(setOf("imdb:tt1234567", ttlSavedKey), outB.local!!.userData.ratings.keys)
        assertTrue(CloudCodec.isSameLogicalState(outA.local!!, outB.local!!))

        val outA2 = a.sync(uidA, outA.local!!)
        assertEquals(0, outA2.pushed)
        assertTrue(CloudCodec.isSameLogicalState(outA.local!!, outA2.local!!))
    }
}
