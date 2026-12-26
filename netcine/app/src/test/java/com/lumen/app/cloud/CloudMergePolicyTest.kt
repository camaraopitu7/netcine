package com.lumen.app.cloud

import com.lumen.app.SavedTitle
import com.lumen.app.WatchEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Política pura e determinística de merge (Fase 4): comparação simétrica de conteúdo
 * e resolução de conflitos/tombstones sem relógio local.
 */
class CloudMergePolicyTest {

    private val profileId = "11111111-1111-4111-8111-111111111111"

    private fun saved(id: String = "tt1234567", name: String = "Filme"): SavedTitle = SavedTitle(
        id = id, type = "movie", name = name, poster = null, background = null,
        genres = listOf("Drama"), releaseInfo = "2020", ageRating = "14",
    )

    private fun history(
        pos: Long,
        dur: Long,
        done: Boolean = false,
        t: Long = 1_000L,
        videoId: String = "v",
        name: String = "Filme",
    ): CloudPayload = CloudPayload.History(
        WatchEntry(
            key = "imdb:tt1234567", id = "tt1234567", type = "movie", name = name,
            poster = null, background = null, genres = emptyList(), season = 0, episode = 0,
            epTitle = "", pos = pos, dur = dur, t = t, done = done,
            videoId = videoId, updatedAt = t, completedAt = if (done) t else null,
        ),
    )

    private fun rating(value: Int, name: String = "Filme"): CloudPayload =
        CloudPayload.Rating(value, saved(name = name))

    private fun pref(value: String): CloudPayload = CloudPayload.Preference(value)

    private fun change(
        kind: CloudItemKind,
        key: String,
        baseVersion: Long,
        deleted: Boolean = false,
        payload: CloudPayload? = null,
    ): CloudLocalChange = CloudLocalChange(CloudItemRef(kind, key), baseVersion, deleted, payload)

    private fun remoteRecord(
        kind: CloudItemKind,
        key: String,
        updatedAt: Long,
        deleted: Boolean = false,
        payload: CloudPayload? = null,
    ): CloudRecord = CloudRecord(CloudItemRef(kind, key), updatedAt, deleted, payload)

    private fun assertSymmetric(kind: CloudItemKind, a: CloudPayload, b: CloudPayload, key: String = "") {
        val ab = CloudMergePolicy.compareLive(kind, a, b, key = key)
        val ba = CloudMergePolicy.compareLive(kind, b, a, key = key)
        assertEquals("compareLive($kind) deve ser antissimétrico", -ab, ba)
        // Determinístico: mesma chamada, mesmo resultado.
        assertEquals(ab, CloudMergePolicy.compareLive(kind, a, b, key = key))
    }

