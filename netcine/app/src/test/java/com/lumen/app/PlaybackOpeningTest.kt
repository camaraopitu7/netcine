package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Abertura do player: spinner curto na tela preta e troca suave para a reprodução. */
class PlaybackOpeningTest {
    @Test
    fun spinnerCoversOnlyTheShortRemainderOfTheOpening() {
        assertEquals(PlaybackOpening.MIN_SPINNER_MS, PlaybackOpening.remainingSpinnerMs(0L))
        assertEquals(PlaybackOpening.MIN_SPINNER_MS - 120L, PlaybackOpening.remainingSpinnerMs(120L))
        assertEquals(0L, PlaybackOpening.remainingSpinnerMs(PlaybackOpening.MIN_SPINNER_MS))
        assertEquals(0L, PlaybackOpening.remainingSpinnerMs(5_000L))
        // Relógio negativo (não deveria acontecer) não vira espera longa.
        assertEquals(PlaybackOpening.MIN_SPINNER_MS, PlaybackOpening.remainingSpinnerMs(-500L))
    }

    @Test
    fun openingTimingIsShortEnoughNotToDelayPlayback() {
        assertTrue(PlaybackOpening.MIN_SPINNER_MS in 150L..400L)
        assertTrue(PlaybackOpening.FADE_MS in 120..320)
    }
}
