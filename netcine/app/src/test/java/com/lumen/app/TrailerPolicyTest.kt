package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regras puras de seleção de trailer: idioma, título certo e rejeição de conteúdo errado. */
class TrailerPolicyTest {
    private fun clip(
        id: String,
        title: String,
        description: String? = null,
        duration: Int = 130,
        language: String? = null,
        owner: String = "Filmow",
        verified: Boolean = true,
        views: Long = 10L,
        audioPtBr: Boolean = false,
    ) = TrailerClip(
        id = id,
        title = title,
        sourceTitle = title,
        description = description,
        durationSeconds = duration,
        source = "Dailymotion",
        language = language,
        owner = owner,
        verified = verified,
        views = views,
        audioPtBr = audioPtBr,
    )

    @Test
    fun untrustedDubbedChannelIsRejectedAndOfficialDubbedBeatsOriginal() {
        val untrusted = clip(
            "dm:dub", "Duna Trailer Dublado", language = "en", owner = "Canal Pequeno",
            verified = false, views = 12,
        )
        assertFalse(TrailerPolicy.clipRelevant(listOf("Duna", "Dune"), untrusted, "2021", false))
        val officialDub = clip(
            "dm:official-dub", "Duna Trailer Dublado", language = "pt",
            owner = "Filmow", verified = true,
        )
        val original = clip(
            "dm:orig", "Duna Official Trailer", language = "en", owner = "Warner Bros",
            verified = true, views = 5_000_000,
        )
        val aliases = listOf("Duna", "Dune")
        val ranked = TrailerPolicy.bestLanguageClips(
            TrailerPolicy.rankedRelevant(listOf(original, officialDub), aliases, "2021", false) { true },
        )
        assertEquals("dm:official-dub", ranked.first().id)
        assertTrue(TrailerPolicy.isDubbed(ranked.first()))
        assertEquals(3, TrailerPolicy.languageTier(ranked.first()))
    }

    @Test
    fun originalIsAcceptedAsFallbackWhenNoDubbedExists() {
        val original = clip(
            "dm:orig", "Oppenheimer - Official Trailer", language = "en",
            owner = "Filmow", verified = true, views = 4,
        )
        val aliases = listOf("Oppenheimer")
        assertTrue(TrailerPolicy.clipRelevant(aliases, original, "2023", false))
        val ranked = TrailerPolicy.bestLanguageClips(
            TrailerPolicy.rankedRelevant(listOf(original), aliases, "2023", false) { true },
        )
        assertEquals(1, ranked.size)
        assertEquals("dm:orig", ranked.first().id)
        assertEquals(1, TrailerPolicy.languageTier(ranked.first()))
        assertFalse(TrailerPolicy.isDubbed(ranked.first()))
    }

    @Test
    fun untrustedChannelWithLowViewsIsRejected() {
        val fromSmallChannel = clip(
            "dm:small", "Jurassic Park Trailer Dublado", owner = "x9i4hg6",
            verified = false, views = 37,
        )
        assertFalse(TrailerPolicy.isOfficialTrailerSource(fromSmallChannel))
        assertFalse(TrailerPolicy.clipRelevant(listOf("Jurassic Park"), fromSmallChannel, "1993", false))
        assertEquals(3, TrailerPolicy.languageTier(fromSmallChannel))
    }

    @Test
    fun tvChannelNarrationAndPromoAreRejectedEvenWhenVerified() {
        val aliases = listOf("Duna")
        val tvChannel = clip(
            "dm:tv", "Duna Trailer Dublado", owner = "Record TV", verified = true,
        )
        val narration = clip(
            "dm:nar", "Duna Trailer Dublado | Narração", owner = "Filmow", verified = true,
        )
        val descNarration = clip(
            "dm:nar-desc", "Duna Trailer Dublado", owner = "Filmow", verified = true,
            description = "Chamada de TV com narração e locução do canal.",
        )
        val tvCall = clip(
            "dm:chamada", "Duna Trailer | Chamada da Record", owner = "Filmow", verified = true,
        )
        assertFalse(TrailerPolicy.isOfficialTrailerSource(tvChannel))
        listOf(tvChannel, narration, descNarration, tvCall).forEach { c ->
            assertFalse(c.id, TrailerPolicy.clipRelevant(aliases, c, "2021", false))
        }
    }

