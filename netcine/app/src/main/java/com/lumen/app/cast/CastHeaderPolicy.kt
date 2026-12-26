package com.lumen.app.cast

import java.util.Locale

/**
 * Decide quais cabeçalhos da fonte original podem ser repassados pela ponte de
 * Cast para um destino. Cabeçalhos sensíveis (Cookie, Authorization, Referer,
 * Origin) ficam restritos ao mesmo host; hosts diferentes (CDN de segmentos,
 * chaves HLS) recebem só o que não identifica a sessão.
 */
internal object CastHeaderPolicy {
    private val ALWAYS_SKIP = setOf("host", "connection", "content-length", "range")
    private val SENSITIVE = setOf("cookie", "authorization", "proxy-authorization", "referer", "origin")

    fun filter(headers: Map<String, String>, targetHost: String, originHost: String): Map<String, String> {
        val target = targetHost.lowercase(Locale.ROOT)
        val origin = originHost.lowercase(Locale.ROOT)
        val sameHost = target.isNotEmpty() && target == origin
        val out = HashMap<String, String>()
        headers.forEach { (k, v) ->
            val lower = k.lowercase(Locale.ROOT)
            if (lower !in ALWAYS_SKIP && (sameHost || lower !in SENSITIVE)) out[k] = v
        }
        return out
    }
}
