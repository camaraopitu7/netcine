package com.lumen.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Normaliza manifestos HLS/DASH ANTES de o Media3 interpretá-los.
 *
 * Motivação (caso Heartstopper e afins):
 *  - `#EXT-X-MEDIA` pode trazer `LANGUAGE="pob"`, `"ptbr"`, `"und"` ou ausente, com
 *    o idioma só no `NAME` ("Português (Brasil)"). O Media3 só olha `LANGUAGE`,
 *    não entende `pob`/`ptbr` e trata `und` como indeterminado — então a faixa em
 *    português vira "desconhecida" e perde para a inglesa `DEFAULT=YES`.
 *  - O `HlsMediaPeriod` do Media3 agrupa rendições de áudio por `NAME`; duas
 *    faixas com o mesmo `NAME` e idiomas diferentes caem no mesmo `TrackGroup`
 *    e o ABR pode trocar de idioma sozinho. Nomes iguais com idiomas diferentes
 *    recebem um sufixo estável para virarem grupos separados.
 *  - No DASH, `AdaptationSet@lang` pode faltar ou vir como `und`/`pob`; o idioma
 *    pode estar só em `<Label>`. A normalização grava o código canônico que o
 *    Media3 entende.
 *
 * O texto original é preservado em todo o resto; nada aqui escolhe faixa — a
 * escolha final continua com `decideAudioSelection` (override no TrackGroup).
 */
object ManifestNormalizer {
    private const val MAX_BYTES = 4 * 1024 * 1024

    /** Só para identificar o tipo de manifesto pela URI ou pelo conteúdo. */
    internal fun looksLikeManifest(path: String?, mainUrl: String?, requestUri: String): Boolean {
        val p = path?.lowercase(Locale.ROOT).orEmpty()
        if (p.endsWith(".m3u8") || p.endsWith(".m3u") || p.endsWith(".mpd")) return true
        if (mainUrl != null && requestUri == mainUrl) return true
        return false
    }

    // ---------------------------------------------------------------- HLS

