package com.lumen.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Ponte com o núcleo em Rust (libnetcine_core.so).
 * Se a biblioteca nativa não estiver no APK, usa a versão equivalente em Kotlin.
 */
object NativeCore {
    private val loaded: Boolean = try {
        System.loadLibrary("netcine_core")
        true
    } catch (e: Throwable) {
        false
    }

    val isNativeActive: Boolean get() = loaded

    private external fun rankStreamsNative(input: String): String?
    private external fun dedupeMetasNative(input: String): String?

    fun rankStreams(json: String): String {
        // Payload acima de 4 MiB é rejeitado antes de cruzar o JNI (memória/DoS).
        if (InputLimits.isPayloadTooLarge(json)) return "[]"
        if (loaded) {
            val r = try { rankStreamsNative(json) } catch (e: Throwable) { null }
            if (r != null) return r
        }
        return KotlinFallback.rankStreams(json)
    }

    fun dedupeMetas(json: String): String {
        if (InputLimits.isPayloadTooLarge(json)) return "[]"
        if (loaded) {
            val r = try { dedupeMetasNative(json) } catch (e: Throwable) { null }
            if (r != null) return r
        }
        return KotlinFallback.dedupeMetas(json)
    }
}

internal object KotlinFallback {
    // Mesmas regras do núcleo em Rust: se a biblioteca nativa faltar no APK, o resultado é o mesmo.
    private val dubMarks = listOf(
        "dublado", "dublada", "dublagem", "pt-br", "ptbr", "dub pt", "audio pt",
        "audio em portugues", "audio portugues", "\uD83C\uDDE7\uD83C\uDDF7",
    )
    private val badMarks = listOf("hdcam", "camrip", "telesync", "hdts", "telecine", " cam ")
    private val adMarks = listOf(
        "audiodescri", "audiodescrito", "audiodescrita", "audionarra",
        "audio descri", "audio-descri", "audio descrito", "audio description", "audio-description",
        "audio described", "audio narração", "audio narracao", "áudio descrição", "áudio-descrição",
        "áudio descrito", "audio descricao", "audio-descricao", "descrição de áudio", "descricao de audio",
        "audiodescricao", "audiodescrição", "descriptive audio", "descriptive video", "descriptive version",
        "described video", "narração descritiva", "narracao descritiva", "dvs",
    )

    private fun resolution(text: String): Int = when {
        "2160" in text || "4k" in text || "uhd" in text -> 2160
        "1080" in text -> 1080
        "720" in text -> 720
        "480" in text || "576" in text -> 480
        "360" in text -> 360
        else -> 0
    }

    fun rankStreams(json: String): String {
        val arr = try { JSONArray(json) } catch (e: Exception) { return "[]" }
        val seen = HashSet<String>()
        val scored = ArrayList<Pair<Int, JSONObject>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url").trim()
            if (!(url.startsWith("http://") || url.startsWith("https://"))) continue
            if (!seen.add(url)) continue
            val text = (o.optString("name") + " " + o.optString("title") + " " + o.optString("description") + " " +
                o.optString("filename") + " " + o.optString("file")).lowercase()
            // Evidência de áudio: só `name`/`title` visíveis, nunca descrição,
            // nome de arquivo ou URL (não se adivinha idioma por caminho).
            val label = (o.optString("name") + " " + o.optString("title")).lowercase()
            val res = resolution(text)
            fun isPt(raw: String): Boolean {
                val l = raw.trim().lowercase()
                if (l.isEmpty()) return false
                if (l == "pt" || l.startsWith("pt-") || l.startsWith("pt_") || l == "ptbr" ||
                    l == "por" || l == "pob" || "portug" in l
                ) return true
                return l.split(Regex("[^a-z0-9]+")).any { it == "pt" || it == "ptbr" || it == "pob" }
            }
            val declared = ArrayList<String>()
            val rawLangs = o.opt("audioLanguages")
            when (rawLangs) {
                is JSONArray -> for (i in 0 until rawLangs.length()) {
                    declared += rawLangs.optString(i).split(',', ';', '/', '|')
                }
                is String -> declared += rawLangs.split(',', ';', '/', '|')
            }
            val declaredClean = declared.map { it.trim() }.filter { it.isNotEmpty() }
            val textDub = label.lineSequence().any { line ->
                val isSub = listOf("legenda", "subtitl", "subs").any { it in line }
                if (isSub && !listOf("dublado", "dublada", "dublagem").any { it in line }) false
                else dubMarks.any { it in line }
            }
            val explicit = o.optBoolean("dubbed", false) || o.optBoolean("adPortuguese", false)
            // Lista declarada é a autoridade: título "Dublado" não contradiz ["en"].
            val dubbed = explicit || if (declaredClean.isNotEmpty()) {
                declaredClean.any(::isPt)
            } else {
                textDub
            }
            val ad = o.optBoolean("audioDescription") || o.optBoolean("ad") || adMarks.any { it in text }
            val hdr = "hdr" in text
            val bad = badMarks.any { it in text }
            var s = when (res) { 2160 -> 460; 1080 -> 420; 720 -> 380; 480 -> 300; 360 -> 100; else -> 250 }
            if (dubbed) s += 1000
            if (hdr) s += 10
            if (bad) s -= 600
            // Direct http(s) streams play in the built-in player regardless of the
            // notWebReady hint, so it must not push a good 1080p below a 720p one.
            o.put("quality", when (res) { 2160 -> "4K"; 1080 -> "1080p"; 720 -> "720p"; 480 -> "480p"; 360 -> "360p"; else -> "" })
            o.put("dubbed", dubbed)
            o.put("audioDescription", ad)
            o.put("score", s)
            scored.add(Pair(s, o))
        }
        // sortedByDescending é estável: empates mantêm a ordem original do add-on.
        val sorted = scored.sortedByDescending { it.first }
        return JSONArray(sorted.map { it.second }).toString()
    }

    fun dedupeMetas(json: String): String {
        val arr = try { JSONArray(json) } catch (e: Exception) { return "[]" }
        val seen = HashSet<String>()
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isEmpty() || !seen.add(id)) continue
            out.put(o)
        }
        return out.toString()
    }
}
