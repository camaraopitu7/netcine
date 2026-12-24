package com.lumen.app

import java.util.concurrent.ConcurrentHashMap

/**
 * Métricas leves de tempo (em memória) para acompanhar a sensação de rapidez:
 * primeira fileira da Home, primeiro vídeo tocável, latência dos add-ons,
 * resolução de trailers etc. Não guarda histórico: cada métrica tem contador,
 * média, mínimo, máximo e último valor. O [sink] recebe uma linha curta por
 * amostra (o app liga no Logcat; testes podem coletar em memória).
 */
object PerfMetrics {
    private class Stat {
        var count: Long = 0L
        var total: Long = 0L
        var min: Long = Long.MAX_VALUE
        var max: Long = 0L
        var last: Long = 0L
    }

    private val stats = ConcurrentHashMap<String, Stat>()

    /** Recebe "nome=valor ms" a cada amostra. Pode ser trocado em testes. */
    @Volatile
    var sink: ((String) -> Unit)? = null

    fun record(name: String, ms: Long) {
        val v = ms.coerceAtLeast(0L)
        val s = stats.computeIfAbsent(name) { Stat() }
        synchronized(s) {
            s.count++
            s.total += v
            if (v < s.min) s.min = v
            if (v > s.max) s.max = v
            s.last = v
        }
        sink?.invoke("$name=${v}ms")
    }

    inline fun <T> timed(name: String, block: () -> T): T {
        val start = System.nanoTime()
        try {
            return block()
        } finally {
            record(name, (System.nanoTime() - start) / 1_000_000L)
        }
    }

    suspend fun <T> measured(name: String, block: suspend () -> T): T {
        val start = System.nanoTime()
        try {
            return block()
        } finally {
            record(name, (System.nanoTime() - start) / 1_000_000L)
        }
    }

    fun snapshot(): Map<String, String> = stats.mapValues { (_, s) ->
        synchronized(s) {
            val avg = if (s.count > 0) s.total / s.count else 0L
            "n=${s.count} avg=${avg} min=${s.min} max=${s.max} last=${s.last}"
        }
    }

    fun reset() {
        stats.clear()
    }
}
