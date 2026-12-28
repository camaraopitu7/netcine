package com.lumen.app.cloud

import com.lumen.app.SavedTitle
import com.lumen.app.UserData
import com.lumen.app.WatchEntry
import com.lumen.app.canonicalHistoryKey
import com.lumen.app.canonicalStateKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contratos puros de schema/codec da nuvem (Fase 4): allowlist de preferências,
 * normalização, fingerprint, encode/decode e aplicação de snapshots remotos.
 */
class CloudSchemaCodecTest {

    private val profileId = "11111111-1111-4111-8111-111111111111"

    private fun watch(
        key: String,
        id: String,
        type: String = "movie",
        name: String = "Título",
        season: Int = 0,
        episode: Int = 0,
        epTitle: String = "",
        pos: Long = 10_000L,
        dur: Long = 100_000L,
        t: Long = 1_000L,
        done: Boolean = false,
        videoId: String = "",
        updatedAt: Long = 2_000L,
        completedAt: Long? = null,
        genres: List<String> = listOf("Drama", "Ação"),
    ): WatchEntry = WatchEntry(
        key = key,
        id = id,
        type = type,
        name = name,
        poster = "https://img.example/p.jpg",
        background = "https://img.example/b.jpg",
        genres = genres,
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

    private fun saved(
        id: String,
        name: String = "Título",
        type: String = "movie",
        genres: List<String> = listOf("Ação", "Drama"),
        releaseInfo: String? = "2020",
    ): SavedTitle = SavedTitle(
        id = id,
        type = type,
        name = name,
        poster = "https://img.example/p.jpg",
        background = "https://img.example/b.jpg",
        genres = genres,
        releaseInfo = releaseInfo,
        ageRating = "14",
    )

    private fun baseSnapshot(): LocalProfileSnapshot {
        val movie = watch(key = "imdb:tt1234567", id = "tt1234567", name = "Filme", videoId = "vid-movie")
        val ep1 = watch(
            key = "imdb:tt7654321|s1|e1", id = "tt7654321", type = "series", name = "Série",
            season = 1, episode = 1, epTitle = "Ep 1", pos = 10_000L, dur = 60_000L,
            t = 3_000L, updatedAt = 3_000L, videoId = "vid-s1e1",
        )
        val ep2 = watch(
            key = "imdb:tt7654321|s1|e2", id = "tt7654321", type = "series", name = "Série",
            season = 1, episode = 2, epTitle = "Ep 2", pos = 60_000L, dur = 60_000L,
            t = 4_000L, done = true, updatedAt = 4_000L, completedAt = 3_900L, videoId = "vid-s1e2",
        )
        val userData = UserData(
            name = "Ana",
            profileId = profileId,
            list = listOf(saved("tt1234567", "Filme")),
            history = linkedMapOf(movie.key to movie, ep1.key to ep1, ep2.key to ep2),
            searches = listOf("busca-secreta"),
            adTitles = linkedSetOf("imdb:tt1234567", "imdb:tt7654321"),
            adOffTitles = linkedSetOf("imdb:tt1111111"),
            ratings = linkedMapOf("imdb:tt1234567" to 2, "imdb:tt2222222" to -1),
            trailers = listOf(saved("tt3333333", "Trailer")),
            ratedTitles = listOf(saved("tt1234567", "Filme"), saved("tt2222222", "Outro")),
        ).canonicalized()
        return LocalProfileSnapshot(
            profileId = profileId,
            name = "Ana",
            userData = userData,
            prefs = linkedMapOf(
                "autonext" to "false",
                "sub" to "en",
                "parental" to "14",
                "pin" to "hash-super-secreto",
                "salt" to "salt-super-secreto",
                "avatar" to "p1",
                "photo" to "/data/foto.jpg",
                "history" to "[{\"spec\":\"p1\"}]",
                "email" to "ana@example.com",
                "token" to "tok-secreto",
            ),
        )
    }

    private fun itemValue(items: Map<CloudItemRef, CloudPayload>, kind: CloudItemKind, key: String): String? =
        when (val p = items[CloudItemRef(kind, key)]) {
            is CloudPayload.Preference -> p.value
            is CloudPayload.ProfileName -> p.name
            else -> null
        }

    @Test
    fun docIdForIsDeterministicSha256AndSafeDocumentId() {
        assertEquals(
            "2d711642b726b04401627ca9fbac32f5c8530fb1903cc4db02258717921a4881",
            CloudSchema.sha256Hex("x"),
        )
        assertEquals(CloudSchema.sha256Hex("x"), CloudSchema.docIdFor("x"))
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            CloudSchema.sha256Hex(""),
        )
        val key = "imdb:tt1234567|s1|e2"
        val a = CloudSchema.docIdFor(key)
        val b = CloudSchema.docIdFor(key)
        assertEquals(a, b)
        assertEquals(64, a.length)
        assertTrue(a.all { it in "0123456789abcdef" })
        assertFalse(a.contains('/'))
        assertFalse(a.contains('.'))
        assertFalse(a.contains(".."))
        assertNotEquals(a, CloudSchema.docIdFor("imdb:tt1234567|s1|e3"))
        // UTF-8 é usado no hash (acento não pode depender de charset da plataforma).
        assertEquals(CloudSchema.sha256Hex("Ação"), CloudSchema.docIdFor("Ação"))
    }

    @Test
    fun preferenceAllowlistIsExactlyExpectedAndExcludesSecrets() {
        val expected = setOf(
            "autonext", "autopreview", "audio", "sub", "subsize", "substyle",
            "gameid", "parental", "displang", "adtitles", "adofftitles",
        )
        assertEquals(expected, CloudSchema.PREFERENCE_KEYS)
        assertEquals(expected, CloudSchema.PREFERENCE_KEYS.toSet())
        assertEquals(11, CloudSchema.PREFERENCE_KEYS.size)
        assertEquals(setOf("adtitles", "adofftitles"), CloudSchema.LARGE_PREFERENCE_KEYS)
        for (bad in listOf(
            "pin", "salt", "avatar", "photo", "history", "email", "token",
            "pin_fails", "pin_until", "searches", "downloads",
        )) {
            assertFalse(bad, CloudSchema.isPreferenceKey(bad))
            assertFalse(bad in CloudSchema.PREFERENCE_KEYS)
        }
        for (good in expected) assertTrue(good, CloudSchema.isPreferenceKey(good))
    }

