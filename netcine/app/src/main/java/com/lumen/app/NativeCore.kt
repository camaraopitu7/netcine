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
        if (loaded) {
            val r = try { rankStreamsNative(json) } catch (e: Throwable) { null }
            if (r != null) return r
        }
        return KotlinFallback.rankStreams(json)
    }

    fun dedupeMetas(json: String): String {
        if (loaded) {
            val r = try { dedupeMetasNative(json) } catch (e: Throwable) { null }
            if (r != null) return r
        }
        return KotlinFallback.dedupeMetas(json)
    }
}

internal object KotlinFallback {
    fun rankStreams(json: String): String {
        val arr = try { JSONArray(json) } catch (e: Exception) { return "[]" }
        val seen = HashSet<String>()
        val scored = ArrayList<Pair<Int, JSONObject>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url").trim()
            if (!(url.startsWith("http://") || url.startsWith("https://"))) continue
            if (!seen.add(url)) continue
            val text = (o.optString("name") + " " + o.optString("title") + " " + o.optString("description")).lowercase()
            val res = when {
                "2160" in text || "4k" in text -> 2160
                "1080" in text -> 1080
                "720" in text -> 720
                "480" in text -> 480
                else -> 0
            }
            val dubbed = listOf("dublado", "dual", "pt-br", "ptbr", "dub pt", "audio pt").any { it in text }
            val ad = listOf("audiodescri", "audio descri", "audio-descri", "descriptive audio").any { it in text }
            var s = when (res) { 2160 -> 380; 1080 -> 400; 720 -> 300; 480 -> 150; else -> 120 }
            if (dubbed) s += 1000
            if (o.optBoolean("notWebReady")) s -= 300
            o.put("quality", when (res) { 2160 -> "4K"; 1080 -> "1080p"; 720 -> "720p"; 480 -> "480p"; else -> "" })
            o.put("dubbed", dubbed)
            o.put("audioDescription", ad)
            o.put("score", s)
            scored.add(Pair(s, o))
        }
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
