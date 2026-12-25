package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fase 6: piso 720p preferencial (480p como fallback), 4K > 1080p > 720p > 480p e MovieBox. */
class QualityPolicyTest {
    private fun stream(
        url: String,
        quality: String = "",
        title: String = "",
        dubbed: Boolean = false,
        torrent: Boolean = false,
        ad: Boolean = false,
    ) = StreamItem(
        source = "Teste",
        name = "Fonte",
        title = title,
        url = url,
        quality = quality,
        dubbed = dubbed,
        headers = emptyMap(),
        audioDescription = ad,
        torrent = torrent,
    )

    @Test
    fun resolvesQualityFromLabelAndText() {
        assertEquals(2160, QualityPolicy.resolutionOf("4K"))
        assertEquals(2160, QualityPolicy.resolutionOf("", "Filme 2160p HDR"))
        assertEquals(1080, QualityPolicy.resolutionOf("1080p"))
        assertEquals(720, QualityPolicy.resolutionOf("720p"))
        assertEquals(480, QualityPolicy.resolutionOf("", "WEB 480p"))
        assertEquals(360, QualityPolicy.resolutionOf("360p"))
        assertEquals(0, QualityPolicy.resolutionOf("", "sem rótulo"))
    }

    @Test
    fun preferredFloorKeeps480AsFallbackButWaitsFor720() {
        assertTrue(QualityPolicy.meetsPreferredFloor(stream("a", "720p")))
        assertTrue(QualityPolicy.meetsPreferredFloor(stream("b", "1080p")))
        // 4K é qualidade alta: também libera a abertura e é preferido quando disponível.
        assertTrue(QualityPolicy.meetsPreferredFloor(stream("c", "4K")))
        assertFalse(QualityPolicy.meetsPreferredFloor(stream("d", "480p")))
        assertFalse(QualityPolicy.meetsPreferredFloor(stream("e", "360p")))
        // Qualidade desconhecida não bloqueia a abertura rápida.
        assertTrue(QualityPolicy.meetsPreferredFloor(stream("f")))
        // O 480p continua na política como resolução de reserva.
        assertTrue(QualityPolicy.isFallbackResolution(stream("g", "480p")))
        assertFalse(QualityPolicy.isFallbackResolution(stream("h", "720p")))
    }

    @Test
    fun ranks4kOver1080pOver720pOver480p() {
        val out = QualityPolicy.order(
            listOf(
                stream("4k", "4K", dubbed = true),
                stream("480", "480p", dubbed = true),
                stream("720", "720p", dubbed = true),
                stream("1080", "1080p", dubbed = true),
            ),
            wantsAd = false,
        )
        assertEquals(listOf("4k", "1080", "720", "480"), out.map { it.url })
    }

    @Test
    fun fourKDirectSourceIsPreferredWhenOnlyOption() {
        val out = QualityPolicy.order(
            listOf(
                stream("480", "480p", dubbed = true),
                stream("4k", "4K", dubbed = true),
            ),
            wantsAd = false,
        )
        assertEquals(listOf("4k", "480"), out.map { it.url })
    }

    @Test
    fun qualityPriorityOnlyFallsBackWhen4kIsAbsent() {
        val out = QualityPolicy.order(
            listOf(
                stream("1080", "1080p", dubbed = true),
                stream("720", "720p", dubbed = true),
                stream("480", "480p", dubbed = true),
            ),
            wantsAd = false,
        )
        assertEquals(listOf("1080", "720", "480"), out.map { it.url })
        val with4k = QualityPolicy.order(
            listOf(
                stream("1080", "1080p", dubbed = true),
                stream("4k", "4K", dubbed = true),
            ),
            wantsAd = false,
        )
        assertEquals(listOf("4k", "1080"), with4k.map { it.url })
    }

    @Test
    fun defaultFenixFlixAsksFor4k() {
        assertTrue(Repository.FENIXFLIX.contains("qualities=4k,"))
    }

    @Test
    fun dubbedPortugueseAlwaysComesFirst() {
        val out = QualityPolicy.order(
            listOf(
                stream("orig4k", "4K", dubbed = false),
                stream("pt720", "720p", dubbed = true),
                stream("orig1080", "1080p", dubbed = false),
                stream("pt480", "480p", dubbed = true),
            ),
            wantsAd = false,
        )
        // Dentro de cada idioma vale a qualidade: 4K > 1080p > 720p > 480p.
        assertEquals(listOf("pt720", "pt480", "orig4k", "orig1080"), out.map { it.url })
    }

    @Test
    fun torrent720ComesBeforeDirect480ButAfterDirect720() {
        val out = QualityPolicy.order(
            listOf(
                stream("d480", "480p", dubbed = true),
                stream("t720", "720p", dubbed = true, torrent = true),
                stream("d720", "720p", dubbed = true),
                stream("d1080", "1080p", dubbed = true),
                stream("t1080", "1080p", dubbed = true, torrent = true),
            ),
            wantsAd = false,
        )
        // 1080p > 720p > 480p; dentro da mesma qualidade, direto antes de torrent;
        // só depois de todos os ≥720p é que o 480p aparece.
        assertEquals(listOf("d1080", "t1080", "d720", "t720", "d480"), out.map { it.url })
    }