    @Test
    fun defaultPreferenceAndLimitsMatchContract() {
        assertEquals("true", CloudSchema.defaultPreference("autonext"))
        assertEquals("true", CloudSchema.defaultPreference("autopreview"))
        assertEquals("pt", CloudSchema.defaultPreference("audio"))
        assertEquals("pt", CloudSchema.defaultPreference("sub"))
        assertEquals("medium", CloudSchema.defaultPreference("subsize"))
        assertEquals("default", CloudSchema.defaultPreference("substyle"))
        assertEquals("", CloudSchema.defaultPreference("gameid"))
        assertEquals("free", CloudSchema.defaultPreference("parental"))
        assertEquals("pt", CloudSchema.defaultPreference("displang"))
        assertEquals("", CloudSchema.defaultPreference("adtitles"))
        assertEquals("", CloudSchema.defaultPreference("adofftitles"))
        assertEquals("", CloudSchema.defaultPreference("desconhecida"))

        assertEquals(CloudSchema.SIMPLE_PREF_MAX, CloudSchema.preferenceMax("sub"))
        assertEquals(CloudSchema.SIMPLE_PREF_MAX, CloudSchema.preferenceMax("parental"))
        assertEquals(CloudSchema.LARGE_PREF_MAX, CloudSchema.preferenceMax("adtitles"))
        assertEquals(CloudSchema.LARGE_PREF_MAX, CloudSchema.preferenceMax("adofftitles"))
    }

    @Test
    fun normalizeSavedTruncatesAndNormalizesGenres() {
        val longId = "i".repeat(CloudSchema.MAX_TITLE_ID + 30)
        val longName = "n".repeat(CloudSchema.MAX_NAME_LEN + 30)
        val longUrl = "https://img.example/" + "u".repeat(CloudSchema.MAX_URL_LEN + 30)
        val longRelease = "r".repeat(CloudSchema.MAX_URL_LEN + 30)
        val raw = SavedTitle(
            id = longId,
            type = "   ",
            name = longName,
            poster = longUrl,
            background = longUrl,
            genres = listOf("  Ação ", "", "ação", "Drama", "Drama") + (1..30).map { "g$it" },
            releaseInfo = longRelease,
            ageRating = "1".repeat(60),
        )
        val n = CloudCodec.normalizeSaved(raw)
        assertEquals(CloudSchema.MAX_TITLE_ID, n.id.length)
        assertEquals("movie", n.type)
        assertEquals(CloudSchema.MAX_NAME_LEN, n.name.length)
        assertEquals(CloudSchema.MAX_URL_LEN, n.poster!!.length)
        assertEquals(CloudSchema.MAX_URL_LEN, n.background!!.length)
        assertEquals(CloudSchema.MAX_URL_LEN, n.releaseInfo!!.length)
        assertEquals(40, n.ageRating!!.length)
        assertEquals(CloudSchema.MAX_GENRES, n.genres.size)
        assertEquals(n.genres.sorted(), n.genres)
        assertEquals(n.genres.distinct(), n.genres)
        // "Ação" e "ação" diferenciam maiúsculas, então ambas sobrevivem distintas.
        assertTrue(n.genres.contains("Ação") || n.genres.contains("ação"))
        assertFalse(n.genres.any { it.isBlank() })
        assertTrue(n.genres.all { it.length <= CloudSchema.MAX_GENRE_LEN })
    }

    @Test
    fun normalizeDropsNonHttpArtworkUrls() {
        val raw = SavedTitle(
            id = "tt1",
            type = "movie",
            name = "Filme",
            poster = "javascript:alert(1)",
            background = "data:image/svg+xml;base64,PHN2Zz4=",
            genres = emptyList(),
            releaseInfo = "2020",
            ageRating = null,
        )
        val saved = CloudCodec.normalizeSaved(raw)
        assertNull(saved.poster)
        assertNull(saved.background)
        assertEquals("2020", saved.releaseInfo)

        val entry = WatchEntry(
            key = "tt1",
            id = "tt1",
            type = "movie",
            name = "Filme",
            poster = "file:///dados/segredo.png",
            background = "https://img.example/backdrop.jpg",
            genres = emptyList(),
            season = 0,
            episode = 0,
            epTitle = "",
            pos = 0L,
            dur = 0L,
            t = 0L,
            done = false,
            releaseInfo = "https://não-é-url",
            ageRating = null,
            videoId = "",
            updatedAt = 1L,
            completedAt = null,
        )
        val watch = CloudCodec.normalizeWatch(entry)
        assertNull(watch.poster)
        assertEquals("https://img.example/backdrop.jpg", watch.background)
        assertEquals("https://não-é-url", watch.releaseInfo)
    }