    @Test
    fun languagePriorityIsDubbedThenPortugueseThenOriginalWithoutSpanish() {
        val dubbed = clip("dm:1", "Matrix Trailer Dublado")
        val ptSub = clip("dm:2", "Matrix Trailer Legendado", language = "pt")
        val original = clip("dm:3", "Matrix Official Trailer", language = "en")
        val spanish = clip("dm:4", "Matrix Tráiler Oficial en Español", language = "es")
        val ordered = TrailerPolicy.bestLanguageClips(listOf(original, spanish, ptSub, dubbed))
        assertEquals(listOf("dm:1", "dm:2", "dm:3"), ordered.map { it.id })
        assertEquals(-1, TrailerPolicy.languageTier(spanish))
        assertFalse(TrailerPolicy.clipRelevant(listOf("Matrix"), spanish, "1999", false))
    }

    @Test
    fun parodyFanEditAndSummaryAreRejected() {
        val aliases = listOf("Duna")
        val parody = clip("dm:p", "Duna Trailer Paródia")
        val fanEdit = clip("dm:f", "Duna Fan Edit Trailer")
        val summary = clip("dm:s", "Duna Resumo do Filme")
        val reaction = clip("dm:r", "Duna Trailer Reação")
        listOf(parody, fanEdit, summary, reaction).forEach { c ->
            assertFalse(c.id, TrailerPolicy.clipRelevant(aliases, c, "2021", false))
        }
    }

    @Test
    fun wrongTitleWrongYearAndWrongPartAreRejected() {
        assertFalse(
            TrailerPolicy.clipRelevant(
                listOf("Duna"), clip("dm:x", "Duna: Parte Dois Trailer Oficial"), "2021", false,
            ),
        )
        assertFalse(
            TrailerPolicy.clipRelevant(
                listOf("Duna"), clip("dm:y", "Duna Trailer Oficial 1984"), "2021", false,
            ),
        )
        assertFalse(
            TrailerPolicy.clipRelevant(
                listOf("Duna"), clip("dm:z", "Interestelar Trailer Oficial"), "2014", false,
            ),
        )
    }

    @Test
    fun clickbaitCharacterNameFromOtherFranchiseIsRejected() {
        val fake = clip("dm:cb", "Vingadores Trailer Dublado | Thor Loki Batman")
        assertFalse(TrailerPolicy.clipRelevant(listOf("Vingadores: Ultimato"), fake, "2019", false))
    }

    @Test
    fun spanishDetectionCoversAccentsLanguageAndWords() {
        assertTrue(TrailerPolicy.isSpanishClip(clip("dm:e1", "Película Tráiler Oficial")))
        assertTrue(TrailerPolicy.isSpanishClip(clip("dm:e2", "Avance exclusivo doblado al castellano")))
        assertTrue(TrailerPolicy.isSpanishClip(clip("dm:e3", "Duna Trailer Oficial", language = "es")))
        assertFalse(TrailerPolicy.isSpanishClip(clip("dm:e4", "Duna Trailer Dublado", language = "pt")))
    }

    @Test
    fun dubbedWithExtraTitleWordBeatsOriginal() {
        val dubbed = clip(
            "dm:dub-filme", "Duna Filme Trailer Dublado", language = "pt", owner = "Filmow",
            verified = true,
        )
        val original = clip(
            "dm:orig-filme", "Duna - Trailer Oficial", language = "en", owner = "Warner Bros",
            verified = true,
        )
        val aliases = listOf("Duna", "Dune")
        assertTrue(TrailerPolicy.clipRelevant(aliases, dubbed, "2021", false))
        val ranked = TrailerPolicy.bestLanguageClips(
            TrailerPolicy.rankedRelevant(listOf(original, dubbed), aliases, "2021", false) { true },
        )
        assertEquals("dm:dub-filme", ranked.first().id)
        assertTrue(TrailerPolicy.isDubbed(ranked.first()))
    }

    @Test
    fun unverifiedCreatorPromoInDescriptionIsRejectedButVerifiedCreatorIsKept() {
        val spam = clip(
            "dm:spam", "Duna Trailer Dublado",
            description = "Bem-Vindo ao Portal Super Filmes! Link abaixo é do nosso bot de Filmes e Séries. " +
                "INSCREVA-SE e acesse nossos canais.",
            owner = "Portal Filmes", verified = false,
        )
        assertFalse(TrailerPolicy.clipRelevant(listOf("Duna"), spam, "2021", false))
        val filmow = clip(
            "dm:filmow", "Duna: Parte 2 | Trailer 2 Dublado",
            description = "Assista ao novo trailer. Se você é fã de cinema, INSCREVA-SE! " +
                "Baixe nossos apps: Android https://goo.gl/exemplo",
            owner = "Filmow", verified = true,
        )
        assertTrue(
            TrailerPolicy.clipRelevant(
                listOf("Duna: Parte 2", "Dune: Part Two"), filmow, "2024", false,
            ),
        )
    }

