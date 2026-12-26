package com.lumen.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDataTest {
    @Test
    fun jsonRoundTripPreservesListHistoryAndRatings() {
        val u = UserData(
            name = "Ana",
            ts = 1234L,
            list = listOf(
                SavedTitle("tt1234567", "movie", "Filme", "p", "b", listOf("Ação"), "2020", "14"),
            ),
            history = mapOf(
                "imdb:tt1234567" to WatchEntry(
                    key = "imdb:tt1234567", id = "tt1234567", type = "movie", name = "Filme",
                    poster = "p", background = "b", genres = listOf("Ação"),
                    season = 0, episode = 0, epTitle = "", pos = 50_000L, dur = 100_000L,
                    t = 111L, done = false, releaseInfo = "2020", ageRating = "14",
                ),
                "imdb:tt7654321|s1|e2" to WatchEntry(
                    key = "imdb:tt7654321|s1|e2", id = "tt7654321", type = "series", name = "Série",
                    poster = null, background = null, genres = emptyList(),
                    season = 1, episode = 2, epTitle = "Ep 2", pos = 20_000L, dur = 60_000L,
                    t = 222L, done = false,
                ),
            ),
            searches = listOf("filme"),
            adTitles = setOf("imdb:tt1234567"),
            adOffTitles = setOf("imdb:tt1111111"),
            ratings = mapOf("imdb:tt1234567" to 2),
            trailers = listOf(SavedTitle("tt1111111", "movie", "Trailer", null, null, emptyList())),
            ratedTitles = listOf(SavedTitle("tt1234567", "movie", "Filme", null, null, listOf("Ação"))),
        ).canonicalized()

        val obj = JSONObject(u.toJson().toString())
        val back = UserData.fromJson(obj, "fallback")
        assertEquals("Ana", back.name)
        assertEquals(1234L, back.ts)
        assertEquals(1, back.list.size)
        assertEquals(2, back.history.size)
        val movie = back.history.values.first { it.id == "tt1234567" }
        assertEquals(50_000L, movie.pos)
        assertEquals(100_000L, movie.dur)
        assertEquals(111L, movie.t)
        assertEquals("14", movie.ageRating)
        val ep = back.history.values.first { it.id == "tt7654321" }
        assertEquals(1, ep.season)
        assertEquals(2, ep.episode)
        assertEquals(20_000L, ep.pos)
        assertEquals(setOf("imdb:tt1234567"), back.adTitles)
        assertEquals(setOf("imdb:tt1111111"), back.adOffTitles)
        assertEquals(2, back.ratings["imdb:tt1234567"])
        assertEquals(listOf("filme"), back.searches)
        assertTrue(back.trailers.any { it.id == "tt1111111" })
        assertTrue(back.ratedTitles.any { it.id == "tt1234567" })
    }

    @Test
    fun canonicalizedKeepsMostRecentEntryWhenDuplicated() {
        val older = WatchEntry(
            key = "imdb:tt1234567", id = "tt1234567", type = "movie", name = "Filme",
            poster = null, background = null, genres = emptyList(), season = 0, episode = 0,
            epTitle = "", pos = 10_000L, dur = 100_000L, t = 100L, done = false,
        )
        val newer = older.copy(key = "tt1234567", pos = 70_000L, t = 500L)
        val u = UserData(name = "Ana", history = mapOf("old" to older, "new" to newer)).canonicalized()
        assertEquals(1, u.history.size)
        val entry = u.history.values.single()
        assertEquals("imdb:tt1234567", entry.key)
        assertEquals(70_000L, entry.pos)
        assertEquals(500L, entry.t)
    }

    @Test
    fun syncReadyFieldsSurviveJsonRoundTrip() {
        val ep = WatchEntry(
            key = "imdb:tt7654321|s2|e5", id = "tt7654321", type = "series", name = "Série",
            poster = null, background = null, genres = emptyList(), season = 2, episode = 5,
            epTitle = "Ep 5", pos = 42_000L, dur = 60_000L, t = 900L, done = true,
            videoId = "vid-7654321-s2e5", updatedAt = 1500L, completedAt = 1400L,
        )
        val u = UserData(name = "Ana", profileId = "11111111-1111-4111-8111-111111111111", history = mapOf(ep.key to ep))
        val raw = JSONObject(u.toJson().toString())
        assertEquals("11111111-1111-4111-8111-111111111111", raw.getString("profileId"))
        val back = UserData.fromJson(raw, "fallback")
        assertEquals("11111111-1111-4111-8111-111111111111", back.profileId)
        val e = back.history.values.single()
        assertEquals("vid-7654321-s2e5", e.videoId)
        assertEquals(1500L, e.updatedAt)
        assertEquals(1500L, e.effectiveUpdatedAt())
        assertEquals(1400L, e.completedAt)
        assertEquals(2, e.season)
        assertEquals(5, e.episode)
    }

    @Test
    fun canonicalizedTieBreakIsDeterministicRegardlessOfOrder() {
        val base = WatchEntry(
            key = "tt1234567", id = "tt1234567", type = "movie", name = "Filme",
            poster = null, background = null, genres = emptyList(), season = 0, episode = 0,
            epTitle = "", pos = 10_000L, dur = 100_000L, t = 100L, done = false,
        )
        val a = base.copy(key = "imdb:tt1234567", pos = 20_000L, updatedAt = 500L, videoId = "a")
        val b = base.copy(key = "tt1234567", pos = 20_000L, updatedAt = 500L, videoId = "b")
        val c = base.copy(key = "ttl:tt1234567", pos = 30_000L, updatedAt = 500L, videoId = "c")
        val u1 = UserData(name = "Ana", history = mapOf("1" to a, "2" to b, "3" to c)).canonicalized()
        val u2 = UserData(name = "Ana", history = mapOf("3" to c, "2" to b, "1" to a)).canonicalized()
        val e1 = u1.history.values.single()
        val e2 = u2.history.values.single()
        assertEquals(e1, e2)
        // Maior updatedAt vence; no empate, maior posição vence.
        assertEquals(30_000L, e1.pos)
        assertEquals("c", e1.videoId)
        val newer = base.copy(key = "imdb:tt1234567", pos = 5_000L, updatedAt = 900L)
        val u3 = UserData(name = "Ana", history = mapOf("x" to c, "y" to newer)).canonicalized()
        assertEquals(5_000L, u3.history.values.single().pos)
        assertEquals(900L, u3.history.values.single().effectiveUpdatedAt())
    }

    @Test
    fun watchForSeparatesEpisodesAndResumeDoesNotLeakAcrossEpisodes() {
        val movieKey = "imdb:tt1234567"
        val movie = WatchEntry(
            key = movieKey, id = "tt1234567", type = "movie", name = "Filme",
            poster = null, background = null, genres = emptyList(), season = 0, episode = 0,
            epTitle = "", pos = 50_000L, dur = 100_000L, t = 10L, done = false,
        )
        val ep1 = WatchEntry(
            key = "imdb:tt7654321|s1|e1", id = "tt7654321", type = "series", name = "Série",
            poster = null, background = null, genres = emptyList(), season = 1, episode = 1,
            epTitle = "Ep 1", pos = 10_000L, dur = 60_000L, t = 11L, done = false,
            videoId = "v-s1e1", updatedAt = 11L,
        )
        val ep2 = ep1.copy(
            key = "imdb:tt7654321|s1|e2", episode = 2, epTitle = "Ep 2",
            pos = 30_000L, t = 20L, videoId = "v-s1e2", updatedAt = 20L,
        )
        val u = UserData(
            name = "Ana",
            history = mapOf(movieKey to movie, ep1.key to ep1, ep2.key to ep2),
        ).canonicalized()
        val mMeta = Meta("tt1234567", "movie", "Filme")
        val sMeta = Meta("tt7654321", "series", "Série")

        // Retomar filme e cada episódio usa a própria entrada, sem sobrescrever a outra.
        assertEquals(50_000L, u.watchFor(movieKey, mMeta, 0, 0)?.pos)
        assertEquals(10_000L, u.watchFor(ep1.key, sMeta, 1, 1)?.pos)
        assertEquals(30_000L, u.watchFor("id-cru-do-addon", sMeta, 1, 2)?.pos)
        assertNull(u.watchFor("id-inexistente", sMeta, 1, 3))
        assertEquals(30_000L, u.watchEntry(ep2.key)?.pos)

        // Concluir o episódio 1 (completedAt) não marca nem move o episódio 2.
        val finished = u.copy(
            history = u.history + (ep1.key to ep1.copy(
                done = true, pos = 60_000L, dur = 60_000L, updatedAt = 99L, completedAt = 99L,
            )),
        ).canonicalized()
        val e1 = finished.watchFor(ep1.key, sMeta, 1, 1)!!
        val e2 = finished.watchFor("outro-id", sMeta, 1, 2)!!
        assertTrue(e1.done)
        assertEquals(99L, e1.completedAt)
        assertFalse(e2.done)
        assertEquals(30_000L, e2.pos)
        assertNull(e2.completedAt)
    }

    @Test
    fun fromJsonIgnoresGamesAndUnknownFields() {
        val raw = """{"name":"Ana","history":[{"key":"tt26340796","id":"tt26340796","type":"movie","name":"La Casa de Papel: O Jogo","pos":10,"dur":20,"t":1}]}"""
        val u = UserData.fromJson(JSONObject(raw), "Ana")
        assertTrue(u.history.isEmpty())
        assertNull(u.ratings["nada"])
    }
}
