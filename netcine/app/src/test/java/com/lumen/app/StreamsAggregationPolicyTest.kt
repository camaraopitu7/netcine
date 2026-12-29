package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Agregação sequencial dos add-ons de fontes: sem regressão e lote final único. */
class StreamsAggregationPolicyTest {
    private fun item(id: String) = StreamItem(
        source = "Teste",
        name = "Fonte",
        title = "",
        url = id,
        quality = "",
        dubbed = false,
        headers = emptyMap(),
    )

    @Test
    fun emitsIncreasingSnapshotsAndFinalIsAlwaysLastAndComplete() {
        var rankCalls = 0
        val agg = StreamsAggregation<String>(askedAddons = 4, adAddons = 1) { list ->
            rankCalls++
            list.map(::item)
        }

        val first = agg.record(listOf("a"), torrentsDelta = 1)!!
        assertTrue(first.first)
        assertFalse(first.last)
        assertFalse(first.result.final)
        assertEquals(4, first.result.askedAddons)
        assertEquals(1, first.result.torrents)
        assertEquals(1, first.result.pendingAd)
        assertEquals(listOf("a"), first.result.items.map { it.url })
        assertEquals(1, rankCalls)

        val failed = agg.record(null)!!
        assertFalse(failed.first)
        assertFalse(failed.last)
        assertEquals(1, failed.result.failedAddons)
        assertEquals(listOf("a"), failed.result.items.map { it.url })
        assertEquals(1, rankCalls)

        val empty = agg.record(emptyList(), isAd = true)!!
        assertFalse(empty.first)
        assertFalse(empty.last)
        assertEquals(0, empty.result.pendingAd)
        assertEquals(1, empty.result.failedAddons)
        assertEquals(listOf("a"), empty.result.items.map { it.url })
        assertEquals(1, rankCalls)

        val last = agg.record(listOf("b"))!!
        assertFalse(last.first)
        assertTrue(last.last)
        assertTrue(last.result.final)
        assertEquals(listOf("a", "b"), last.result.items.map { it.url })
        assertEquals(2, rankCalls)

        // Nenhum lote pode sair depois do final.
        assertNull(agg.record(listOf("atrasado")))
    }

    @Test
    fun adFailureClearsPendingAdAndCountsAsFailure() {
        val agg = StreamsAggregation<String>(askedAddons = 2, adAddons = 1) { list -> list.map(::item) }
        val first = agg.record(listOf("x"), isAd = false)!!
        assertEquals(1, first.result.pendingAd)
        val last = agg.record(null, isAd = true)!!
        assertTrue(last.result.final)
        assertEquals(0, last.result.pendingAd)
        assertEquals(1, last.result.failedAddons)
        assertEquals(listOf("x"), last.result.items.map { it.url })
    }
}