    @Test
    fun normalizeWatchClampsFieldsAndFillsCompletion() {
        val longKey = "k".repeat(CloudSchema.MAX_KEY_LEN + 5)
        val raw = WatchEntry(
            key = longKey,
            id = "i".repeat(CloudSchema.MAX_TITLE_ID + 5),
            type = "",
            name = "n".repeat(CloudSchema.MAX_NAME_LEN + 5),
            poster = "https://img.example/" + "p".repeat(CloudSchema.MAX_URL_LEN + 5),
            background = "https://img.example/" + "b".repeat(CloudSchema.MAX_URL_LEN + 5),
            genres = listOf("B", "A", "A"),
            season = -2,
            episode = -3,
            epTitle = "e".repeat(CloudSchema.MAX_EP_TITLE + 5),
            pos = -50L,
            dur = -10L,
            t = 1_500L,
            done = true,
            releaseInfo = "r".repeat(CloudSchema.MAX_URL_LEN + 5),
            ageRating = "a".repeat(60),
            videoId = "v".repeat(CloudSchema.MAX_VIDEO_ID + 5),
            updatedAt = 0L,
            completedAt = null,
        )
        val n = CloudCodec.normalizeWatch(raw)
        assertEquals(CloudSchema.MAX_KEY_LEN, n.key.length)
        assertEquals(CloudSchema.MAX_TITLE_ID, n.id.length)
        assertEquals("movie", n.type)
        assertEquals(CloudSchema.MAX_NAME_LEN, n.name.length)
        assertEquals(CloudSchema.MAX_URL_LEN, n.poster!!.length)
        assertEquals(CloudSchema.MAX_URL_LEN, n.background!!.length)
        assertEquals(listOf("A", "B"), n.genres)
        assertEquals(0, n.season)
        assertEquals(0, n.episode)
        assertEquals(CloudSchema.MAX_EP_TITLE, n.epTitle.length)
        assertEquals(0L, n.pos)
        assertEquals(0L, n.dur)
        assertEquals(CloudSchema.MAX_URL_LEN, n.releaseInfo!!.length)
        assertEquals(40, n.ageRating!!.length)
        assertEquals(CloudSchema.MAX_VIDEO_ID, n.videoId.length)
        // updatedAt ausente usa t como reserva; concluído sem completedAt herda o instante.
        assertEquals(1_500L, n.updatedAt)
        assertEquals(1_500L, n.completedAt)

        val live = raw.copy(done = false, completedAt = 1_400L, updatedAt = 2_500L)
        val nl = CloudCodec.normalizeWatch(live)
        assertEquals(2_500L, nl.updatedAt)
        assertNull(nl.completedAt)

        val completed = raw.copy(done = true, completedAt = 1_400L, updatedAt = 2_500L)
        assertEquals(1_400L, CloudCodec.normalizeWatch(completed).completedAt)
    }

    @Test
    fun normalizePayloadAppliesBounds() {
        assertEquals(CloudPayload.ProfileName("12345678901234567890"), CloudCodec.normalize(CloudPayload.ProfileName("12345678901234567890EXTRA")))
        val big = "x".repeat(CloudSchema.LARGE_PREF_MAX + 50)
        val np = CloudCodec.normalize(CloudPayload.Preference(big)) as CloudPayload.Preference
        assertEquals(CloudSchema.LARGE_PREF_MAX, np.value.length)
    }

    @Test
    fun fingerprintIsStableDeterministicAndSensitive() {
        val a = CloudPayload.History(watch(key = "imdb:tt1", id = "tt1", name = "T", genres = listOf("B", "A")))
        val equivalent = CloudPayload.History(watch(key = "imdb:tt1", id = "tt1", name = "T", genres = listOf("A", "B", "A")).copy(t = 1_000L))
        val fa = CloudCodec.fingerprint(CloudItemKind.HISTORY, false, a)
        assertEquals(64, fa.length)
        assertEquals(fa, CloudCodec.fingerprint(CloudItemKind.HISTORY, false, equivalent))
        assertEquals(fa, CloudCodec.fingerprint(CloudItemKind.HISTORY, false, a.copy()))
        // Mudanças de conteúdo mudam o fingerprint.
        assertNotEquals(fa, CloudCodec.fingerprint(CloudItemKind.HISTORY, false, (a.entry.copy(pos = 99_000L).let { CloudPayload.History(it) })))
        assertNotEquals(fa, CloudCodec.fingerprint(CloudItemKind.HISTORY, false, CloudPayload.History(a.entry.copy(name = "Outro"))))
        assertNotEquals(fa, CloudCodec.fingerprint(CloudItemKind.HISTORY, false, CloudPayload.History(a.entry.copy(videoId = "v"))))
        assertNotEquals(fa, CloudCodec.fingerprint(CloudItemKind.HISTORY, false, CloudPayload.History(a.entry.copy(done = true))))
        // O tipo lógico entra no fingerprint.
        val sameSaved = saved("tt42", "X")
        assertNotEquals(
            CloudCodec.fingerprint(CloudItemKind.SAVED, false, CloudPayload.Saved(sameSaved)),
            CloudCodec.fingerprint(CloudItemKind.TRAILER, false, CloudPayload.Trailer(sameSaved)),
        )
        // Rating muda com o valor.
        val r1 = CloudCodec.fingerprint(CloudItemKind.RATING, false, CloudPayload.Rating(1, sameSaved))
        val r2 = CloudCodec.fingerprint(CloudItemKind.RATING, false, CloudPayload.Rating(2, sameSaved))
        assertNotEquals(r1, r2)
        // Preferência muda com o valor.
        assertNotEquals(
            CloudCodec.fingerprint(CloudItemKind.PREFERENCE, false, CloudPayload.Preference("14")),
            CloudCodec.fingerprint(CloudItemKind.PREFERENCE, false, CloudPayload.Preference("18")),
        )
    }

    @Test
    fun fingerprintTombstoneIsConstant() {
        val payload = CloudPayload.Saved(saved("tt42"))
        assertEquals("TOMBSTONE", CloudSchema.FINGERPRINT_TOMBSTONE)
        assertEquals("TOMBSTONE", CloudCodec.fingerprint(CloudItemKind.SAVED, true, payload))
        assertEquals("TOMBSTONE", CloudCodec.fingerprint(CloudItemKind.SAVED, false, null))
        val recTomb = CloudRecord(CloudItemRef(CloudItemKind.SAVED, "imdb:tt42"), updatedAt = 1L, deleted = true, payload = null)
        assertEquals("TOMBSTONE", CloudCodec.fingerprint(recTomb))
        val recWithPayloadButDeleted = recTomb.copy(payload = CloudPayload.Saved(saved("tt42")))
        assertEquals("TOMBSTONE", CloudCodec.fingerprint(recWithPayloadButDeleted))
        val live1 = CloudRecord(CloudItemRef(CloudItemKind.SAVED, "imdb:tt42"), updatedAt = 1L, deleted = false, payload = payload)
        val live2 = live1.copy(updatedAt = 999L)
        assertEquals(CloudCodec.fingerprint(live1), CloudCodec.fingerprint(live2))
        assertNotEquals("TOMBSTONE", CloudCodec.fingerprint(live1))
    }