    private fun hlsAttrs(line: String): LinkedHashMap<String, String> {
        val body = line.substringAfter(':', "")
        val out = LinkedHashMap<String, String>()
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

    private fun attrEscape(v: String): String = v.replace("\"", "")

    private val unquotedHlsAttrs = setOf("TYPE", "DEFAULT", "AUTOSELECT", "FORCED", "BYTERANGE")

    private fun buildHlsLine(tag: String, attrs: Map<String, String>): String =
        tag + ":" + attrs.entries.joinToString(",") { (k, v) ->
            if (k in unquotedHlsAttrs) "$k=$v" else "$k=\"${attrEscape(v)}\""
        }

    fun normalizeHlsMaster(text: String): String {
        if (!text.contains("#EXTM3U", ignoreCase = false)) return text
        if (!text.contains("#EXT-X-STREAM-INF", ignoreCase = true)) return text
        val lines = text.split("\n").toMutableList()
        // 1) coleta tags canônicas de cada EXT-X-MEDIA de áudio
        data class MediaRef(val idx: Int, val tag: String?, val group: String, val name: String)
        val refs = ArrayList<MediaRef>()
        for ((idx, raw) in lines.withIndex()) {
            val line = raw.trim()
            if (!line.startsWith("#EXT-X-MEDIA:", true)) continue
            val a = hlsAttrs(line)
            if (!a["TYPE"].equals("AUDIO", true)) continue
            val lang = a["LANGUAGE"].orEmpty()
            val name = a["NAME"].orEmpty()
            val tag = AudioLanguagePolicy.trackTag(lang, name)
            refs += MediaRef(idx, tag, a["GROUP-ID"].orEmpty(), name)
        }
        if (refs.isEmpty()) return text
        // 2) nomes repetidos com idiomas diferentes (ou um identificado e outro
        //    não) viram nomes distintos. O Media3 agrupa rendições de áudio por
        //    NAME mesmo entre GROUP-ID diferentes; sem isso, "English" no grupo
        //    de 108p e no grupo de 720p viram um único TrackGroup e o ABR pode
        //    trocar de idioma. A comparação é global entre todas as rendições de
        //    áudio do master.
        val byGroupName = refs.groupBy { it.name.lowercase(Locale.ROOT) }
        val renamed = HashMap<Int, String>()
        for ((_, group) in byGroupName) {
            if (group.size <= 1) continue
            val tags = group.map { it.tag }.toSet()
            if (tags.size <= 1) continue
            for (r in group) {
                val suffix = r.tag ?: "und"
                renamed[r.idx] = (r.name.ifBlank { "Audio" }) + " [" + suffix + "]"
            }
        }
        // 3) reescreve só as linhas de áudio que precisam de mudança
        for (r in refs) {
            val line = lines[r.idx].trim()
            val a = hlsAttrs(line)
            var changed = false
            if (r.tag != null) {
                val canonical = r.tag
                if (a["LANGUAGE"] != canonical) {
                    a["LANGUAGE"] = canonical
                    changed = true
                }
            }
            renamed[r.idx]?.let { a["NAME"] = it; changed = true }
            if (changed) lines[r.idx] = buildHlsLine("#EXT-X-MEDIA", a)
        }
        return lines.joinToString("\n")
    }

    // ---------------------------------------------------------------- DASH

    private val adaptationRe = Regex("""<AdaptationSet\b[^>]*>[\s\S]*?</AdaptationSet>""")
    private val labelRe = Regex("""<Label\b[^>]*>([\s\S]*?)</Label>""", RegexOption.IGNORE_CASE)
    private val langAttrRe = Regex("""\blang\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val labelAttrRe = Regex("""\blabel\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)

    private fun xmlDecode(s: String): String = s
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'").trim()

    fun normalizeDashManifest(text: String): String {
        if (!text.contains("<MPD", ignoreCase = true)) return text
        return adaptationRe.replace(text) { m ->
            val block = m.value
            val openEnd = block.indexOf('>')
            if (openEnd < 0) return@replace block
            val open = block.substring(0, openEnd)
            val rest = block.substring(openEnd)
            val isAudio = Regex("""contentType\s*=\s*"audio"""", RegexOption.IGNORE_CASE).containsMatchIn(open) ||
                Regex("""mimeType\s*=\s*"audio/""", RegexOption.IGNORE_CASE).containsMatchIn(open) ||
                Regex("""mimeType\s*=\s*"audio/""", RegexOption.IGNORE_CASE).containsMatchIn(rest)
            if (!isAudio) return@replace block
            val langMatch = langAttrRe.find(open)
            val currentRaw = langMatch?.groupValues?.getOrNull(1).orEmpty()
            val currentTag = normalizeLangTag(currentRaw)
            val label = labelAttrRe.find(open)?.groupValues?.getOrNull(1)?.let(::xmlDecode)
                ?: labelRe.find(rest)?.groupValues?.getOrNull(1)?.let(::xmlDecode).orEmpty()
            val labelTag = if (label.isNotEmpty()) AudioLanguagePolicy.inferTagFromLabel(label) else null
            val target = when {
                currentTag != null && labelTag != null && primaryLangCode(currentTag) != primaryLangCode(labelTag) -> {
                    // Metadado contraditório: mantém o atributo técnico `lang`,
                    // que é a autoridade do manifesto.
                    currentTag
                }
                currentTag != null -> currentTag
                labelTag != null -> labelTag
                else -> null
            } ?: return@replace block
            val newOpen = if (langMatch != null) {
                open.replaceRange(langMatch.range, "lang=\"$target\"")
            } else {
                open + " lang=\"$target\""
            }
            newOpen + rest
        }
    }

    // ---------------------------------------------------------------- teste puro

    /** Aplica a normalização adequada ao texto (auto-detecta HLS/DASH). */
    fun normalizeManifest(text: String): String {
        val t = text.trimStart()
        return when {
            t.startsWith("#EXTM3U") -> normalizeHlsMaster(text)
            t.startsWith("<") && t.contains("<MPD", ignoreCase = true) -> normalizeDashManifest(text)
            else -> text
        }
    }

    // ---------------------------------------------------------------- DataSource

    /**
     * Envolve um DataSource.Factory: manifestos candidatos são lidos inteiros
     * (pequenos), normalizados e servidos em memória; todo o resto passa direto.
     * Manifestos nunca são cacheados aqui (o PlayerMediaCache já os exclui).
     */
    fun wrap(upstream: DataSource.Factory, mainUrl: String?): DataSource.Factory = DataSource.Factory {
        val base = upstream.createDataSource()
        object : DataSource {
            private var delegate: DataSource? = null
            private var buffer: ByteArray? = null
            private var pos = 0
            private var cachedUri: Uri? = null
            private var headers: Map<String, List<String>> = emptyMap()

            override fun addTransferListener(transferListener: TransferListener) {
                // Mantém o medidor de banda/ABR do Media3 funcionando também
                // para o DataSource envolvido.
                runCatching { base.addTransferListener(transferListener) }
            }

            override fun open(dataSpec: DataSpec): Long {
                cachedUri = dataSpec.uri
                if (!looksLikeManifest(dataSpec.uri.path, mainUrl, dataSpec.uri.toString())) {
                    buffer = null
                    delegate = base
                    return base.open(dataSpec)
                }
                val d = base
                delegate = d
                val length = d.open(dataSpec)
                headers = d.responseHeaders
                val out = ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                var total = 0L
                var tooBig = false
                while (true) {
                    val n = d.read(chunk, 0, chunk.size)
                    if (n == C.RESULT_END_OF_INPUT) break
                    total += n
                    if (total > MAX_BYTES) tooBig = true
                    out.write(chunk, 0, n)
                }
                runCatching { d.close() }
                val original = out.toByteArray()
                // Manifesto anormalmente grande passa direto, sem normalizar
                // nem truncar (não é um master HLS/DASH normal).
                if (tooBig) {
                    buffer = original
                    pos = 0
                    return C.LENGTH_UNSET.toLong()
                }
                val text = String(original, Charsets.UTF_8)
                val normalized = normalizeManifest(text)
                val bytes = if (normalized == text) original else normalized.toByteArray(Charsets.UTF_8)
                buffer = bytes
                pos = 0
                // Comprimento desconhecido quando normalizado (mudou de tamanho).
                return if (bytes !== original) C.LENGTH_UNSET.toLong() else length
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val b = this.buffer
                if (b != null) {
                    if (pos >= b.size) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, b.size - pos)
                    System.arraycopy(b, pos, buffer, offset, n)
                    pos += n
                    return n
                }
                return (delegate ?: return C.RESULT_END_OF_INPUT).read(buffer, offset, length)
            }

            override fun getUri(): Uri? = cachedUri ?: delegate?.uri

            override fun getResponseHeaders(): Map<String, List<String>> =
                headers.ifEmpty { delegate?.responseHeaders ?: emptyMap() }

            override fun close() {
                buffer = null
                pos = 0
                runCatching { delegate?.close() }
                delegate = null
            }
        }
    }
}
