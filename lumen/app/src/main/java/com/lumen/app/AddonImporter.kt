package com.lumen.app

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Lê um arquivo baixado no navegador e extrai os links de add-on.
 *
 * Aceita:
 *  - arquivo JSON do add-on (com transportUrl/manifestUrl/url),
 *  - backup de add-ons do Stremio (lista com vários add-ons),
 *  - página HTML salva do site do add-on (procura links stremio:// e manifest.json),
 *  - um simples arquivo de texto com um ou mais links.
 */
object AddonImporter {
    private val KEYS = setOf(
        "transporturl", "manifesturl", "url", "addonurl", "installurl",
        "stremio", "link", "href",
    )

    private val URL_RE = Regex("""(?:stremio:(?://)?|https?://)[^\s"'<>\\]+""", RegexOption.IGNORE_CASE)

    fun extract(text: String): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()

        val out = LinkedHashSet<String>()
        if (clean.startsWith("{") || clean.startsWith("[")) {
            runCatching { JSONTokener(clean).nextValue() }.getOrNull()?.let { scan(it, out, 0) }
        }

        // Se o JSON não trouxe nenhum link (ou o arquivo não é JSON), procura
        // links no texto/HTML. Também serve para páginas salvas do navegador.
        if (out.isEmpty()) {
            val plain = clean
                .replace("\\/", "/")
                .replace("&amp;", "&")
                .replace("&#x2F;", "/")
                .replace("&#47;", "/")
            URL_RE.findAll(plain).forEach { m ->
                val u = m.value.trimEnd('.', ',', ';', ')', ']', '}', '\\')
                if (u.startsWith("stremio:", true) || u.contains("manifest.json", true)) out += u
            }
        }

        return out
            .map { it.trim() }
            .filter { it.length in 8..2000 }
            .distinct()
            .take(50)
    }

    private fun scan(value: Any?, out: MutableSet<String>, depth: Int) {
        if (depth > 6) return
        when (value) {
            is JSONObject -> {
                val keys = value.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = value.opt(k)
                    if (v is String && k.lowercase() in KEYS && looksLikeUrl(v)) {
                        out += v.trim()
                    } else {
                        scan(v, out, depth + 1)
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until value.length()) scan(value.opt(i), out, depth + 1)
            }
            is String -> {
                if (looksLikeUrl(value) &&
                    (value.startsWith("stremio:", true) || value.contains("manifest.json", true))
                ) {
                    out += value.trim()
                }
            }
        }
    }

    private fun looksLikeUrl(s: String): Boolean {
        val v = s.trim()
        return v.startsWith("stremio:", true) ||
            v.startsWith("http://", true) ||
            v.startsWith("https://", true)
    }
}