    @Test
    fun compareHistoryDoneWinsEvenWithLessProgressAndIsSymmetric() {
        val doneLittle = history(pos = 1_000L, dur = 100_000L, done = true, videoId = "done")
        val liveFar = history(pos = 90_000L, dur = 100_000L, done = false, videoId = "live")
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.HISTORY, doneLittle, liveFar) > 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.HISTORY, liveFar, doneLittle) < 0)
        assertSymmetric(CloudItemKind.HISTORY, doneLittle, liveFar)
    }

    @Test
    fun compareHistoryUsesExactFractionAndSymmetricCrossMultiplication() {
        // 1/3 < 2/5 (0,333 < 0,4) sem ponto flutuante.
        val a = history(pos = 1_000L, dur = 3_000L, videoId = "a")
        val b = history(pos = 2_000L, dur = 5_000L, videoId = "b")
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.HISTORY, a, b) < 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.HISTORY, b, a) > 0)
        assertSymmetric(CloudItemKind.HISTORY, a, b)

        // 2/4 == 1/2: empate de fração cai no fingerprint canônico.
        val x = history(pos = 2_000L, dur = 4_000L, videoId = "x")
        val y = history(pos = 1_000L, dur = 2_000L, videoId = "y")
        val fx = CloudCodec.fingerprint(CloudItemKind.HISTORY, false, x)
        val fy = CloudCodec.fingerprint(CloudItemKind.HISTORY, false, y)
        assertEquals(Integer.signum(fx.compareTo(fy)), Integer.signum(CloudMergePolicy.compareLive(CloudItemKind.HISTORY, x, y)))
        assertSymmetric(CloudItemKind.HISTORY, x, y)

        // Valores grandes não estouram Long no produto cruzado.
        val huge1 = history(pos = 3_000_000_000_000L, dur = 9_000_000_000_000L, videoId = "h1")
        val huge2 = history(pos = 2_000_000_000_000L, dur = 5_000_000_000_000L, videoId = "h2")
        // 1/3 < 2/5.
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.HISTORY, huge1, huge2) < 0)
        assertSymmetric(CloudItemKind.HISTORY, huge1, huge2)

        // Duração zero é tratada como denominador 1, sem divisão por zero.
        val noDur = history(pos = 10L, dur = 0L, videoId = "nd")
        val withDur = history(pos = 9L, dur = 1_000L, videoId = "wd")
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.HISTORY, noDur, withDur) > 0)
        assertSymmetric(CloudItemKind.HISTORY, noDur, withDur)
    }

    @Test
    fun compareHistoryEqualPayloadIsZero() {
        val a = history(pos = 1_000L, dur = 2_000L, videoId = "same", t = 500L)
        val b = history(pos = 1_000L, dur = 2_000L, videoId = "same", t = 500L)
        assertEquals(0, CloudMergePolicy.compareLive(CloudItemKind.HISTORY, a, b))
        assertSymmetric(CloudItemKind.HISTORY, a, b)
    }

    @Test
    fun compareRatingOrdersTwoGreaterThanOneGreaterThanNegativeOne() {
        val two = rating(2)
        val one = rating(1)
        val neg = rating(-1)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.RATING, two, one) > 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.RATING, one, two) < 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.RATING, one, neg) > 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.RATING, neg, one) < 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.RATING, two, neg) > 0)
        assertSymmetric(CloudItemKind.RATING, two, one)
        assertSymmetric(CloudItemKind.RATING, one, neg)
        assertSymmetric(CloudItemKind.RATING, two, neg)
        // Mesmo valor: decidido por fingerprint (título diferente muda).
        val twoOther = rating(2, name = "Outro")
        val cmp = CloudMergePolicy.compareLive(CloudItemKind.RATING, two, twoOther)
        val f1 = CloudCodec.fingerprint(CloudItemKind.RATING, false, two)
        val f2 = CloudCodec.fingerprint(CloudItemKind.RATING, false, twoOther)
        assertEquals(Integer.signum(f1.compareTo(f2)), Integer.signum(cmp))
        assertSymmetric(CloudItemKind.RATING, two, twoOther)
        assertEquals(0, CloudMergePolicy.compareLive(CloudItemKind.RATING, two, rating(2)))
    }

    @Test
    fun compareParentalPrefersMostRestrictiveAndUnknownIsFailClosed() {
        val order = listOf("free", "10", "12", "14", "16", "18")
        for (i in order.indices) {
            for (j in order.indices) {
                val a = pref(order[i])
                val b = pref(order[j])
                val ab = CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, a, b, key = "parental")
                val ba = CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, b, a, key = "parental")
                assertEquals("rank ${order[i]} vs ${order[j]}", Integer.signum(i.compareTo(j)), Integer.signum(ab))
                assertEquals(-Integer.signum(ab), Integer.signum(ba))
            }
            assertTrue(CloudMergePolicy.parentalRank(order[i]) >= 0)
        }
        assertEquals(0, CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("18"), pref("18"), key = "parental"))
        assertEquals(0, Integer.signum(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("18"), pref("18"), key = "parental")))
        // Desconhecido conta como mais restritivo (fail-closed) que 18.
        assertEquals(19, CloudMergePolicy.parentalRank("desconhecido"))
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("bogus"), pref("18"), key = "parental") > 0)
        // Só a chave "parental" usa a ordem; outra preferência usa fingerprint.
        val free = pref("free")
        val eighteen = pref("18")
        val f1 = CloudCodec.fingerprint(CloudItemKind.PREFERENCE, false, free)
        val f2 = CloudCodec.fingerprint(CloudItemKind.PREFERENCE, false, eighteen)
        val cmp = CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, free, eighteen, key = "sub")
        assertEquals(Integer.signum(f1.compareTo(f2)), Integer.signum(cmp))
        assertSymmetric(CloudItemKind.PREFERENCE, free, eighteen, key = "sub")
    }

    @Test
    fun comparePreferenceCustomValueBeatsAppDefaultSymmetrically() {
        // "pt" é o padrão de "sub"; "en" é personalizado e deve vencer nos dois lados.
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("en"), pref("pt"), key = "sub") > 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("pt"), pref("en"), key = "sub") < 0)
        assertSymmetric(CloudItemKind.PREFERENCE, pref("en"), pref("pt"), key = "sub")
        // Booleanos e listas grandes: valor não padrão vence o padrão.
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("false"), pref("true"), key = "autonext") > 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("true"), pref("false"), key = "autonext") < 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref("imdb:tt1"), pref(""), key = "adtitles") > 0)
        assertTrue(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, pref(""), pref("imdb:tt1"), key = "adtitles") < 0)
        assertSymmetric(CloudItemKind.PREFERENCE, pref("imdb:tt1"), pref(""), key = "adtitles")
        // Dois valores personalizados continuam decididos pelo fingerprint canônico.
        val en = pref("en")
        val es = pref("es")
        val fEn = CloudCodec.fingerprint(CloudItemKind.PREFERENCE, false, en)
        val fEs = CloudCodec.fingerprint(CloudItemKind.PREFERENCE, false, es)
        assertEquals(
            Integer.signum(fEn.compareTo(fEs)),
            Integer.signum(CloudMergePolicy.compareLive(CloudItemKind.PREFERENCE, en, es, key = "sub")),
        )
    }

    @Test
    fun compareOtherKindsUsesLexicographicFingerprint() {
        val s1 = CloudPayload.Saved(saved(name = "Alfa"))
        val s2 = CloudPayload.Saved(saved(name = "Beta"))
        for (kind in listOf(CloudItemKind.SAVED, CloudItemKind.TRAILER)) {
            val p1 = if (kind == CloudItemKind.SAVED) s1 as CloudPayload.Saved else CloudPayload.Trailer(saved(name = "Alfa"))
            val p2 = if (kind == CloudItemKind.SAVED) s2 as CloudPayload.Saved else CloudPayload.Trailer(saved(name = "Beta"))
            val f1 = CloudCodec.fingerprint(kind, false, p1)
            val f2 = CloudCodec.fingerprint(kind, false, p2)
            val cmp = CloudMergePolicy.compareLive(kind, p1, p2)
            assertEquals(Integer.signum(f1.compareTo(f2)), Integer.signum(cmp))
            assertSymmetric(kind, p1, p2)
        }
        val name1 = CloudPayload.ProfileName("Ana")
        val name2 = CloudPayload.ProfileName("Bia")
        val fn1 = CloudCodec.fingerprint(CloudItemKind.PROFILE, false, name1)
        val fn2 = CloudCodec.fingerprint(CloudItemKind.PROFILE, false, name2)
        assertEquals(
            Integer.signum(fn1.compareTo(fn2)),
            Integer.signum(CloudMergePolicy.compareLive(CloudItemKind.PROFILE, name1, name2)),
        )
        assertSymmetric(CloudItemKind.PROFILE, name1, name2)
    }

    @Test
    fun resolveWithoutRemoteWritesLocalOrTombstone() {
        val liveChange = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 0L, payload = CloudPayload.Saved(saved("tt1")))
        val r1 = CloudMergePolicy.resolve(profileId, "device", liveChange, remote = null)
        assertEquals(CloudConflictDecision.WriteLocal(false, liveChange.payload), r1.decision)
        assertNull(r1.conflict)

        val deleteChange = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 0L, deleted = true, payload = null)
        val r2 = CloudMergePolicy.resolve(profileId, "device", deleteChange, remote = null)
        assertEquals(CloudConflictDecision.WriteLocal(true, null), r2.decision)
        assertNull(r2.conflict)

        val liveWithoutPayload = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 0L, payload = null)
        val r3 = CloudMergePolicy.resolve(profileId, "device", liveWithoutPayload, remote = null)
        assertEquals(CloudConflictDecision.KeepRemote, r3.decision)
        assertNull(r3.conflict)
    }

    @Test
    fun resolveUnchangedRemoteLetsLocalWinIncludingRecreateAndDelete() {
        val remoteLive = remoteRecord(CloudItemKind.SAVED, "imdb:tt1", updatedAt = 500L, payload = CloudPayload.Saved(saved("tt1", "Antigo")))
        val localLive = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 500L, payload = CloudPayload.Saved(saved("tt1", "Novo")))
        val rLive = CloudMergePolicy.resolve(profileId, "device", localLive, remoteLive)
        assertEquals(CloudConflictDecision.WriteLocal(false, localLive.payload), rLive.decision)
        assertNull(rLive.conflict)

        // Exclusão local após base atual grava tombstone sem conflito.
        val localDelete = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 500L, deleted = true, payload = null)
        val rDel = CloudMergePolicy.resolve(profileId, "device", localDelete, remoteLive)
        assertEquals(CloudConflictDecision.WriteLocal(true, null), rDel.decision)
        assertNull(rDel.conflict)

        // Recriar live após tombstone já conhecido (base == updatedAt do tombstone).
        val remoteTomb = remoteRecord(CloudItemKind.SAVED, "imdb:tt1", updatedAt = 700L, deleted = true, payload = null)
        val recreate = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 700L, payload = CloudPayload.Saved(saved("tt1", "Renascido")))
        val rRecreate = CloudMergePolicy.resolve(profileId, "device", recreate, remoteTomb)
        assertEquals(CloudConflictDecision.WriteLocal(false, recreate.payload), rRecreate.decision)
        assertNull(rRecreate.conflict)

        // Ambos tombstone já na mesma versão: mantém remoto sem conflito.
        val deleteAgain = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 700L, deleted = true, payload = null)
        val rBoth = CloudMergePolicy.resolve(profileId, "device", deleteAgain, remoteTomb)
        assertEquals(CloudConflictDecision.KeepRemote, rBoth.decision)
        assertNull(rBoth.conflict)
    }

    @Test
    fun resolveConcurrentLiveVersionsPicksPolicyWinnerAndArchivesLoser() {
        val remoteHist = remoteRecord(CloudItemKind.HISTORY, "imdb:tt1234567", updatedAt = 900L, payload = history(10_000L, 100_000L, videoId = "remote"))
        val localHist = change(CloudItemKind.HISTORY, "imdb:tt1234567", baseVersion = 500L, payload = history(80_000L, 100_000L, videoId = "local"))
        val rHist = CloudMergePolicy.resolve(profileId, "phone", localHist, remoteHist)
        assertEquals(CloudConflictDecision.WriteLocal(false, localHist.payload), rHist.decision)
        val cHist = rHist.conflict
        assertNotNull(cHist)
        assertEquals(profileId, cHist!!.profileId)
        assertEquals("phone", cHist.source)
        assertEquals(localHist.ref, cHist.ref)
        assertEquals(ConflictVersion(false, localHist.payload), cHist.winner)
        assertEquals(ConflictVersion(false, remoteHist.payload), cHist.loser)

        // Invertendo os lados, o vencedor (mesmo conteúdo) é o mesmo e o perdedor muda de lado.
        val localLoses = change(CloudItemKind.HISTORY, "imdb:tt1234567", baseVersion = 500L, payload = history(10_000L, 100_000L, videoId = "remote"))
        val remoteWins = remoteRecord(CloudItemKind.HISTORY, "imdb:tt1234567", updatedAt = 900L, payload = history(80_000L, 100_000L, videoId = "local"))
        val rLose = CloudMergePolicy.resolve(profileId, "tv", localLoses, remoteWins)
        assertEquals(CloudConflictDecision.KeepRemote, rLose.decision)
        assertNotNull(rLose.conflict)
        assertEquals(ConflictVersion(false, remoteWins.payload), rLose.conflict!!.winner)
        assertEquals(ConflictVersion(false, localLoses.payload), rLose.conflict!!.loser)
    }

    @Test
    fun resolveConcurrentEqualFingerprintKeepRemoteWithoutConflict() {
        val payload = CloudPayload.Saved(saved("tt1", "Igual"))
        val remote = remoteRecord(CloudItemKind.SAVED, "imdb:tt1", updatedAt = 900L, payload = payload)
        val local = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 500L, payload = CloudPayload.Saved(saved("tt1", "Igual")))
        val r = CloudMergePolicy.resolve(profileId, "device", local, remote)
        assertEquals(CloudConflictDecision.KeepRemote, r.decision)
        assertNull(r.conflict)
    }

    @Test
    fun resolveConcurrentParentalAndRatingUseTheirPolicies() {
        val remoteParental = remoteRecord(CloudItemKind.PREFERENCE, "parental", updatedAt = 900L, payload = pref("14"))
        val localFree = change(CloudItemKind.PREFERENCE, "parental", baseVersion = 500L, payload = pref("free"))
        val rLose = CloudMergePolicy.resolve(profileId, "device", localFree, remoteParental)
        assertEquals(CloudConflictDecision.KeepRemote, rLose.decision)
        assertEquals(ConflictVersion(false, remoteParental.payload), rLose.conflict!!.winner)
        assertEquals(ConflictVersion(false, localFree.payload), rLose.conflict!!.loser)

        val local18 = change(CloudItemKind.PREFERENCE, "parental", baseVersion = 500L, payload = pref("18"))
        val rWin = CloudMergePolicy.resolve(profileId, "device", local18, remoteParental)
        assertEquals(CloudConflictDecision.WriteLocal(false, local18.payload), rWin.decision)
        assertEquals(ConflictVersion(false, local18.payload), rWin.conflict!!.winner)
        assertEquals(ConflictVersion(false, remoteParental.payload), rWin.conflict!!.loser)

        val remoteRating = remoteRecord(CloudItemKind.RATING, "imdb:tt1", updatedAt = 900L, payload = rating(1))
        val localRating2 = change(CloudItemKind.RATING, "imdb:tt1", baseVersion = 500L, payload = rating(2))
        val rRating = CloudMergePolicy.resolve(profileId, "device", localRating2, remoteRating)
        assertEquals(CloudConflictDecision.WriteLocal(false, localRating2.payload), rRating.decision)
        assertEquals(ConflictVersion(false, localRating2.payload), rRating.conflict!!.winner)
        assertEquals(ConflictVersion(false, remoteRating.payload), rRating.conflict!!.loser)
    }

    @Test
    fun resolveRemoteTombstoneWinsOverLateLocalEditAndArchivesConflict() {
        val remoteTomb = remoteRecord(CloudItemKind.HISTORY, "imdb:tt1234567", updatedAt = 900L, deleted = true, payload = null)
        val localEdit = change(
            CloudItemKind.HISTORY, "imdb:tt1234567", baseVersion = 500L,
            payload = history(50_000L, 100_000L, videoId = "local"),
        )
        val r = CloudMergePolicy.resolve(profileId, "phone", localEdit, remoteTomb)
        assertEquals(CloudConflictDecision.KeepRemote, r.decision)
        assertNotNull(r.conflict)
        assertEquals(ConflictVersion(true, null), r.conflict!!.winner)
        assertEquals(ConflictVersion(false, localEdit.payload), r.conflict!!.loser)

        // Exclusão local concorrente com exclusão remota: sem conflito.
        val localDelete = change(CloudItemKind.HISTORY, "imdb:tt1234567", baseVersion = 500L, deleted = true, payload = null)
        val rBoth = CloudMergePolicy.resolve(profileId, "phone", localDelete, remoteTomb)
        assertEquals(CloudConflictDecision.KeepRemote, rBoth.decision)
        assertNull(rBoth.conflict)
    }

    @Test
    fun resolveLocalDeleteWinsOverConcurrentRemoteEdit() {
        val remoteLive = remoteRecord(
            CloudItemKind.SAVED, "imdb:tt1", updatedAt = 900L,
            payload = CloudPayload.Saved(saved("tt1", "Editado remoto")),
        )
        val localDelete = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 500L, deleted = true, payload = null)
        val r = CloudMergePolicy.resolve(profileId, "phone", localDelete, remoteLive)
        assertEquals(CloudConflictDecision.WriteLocal(true, null), r.decision)
        assertNotNull(r.conflict)
        assertEquals(ConflictVersion(true, null), r.conflict!!.winner)
        assertEquals(ConflictVersion(false, remoteLive.payload), r.conflict!!.loser)

        // Simetria com o outro dispositivo: o remoto (agora tombstone) vence a edição live local.
        val otherLocalEdit = change(
            CloudItemKind.SAVED, "imdb:tt1", baseVersion = 500L,
            payload = CloudPayload.Saved(saved("tt1", "Editado remoto")),
        )
        val otherRemoteTomb = remoteRecord(CloudItemKind.SAVED, "imdb:tt1", updatedAt = 1_000L, deleted = true, payload = null)
        val other = CloudMergePolicy.resolve(profileId, "tv", otherLocalEdit, otherRemoteTomb)
        assertEquals(CloudConflictDecision.KeepRemote, other.decision)
        assertEquals(ConflictVersion(true, null), other.conflict!!.winner)
        assertEquals(ConflictVersion(false, otherLocalEdit.payload), other.conflict!!.loser)
    }

    @Test
    fun resolveHandlesMissingPayloadGracefully() {
        val remote = remoteRecord(CloudItemKind.SAVED, "imdb:tt1", updatedAt = 900L, payload = CloudPayload.Saved(saved("tt1")))
        val localNoPayload = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 500L, payload = null)
        val r1 = CloudMergePolicy.resolve(profileId, "device", localNoPayload, remote)
        assertEquals(CloudConflictDecision.KeepRemote, r1.decision)
        assertNotNull(r1.conflict)
        assertEquals(ConflictVersion(false, remote.payload), r1.conflict!!.winner)
        assertEquals(ConflictVersion(false, null), r1.conflict!!.loser)

        val remoteNoPayload = remoteRecord(CloudItemKind.SAVED, "imdb:tt1", updatedAt = 900L, deleted = false, payload = null)
        val local = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 500L, payload = CloudPayload.Saved(saved("tt1")))
        val r2 = CloudMergePolicy.resolve(profileId, "device", local, remoteNoPayload)
        assertEquals(CloudConflictDecision.WriteLocal(false, local.payload), r2.decision)
        assertNotNull(r2.conflict)
        assertEquals(ConflictVersion(false, local.payload), r2.conflict!!.winner)
        assertEquals(ConflictVersion(false, null), r2.conflict!!.loser)
    }

    @Test
    fun conflictKeyIsStableAcrossSidesAndChangesWithContent() {
        val payloadA = CloudPayload.Saved(saved("tt1", "A"))
        val payloadB = CloudPayload.Saved(saved("tt1", "B"))
        val remoteA = remoteRecord(CloudItemKind.SAVED, "imdb:tt1", updatedAt = 900L, payload = payloadA)
        val localB = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 500L, payload = payloadB)
        val r1 = CloudMergePolicy.resolve(profileId, "phone", localB, remoteA)
        assertNotNull(r1.conflict)
        val key1 = CloudMergePolicy.conflictKey(r1.conflict!!)

        // Reconstrução equivalente (mesmo winner/loser lógicos) gera a mesma chave.
        val copy = r1.conflict!!.copy(source = "outro", profileId = "outro-perfil")
        assertEquals(key1, CloudMergePolicy.conflictKey(copy))

        // Lado oposto resolvendo o mesmo par converge para a mesma chave winner/loser.
        val localA = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 400L, payload = payloadA)
        val remoteB = remoteRecord(CloudItemKind.SAVED, "imdb:tt1", updatedAt = 950L, payload = payloadB)
        val r2 = CloudMergePolicy.resolve("outro-perfil", "tv", localA, remoteB)
        assertNotNull(r2.conflict)
        val key2 = CloudMergePolicy.conflictKey(r2.conflict!!)
        val expectedWinnerFp = maxOf(
            CloudCodec.fingerprint(CloudItemKind.SAVED, false, payloadA),
            CloudCodec.fingerprint(CloudItemKind.SAVED, false, payloadB),
        )
        val expectedLoserFp = minOf(
            CloudCodec.fingerprint(CloudItemKind.SAVED, false, payloadA),
            CloudCodec.fingerprint(CloudItemKind.SAVED, false, payloadB),
        )
        assertEquals("SAVED|imdb:tt1#$expectedWinnerFp#$expectedLoserFp", key1)
        assertEquals(key1, key2)
        assertTrue(key2.startsWith("SAVED|imdb:tt1#"))

        // Conteúdo diferente muda a chave.
        val localC = change(CloudItemKind.SAVED, "imdb:tt1", baseVersion = 500L, payload = CloudPayload.Saved(saved("tt1", "C")))
        val r3 = CloudMergePolicy.resolve(profileId, "phone", localC, remoteA)
        assertNotNull(r3.conflict)
        assertFalse(key1 == CloudMergePolicy.conflictKey(r3.conflict!!))

        // Tombstone no winner usa "TOMBSTONE".
        val tomb = remoteRecord(CloudItemKind.SAVED, "imdb:tt1", updatedAt = 1_000L, deleted = true, payload = null)
        val r4 = CloudMergePolicy.resolve(profileId, "phone", localB, tomb)
        assertNotNull(r4.conflict)
        assertTrue(CloudMergePolicy.conflictKey(r4.conflict!!).contains("#TOMBSTONE#"))
    }
}
