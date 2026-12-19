package com.lumen.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Traduz para português do Brasil os textos que os add-ons entregam em inglês
 * (sinopses, títulos de episódios). Textos que já estão em português e títulos
 * com versão consagrada no Brasil (dicionário em [Titles]) não são tocados.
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
        if (prefs == null) prefs = AppPrefs.open(context, "netcine_tr")
    }

    private val englishWords = setOf(
        "the", "and", "of", "to", "in", "is", "his", "her", "with", "for", "that", "on", "as", "at", "by",
        "an", "from", "they", "who", "when", "after", "while", "their", "it", "he", "she", "are", "was",
        "has", "into", "him", "must", "but", "this", "will", "out", "up", "one", "new", "life", "your", "you",
        "last", "day", "man", "woman", "men", "women", "boy", "girl", "king", "queen", "lord", "lady",
        "war", "wars", "star", "stars", "dark", "night", "house", "home", "world", "game", "games",
        "love", "dead", "walking", "things", "stranger", "inside", "frozen", "lost", "black", "white", "red",
        "blue", "green", "great", "little", "big", "long", "first", "second", "third", "final", "secret",
        "secrets", "return", "returns", "rise", "fall", "falls", "begin", "begins", "beginning", "end", "ends",
        "story", "stories", "tale", "tales", "legend", "legends", "hero", "heroes", "city", "town", "school",
        "high", "mission", "impossible", "fast", "furious", "fury", "iron", "captain", "america",
        "civil", "winter", "soldier", "guardians", "galaxy", "thor", "hulk", "doctor", "strange",
        "panther", "ant", "wasp", "marvel", "super", "mario", "bros", "movie", "sonic", "hedgehog", "alien",
        "fight", "silence", "lambs", "mile", "matrix", "godfather", "pulp", "fiction",
        "breaking", "bad", "better", "call", "saul", "crown", "office", "friends", "chernobyl",
        "witcher", "mandalorian", "boys", "bear", "severance", "succession", "euphoria", "lasso", "umbrella",
        "academy", "sandman", "kingdom", "dragon", "dragons", "thrones", "flash",
        "arrow", "prison", "break", "grey", "anatomy", "rick", "morty", "south", "park", "simpsons", "family",
        "guy", "attack", "titan", "demon", "slayer", "academia", "hunter", "ball", "solo",
        "leveling", "naruto", "bleach", "pokemon", "invincible", "minecraft", "detective", "pikachu", "titanic",
        "oppenheimer", "barbie", "wicked", "wonka", "romulus", "quiet", "place", "conjuring", "thing", "lion",
        "toy", "finding", "nemo", "dory", "moana", "encanto", "coco", "soul",
        "luca", "cars", "shrek", "madagascar", "kung", "fu", "panda", "train", "ice",
        "age", "despicable", "minions", "monsters", "inc", "incredibles", "wall", "brave", "zootopia", "tangled",
        "mermaid", "beauty", "beast", "aladdin", "mulan", "hercules", "tarzan", "jungle", "book",
        "wreck", "nightmare", "before", "christmas", "corpse", "bride", "princess", "frog", "turning",
        "dinosaur", "onward", "elemental", "wish", "flow", "hunters",
    )

    private val ptStrong = setOf(
        "de", "da", "do", "das", "dos", "que", "em", "no", "na", "nos", "nas", "para", "por", "com", "sem",
        "sobre", "entre", "quando", "onde", "como", "mas", "seu", "sua", "seus", "suas", "ele", "ela", "eles",
        "elas", "voce", "ao", "aos", "pelo", "pela", "pelos", "pelas", "sao", "esta", "estao", "foi", "era",
        "tem", "mais", "muito", "tambem", "apos", "depois", "antes", "enquanto", "descobre", "precisa",
        "pode", "faz", "fazer", "vida", "mundo", "uma", "umas", "uns", "nao",
    )

    /** Texto já em português? Evita traduzir sinopses e títulos que já chegaram em pt-BR. */
    fun looksPortuguese(text: String): Boolean {
        val raw = text.trim()
        if (raw.isEmpty()) return false
        val words = SearchRank.norm(raw).split(' ').filter { it.isNotEmpty() }
        if (words.size < 2) return false
        var hits = 0
        for (w in words) if (w in ptStrong) hits++
        val accent = raw.any { it in "ãõçáéíóúâêôàÃÕÇÁÉÍÓÚÂÊÔÀ" }
        if (accent && hits >= 1) return true
        return hits >= 2 && hits.toDouble() / words.size >= 0.16
    }

    /** Parece inglês? Cobre títulos curtos, sinopses e nomes de episódios. */
    fun looksEnglish(text: String): Boolean {
        val raw = text.trim()
        if (raw.isEmpty()) return false
        // Nomes com versão consagrada no Brasil: só traduz se o dicionário mudar o texto.
        val curated = Titles.curatedTitle(raw)
        if (curated != null) return SearchRank.norm(curated) != SearchRank.norm(raw)
        if (looksPortuguese(raw)) return false
        val words = raw.lowercase().split(Regex("[^a-z']+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        var hits = 0
        for (w in words) if (w in englishWords) hits++
        if (words.size >= 3) return hits.toDouble() / words.size >= 0.18
        if (words.size == 2) return hits >= 1
        // Uma palavra só: só arrisca com títulos claramente em inglês, nunca nomes próprios curtos.
        if (words[0] in setOf("up", "it", "flow")) return false
        return words[0] in englishWords
    }

    private fun key(text: String) = "t" + text.hashCode().toString() + "_" + text.length

    fun cached(text: String): String? {
        Titles.curatedTitle(text)?.let { return it }
        return prefs?.getString(key(text), null)
    }

    /** Chama o serviço de tradução. Devolve null se não deu certo (o texto original continua na tela). */
    suspend fun translate(text: String): String? {
        Titles.curatedTitle(text)?.let { return it }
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
