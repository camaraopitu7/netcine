package com.lumen.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap

/**
 * Junta chamadas concorrentes para a mesma chave numa única execução.
 *
 * A primeira chamada executa [block]; quem chega enquanto ela ainda está
 * rodando espera o mesmo resultado, sem repetir rede/tradução. Falhas e
 * cancelamentos da primeira chamada são repassados aos que esperavam; se o
 * líder for cancelado, quem ainda estiver ativo tenta assumir a execução em
 * vez de falhar sem motivo. A chave é liberada ao final, então uma chamada
 * futura pode tentar de novo.
 */
class SingleFlight<K : Any, V> {
    private val inFlight = ConcurrentHashMap<K, CompletableDeferred<Result<V>>>()

    suspend fun run(key: K, block: suspend () -> V): Result<V> {
        while (true) {
            val mine = CompletableDeferred<Result<V>>()
            val previous = inFlight.putIfAbsent(key, mine)
            if (previous != null) {
                val result = try {
                    previous.await()
                } catch (e: CancellationException) {
                    // Distingue cancelamento de quem espera (propaga) do líder
                    // que sumiu sem completar (tenta de novo).
                    currentCoroutineContext().ensureActive()
                    continue
                }
                val failure = result.exceptionOrNull()
                if (failure is CancellationException) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
                return result
            }
            try {
                val value = block()
                val result = Result.success(value)
                mine.complete(result)
                return result
            } catch (e: CancellationException) {
                mine.complete(Result.failure(e))
                throw e
            } catch (e: Exception) {
                val result = Result.failure<V>(e)
                mine.complete(result)
                return result
            } catch (t: Throwable) {
                mine.complete(Result.failure(t))
                throw t
            } finally {
                inFlight.remove(key, mine)
            }
        }
    }
}
