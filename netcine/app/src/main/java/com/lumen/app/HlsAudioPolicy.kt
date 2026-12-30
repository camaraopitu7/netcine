package com.lumen.app

import java.net.URI
import java.util.Locale

/**
 * Regras puras para playlists HLS master: lê EXT-X-MEDIA (TYPE=AUDIO) e
 * EXT-X-STREAM-INF/AUDIO, e escolhe a faixa de áudio seguindo a mesma
 * hierarquia do player (pt-BR > pt > pt-PT > idioma preferido/secundário),
 * sem confiar cegamente em DEFAULT=YES.
 */
object HlsAudioPolicy {
    data class AudioRendition(
        val groupId: String,
        val name: String,
        val language: String?,
        val uri: String?,
        val default: Boolean,
        val autoSelect: Boolean,
        val ad: Boolean,
    ) {
        val tag: String? get() = AudioLanguagePolicy.trackTag(language, name)
    }

    data class Variant(
        val url: String,
        val bandwidth: Long,
        val audioGroup: String?,
    )

    data class Master(
        val variants: List<Variant>,
        val audio: List<AudioRendition>,
    )

    private fun attrs(line: String): Map<String, String> {
        val body = line.substringAfter(':', "")
        val out = HashMap<String, String>()
        var i = 0
        while (i < body.length) {
            val eq = body.indexOf('=', i)
            if (eq < 0) break
            val key = body.substring(i, eq).trim().uppercase(Locale.ROOT)
            var j = eq + 1
            while (j < body.length && body[j] == ' ') j++
            val value: String
            if (j < body.length && body[j] == '"') {
                val end = body.indexOf('"', j + 1)
                if (end < 0) {
                    value = body.substring(j + 1)
                    j = body.length
                } else {
                    value = body.substring(j + 1, end)
                    j = end + 1
                }
            } else {
                val comma = body.indexOf(',', j)
                if (comma < 0) {
                    value = body.substring(j)
                    j = body.length
                } else {
                    value = body.substring(j, comma)
                    j = comma
                }
            }
            out[key] = value.trim()
            val next = body.indexOf(',', j)
            if (next < 0) break
            i = next + 1
        }
        return out
    }

    private fun resolve(base: String, ref: String): String =
        runCatching { URI(base.trim()).resolve(ref.trim()).toString() }.getOrElse { ref.trim() }

    /** Devolve o master quando a playlist tem variantes; null para playlist de mídia. */
    fun parse(text: String, baseUrl: String): Master? {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.none { it.startsWith("#EXT-X-STREAM-INF", true) }) return null
        val variants = ArrayList<Variant>()
        val audio = ArrayList<AudioRendition>()
        var pending: Map<String, String>? = null
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA:", true) -> {
                    val a = attrs(line)
                    if (!a["TYPE"].equals("AUDIO", true)) continue
                    val group = a["GROUP-ID"].orEmpty()
                    if (group.isEmpty()) continue
                    val name = a["NAME"].orEmpty().ifBlank { a["LANGUAGE"].orEmpty() }
                    val chars = a["CHARACTERISTICS"].orEmpty().lowercase(Locale.ROOT)
                    val ad = chars.contains("describes-video") || chars.contains("describes-punctuation") ||
                        AudioDescription.matchesTrack(name) || AudioDescription.matchesTrack(a["LANGUAGE"])
                    audio += AudioRendition(
                        groupId = group,
                        name = name,
                        language = a["LANGUAGE"]?.takeIf { it.isNotBlank() },
                        uri = a["URI"]?.takeIf { it.isNotBlank() }?.let { resolve(baseUrl, it) },
                        default = a["DEFAULT"].equals("YES", true),
                        autoSelect = a["AUTOSELECT"].equals("YES", true),
                        ad = ad,
                    )
                }
                line.startsWith("#EXT-X-STREAM-INF", true) -> {
                    pending = attrs(line)
                }
                !line.startsWith("#") && pending != null -> {
                    val a = pending
                    pending = null
                    variants += Variant(
                        url = resolve(baseUrl, line),
                        bandwidth = a["BANDWIDTH"]?.toLongOrNull() ?: 0L,
                        audioGroup = a["AUDIO"]?.takeIf { it.isNotBlank() },
                    )
                }
            }
        }
        return Master(variants, audio)
    }

    /**
     * Escolhe a faixa de áudio de um grupo: idioma preferido primeiro
     * (pt-BR > pt > pt-PT quando o perfil prefere português), faixa normal
     * antes de audiodescrição, e só então DEFAULT/AUTOSELECT como desempate.
     * Nunca devolve aleatoriamente a primeira faixa de outro idioma.
     */
    fun chooseAudio(renditions: List<AudioRendition>, preferredLang: String?): AudioRendition? {
        val withUri = renditions.filter { !it.uri.isNullOrBlank() }
        val pool = if (withUri.isNotEmpty()) withUri else renditions
        if (pool.isEmpty()) return null
        val pref = normalizeProfileAudioLang(preferredLang)
        return pool.minWithOrNull(
            compareBy<AudioRendition> { if (it.ad) 1 else 0 }
                .thenBy { r ->
                    val tag = r.tag ?: return@thenBy 90
                    AudioLanguagePolicy.preferenceRank(tag, pref, null) ?: 90
                }
                .thenBy { r -> if (r.tag != null) 0 else 1 }
                .thenBy { r -> if (r.default) 0 else 1 }
                .thenBy { r -> if (r.autoSelect) 0 else 1 }
                .thenBy { r -> r.name.lowercase(Locale.ROOT) }
                .thenBy { r -> r.language.orEmpty() },
        )
    }

    /** Variante de vídeo: maior BANDWIDTH; se o perfil prefere um idioma, prioriza grupo com esse áudio. */
    fun chooseVariant(master: Master, preferredLang: String?): Variant? {
        if (master.variants.isEmpty()) return null
        val pref = normalizeProfileAudioLang(preferredLang)
        val preferredPresent = master.variants.filter { v ->
            val g = v.audioGroup ?: return@filter false
            val group = master.audio.filter { it.groupId == g }
            val picked = chooseAudio(group, pref) ?: return@filter false
            AudioLanguagePolicy.matchesPreferred(picked.tag, picked.name, pref)
        }
        val pool = if (preferredPresent.isNotEmpty()) preferredPresent else master.variants
        return pool.maxWithOrNull(compareBy<Variant> { it.bandwidth })
    }
}
