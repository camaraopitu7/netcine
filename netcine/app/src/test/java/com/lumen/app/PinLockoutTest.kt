package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinLockoutTest {
    @Test
    fun firstFailuresAreFreeOfLockout() {
        for (f in 0 until PinLockout.FREE_ATTEMPTS) {
            assertEquals(0L, PinLockout.lockMsAfter(f))
            assertEquals(0L, PinLockout.lockUntil(f, 1_000L))
        }
    }

    @Test
    fun lockStartsAtThirtySecondsAndDoublesUpToCap() {
        assertEquals(30_000L, PinLockout.lockMsAfter(5))
        assertEquals(60_000L, PinLockout.lockMsAfter(6))
        assertEquals(120_000L, PinLockout.lockMsAfter(7))
        assertEquals(240_000L, PinLockout.lockMsAfter(8))
        assertEquals(480_000L, PinLockout.lockMsAfter(9))
        assertEquals(900_000L, PinLockout.lockMsAfter(10))
        assertEquals(PinLockout.MAX_LOCK_MS, PinLockout.lockMsAfter(11))
        assertEquals(PinLockout.MAX_LOCK_MS, PinLockout.lockMsAfter(10_000))
    }

    @Test
    fun remainingTimeNeverNegative() {
        assertEquals(25_000L, PinLockout.remainingMs(125_000L, 100_000L))
        assertEquals(0L, PinLockout.remainingMs(100_000L, 125_000L))
        assertTrue(PinLockout.lockUntil(5, 1_000L) == 31_000L)
    }
}
