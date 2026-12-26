package com.lumen.app.cloud

import com.lumen.app.ProfileIdentity
import com.lumen.app.SavedTitle
import com.lumen.app.UserData
import com.lumen.app.WatchEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudMigrationPlannerTest {

    private val pid = "11111111-1111-4111-8111-111111111111"
    private val uid = "uid-conta-a"

    private fun saved(id: String = "tt1234567", name: String = "Filme"): SavedTitle = SavedTitle(
        id = id, type = "movie", name = name, poster = null, background = null,
        genres = listOf("Drama"), releaseInfo = "2020", ageRating = "14",
    )

    private fun watch(key: String = "imdb:tt1234567", id: String = "tt1234567"): WatchEntry = WatchEntry(
        key = key, id = id, type = "movie", name = "Filme",
        poster = null, background = null, genres = emptyList(), season = 0, episode = 0,
        epTitle = "", pos = 50_000L, dur = 100_000L, t = 1_000L, done = false,
        videoId = "vid", updatedAt = 1_000L, completedAt = null,
    )

    private fun snapshot(
        name: String = "Ana",
        id: String = pid,
        history: Boolean = true,
        list: Boolean = true,
        rating: Boolean = true,
        trailer: Boolean = true,
        pref: String = "pt",
    ): LocalProfileSnapshot {
        val ud = UserData(
            name = name,
            profileId = id,
            history = if (history) linkedMapOf("imdb:tt1234567" to watch()) else emptyMap(),
            list = if (list) listOf(saved()) else emptyList(),
            ratings = if (rating) linkedMapOf("tt1234567" to 2) else emptyMap(),
            trailers = if (trailer) listOf(saved("tt7654321", "Trailer")) else emptyList(),
        ).canonicalized()
        return LocalProfileSnapshot(
            profileId = id,
            name = name,
            userData = ud,
            prefs = mapOf("sub" to pref),
        )
    }

    private fun local(
        snap: LocalProfileSnapshot = snapshot(),
        hasPin: Boolean = false,
        linked: Set<String> = emptySet(),
    ): CloudMigrationLocalProfile = CloudMigrationLocalProfile(
        profileId = snap.profileId,
        snapshot = snap,
        hasPin = hasPin,
        linkedAccounts = linked,
    )

    private fun remoteFrom(snap: LocalProfileSnapshot): RemoteProfileSnapshot {
        val items = LinkedHashMap<CloudItemRef, CloudRecord>()
        var ts = 100L
        for ((ref, payload) in CloudCodec.localItems(snap)) {
            if (ref.kind == CloudItemKind.PROFILE) continue
            items[ref] = CloudRecord(ref, ts++, false, payload)
        }
        val profRef = CloudItemRef(CloudItemKind.PROFILE, snap.profileId)
        val prof = CloudRecord(profRef, ts, false, CloudPayload.ProfileName(snap.name))
        return RemoteProfileSnapshot(prof, items)
    }

    @Test
    fun classifiesNewWhenRemoteIsAbsentOrEmpty() {
        val loc = local()
        assertEquals(
            CloudMigrationClass.NEW,
            CloudMigrationPlanner.classify(uid, loc, RemoteProfileSnapshot.EMPTY),
        )
    }

    @Test
    fun classifiesSameWhenLogicalStateMatchesIgnoringServerTimestamps() {
        val snap = snapshot()
        val remote = remoteFrom(snap)
        // Muda timestamps do servidor sem mudar o conteúdo lógico.
        val touched = RemoteProfileSnapshot(
            profile = remote.profile!!.copy(updatedAt = 9_999_999L),
            items = remote.items.mapValues { (_, r) -> r.copy(updatedAt = r.updatedAt + 10_000L) },
        )
        assertEquals(CloudMigrationClass.SAME, CloudMigrationPlanner.classify(uid, local(snap), touched))
        assertTrue(CloudMigrationPlanner.logicalEquals(snap, touched))
    }

    @Test
    fun classifiesConflictWhenNameHistoryOrPreferenceDiffers() {
        val snap = snapshot()
        val remote = remoteFrom(snap)

        val otherName = remote.copy(
            profile = remote.profile!!.copy(payload = CloudPayload.ProfileName("Bia")),
        )
        assertEquals(CloudMigrationClass.CONFLICT, CloudMigrationPlanner.classify(uid, local(snap), otherName))

        val changedHistory = remote.copy(
            items = remote.items.mapValues { (ref, rec) ->
                if (ref.kind == CloudItemKind.HISTORY) {
                    rec.copy(payload = CloudPayload.History(watch().copy(pos = 90_000L)))
                } else rec
            },
        )
        assertEquals(CloudMigrationClass.CONFLICT, CloudMigrationPlanner.classify(uid, local(snap), changedHistory))

        val changedPref = remote.copy(
            items = remote.items.mapValues { (ref, rec) ->
                if (ref.kind == CloudItemKind.PREFERENCE && ref.key == "sub") {
                    rec.copy(payload = CloudPayload.Preference("en"))
                } else rec
            },
        )
        assertEquals(CloudMigrationClass.CONFLICT, CloudMigrationPlanner.classify(uid, local(snap), changedPref))
        assertFalse(CloudMigrationPlanner.logicalEquals(snap, changedPref))
    }

    @Test
    fun classifiesConflictWhenRemoteHasOrphanItemsOrExtraLiveItem() {
        val snap = snapshot()
        val orphanRef = CloudItemRef(CloudItemKind.HISTORY, "imdb:tt9999999")
        val orphan = RemoteProfileSnapshot(
            profile = null,
            items = mapOf(orphanRef to CloudRecord(orphanRef, 50L, false, CloudPayload.History(watch("imdb:tt9999999", "tt9999999")))),
        )
        assertEquals(CloudMigrationClass.CONFLICT, CloudMigrationPlanner.classify(uid, local(snap), orphan))

        val remote = remoteFrom(snap)
        val extraRef = CloudItemRef(CloudItemKind.SAVED, "extra")
        val extra = remote.copy(
            items = remote.items + (extraRef to CloudRecord(extraRef, 77L, false, CloudPayload.Saved(saved("tt0000001", "Extra")))),
        )
        assertEquals(CloudMigrationClass.CONFLICT, CloudMigrationPlanner.classify(uid, local(snap), extra))
    }

    @Test
    fun classifiesRemoteDeletedAndLinkedOtherAccount() {
        val snap = snapshot()
        val remote = remoteFrom(snap)
        val tombstone = remote.copy(
            profile = remote.profile!!.copy(deleted = true, payload = null),
        )
        assertEquals(CloudMigrationClass.REMOTE_DELETED, CloudMigrationPlanner.classify(uid, local(snap), tombstone))

        // Tombstone de item para ref vivo local também é divergência.
        val itemTomb = remote.copy(
            items = remote.items.mapValues { (ref, rec) ->
                if (ref.kind == CloudItemKind.HISTORY) rec.copy(deleted = true, payload = null) else rec
            },
        )
        assertEquals(CloudMigrationClass.CONFLICT, CloudMigrationPlanner.classify(uid, local(snap), itemTomb))

        // Tombstone de item que não existe localmente é consistente.
        val deadRef = CloudItemRef(CloudItemKind.SAVED, "sumiu")
        val harmlessTomb = remote.copy(
            items = remote.items + (deadRef to CloudRecord(deadRef, 88L, true, null)),
        )
        assertEquals(CloudMigrationClass.SAME, CloudMigrationPlanner.classify(uid, local(snap), harmlessTomb))

        assertEquals(
            CloudMigrationClass.LINKED_OTHER_ACCOUNT,
            CloudMigrationPlanner.classify(uid, local(snap, linked = setOf("uid-outra")), remote),
        )
    }

    @Test
    fun invalidRemoteProfileNameOrPayloadIsConflict() {
        val snap = snapshot()
        val remote = remoteFrom(snap)
        val noName = remote.copy(profile = remote.profile!!.copy(payload = null))
        assertEquals(CloudMigrationClass.CONFLICT, CloudMigrationPlanner.classify(uid, local(snap), noName))
        val blank = remote.copy(profile = remote.profile!!.copy(payload = CloudPayload.ProfileName("   ")))
        assertEquals(CloudMigrationClass.CONFLICT, CloudMigrationPlanner.classify(uid, local(snap), blank))
        val tooLong = remote.copy(profile = remote.profile!!.copy(payload = CloudPayload.ProfileName("x".repeat(21))))
        assertEquals(CloudMigrationClass.CONFLICT, CloudMigrationPlanner.classify(uid, local(snap), tooLong))
    }

    @Test
    fun summaryCountsOnlyUserContentAndErrorCodesAreSanitized() {
        val snap = snapshot()
        assertEquals(CloudMigrationSummary(1, 1, 1, 1), CloudMigrationPlanner.summary(snap))
        assertEquals(
            CloudMigrationSummary(0, 0, 0, 0),
            CloudMigrationPlanner.summary(snapshot(history = false, list = false, rating = false, trailer = false)),
        )
        assertEquals("offline", CloudMigrationPlanner.sanitizeError("offline"))
        assertNull(CloudMigrationPlanner.sanitizeError("exception: token=abc"))
        assertNull(CloudMigrationPlanner.sanitizeError(null))
        assertTrue(ProfileIdentity.isValidId(pid))
    }
}
