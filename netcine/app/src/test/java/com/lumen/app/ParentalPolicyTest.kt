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
    fun unknownRatingIsNotBlocked() {
        // Sem classificação informada pelo add-on não há como adivinhar.
        assertTrue(ParentalPolicy.allows("10", null))
        assertTrue(ParentalPolicy.allows("10", ""))
        assertTrue(ParentalPolicy.allows("10", "desconhecida"))
    }
}