    @Test
    fun introLogoVinhetaAndPropagandaTitlesAreRejected() {
        val aliases = listOf("Duna")
        listOf(
            "Duna Trailer Dublado | Intro",
            "Duna Trailer Dublado com Logotipo",
            "Duna Trailer Dublado - Vinheta",
            "Duna Trailer Dublado - Propaganda",
            "Duna Trailer Dublado (Marca d'Água)",
            "Duna Trailer Dublado - Abertura",
        ).forEachIndexed { i, title ->
            assertFalse(
                title,
                TrailerPolicy.clipRelevant(aliases, clip("dm:ruido-$i", title), "2021", false),
            )
        }
    }

    @Test
    fun dubTypoDuladoAndDuladaCountAsDubbed() {
        val dulada = clip("dm:dulada", "Duna Trailer Dulada", language = "en", owner = "adorocinema", verified = true)
        assertTrue(TrailerPolicy.hasDubMark(SearchRank.norm("Trailer Dulado")))
        assertTrue(TrailerPolicy.isDubbed(dulada))
        assertEquals(3, TrailerPolicy.languageTier(dulada))
    }

    @Test
    fun explicitBrazilianAudioFlagMarksDubbedEvenWithoutDubWord() {
        val official = clip(
            "yt:official", "Vingadores: Doutor Destino | Trailer Oficial",
            language = "pt", owner = "Marvel Brasil", verified = true, audioPtBr = true,
        )
        assertTrue(TrailerPolicy.isDubbed(official))
        assertEquals(3, TrailerPolicy.languageTier(official))
        val original = clip(
            "dm:orig", "Vingadores: Doutor Destino | Trailer Oficial",
            language = "en", owner = "Filmow", verified = true,
        )
        val ranked = TrailerPolicy.bestLanguageClips(
            TrailerPolicy.rankedRelevant(
                listOf(original, official),
                listOf("Vingadores: Doutor Destino", "Avengers: Doomsday"), "2026", false,
            ) { true },
        )
        assertEquals("yt:official", ranked.first().id)
    }

    @Test
    fun officialChannelTrailerWithoutDubWordIsDubbedUnlessMarkedLegendadoOrOriginal() {
        assertTrue(TrailerPolicy.isBrazilianOfficialChannel("Netflix Brasil", "UCc1l5mTmAv2GC_PXrBpqyKQ"))
        assertTrue(TrailerPolicy.isBrazilianOfficialChannel("Marvel Brasil e Walt Disney Studios BR", ""))
        assertTrue(TrailerPolicy.isBrazilianOfficialChannel("ingresso.com", "UC5XG4yYM-_DQ-3HPRuam76Q"))
        assertFalse(TrailerPolicy.isBrazilianOfficialChannel("Trailers em Português", "UClONba3MjCLpwVBG0sqt1cQ"))
        assertTrue(TrailerPolicy.looksDubbedByOfficialChannel("Wandinha: Temporada 2 | Trailer oficial | Netflix"))
        assertTrue(TrailerPolicy.looksDubbedByOfficialChannel("Solo Leveling em PORTUGUÊS | TRAILER OFICIAL"))
        assertFalse(TrailerPolicy.looksDubbedByOfficialChannel("A Lenda de Zelda | Trailer Oficial | Legendado"))
        assertFalse(TrailerPolicy.looksDubbedByOfficialChannel("Duna | Official Trailer"))
    }

    @Test
    fun localizedAliasMatchesTranslatedTrailerTitle() {
        val c = clip(
            "dm:x8ch8qm", "Dragon Ball Super: Super Herói Trailer Dulado",
            duration = 57, language = "en", owner = "adorocinema", verified = true,
        )
        val aliases = listOf("Dragon Ball Super: Super Hero", "Dragon Ball Super: Super-Herói")
        assertTrue(TrailerPolicy.clipRelevant(aliases, c, "2022", false))
        assertEquals(3, TrailerPolicy.languageTier(c))
    }

    @Test
    fun unverifiedSourceIsRejectedEvenWithSameTitleAndLanguage() {
        val aliases = listOf("Matrix")
        val unverified = clip("dm:u", "Matrix Trailer Dublado", owner = "Canal Comum", verified = false)
        val verified = clip("dm:v", "Matrix Trailer Dublado", owner = "Warner Bros", verified = true)
        val ranked = TrailerPolicy.bestLanguageClips(
            TrailerPolicy.rankedRelevant(listOf(unverified, verified), aliases, "1999", false) { true },
        )
        assertEquals(listOf("dm:v"), ranked.map { it.id })
    }
}
