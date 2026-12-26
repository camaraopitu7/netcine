package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParentalPolicyTest {

    @Test
    fun readsBrazilianAndInternationalRatings() {
        assertEquals(0, ParentalPolicy.ageFromRating("L"))
        assertEquals(0, ParentalPolicy.ageFromRating("Livre"))
        assertEquals(10, ParentalPolicy.ageFromRating("10"))
        assertEquals(12, ParentalPolicy.ageFromRating("12 anos"))
        assertEquals(14, ParentalPolicy.ageFromRating("14"))
        assertEquals(16, ParentalPolicy.ageFromRating("16"))
        assertEquals(18, ParentalPolicy.ageFromRating("18"))
        assertEquals(10, ParentalPolicy.ageFromRating("TV-PG"))
        assertEquals(14, ParentalPolicy.ageFromRating("TV-14"))
        assertEquals(18, ParentalPolicy.ageFromRating("TV-MA"))
        assertEquals(13, ParentalPolicy.ageFromRating("PG-13"))
        assertNull(ParentalPolicy.ageFromRating(""))
        assertNull(ParentalPolicy.ageFromRating(null))
    }

    @Test
    fun freeProfileAllowsEverything() {
        assertTrue(ParentalPolicy.allows("free", "18"))
        assertTrue(ParentalPolicy.allows(null, "TV-MA"))
        assertTrue(ParentalPolicy.allows("", "18"))
    }

    @Test
    fun limitBlocksOnlyTitlesAboveTheRating() {
        assertTrue(ParentalPolicy.allows("12", "L"))
        assertTrue(ParentalPolicy.allows("12", "12"))
        assertFalse(ParentalPolicy.allows("12", "14"))
        assertFalse(ParentalPolicy.allows("12", "TV-MA"))
        assertFalse(ParentalPolicy.allows("16", "18"))
        assertTrue(ParentalPolicy.allows("18", "18"))
    }

    @Test
    fun unknownRatingIsBlockedWhenThereIsALimit() {
        // Fail-closed: com limite configurado, classificação ausente/desconhecida bloqueia.
        assertFalse(ParentalPolicy.allows("10", null))
        assertFalse(ParentalPolicy.allows("10", ""))
        assertFalse(ParentalPolicy.allows("10", "desconhecida"))
        // Sem limite, nada é filtrado.
        assertTrue(ParentalPolicy.allows("free", null))
        assertTrue(ParentalPolicy.allows(null, "desconhecida"))
    }

    @Test
    fun invalidLimitIsFailClosed() {
        assertFalse(ParentalPolicy.allows("abc", "L"))
        assertFalse(ParentalPolicy.allows("99", "L"))
        assertFalse(ParentalPolicy.allows("-1", "L"))
        assertEquals(18, ParentalPolicy.limitAge("abc"))
        assertNull(ParentalPolicy.limitAge("free"))
    }

    @Test
    fun profileCreationGuard() {
        assertEquals(
            ParentalPolicy.CreateGuard.Open,
            ParentalPolicy.creationGuard(listOf(false, false), listOf("free", "free")),
        )
        assertEquals(
            ParentalPolicy.CreateGuard.RequireGuardianPin,
            ParentalPolicy.creationGuard(listOf(false, true), listOf("free", "free")),
        )
        // Controle parental configurado sem PIN bloqueia a criação até haver responsável.
        assertEquals(
            ParentalPolicy.CreateGuard.BlockedNoGuardian,
            ParentalPolicy.creationGuard(listOf(false, false), listOf("free", "14")),
        )
        assertEquals(
            ParentalPolicy.CreateGuard.RequireGuardianPin,
            ParentalPolicy.creationGuard(listOf(true), listOf("12")),
        )
        assertEquals(
            ParentalPolicy.CreateGuard.BlockedNoGuardian,
            ParentalPolicy.creationGuard(listOf(false), listOf("inválido")),
        )
    }
}