    @Test
    fun encodeDecodeRoundTripAllPayloadKinds() {
        val profile = CloudPayload.ProfileName("Ana")
        assertEquals(profile, CloudCodec.decodePayload(CloudItemKind.PROFILE, profileId, CloudCodec.encodePayload(profile)))

        val entry = watch(
            key = "imdb:tt7654321|s1|e2", id = "tt7654321", type = "series", name = "Série",
            season = 1, episode = 2, epTitle = "Ep 2", pos = 60_000L, dur = 60_000L,
            t = 4_000L, done = true, videoId = "vid-s1e2", updatedAt = 4_100L, completedAt = 4_050L,
        )
        val history = CloudPayload.History(entry)
        val hMap = CloudCodec.encodePayload(history)
        assertEquals(4_100L, (hMap["updatedAt"] as Number).toLong())
        assertEquals(4_050L, (hMap["completedAt"] as Number).toLong())
        assertEquals("vid-s1e2", hMap["videoId"])
        assertEquals(true, hMap["done"])
        assertEquals(CloudCodec.normalize(history), CloudCodec.decodePayload(CloudItemKind.HISTORY, entry.key, hMap))

        val savedPayload = CloudPayload.Saved(saved("tt1234567", "Filme"))
        assertEquals(savedPayload, CloudCodec.decodePayload(CloudItemKind.SAVED, "imdb:tt1234567", CloudCodec.encodePayload(savedPayload)))
        assertEquals(
            CloudPayload.Trailer(saved("tt3333333", "Trailer")),
            CloudCodec.decodePayload(CloudItemKind.TRAILER, "imdb:tt3333333", CloudCodec.encodePayload(CloudPayload.Trailer(saved("tt3333333", "Trailer")))),
        )
        for (value in listOf(-1, 1, 2)) {
            val rating = CloudPayload.Rating(value, saved("tt1234567", "Filme"))
            assertEquals(rating, CloudCodec.decodePayload(CloudItemKind.RATING, "imdb:tt1234567", CloudCodec.encodePayload(rating)))
        }
        for (value in listOf("pt", "en", "14", "", "linha1\nlinha2")) {
            val pref = CloudPayload.Preference(value)
            assertEquals(pref, CloudCodec.decodePayload(CloudItemKind.PREFERENCE, "sub", CloudCodec.encodePayload(pref)))
        }
    }

    @Test
    fun decodePayloadRejectsMissingOrInvalidFields() {
        assertNull(CloudCodec.decodePayload(CloudItemKind.PROFILE, profileId, emptyMap()))
        assertNull(CloudCodec.decodePayload(CloudItemKind.HISTORY, "k", mapOf("name" to "Sem id")))
        assertNull(CloudCodec.decodePayload(CloudItemKind.SAVED, "k", mapOf("name" to "Sem id")))
        assertNull(CloudCodec.decodePayload(CloudItemKind.TRAILER, "k", mapOf("name" to "Sem id")))
        assertNull(CloudCodec.decodePayload(CloudItemKind.PREFERENCE, "sub", emptyMap()))
        val title = CloudCodec.encodePayload(CloudPayload.Saved(saved("tt1"))) as Map<String, Any?>
        for (bad in listOf(0, 3, -2, 99)) {
            assertNull(
                "rating $bad deve ser rejeitado",
                CloudCodec.decodePayload(CloudItemKind.RATING, "imdb:tt1", mapOf("value" to bad, "title" to title)),
            )
        }
        assertNull(CloudCodec.decodePayload(CloudItemKind.RATING, "imdb:tt1", mapOf("value" to 2)))
        assertNull(CloudCodec.decodePayload(CloudItemKind.RATING, "imdb:tt1", mapOf("title" to title)))
        assertNull(CloudCodec.decodePayload(CloudItemKind.RATING, "imdb:tt1", mapOf("value" to "2", "title" to title)))
        assertNull(CloudCodec.decodePayload(CloudItemKind.RATING, "imdb:tt1", mapOf("value" to 2, "title" to "não-mapa")))
    }

