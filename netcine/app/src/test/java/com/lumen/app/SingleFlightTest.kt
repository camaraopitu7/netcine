package com.lumen.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Chamadas concorrentes para a mesma chave compartilham uma única execução. */
class SingleFlightTest {
    @Test
    fun concurrentCallsForTheSameKeyRunOnceAndShareTheResult() = runBlocking {
        val flights = SingleFlight<String, String>()
        val runs = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        // UNDISPATCHED: cada chamada entra e fica esperando o líder antes da
        // próxima começar, sem depender de sleep para vencer a corrida.
        val calls = (1..20).map {
            async(start = CoroutineStart.UNDISPATCHED) {
                flights.run("k") {
                    runs.incrementAndGet()
                    gate.await()
                    "valor"
                }
            }
        }
        gate.complete(Unit)
        val results = calls.awaitAll()
        assertEquals(1, runs.get())
        assertTrue(results.all { it.getOrNull() == "valor" })
    }

    @Test
    fun differentKeysRunIndependentlyAndCompletedKeysCanRunAgain() = runBlocking {
        val flights = SingleFlight<String, Int>()
        val runs = AtomicInteger()
        val a = flights.run("a") { runs.incrementAndGet(); 1 }
        val b = flights.run("b") { runs.incrementAndGet(); 2 }
        assertEquals(1, a.getOrNull())
        assertEquals(2, b.getOrNull())
        assertEquals(2, runs.get())
        // Depois de terminar, a mesma chave pode ser consultada de novo.
        val again = flights.run("a") { runs.incrementAndGet(); 3 }
        assertEquals(3, again.getOrNull())
        assertEquals(3, runs.get())
    }

    @Test
    fun failureIsSharedWhileInFlightAndRetriedByTheNextCall() = runBlocking {
        val flights = SingleFlight<String, String>()
        val runs = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val failure = IllegalStateException("falhou")
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            flights.run("k") {
                runs.incrementAndGet()
                gate.await()
                throw failure
            }
        }
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            flights.run("k") { runs.incrementAndGet(); "não deveria rodar" }
        }
        gate.complete(Unit)
        val r1 = first.await()
        val r2 = second.await()
        assertSame(failure, r1.exceptionOrNull())
        assertSame(failure, r2.exceptionOrNull())
        assertEquals(1, runs.get())
        // A chave foi liberada: uma nova tentativa executa de novo.
        val retry = flights.run("k") { runs.incrementAndGet(); "ok" }
        assertEquals("ok", retry.getOrNull())
        assertEquals(2, runs.get())
    }

    @Test
    fun cancelledLeaderLetsWaitingCallerTakeOver() = runBlocking {
        val flights = SingleFlight<String, String>()
        val leader = launch(start = CoroutineStart.UNDISPATCHED) {
            flights.run("k") {
                delay(10_000)
                "nunca"
            }
        }
        val follower = async(start = CoroutineStart.UNDISPATCHED) {
            flights.run("k") { "assumiu" }
        }
        leader.cancelAndJoin()
        assertEquals("assumiu", follower.await().getOrNull())
    }

    @Test
    fun cancellingTheFollowerDoesNotCancelTheLeader() = runBlocking {
        val flights = SingleFlight<String, String>()
        val release = CompletableDeferred<Unit>()
        val leader = async(start = CoroutineStart.UNDISPATCHED) {
            flights.run("k") {
                release.await()
                "líder"
            }
        }
        val follower = launch(start = CoroutineStart.UNDISPATCHED) {
            flights.run("k") { "não deveria rodar" }
        }
        follower.cancelAndJoin()
        release.complete(Unit)
        assertEquals("líder", leader.await().getOrNull())
        assertTrue(follower.isCancelled)
    }
}
