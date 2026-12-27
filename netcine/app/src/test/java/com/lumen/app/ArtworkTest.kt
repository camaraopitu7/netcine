package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Normalização de arte por destino: miniaturas pequenas e fundos no tamanho certo. */
class ArtworkTest {
    @Test
    fun tmdbSizeDependsOnDestinationAndScreen() {
        val raw = "https://image.tmdb.org/t/p/original/abc.jpg"
        assertEquals("https://image.tmdb.org/t/p/w500/abc.jpg", Artwork.normalize(raw, "poster", tv = false))
        assertEquals("https://image.tmdb.org/t/p/w780/abc.jpg", Artwork.normalize(raw, "poster", tv = true))
        assertEquals("https://image.tmdb.org/t/p/w500/abc.jpg", Artwork.normalize(raw, "thumb", tv = false))
        assertEquals("https://image.tmdb.org/t/p/w780/abc.jpg", Artwork.normalize(raw, "thumb", tv = true))
        assertEquals("https://image.tmdb.org/t/p/w1280/abc.jpg", Artwork.normalize(raw, "background", tv = false))
        assertEquals("https://image.tmdb.org/t/p/w1280/abc.jpg", Artwork.normalize(raw, "background", tv = true))
        val thumb = Artwork.thumb("http://image.tmdb.org/t/p/original/abc.jpg")!!
        assertTrue(thumb.startsWith("https://image.tmdb.org/t/p/"))
        assertFalse(thumb.contains("/original/"))
    }

    @Test
    fun metahubBackgroundUsesLightHostAndJustwatchAcceptsBackdrops() {
        assertEquals(
            "https://live.metahub.space/background/medium/tt1234567/img",
            Artwork.normalize("//images.metahub.space/background/large/tt1234567/img", "background", tv = false),
        )
        assertEquals(
            "https://live.metahub.space/background/large/tt1234567/img",
            Artwork.normalize("//images.metahub.space/background/large/tt1234567/img", "background", tv = true),
        )
        assertEquals(
            "https://images.justwatch.com/backdrop/123/s592/img",
            Artwork.normalize("//images.justwatch.com/backdrop/123/s332/img", "thumb", tv = false),
        )
        assertEquals(
            "https://images.justwatch.com/poster/123/s718/img",
            Artwork.normalize("//images.justwatch.com/poster/123/s332/img", "poster", tv = true),
        )
    }

    @Test
    fun blankInputsReturnNullAndPlainHttpsIsPreserved() {
        assertNull(Artwork.normalize(null, "poster"))
        assertNull(Artwork.normalize("   ", "poster"))
        assertEquals("https://example.com/a.jpg", Artwork.normalize("http://example.com/a.jpg", "poster"))
        assertEquals("https://example.com/b.jpg", Artwork.normalize("//example.com/b.jpg", "background"))
    }

    @Test
    fun thumbChainPrefersBackgroundFallbacksAndDeduplicates() {
        val thumb = Artwork.chain("https://image.tmdb.org/t/p/original/abc.jpg", id = "tt1234567", kind = "thumb")
        assertTrue(thumb.first().contains("/w500/") || thumb.first().contains("/w780/"))
        // A primeira reserva de thumb é um fundo (não a capa vertical).
        assertTrue(thumb[1].contains("/background/"))
        assertTrue(thumb[1].contains("/tt1234567/"))
        assertEquals(thumb.size, thumb.distinct().size)
    }

    @Test
    fun imdbIdExtractsFromEpisodeAndPlainIds() {
        assertEquals("tt1234567", Artwork.imdbId("tt1234567"))
        assertEquals("tt1234567", Artwork.imdbId("tt1234567:2:5"))
        assertNull(Artwork.imdbId("tmdb:99"))
        assertEquals("tt1234567", Artwork.posterFallbacks("tt1234567").first().substringAfter("medium/").substringBefore("/img"))
    }
}