    @Test
    fun decodeRecordRejectsUnknownSchemaDivergentKeyAndInvalidFields() {
        val key = "imdb:tt1234567"
        val validSaved = mapOf<String, Any?>(
            "schemaVersion" to CloudSchema.VERSION,
            "key" to key,
            "deleted" to false,
            "id" to "tt1234567",
            "type" to "movie",
            "name" to "Filme",
            "genres" to listOf("Drama"),
        )
        val ok = CloudCodec.decodeRecord(CloudItemKind.SAVED, key, validSaved, updatedAt = 777L)
        assertNotNull(ok)
        assertEquals(key, ok!!.ref.key)
        assertEquals(CloudItemKind.SAVED, ok.ref.kind)
        assertEquals(777L, ok.updatedAt)
        assertFalse(ok.deleted)
        assertEquals("Filme", (ok.payload as CloudPayload.Saved).item.name)

        // schemaVersion desconhecido ou ausente/tipo errado.
        assertNull(CloudCodec.decodeRecord(CloudItemKind.SAVED, key, validSaved + ("schemaVersion" to 2L), 1L))
        assertNull(CloudCodec.decodeRecord(CloudItemKind.SAVED, key, validSaved + ("schemaVersion" to 0L), 1L))
        assertNull(CloudCodec.decodeRecord(CloudItemKind.SAVED, key, validSaved - "schemaVersion", 1L))
        assertNull(CloudCodec.decodeRecord(CloudItemKind.SAVED, key, validSaved + ("schemaVersion" to "1"), 1L))

        // key divergente ou ausente.
        assertNull(CloudCodec.decodeRecord(CloudItemKind.SAVED, "imdb:tt9999999", validSaved, 1L))
        assertNull(CloudCodec.decodeRecord(CloudItemKind.SAVED, key, validSaved - "key", 1L))

        // campo inválido no payload (id ausente; rating fora de {-1,1,2}).
        assertNull(CloudCodec.decodeRecord(CloudItemKind.SAVED, key, validSaved - "id", 1L))
        val ratingBase = mapOf<String, Any?>(
            "schemaVersion" to CloudSchema.VERSION,
            "key" to key,
            "deleted" to false,
            "value" to 0,
            "title" to mapOf("id" to "tt1234567", "type" to "movie", "name" to "Filme"),
        )
        assertNull(CloudCodec.decodeRecord(CloudItemKind.RATING, key, ratingBase, 1L))
        assertNull(CloudCodec.decodeRecord(CloudItemKind.RATING, key, ratingBase + ("value" to 3), 1L))
        val okRating = CloudCodec.decodeRecord(CloudItemKind.RATING, key, ratingBase + ("value" to 2), 1L)
        assertEquals(2, (okRating!!.payload as CloudPayload.Rating).value)

        // Tombstone válido não exige payload; mas schema/key continuam obrigatórios.
        val tomb = mapOf<String, Any?>(
            "schemaVersion" to CloudSchema.VERSION,
            "key" to key,
            "deleted" to true,
        )
        val t = CloudCodec.decodeRecord(CloudItemKind.SAVED, key, tomb, 55L)
        assertNotNull(t)
        assertTrue(t!!.deleted)
        assertNull(t.payload)
        assertNull(CloudCodec.decodeRecord(CloudItemKind.SAVED, key, tomb + ("schemaVersion" to 3L), 55L))
        assertNull(CloudCodec.decodeRecord(CloudItemKind.SAVED, "imdb:tt0000000", tomb, 55L))

        // deleted=false sem payload válido é rejeitado.
        assertNull(
            CloudCodec.decodeRecord(
                CloudItemKind.SAVED, key,
                mapOf("schemaVersion" to CloudSchema.VERSION, "key" to key, "deleted" to false), 1L,
            ),
        )
    }

