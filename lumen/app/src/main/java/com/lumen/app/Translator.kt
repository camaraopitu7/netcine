package com.lumen.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Traduz para português do Brasil os textos que os add-ons entregam em inglês
 * (sinopses, títulos de episódios). Textos que já estão em português não são tocados.
 * O resultado fica guardado no aparelho, então cada texto é traduzido uma vez só.
 *
 * Usa dois serviços públicos em sequência: primeiro o endpoint leve do Google
 * Tradutor (o mesmo usado por extensões do navegador), depois o MyMemory como
 * reserva. Se os dois falharem, o app segue com o texto original e tenta de novo
 * mais tarde, sem travar a tela.
 */
object Translator {
    private var prefs: android.content.SharedPreferences? = null
    private val failedAt = HashMap<String, Long>()

    fun init(context: Context) {
        if (prefs == null) prefs = context.getSharedPreferences("lumen_tr", Context.MODE_PRIVATE)
    }

    private val englishWords = setOf(
        "the", "and", "of", "to", "in", "is", "his", "her", "with", "for", "that", "on", "as", "at", "by",
        "an", "from", "they", "who", "when", "after", "while", "their", "it", "he", "she", "are", "was",
        "has", "into", "him", "must", "but", "this", "will", "out", "up", "one", "new", "life", "your", "you",
    )

    /** Parece inglês? Exige pelo menos 3 palavras e uma boa fração de palavras comuns do inglês. */
    fun looksEnglish(text: String): Boolean {
        val words = text.lowercase().split(Regex("[^a-z']+")).filter { it.isNotEmpty() }
        if (words.size < 3) return false
        val hits = words.count { it in englishWords }
        return hits.toDouble() / words.size >= 0.2
    }

    private fun key(text: String) = "t" + text.hashCode().toString() + "_" + text.length

    fun cached(text: String): String? = prefs?.getString(key(text), null)

    /** Chama o serviço de tradução. Devolve null se não deu certo (o texto original continua na tela). */
    suspend fun translate(text: String): String? {
        cached(text)?.let { return it }
        val k = key(text)
        val now = System.currentTimeMillis()
        failedAt[k]?.let { if (now - it < 60_000L) return null }
        val src = text.take(900)
        val out = google(src) ?: myMemory(src.take(450))
        if (out.isNullOrBlank()) {
            failedAt[k] = now
            return null
        }
        failedAt.remove(k)
        prefs?.edit()?.putString(k, out)?.apply()
        return out
    }

    private suspend fun google(text: String): String? = try {
        withTimeoutOrNull(6_000) {
            val q = Uri.encode(text)
            val body = Http.get(
                "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=pt-BR&q=$q",
                retries = 1,
            )
            val arr = JSONArray(body)
            val first = arr.opt(0)
            val out = when (first) {
                is JSONArray -> first.optString(0)
                is String -> first
                else -> ""
            }
            out.trim().ifEmpty { null }
        }
    } catch (_: Throwable) {
        null
    }

    private suspend fun myMemory(text: String): String? = try {
        withTimeoutOrNull(6_000) {
            val q = Uri.encode(text)
            val body = Http.get(
                "https://api.mymemory.translated.net/get?q=$q&langpair=en|pt-BR",
                retries = 1,
            )
            val out = JSONObject(body).optJSONObject("responseData")?.optString("translatedText").orEmpty().trim()
            if (out.isEmpty() || out.startsWith("MYMEMORY WARNING", true)) null else out
        }
    } catch (_: Throwable) {
        null
    }
}
