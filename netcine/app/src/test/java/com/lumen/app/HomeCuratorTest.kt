package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home híbrida: "Em alta" real intacto + fileiras editoriais e escolhas personalizadas. */
class HomeCuratorTest {
    private fun meta(id: String, name: String, genre: String = "Ação", type: String = "movie") = Meta(
        id = id,
        type = type,
        name = name,
        genres = if (genre.isBlank()) emptyList() else listOf(genre),
        rating = "8.0",
    )

    private fun saved(m: Meta) = SavedTitle(m.id, m.type, m.name, m.poster, m.background, m.genres, m.releaseInfo)

    private val seen = meta("tt1000001", "Já Visto", "Ação")
    private val loved = meta("tt1000002", "Ação Amada", "Ação")
    private val other = meta("tt1000003", "Terror Qualquer", "Terror")
    private val actionCandidate = meta("tt1000004", "Ação Nova", "Ação")

    private fun tasteUser(now: Long): UserData {
        val seenKey = canonicalHistoryKey(seen, 0, 0)
        val h = mapOf(
            seenKey to WatchEntry(
                key = seenKey, id = seen.id, type = seen.type, name = seen.name,
                poster = null, background = null, genres = seen.genres, season = 0, episode = 0,
                epTitle = "", pos = 60_000L, dur = 7_200_000L, t = now - 5_000L, done = false,
            ),
        )
        return UserData(
            name = "Teste",
            history = h,
            ratedTitles = listOf(saved(loved)),
            ratings = mapOf(metaStateKey(loved) to 2),
        )
    }

    @Test
    fun trendingRowsStayExactlyAsTheyCameEvenWithTaste() {
        val now = 1_800_000_000_000L
        val u = tasteUser(now)
        val trending = HomeRow("Em alta: filmes", listOf(seen, other, loved))
        val ranked = HomeCurator.feed(listOf(trending), emptyList(), u, now)
        assertEquals(listOf(trending), ranked)
        assertEquals(listOf(seen.id, other.id, loved.id), ranked[0].items.map { it.id })
    }

    @Test
    fun launchesArePersonalizedAndSeenTitlesRemoved() {
        val now = 1_800_000_000_000L
        val u = tasteUser(now)
        val launches = HomeRow("Lançamentos: filmes", listOf(seen, other, actionCandidate))
        val feed = HomeCurator.feed(listOf(launches), emptyList(), u, now)
        assertEquals(1, feed.size)
        val ids = feed[0].items.map { it.id }
        assertFalse("título já visto não deve aparecer", seen.id in ids)
        assertEquals("gênero amado vem primeiro", actionCandidate.id, ids.first())
        assertTrue(other.id in ids)
    }

    @Test
    fun newProfileSeesEditorialRowsUntouched() {
        val now = 1_800_000_000_000L
        val rows = listOf(
            HomeRow("Em alta: filmes", listOf(seen, other)),
            HomeRow("Lançamentos: filmes", listOf(loved, other)),
        )
        val feed = HomeCurator.feed(rows, emptyList(), UserData("Novo"), now)
        assertEquals(rows, feed)
        assertTrue(HomeCurator.picks(listOf(loved, other), rows, UserData("Novo"), 10).isEmpty())
    }

    @Test
    fun picksMixAlgorithmWithUnseenEditorialDiscovery() {
        val now = 1_800_000_000_000L
        val u = tasteUser(now)
        val algo = (1..5).map { meta("tt200000$it", "Algoritmo $it", "Ação") }
        val editorial = listOf(
            HomeRow("Lançamentos: filmes", listOf(seen, other)),
            HomeRow("Em alta: filmes", listOf(loved)),
        )
        val picks = HomeCurator.picks(algo, editorial, u, limit = 8)
        val ids = picks.map { it.id }
        assertEquals(algo.first().id, ids.first())
        assertTrue("descoberta editorial entra no meio", other.id in ids)
        assertFalse("já visto não entra", seen.id in ids)
        assertTrue("título amado já está no algoritmo ou entra sem duplicar", ids.count { it == loved.id } <= 1)
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(picks.size <= 8)
    }

    @Test
    fun picksSkipSeenAndDoNotDuplicateEditorialTitleAlreadyInAlgorithm() {
        val now = 1_800_000_000_000L
        val u = tasteUser(now)
        val algo = listOf(meta(loved.id, loved.name, "Ação"), other)
        val editorial = listOf(HomeRow("Lançamentos: filmes", listOf(other, meta("tt3000001", "Extra", "Ação"))))
        val picks = HomeCurator.picks(algo, editorial, u, limit = 10)
        assertEquals(listOf(other.id, "tt3000001"), picks.map { it.id })
    }

    @Test
    fun withoutEditorialFallsBackToPersonalizedAddonRows() {
        val now = 1_800_000_000_000L
        val u = tasteUser(now)
        val addon = listOf(HomeRow("Populares do add-on", listOf(seen, other)))
        val feed = HomeCurator.feed(emptyList(), addon, u, now)
        assertEquals(1, feed.size)
        assertEquals(listOf(other.id), feed[0].items.map { it.id })
        assertTrue(HomeCurator.isTrending(HomeRow("Em alta: séries", emptyList())))
        assertFalse(HomeCurator.isTrending(HomeRow("Lançamentos: séries", emptyList())))
    }
}
