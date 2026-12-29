package com.lumen.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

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
    private const val FAIL_TTL_MS = 60_000L
    private const val MAX_FAILED = 256

    private var prefs: android.content.SharedPreferences? = null
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val inFlight = SingleFlight<String, String?>()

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
        // Palavras comuns de sinopses longas (mantêm a detecção de inglês confiável em textos grandes).
        "about", "after", "all", "also", "any", "be", "because", "been", "before", "can", "could", "did",
        "do", "does", "each", "even", "every", "find", "get", "go", "had", "has", "have", "her", "here",
        "him", "how", "if", "just", "like", "made", "make", "many", "may", "more", "most", "not", "now",
        "other", "our", "over", "own", "said", "same", "see", "she", "should", "so", "some", "such",
        "take", "than", "their", "them", "then", "there", "these", "those", "through", "time", "too",
        "two", "very", "want", "way", "well", "were", "what", "when", "where", "which", "who", "would",
        "year", "years", "people", "young", "old", "new", "own", "only", "back", "still", "against",
        "between", "during", "without", "around", "another", "being", "both", "down", "off", "again",
        "further", "once", "under", "until", "while", "because", "against", "family", "father", "mother",
        "daughter", "son", "brother", "sister", "wife", "husband", "friend", "friends", "team", "group",
        "police", "school", "town", "city", "country", "government", "company", "help", "save", "stop",
        "discover", "discovered", "finds", "found", "tries", "try", "keep", "keeps", "turn", "turns",
        "become", "becomes", "leave", "leaves", "come", "comes", "goes", "going", "gets", "got", "knows",
        "think", "thinks", "seems", "feels", "realizes", "decides", "begins", "starts", "start", "ends",
        "must", "can", "cannot", "will", "won't", "don't", "doesn't", "didn't", "isn't", "aren't", "wasn't",
        "were", "we", "us", "use", "used", "using", "work", "works", "working", "live", "lives", "living",
        "years", "days", "night", "days", "days", "until", "upon", "near", "far", "away", "together",
        "alone", "again", "never", "always", "everything", "something", "anything", "nothing", "everyone",
        "someone", "anyone", "noone", "nothing",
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

    private val WORD_RE = Regex("[^a-z']+")
    private val shortEnglish = setOf("up", "it", "flow")

    /** Parece inglês? Cobre títulos curtos, sinopses e nomes de episódios. */
    fun looksEnglish(text: String): Boolean {
        val raw = text.trim()
        if (raw.isEmpty()) return false
        // Nomes com versão consagrada no Brasil: só traduz se o dicionário mudar o texto.
        val curated = Titles.curatedTitle(raw)
        if (curated != null) return SearchRank.norm(curated) != SearchRank.norm(raw)
        if (looksPortuguese(raw)) return false
        val words = raw.lowercase().split(WORD_RE).filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        var hits = 0
        for (w in words) if (w in englishWords) hits++
        val ratio = hits.toDouble() / words.size
        if (words.size >= 3) return hits >= 2 && ratio >= 0.12
        if (words.size == 2) return hits >= 1
        // Uma palavra só: só arrisca com títulos claramente em inglês, nunca nomes próprios curtos.
        if (words[0] in shortEnglish) return false
        return words[0] in englishWords
    }

    private fun key(text: String) = "t" + text.hashCode().toString() + "_" + text.length

    fun cached(text: String): String? {
        Titles.curatedTitle(text)?.let { return it }
        return prefs?.getString(key(text), null)
    }

    private fun recentlyFailed(k: String): Boolean {
        val t = failedAt[k] ?: return false
        if (System.currentTimeMillis() - t < FAIL_TTL_MS) return true
        failedAt.remove(k, t)
        return false
    }

    private fun markFailed(k: String) {
        val now = System.currentTimeMillis()
        failedAt[k] = now
        if (failedAt.size > MAX_FAILED) {
            failedAt.forEach { (key, t) -> if (now - t >= FAIL_TTL_MS) failedAt.remove(key, t) }
        }
    }

    /** Chama o serviço de tradução. Devolve null se não deu certo (o texto original continua na tela). */
    suspend fun translate(text: String): String? {
        Titles.curatedTitle(text)?.let { return it }
        cached(text)?.let { return it }
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return null
        val k = key(text)
        if (recentlyFailed(k)) return null
        // Pedidos simultâneos do mesmo texto compartilham uma única chamada.
        return inFlight.run(k) {
            cached(text)?.let { return@run it }
            if (recentlyFailed(k)) return@run null
            // Textos longos (sinopses completas) vão em blocos: assim nenhum pedaço é
            // cortado pelo limite do serviço e o resultado final cobre o texto inteiro.
            val parts = ArrayList<String>()
            for (piece in chunks(clean, GOOGLE_CHUNK)) {
                val translated = translateChunk(piece)
                if (translated.isNullOrBlank()) {
                    markFailed(k)
                    return@run null
                }
                parts += translated.trim()
            }
            val out = parts.joinToString(" ").replace(Regex("\\s+"), " ").trim().ifEmpty { null }
            if (out == null) {
                markFailed(k)
                return@run null
            }
            failedAt.remove(k)
            prefs?.edit()?.putString(k, out)?.apply()
            out
        }.getOrNull()
    }

    private const val GOOGLE_CHUNK = 800
    private const val MYMEMORY_CHUNK = 400

    private suspend fun translateChunk(text: String): String? {
        google(text)?.let { return it }
        if (text.length <= MYMEMORY_CHUNK) return myMemory(text)
        val parts = ArrayList<String>()
        for (piece in chunks(text, MYMEMORY_CHUNK)) {
            val t = myMemory(piece) ?: return null
            parts += t.trim()
        }
        return parts.joinToString(" ")
    }

    /** Divide em blocos de até [maxChars], preferindo fim de frase e depois espaço. */
    private fun chunks(text: String, maxChars: Int): List<String> {
        if (text.length <= maxChars) return listOf(text)
        val out = ArrayList<String>()
        var i = 0
        val n = text.length
        while (i < n) {
            var end = minOf(i + maxChars, n)
            if (end < n) {
                val window = text.substring(i, end)
                val stop = maxOf(window.lastIndexOf(". "), window.lastIndexOf("! "), window.lastIndexOf("? "))
                val comma = window.lastIndexOf(", ")
                val space = window.lastIndexOf(' ')
                val cut = when {
                    stop >= maxChars / 2 -> stop + 1
                    space >= maxChars / 2 -> space
                    comma >= maxChars / 2 -> comma + 1
                    else -> maxChars
                }
                end = i + cut
            }
            val piece = text.substring(i, end).trim()
            if (piece.isNotEmpty()) out += piece
            i = end
            while (i < n && text[i].isWhitespace()) i++
        }
        return out
    }

    private suspend fun google(text: String): String? = try {
        withTimeoutOrNull(8_000) {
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
    } catch (e: CancellationException) {
        throw e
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
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
}
