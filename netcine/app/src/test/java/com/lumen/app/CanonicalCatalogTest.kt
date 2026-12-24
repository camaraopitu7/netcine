package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fase 5: catálogo editorial canônico (leitura, mescla na Home e robustez). */
class CanonicalCatalogTest {
    private val sample = """
        {
          "version": 1,
          "updated": "2026-12-24T06:17:00Z",
          "rows": [
            {
              "id": "em_alta_filmes",
              "title": "Em alta: filmes",
              "type": "movie",
              "items": [
                {"id": "tt21357150", "name": "Vingadores: Doutor Destino", "poster": "https://img/a.jpg", "releaseInfo": "2026", "genres": ["Ação", "Aventura"], "rating": "8.1"},
                {"id": "tt21357150", "name": "Vingadores: Doutor Destino", "poster": "https://img/b.jpg"},
                {"id": "", "name": "Sem id"},
                {"id": "tt999", "name": ""}
              ]
            },
            {
              "id": "em_alta_series",
              "title": "Em alta: séries",
              "type": "series",
              "items": [
                {"id": "tt52075430", "name": "Rauls", "type": "series", "poster": "https://img/r.jpg"}
              ]
            },
            {"title": "Vazia", "items": []}
          ]
        }
    """.trimIndent()

    @Test
    fun parsesRowsAndDropsInvalidOrDuplicateItems() {
        val rows = CanonicalCatalog.parse(sample)
        assertEquals(2, rows.size)
        assertEquals("Em alta: filmes", rows[0].title)
        assertEquals(1, rows[0].items.size)
        val movie = rows[0].items[0]
        assertEquals("tt21357150", movie.id)
        assertEquals("movie", movie.type)
        assertEquals("Vingadores: Doutor Destino", movie.name)
        assertEquals(listOf("Ação", "Aventura"), movie.genres)
        assertEquals("8.1", movie.rating)
        assertEquals("2026", movie.releaseInfo)
        assertEquals("series", rows[1].items[0].type)
    }

    @Test
    fun malformedOrEmptyJsonIsIgnoredWithoutCrashing() {
        assertTrue(CanonicalCatalog.parse("").isEmpty())
        assertTrue(CanonicalCatalog.parse("not json").isEmpty())
        assertTrue(CanonicalCatalog.parse("{}").isEmpty())
        assertTrue(CanonicalCatalog.parse("""{"rows":[{"title":"x"}]}""").isEmpty())
    }

    @Test
    fun editorialRowsGoFirstAndWinAgainstDuplicateAddonTitles() {
        val editorial = CanonicalCatalog.parse(sample)
        val addon = listOf(
            HomeRow("Filmes Populares", listOf(
                Meta(id = "tt21357150", type = "movie", name = "Vingadores: Doutor Destino", poster = "https://addon/p.jpg"),
                Meta(id = "tt777", type = "movie", name = "Outro Filme", releaseInfo = "2024"),
            )),
            HomeRow("Séries Populares", listOf(
                Meta(id = "tt888", type = "series", name = "Outra Série", releaseInfo = "2023"),
            )),
        )
        val merged = CanonicalCatalog.mergeInto(editorial, addon)
        assertEquals("Em alta: filmes", merged[0].title)
        assertEquals("Em alta: séries", merged[1].title)
        // O título repetido não aparece de novo na fileira do add-on.
        val addonRow = merged.first { it.title == "Filmes Populares" }
        assertEquals(listOf("tt777"), addonRow.items.map { it.id })
        assertEquals(4, merged.size)
        // O mesmo vale quando a Home está só com o catálogo editorial (sem add-ons).
        assertEquals(editorial.map { it.title }, CanonicalCatalog.mergeInto(editorial, emptyList()).map { it.title })
        assertFalse(CanonicalCatalog.mergeInto(editorial, addon).any { it.items.isEmpty() })
    }

    @Test
    fun toJsonRoundTripsThroughParse() {
        val rows = CanonicalCatalog.parse(sample)
        val again = CanonicalCatalog.parse(CanonicalCatalog.toJson(rows, "2026-12-24"))
        assertEquals(rows.map { it.title }, again.map { it.title })
        assertEquals(rows[0].items.map { it.id }, again[0].items.map { it.id })
        assertEquals(rows[0].items[0].genres, again[0].items[0].genres)
    }
}