    @Test
    fun keeps480FallbackWhenNo720SourceExists() {
        val out = QualityPolicy.order(
            listOf(
                stream("s480", "480p", dubbed = true),
                stream("s360", "360p", dubbed = true),
            ),
            wantsAd = false,
        )
        assertEquals(listOf("s480", "s360"), out.map { it.url })
    }

    @Test
    fun audioDescriptionWinsWhenRequested() {
        val out = QualityPolicy.order(
            listOf(
                stream("normal", "1080p", ad = false),
                stream("ad720", "720p", ad = true),
                stream("ad480", "480p", ad = true),
            ),
            wantsAd = true,
        )
        assertEquals(listOf("ad720", "ad480", "normal"), out.map { it.url })
    }

    @Test
    fun episodeIdsKeepProviderPrefixesAndSplitSeasonEpisode() {
        assertEquals(EpisodeRef("tt123", 1, 2), EpisodeRef.parse("tt123:1:2"))
        assertEquals(EpisodeRef("tmdb:402431", 2, 5), EpisodeRef.parse("tmdb:402431:2:5"))
        // Id de filme com prefixo (uma só parte depois dos dois-pontos) não vira episódio.
        assertEquals(EpisodeRef("tmdb:402431", 1, 1), EpisodeRef.parse("tmdb:402431"))
        assertEquals("tt123", EpisodeRef.baseId("tt123:3:7"))
    }

    @Test
    fun movieBoxBase62MatchesKnownDetailPath() {
        assertEquals(
            "https://moviebox01.com/detail/ceUeBbdzpqa",
            MovieBoxSource.base62Detail("8750540417067895184"),
        )
    }

    @Test
    fun movieBoxTitleNormalizationIgnoresAccentsBracketsAndPunctuation() {
        assertEquals("heartstopper", MovieBoxSource.normTitle("Heartstopper [Portuguese]"))
        assertEquals("ainda estou aqui", MovieBoxSource.normTitle("Ainda Estou Aqui!"))
        assertEquals("i m still here", MovieBoxSource.normTitle("I'm Still Here"))
    }

    private fun subject(title: String, releaseDate: String, language: String = "en", type: Int = 1) =
        org.json.JSONObject()
            .put("title", title)
            .put("releaseDate", releaseDate)
            .put("language", language)
            .put("subjectType", type)

    @Test
    fun movieBoxMatchingRejectsSameYearButWrongTitle() {
        // "Ainda Estou Aqui" (2024) não pode casar com "Beetlejuice Beetlejuice" só pelo ano.
        assertEquals(
            -1,
            MovieBoxSource.scoreCandidate(
                subject("Beetlejuice Beetlejuice", "2024-09-06"),
                MovieBoxSource.normTitle("Ainda Estou Aqui"),
                2024,
            ),
        )
        // Já o título original em inglês, no mesmo ano, casa bem.
        val hit = MovieBoxSource.scoreCandidate(
            subject("I'm Still Here", "2025-02-07", "Portuguese, French"),
            MovieBoxSource.normTitle("I'm Still Here"),
            2025,
        )
        assertTrue(hit >= 160)
    }

    @Test
    fun movieBoxMatchingRejectsSequelFromAnotherYear() {
        // "Wicked" x "Wicked: For Good" (ano diferente): não é o mesmo filme.
        assertEquals(
            -1,
            MovieBoxSource.scoreCandidate(
                subject("Wicked: For Good", "2025-11-21"),
                MovieBoxSource.normTitle("Wicked"),
                2024,
            ),
        )
        val exact = MovieBoxSource.scoreCandidate(
            subject("Wicked [Portuguese]", "2024-11-22", "Portuguese"),
            MovieBoxSource.normTitle("Wicked"),
            2024,
        )
        assertTrue(exact >= 160)
    }

    @Test
    fun movieBoxMatchingAcceptsPortugueseLocalizedEntryWithSameYear() {
        val sc = MovieBoxSource.scoreCandidate(
            subject("Heartstopper [Portuguese]", "2022-04-22", "Portuguese", type = 2),
            MovieBoxSource.normTitle("Heartstopper"),
            2022,
        )
        assertTrue(sc >= 160)
    }

    @Test
    fun mobileSignatureCanonicalQueryDecodesAndSortsByKey() {
        assertEquals(
            "/wefeed-mobile-bff/subject-api/play-info?ep=5&se=1&subjectId=123",
            MovieBoxSource.canonicalPath(
                "https://api6.aoneroom.com/wefeed-mobile-bff/subject-api/play-info?subjectId=123&se=1&ep=5",
            ),
        )
        assertEquals(
            "/wefeed-mobile-bff/user-api/visitor-login",
            MovieBoxSource.canonicalPath("https://api6.aoneroom.com/wefeed-mobile-bff/user-api/visitor-login"),
        )
    }
}
