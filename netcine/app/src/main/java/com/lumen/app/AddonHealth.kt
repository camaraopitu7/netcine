package com.lumen.app

import android.content.SharedPreferences

/** Estatísticas leves de um add-on: quantas vezes respondeu, falhou e quão rápido costuma ser. */
data class AddonStat(
    val ok: Int = 0,
    val fail: Int = 0,
    val latencyMs: Long = 0L,
    val lastOk: Long = 0L,
    val lastFail: Long = 0L,
)

/**
 * Ordena add-ons por saúde e latência observadas neste aparelho. Um add-on que
 * acabou de falhar vai para o fim por alguns minutos; os que já responderam
 * rápido ficam na frente; os ainda desconhecidos vêm logo depois dos bons,
 * preservando a ordem original (e a estabilidade do embaralhamento de cada tipo).
 */
object AddonHealthPolicy {
    /** Tempo em que uma falha recente ainda pesa contra o add-on. */
    const val BAD_TTL_MS = 10 * 60_000L

    private const val UNKNOWN_SCORE = 2_500L
    private const val FAIL_PENALTY = 350L
    private const val MAX_FAIL_PENALTY = 1_400L
    private const val EWMA_OLD = 0.6
    private const val EWMA_NEW = 0.4

    private const val TIER_GOOD = 0L
    private const val TIER_UNKNOWN = 1L
    private const val TIER_BAD = 2L

    /** Próxima estatística depois de uma chamada (sucesso atualiza a média móvel). */
    fun next(prev: AddonStat?, latencyMs: Long, ok: Boolean, now: Long): AddonStat {
        val base = prev ?: AddonStat()
        val lat = latencyMs.coerceAtLeast(0L)
        return if (ok) {
            val avg = if (base.ok == 0 || base.latencyMs <= 0L) lat
            else (base.latencyMs * EWMA_OLD + lat * EWMA_NEW).toLong()
            base.copy(
                ok = base.ok + 1,
                latencyMs = avg,
                lastOk = now,
                // Um sucesso recente apaga uma falha antiga do placar.
                fail = (base.fail - 1).coerceAtLeast(0),
            )
        } else {
            base.copy(fail = base.fail + 1, lastFail = now)
        }
    }

    /** Menor é melhor. Bom < desconhecido < falhou recentemente. */
    fun score(s: AddonStat?, now: Long): Long {
        if (s == null || (s.ok == 0 && s.fail == 0)) {
            return tier(TIER_UNKNOWN, UNKNOWN_SCORE, 0)
        }
        val recentBad = s.fail > 0 && s.lastFail > s.lastOk && now - s.lastFail < BAD_TTL_MS
        // Um add-on que nunca respondeu bem (ok=0, fail>0) continua atrás dos
        // desconhecidos mesmo depois do TTL da última falha; antes ele voltava
        // para o tier "bom" só porque a falha ficou velha.
        if (recentBad || s.ok == 0) {
            val fails = s.fail.coerceAtMost(4)
            return tier(TIER_BAD, s.latencyMs + fails * FAIL_PENALTY, s.fail)
        }
        val lat = if (s.ok > 0 && s.latencyMs > 0L) s.latencyMs else UNKNOWN_SCORE
        val penalty = minOf(s.fail * FAIL_PENALTY, MAX_FAIL_PENALTY)
        return tier(TIER_GOOD, lat + penalty, s.fail)
    }

    private fun tier(t: Long, value: Long, fails: Int): Long =
        (t shl 48) or (value.coerceIn(0L, 0xFFFF_FFFFL) shl 12) or fails.coerceIn(0, 4095).toLong()

    fun <T> sort(
        items: List<T>,
        id: (T) -> String,
        stats: Map<String, AddonStat>,
        now: Long = System.currentTimeMillis(),
    ): List<T> {
        if (items.size < 2) return items
        return items.mapIndexed { i, a -> Triple(a, score(stats[id(a)], now), i) }
            .sortedWith(compareBy<Triple<T, Long, Int>> { it.second }.thenBy { it.third })
            .map { it.first }
    }

    /** Formato compacto para SharedPreferences: "ok,fail,lat,lastOk,lastFail". */
    fun encode(s: AddonStat): String =
        "${s.ok},${s.fail},${s.latencyMs},${s.lastOk},${s.lastFail}"

    fun decode(raw: String?): AddonStat? {
        val p = raw?.split(',') ?: return null
        if (p.size < 5) return null
        return AddonStat(
            ok = p[0].toIntOrNull() ?: return null,
            fail = p[1].toIntOrNull() ?: return null,
            latencyMs = p[2].toLongOrNull() ?: return null,
            lastOk = p[3].toLongOrNull() ?: return null,
            lastFail = p[4].toLongOrNull() ?: return null,
        )
    }
}

/** Guarda as estatísticas de saúde dos add-ons nas preferências do aparelho. */
class AddonHealthStore(private val prefs: SharedPreferences) {
    private fun key(url: String) = "ah::$url"

    fun stat(url: String): AddonStat? = AddonHealthPolicy.decode(prefs.getString(key(url), null))

    /** Leitura-modificação-escrita serializada: vários add-ons respondem ao mesmo tempo. */
    @Synchronized
    fun record(url: String, latencyMs: Long, ok: Boolean, now: Long = System.currentTimeMillis()): AddonStat {
        val next = AddonHealthPolicy.next(stat(url), latencyMs, ok, now)
        prefs.edit().putString(key(url), AddonHealthPolicy.encode(next)).apply()
        return next
    }

    /** Esquece a saúde de um add-on removido para não deixar lixo em `ah::`. */
    @Synchronized
    fun remove(url: String) {
        prefs.edit().remove(key(url)).apply()
    }

    fun snapshot(urls: List<String>): Map<String, AddonStat> {
        val out = HashMap<String, AddonStat>()
        for (u in urls) stat(u)?.let { out[u] = it }
        return out
    }
}
