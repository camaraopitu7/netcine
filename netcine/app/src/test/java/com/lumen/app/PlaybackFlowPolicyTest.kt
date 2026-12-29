package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regras puras da abertura de vídeo e do estado do trailer nos detalhes/celular e TV. */
class PlaybackFlowPolicyTest {
    @Test
    fun trailerDetailShowsLoadingBeforeAnyResult() {
        assertEquals(
            TrailerDetailPolicy.PreviewState.LOADING,
            TrailerDetailPolicy.state(pending = true, hasClip = false),
        )
        assertFalse(TrailerDetailPolicy.showRetry(pending = true, hasClip = false))
    }

    @Test
    fun trailerDetailShowsClipWithoutRetryWhenReady() {
        assertEquals(
            TrailerDetailPolicy.PreviewState.READY,
            TrailerDetailPolicy.state(pending = false, hasClip = true),
        )
        assertFalse(TrailerDetailPolicy.showRetry(pending = false, hasClip = true))
    }

    @Test
    fun trailerDetailOffersRetryAfterMissOrFailure() {
        assertEquals(
            TrailerDetailPolicy.PreviewState.UNAVAILABLE,
            TrailerDetailPolicy.state(pending = false, hasClip = false),
        )
        assertTrue(TrailerDetailPolicy.showRetry(pending = false, hasClip = false))
    }

    @Test
    fun homeCatalogsAreLimitedSoInteractiveRequestsKeepQueueSpace() {
        assertTrue(SpeedTuning.HOME_CATALOG_CONCURRENCY in 1..6)
        assertTrue(SpeedTuning.HOME_CATALOG_CONCURRENCY < 8)
    }

    @Test
    fun backgroundTrailerWaitHasABoundDuringPlayback() {
        assertTrue(SpeedTuning.BACKGROUND_IDLE_WAIT_MS in 1_000L..6_000L)
    }
}