    @Test
    fun localItemsIncludesProfileHistoryListRatingsTrailersAndDerivedPrefs() {
        val snap = baseSnapshot()
        val items = CloudCodec.localItems(snap)

        // Perfil.
        assertEquals("Ana", itemValue(items, CloudItemKind.PROFILE, profileId))
        assertEquals(CloudPayload.ProfileName("Ana"), items[CloudItemRef(CloudItemKind.PROFILE, profileId)])

        // Histórico (filme + dois episódios distintos).
        assertTrue(items.containsKey(CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567")))
        assertTrue(items.containsKey(CloudItemRef(CloudItemKind.HISTORY, "imdb:tt7654321|s1|e1")))
        assertTrue(items.containsKey(CloudItemRef(CloudItemKind.HISTORY, "imdb:tt7654321|s1|e2")))
        val ep2 = (items[CloudItemRef(CloudItemKind.HISTORY, "imdb:tt7654321|s1|e2")] as CloudPayload.History).entry
        assertTrue(ep2.done)
        assertEquals(3_900L, ep2.completedAt)
        assertEquals("vid-s1e2", ep2.videoId)

        // Lista, trailers e avaliações.
        assertTrue(items.containsKey(CloudItemRef(CloudItemKind.SAVED, "imdb:tt1234567")))
        assertTrue(items.containsKey(CloudItemRef(CloudItemKind.TRAILER, "imdb:tt3333333")))
        assertTrue(items.containsKey(CloudItemRef(CloudItemKind.RATING, "imdb:tt1234567")))
        assertTrue(items.containsKey(CloudItemRef(CloudItemKind.RATING, "imdb:tt2222222")))
        assertEquals(2, (items[CloudItemRef(CloudItemKind.RATING, "imdb:tt1234567")] as CloudPayload.Rating).value)
        assertEquals(-1, (items[CloudItemRef(CloudItemKind.RATING, "imdb:tt2222222")] as CloudPayload.Rating).value)
        assertEquals("Filme", (items[CloudItemRef(CloudItemKind.RATING, "imdb:tt1234567")] as CloudPayload.Rating).title.name)

        // Preferências: allowlist completa; valores explícitos e defaults; listas derivadas ordenadas.
        val prefRefs = items.keys.filter { it.kind == CloudItemKind.PREFERENCE }.map { it.key }.toSet()
        assertEquals(CloudSchema.PREFERENCE_KEYS, prefRefs)
        assertEquals("false", itemValue(items, CloudItemKind.PREFERENCE, "autonext"))
        assertEquals("true", itemValue(items, CloudItemKind.PREFERENCE, "autopreview"))
        assertEquals("pt", itemValue(items, CloudItemKind.PREFERENCE, "audio"))
        assertEquals("en", itemValue(items, CloudItemKind.PREFERENCE, "sub"))
        assertEquals("medium", itemValue(items, CloudItemKind.PREFERENCE, "subsize"))
        assertEquals("default", itemValue(items, CloudItemKind.PREFERENCE, "substyle"))
        assertEquals("", itemValue(items, CloudItemKind.PREFERENCE, "gameid"))
        assertEquals("14", itemValue(items, CloudItemKind.PREFERENCE, "parental"))
        assertEquals("pt", itemValue(items, CloudItemKind.PREFERENCE, "displang"))
        assertEquals("imdb:tt1234567\nimdb:tt7654321", itemValue(items, CloudItemKind.PREFERENCE, "adtitles"))
        assertEquals("imdb:tt1111111", itemValue(items, CloudItemKind.PREFERENCE, "adofftitles"))
    }

    @Test
    fun localItemsExcludesSearchesPinAvatarPhotoHistoryEmailToken() {
        val snap = baseSnapshot()
        val items = CloudCodec.localItems(snap)
        val prefKeys = items.keys.filter { it.kind == CloudItemKind.PREFERENCE }.map { it.key }.toSet()
        for (bad in listOf("pin", "salt", "avatar", "photo", "history", "email", "token")) {
            assertFalse("preferência proibida vazou: $bad", bad in prefKeys)
            assertFalse(items.keys.any { it.key == bad })
        }
        // Nenhum payload carrega buscas nem os segredos das prefs locais.
        val serialized = items.values.joinToString("\n") { it.toString() }
        assertFalse(serialized.contains("busca-secreta"))
        assertFalse(serialized.contains("hash-super-secreto"))
        assertFalse(serialized.contains("salt-super-secreto"))
        assertFalse(serialized.contains("/data/foto.jpg"))
        assertFalse(serialized.contains("ana@example.com"))
        assertFalse(serialized.contains("tok-secreto"))
        assertFalse(serialized.contains("spec"))
        // item count inclui as 11 prefs. Buscas não viram item.
        assertFalse(items.keys.any { it.kind == CloudItemKind.HISTORY && it.key.contains("busca") })
    }

    @Test
    fun localItemsKeepsDifferentEpisodesOfSameSeries() {
        val ep1 = watch(
            key = "imdb:tt7654321|s1|e1", id = "tt7654321", type = "series", name = "Série",
            season = 1, episode = 1, epTitle = "Ep 1", pos = 10_000L, dur = 60_000L,
            updatedAt = 3_000L, videoId = "v1",
        )
        val ep2 = watch(
            key = "imdb:tt7654321|s1|e2", id = "tt7654321", type = "series", name = "Série",
            season = 1, episode = 2, epTitle = "Ep 2", pos = 30_000L, dur = 60_000L,
            updatedAt = 4_000L, videoId = "v2",
        )
        val snap = LocalProfileSnapshot(
            profileId = profileId,
            name = "Ana",
            userData = UserData(
                name = "Ana", profileId = profileId,
                history = linkedMapOf(ep1.key to ep1, ep2.key to ep2),
            ).canonicalized(),
            prefs = emptyMap(),
        )
        val items = CloudCodec.localItems(snap)
        val history = items.filterKeys { it.kind == CloudItemKind.HISTORY }
        assertEquals(2, history.size)
        val k1 = CloudItemRef(CloudItemKind.HISTORY, ep1.canonicalHistoryKey())
        val k2 = CloudItemRef(CloudItemKind.HISTORY, ep2.canonicalHistoryKey())
        assertNotEquals(k1.key, k2.key)
        assertEquals("v1", (items[k1] as CloudPayload.History).entry.videoId)
        assertEquals("v2", (items[k2] as CloudPayload.History).entry.videoId)
        assertEquals(10_000L, (items[k1] as CloudPayload.History).entry.pos)
        assertEquals(30_000L, (items[k2] as CloudPayload.History).entry.pos)
    }

    @Test
    fun localItemsCanonicalizesImdbAndTtlHistoryKeys() {
        val rawImdb = WatchEntry(
            key = "tt1234567", id = "tt1234567", type = "movie", name = "Filme",
            poster = null, background = null, genres = emptyList(), season = 0, episode = 0,
            epTitle = "", pos = 50_000L, dur = 100_000L, t = 100L, done = false,
            updatedAt = 500L, videoId = "vid",
        )
        val ttlEp = WatchEntry(
            key = "ep-addon-1", id = "addon:serie", type = "series", name = "Série TTL",
            poster = null, background = null, genres = emptyList(), season = 2, episode = 3,
            epTitle = "Ep 3", pos = 20_000L, dur = 60_000L, t = 200L, done = false,
            releaseInfo = "2021", updatedAt = 600L, videoId = "ttl-vid",
        )
        val ud = UserData(
            name = "Ana", profileId = profileId,
            history = linkedMapOf(rawImdb.key to rawImdb, ttlEp.key to ttlEp),
        ).canonicalized()
        val snap = LocalProfileSnapshot(profileId, "Ana", ud, emptyMap())
        val items = CloudCodec.localItems(snap)
        val histKeys = items.keys.filter { it.kind == CloudItemKind.HISTORY }.map { it.key }.toSet()
        val expectedImdb = "imdb:tt1234567"
        val expectedTtl = ud.history.values.first { it.id == "addon:serie" }.canonicalHistoryKey()
        assertTrue("chave IMDb canônica esperada", expectedImdb in histKeys)
        assertTrue("chave TTL começa com ttl:", expectedTtl.startsWith("ttl:"))
        assertTrue(expectedTtl.endsWith("|s2|e3"))
        assertTrue("chave TTL canônica esperada: $expectedTtl", expectedTtl in histKeys)
        assertEquals(2, histKeys.size)
        // Chaves canônicas são estáveis independentemente da ordem do mapa de entrada.
        val udReverse = UserData(
            name = "Ana", profileId = profileId,
            history = linkedMapOf(ttlEp.key to ttlEp, rawImdb.key to rawImdb),
        ).canonicalized()
        val items2 = CloudCodec.localItems(LocalProfileSnapshot(profileId, "Ana", udReverse, emptyMap()))
        assertEquals(
            items.keys.filter { it.kind == CloudItemKind.HISTORY }.map { it.key }.toSet(),
            items2.keys.filter { it.kind == CloudItemKind.HISTORY }.map { it.key }.toSet(),
        )
    }

    @Test
    fun applyRemoteItemTombstonesRemoveHistoryListRatingTrailerAndPreference() {
        val base = baseSnapshot()
        val u = base.userData

        val historyTomb = CloudRecord(
            CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567"), 900L, deleted = true, payload = null,
        )
        val afterHist = CloudCodec.applyRemoteItem(base, historyTomb)
        assertFalse(afterHist.userData.history.containsKey("imdb:tt1234567"))
        assertTrue(afterHist.userData.history.containsKey("imdb:tt7654321|s1|e1"))
        assertTrue(afterHist.userData.history.containsKey("imdb:tt7654321|s1|e2"))

        val savedTomb = CloudRecord(
            CloudItemRef(CloudItemKind.SAVED, "imdb:tt1234567"), 901L, deleted = true, payload = null,
        )
        assertTrue(CloudCodec.applyRemoteItem(base, savedTomb).userData.list.isEmpty())

        val ratingTomb = CloudRecord(
            CloudItemRef(CloudItemKind.RATING, "imdb:tt1234567"), 902L, deleted = true, payload = null,
        )
        val afterRating = CloudCodec.applyRemoteItem(base, ratingTomb)
        assertFalse(afterRating.userData.ratings.containsKey("imdb:tt1234567"))
        assertTrue(afterRating.userData.ratings.containsKey("imdb:tt2222222"))
        assertFalse(afterRating.userData.ratedTitles.any { it.id == "tt1234567" })
        assertTrue(afterRating.userData.ratedTitles.any { it.id == "tt2222222" })

        val trailerTomb = CloudRecord(
            CloudItemRef(CloudItemKind.TRAILER, "imdb:tt3333333"), 903L, deleted = true, payload = null,
        )
        assertTrue(CloudCodec.applyRemoteItem(base, trailerTomb).userData.trailers.isEmpty())

        val prefTomb = CloudRecord(
            CloudItemRef(CloudItemKind.PREFERENCE, "parental"), 904L, deleted = true, payload = null,
        )
        val afterPref = CloudCodec.applyRemoteItem(base, prefTomb)
        assertFalse(afterPref.prefs.containsKey("parental"))
        assertEquals("free", CloudCodec.effectivePrefs(afterPref)["parental"])
        val localPref = CloudCodec.localItems(afterPref)[CloudItemRef(CloudItemKind.PREFERENCE, "parental")]
        assertEquals(CloudPayload.Preference("free"), localPref)
        // Os demais itens locais permanecem.
        assertEquals(u.history.keys, afterPref.userData.history.keys)
        assertEquals(u.list, afterPref.userData.list)
    }

    @Test
    fun applyRemoteItemPreferenceTombstonesHandleAdLists() {
        val base = baseSnapshot()
        val adTomb = CloudRecord(
            CloudItemRef(CloudItemKind.PREFERENCE, "adtitles"), 910L, deleted = true, payload = null,
        )
        assertTrue(CloudCodec.applyRemoteItem(base, adTomb).userData.adTitles.isEmpty())

        val offTomb = CloudRecord(
            CloudItemRef(CloudItemKind.PREFERENCE, "adofftitles"), 911L, deleted = true, payload = null,
        )
        val afterOff = CloudCodec.applyRemoteItem(base, offTomb)
        assertTrue(afterOff.userData.adOffTitles.isEmpty())

        val offLive = CloudRecord(
            CloudItemRef(CloudItemKind.PREFERENCE, "adofftitles"), 912L, deleted = false,
            payload = CloudPayload.Preference("imdb:tt1234567\nimdb:tt9999999"),
        )
        val afterLiveOff = CloudCodec.applyRemoteItem(base, offLive)
        assertEquals(setOf("imdb:tt1234567", "imdb:tt9999999"), afterLiveOff.userData.adOffTitles)
        // Títulos desligados não permanecem ligados.
        assertFalse(afterLiveOff.userData.adTitles.contains("imdb:tt1234567"))
        assertTrue(afterLiveOff.userData.adTitles.contains("imdb:tt7654321"))

        val adLive = CloudRecord(
            CloudItemRef(CloudItemKind.PREFERENCE, "adtitles"), 913L, deleted = false,
            payload = CloudPayload.Preference("imdb:tt5555555\nimdb:tt1234567"),
        )
        val afterLiveAd = CloudCodec.applyRemoteItem(base, adLive)
        assertEquals(setOf("imdb:tt1234567", "imdb:tt5555555"), afterLiveAd.userData.adTitles)
    }

    @Test
    fun applyRemoteItemAppliesLiveValues() {
        val base = baseSnapshot()

        val newHist = watch(
            key = "imdb:tt8888888", id = "tt8888888", name = "Novo",
            pos = 70_000L, dur = 100_000L, updatedAt = 5_000L, videoId = "novo-vid",
        )
        val histLive = CloudRecord(
            CloudItemRef(CloudItemKind.HISTORY, "imdb:tt8888888"), 920L, deleted = false,
            payload = CloudPayload.History(newHist),
        )
        val afterHist = CloudCodec.applyRemoteItem(base, histLive)
        val appliedHist = afterHist.userData.history["imdb:tt8888888"]
        assertNotNull(appliedHist)
        assertEquals(70_000L, appliedHist!!.pos)
        assertEquals("imdb:tt8888888", appliedHist.key)

        val savedLive = CloudRecord(
            CloudItemRef(CloudItemKind.SAVED, "imdb:tt4444444"), 921L, deleted = false,
            payload = CloudPayload.Saved(saved("tt4444444", "Quarto")),
        )
        val afterSaved = CloudCodec.applyRemoteItem(base, savedLive)
        assertTrue(afterSaved.userData.list.any { it.id == "tt4444444" })
        assertEquals(afterSaved.userData.list.map { it.canonicalStateKey() }.sorted(), afterSaved.userData.list.map { it.canonicalStateKey() })

        val ratingLive = CloudRecord(
            CloudItemRef(CloudItemKind.RATING, "imdb:tt1234567"), 922L, deleted = false,
            payload = CloudPayload.Rating(1, saved("tt1234567", "Filme")),
        )
        val afterRating = CloudCodec.applyRemoteItem(base, ratingLive)
        assertEquals(1, afterRating.userData.ratings["imdb:tt1234567"])
        assertEquals("Filme", afterRating.userData.ratedTitles.first { it.id == "tt1234567" }.name)

        val trailerLive = CloudRecord(
            CloudItemRef(CloudItemKind.TRAILER, "imdb:tt5555555"), 923L, deleted = false,
            payload = CloudPayload.Trailer(saved("tt5555555", "Trailer novo")),
        )
        val afterTrailer = CloudCodec.applyRemoteItem(base, trailerLive)
        assertTrue(afterTrailer.userData.trailers.any { it.id == "tt5555555" })

        val prefLive = CloudRecord(
            CloudItemRef(CloudItemKind.PREFERENCE, "sub"), 924L, deleted = false,
            payload = CloudPayload.Preference("en"),
        )
        assertEquals("en", CloudCodec.applyRemoteItem(base, prefLive).prefs["sub"])

        val longPref = CloudRecord(
            CloudItemRef(CloudItemKind.PREFERENCE, "sub"), 925L, deleted = false,
            payload = CloudPayload.Preference("x".repeat(500)),
        )
        // Preferência remota fora do contrato (enum/tamanho) é ignorada, sem envenenar o estado local.
        assertEquals(base, CloudCodec.applyRemoteItem(base, longPref))

        val profileLive = CloudRecord(
            CloudItemRef(CloudItemKind.PROFILE, profileId), 926L, deleted = false,
            payload = CloudPayload.ProfileName("Beatriz"),
        )
        val afterProfile = CloudCodec.applyRemoteItem(base, profileLive)
        assertEquals("Beatriz", afterProfile.name)
        assertEquals("Beatriz", afterProfile.userData.name)

        // Tombstone de perfil não altera o snapshot (apenas desvincula no engine).
        val profileTomb = CloudRecord(
            CloudItemRef(CloudItemKind.PROFILE, profileId), 927L, deleted = true, payload = null,
        )
        assertEquals(base, CloudCodec.applyRemoteItem(base, profileTomb))
    }

    @Test
    fun applyRemoteSnapshotAppliesLiveAndTombstonesAndIsSameLogicalState() {
        val base = baseSnapshot()
        val remote = RemoteProfileSnapshot(
            profile = CloudRecord(
                CloudItemRef(CloudItemKind.PROFILE, profileId), 1_000L, deleted = false,
                payload = CloudPayload.ProfileName("Carla"),
            ),
            items = linkedMapOf(
                CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567") to CloudRecord(
                    CloudItemRef(CloudItemKind.HISTORY, "imdb:tt1234567"), 1_001L, deleted = true, payload = null,
                ),
                CloudItemRef(CloudItemKind.SAVED, "imdb:tt4444444") to CloudRecord(
                    CloudItemRef(CloudItemKind.SAVED, "imdb:tt4444444"), 1_002L, deleted = false,
                    payload = CloudPayload.Saved(saved("tt4444444", "Novo salvo")),
                ),
                CloudItemRef(CloudItemKind.TRAILER, "imdb:tt3333333") to CloudRecord(
                    CloudItemRef(CloudItemKind.TRAILER, "imdb:tt3333333"), 1_003L, deleted = true, payload = null,
                ),
                CloudItemRef(CloudItemKind.RATING, "imdb:tt1234567") to CloudRecord(
                    CloudItemRef(CloudItemKind.RATING, "imdb:tt1234567"), 1_004L, deleted = false,
                    payload = CloudPayload.Rating(1, saved("tt1234567", "Filme")),
                ),
                CloudItemRef(CloudItemKind.PREFERENCE, "parental") to CloudRecord(
                    CloudItemRef(CloudItemKind.PREFERENCE, "parental"), 1_005L, deleted = false,
                    payload = CloudPayload.Preference("18"),
                ),
                CloudItemRef(CloudItemKind.PREFERENCE, "adtitles") to CloudRecord(
                    CloudItemRef(CloudItemKind.PREFERENCE, "adtitles"), 1_006L, deleted = false,
                    payload = CloudPayload.Preference("imdb:tt1234567"),
                ),
            ),
        )
        val applied = CloudCodec.applyRemoteSnapshot(base, remote)
        assertEquals("Carla", applied.name)
        assertEquals("Carla", applied.userData.name)
        assertFalse(applied.userData.history.containsKey("imdb:tt1234567"))
        assertTrue(applied.userData.history.containsKey("imdb:tt7654321|s1|e2"))
        assertTrue(applied.userData.list.any { it.id == "tt4444444" })
        assertTrue(applied.userData.trailers.isEmpty())
        assertEquals(1, applied.userData.ratings["imdb:tt1234567"])
        assertEquals("18", applied.prefs["parental"])
        assertEquals(setOf("imdb:tt1234567"), applied.userData.adTitles)

        assertEquals("Carla", CloudCodec.remoteProfileName(remote))
        assertFalse(CloudCodec.remoteProfileDeleted(remote))
        val tombRemote = remote.copy(
            profile = CloudRecord(
                CloudItemRef(CloudItemKind.PROFILE, profileId), 2_000L, deleted = true, payload = null,
            ),
        )
        assertNull(CloudCodec.remoteProfileName(tombRemote))
        assertTrue(CloudCodec.remoteProfileDeleted(tombRemote))
        assertNull(CloudCodec.remoteProfileName(RemoteProfileSnapshot.EMPTY))
    }

    @Test
    fun isSameLogicalStateIgnoresNonSyncedDataAndDetectsSyncedChanges() {
        val a = baseSnapshot()
        val b = a.copy(
            userData = a.userData.copy(
                searches = listOf("outra busca"),
                ts = 999_999L,
                history = a.userData.history.entries.reversed().associate { it.key to it.value },
            ),
            prefs = a.prefs + mapOf("pin" to "outro-hash", "avatar" to "p9", "email" to "x@y"),
        )
        assertTrue(CloudCodec.isSameLogicalState(a, b))

        val changedHistory = a.copy(
            userData = a.userData.copy(
                history = a.userData.history + ("imdb:tt1234567" to a.userData.history.getValue("imdb:tt1234567").copy(pos = 55_000L)),
            ),
        )
        assertFalse(CloudCodec.isSameLogicalState(a, changedHistory))

        val changedList = a.copy(userData = a.userData.copy(list = emptyList()))
        assertFalse(CloudCodec.isSameLogicalState(a, changedList))

        val changedPref = a.copy(prefs = a.prefs + ("sub" to "es"))
        assertFalse(CloudCodec.isSameLogicalState(a, changedPref))

        val changedName = a.copy(name = "Outro")
        assertFalse(CloudCodec.isSameLogicalState(a, changedName))
    }
}
