package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Test

/** Busca: faixa de correspondência do nome vem antes de popularidade. */
class SearchRankTest {
    private fun meta(
        id: String,
        name: String,
        type: String = "movie",
        releaseInfo: String? = null,
        rating: String? = "7.5",
        votes: Long = 0L,
    ) = Meta(
        id = id,
        type = type,
        name = name,
        releaseInfo = releaseInfo,
        rating = rating,
        votes = votes,
    )

    @Test
    fun exactNameOutranksPopularTitlesThatOnlyStartWithTheQuery() {
        val results = listOf(
            meta("tt0241527", "Harry Potter e a Pedra Filosofal", releaseInfo = "2001", rating = "7.7", votes = 983_623L),
            meta("tt0295297", "Harry Potter e a Câmara Secreta", releaseInfo = "2002", rating = "7.5", votes = 790_517L),
            meta("tt1201607", "Harry Potter e as Relíquias da Morte: Parte 2", releaseInfo = "2011", rating = "8.1", votes = 1_076_381L),
            meta("tt13918446", "Harry Potter", type = "series", releaseInfo = "2026", rating = "8.1", votes = 46_375L),
        )

        val ranked = SearchRank.rank(results, "Harry Potter")

        assertEquals("tt13918446", ranked.first().id)
    }

    @Test
    fun exactHomonymsStillPreferTheMostPopularTitle() {
        val results = listOf(
            meta("tt0087182", "Duna", releaseInfo = "1984", rating = "8.0", votes = 200_000L),
            meta("tt1160419", "Duna", releaseInfo = "2021", rating = "8.0", votes = 1_000_000L),
        )

        val ranked = SearchRank.rank(results, "Duna")

        assertEquals(listOf("tt1160419", "tt0087182"), ranked.map { it.id })
    }
}
