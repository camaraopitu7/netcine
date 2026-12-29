package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Continuar assistindo": entradas válidas, agrupamento por série e episódio concluído. */
class ContinueWatchingPolicyTest {
    private fun entry(
        key: String,
        id: String = "tt5753856",
        type: String = "series",
        name: String = "Dark",
        season: Int = 2,
        episode: Int = 6,
        pos: Long = 589_962L,
        dur: Long = 3_274_375L,
        t: Long = 1_798_556_488_646L,
        done: Boolean = false,
    ) = WatchEntry(
        key = key,
        id = id,
        type = type,
        name = name,
        poster = null,
        background = null,
        genres = emptyList(),
        season = season,
        episode = episode,
        epTitle = "",
        pos = pos,
        dur = dur,
        t = t,
        done = done,
        videoId = "$id:$season:$episode",
    )

    @Test
    fun darkEpisodeSavedOnDeviceAppearsInContinueWatching() {
        val dark = entry("imdb:tt5753856|s2|e6")

        val list = ContinueWatchingPolicy.select(listOf(dark), allows = { true })

        assertEquals(1, list.size)
        assertEquals("imdb:tt5753856|s2|e6", list.single().key)
        assertEquals(589_962L, list.single().pos)
        assertEquals(2, list.single().season)
        assertEquals(6, list.single().episode)
    }

    @Test
    fun filtersDoneShortZeroDurationLiveAndBlockedTitles() {
        val entries = listOf(
            entry("done", done = true),
            entry("short", pos = 10_000L, t = 90L),
            entry("zero-dur", dur = 0L, t = 80L),
            entry("live", id = "tv:canal", type = "tv", name = "Canal", t = 70L),
            entry("blocked", id = "tt9999999", name = "Bloqueado", t = 60L),
            entry("ok", id = "tt1111111", name = "Liberado", t = 50L),
        )

        val list = ContinueWatchingPolicy.select(entries, allows = { it.id != "tt9999999" })

        assertEquals(listOf("ok"), list.map { it.key })
    }

    @Test
    fun completedLatestEpisodeDoesNotHideOlderEpisodeStillInProgress() {
        val ep1 = entry("imdb:tt5753856|s2|e5", season = 2, episode = 5, pos = 500_000L, t = 100L)
        val ep2Done = entry("imdb:tt5753856|s2|e6", season = 2, episode = 6, pos = 3_274_375L, done = true, t = 200L)

        val list = ContinueWatchingPolicy.select(listOf(ep1, ep2Done), allows = { true })

        assertEquals(listOf(ep1.key), list.map { it.key })
    }

    @Test
    fun mostRecentInProgressEpisodeWinsWithinTheSameSeriesAndRowsSortByTime() {
        val movie = entry("imdb:tt0000001", id = "tt0000001", type = "movie", name = "Filme", season = 0, episode = 0, t = 50L)
        val ep1 = entry("imdb:tt5753856|s2|e5", season = 2, episode = 5, t = 100L)
        val ep2 = entry("imdb:tt5753856|s2|e6", season = 2, episode = 6, t = 300L)

        val list = ContinueWatchingPolicy.select(listOf(ep1, movie, ep2), allows = { true })

        assertEquals(listOf(ep2.key, movie.key), list.map { it.key })
        assertTrue(list.first().t > list.last().t)
    }
}
