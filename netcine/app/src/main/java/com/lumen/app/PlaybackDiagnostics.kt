package com.lumen.app

import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Diagnóstico sanitizado das decisões de áudio/failover: só registra códigos e
 * rótulos técnicos (idioma normalizado, motivo, disponibilidade), nunca URL,
 * cabeçalhos, título ou qualquer dado pessoal. Serve para explicar em log por
 * que uma faixa foi escolhida, restaurada ou um failover bloqueado, e pode ser
 * coletado por um sink de teste.
 */
object PlaybackDiagnostics {
    private const val TAG = "NetcineAudio"
    private const val MAX_ENTRIES = 200

    data class Entry(val event: String, val line: String, val fields: Map<String, String>)

    private val sinks = CopyOnWriteArrayList<(Entry) -> Unit>()
    private val recent = ArrayDeque<Entry>()

    /** Só código técnico em uma linha, curto, sem URLs nem caracteres de controle. */
    internal fun clean(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val single = value
            .replace(Regex("(?i)https?://\\S+"), "[url]")
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
            .take(120)
        return single.ifBlank { null }
    }

    /** Monta a linha sem tocar em Android (testável na JVM). */
    internal fun format(event: String, language: String?, reason: String?, detail: String?): String {
        val parts = ArrayList<String>(3)
        if (!language.isNullOrBlank()) parts += "lang=${normalizeLangTag(language) ?: "desconhecido"}"
        clean(reason)?.let { parts += "reason=$it" }
        clean(detail)?.let { parts += "detail=$it" }
        val name = eventName(event)
        return if (parts.isEmpty()) name else "$name ${parts.joinToString(" ")}"
    }

    private fun eventName(event: String): String = event
        .map { if (it.isLetterOrDigit() || it == '_' || it == '.') it else '_' }
        .joinToString("")
        .take(40)

    internal fun addSink(sink: (Entry) -> Unit) { sinks += sink }
    internal fun removeSink(sink: (Entry) -> Unit) { sinks -= sink }
    internal fun entries(): List<Entry> = synchronized(recent) { recent.toList() }
    internal fun clear() {
        synchronized(recent) { recent.clear() }
        sinks.clear()
    }

    fun event(event: String, language: String? = null, reason: String? = null, detail: String? = null) {
        val line = format(event, language, reason, detail)
        val fields = LinkedHashMap<String, String>()
        if (!language.isNullOrBlank()) fields["lang"] = normalizeLangTag(language) ?: "desconhecido"
        clean(reason)?.let { fields["reason"] = it }
        clean(detail)?.let { fields["detail"] = it }
        publish(eventName(event), line, fields)
    }

    /** Evento estruturado com campos técnicos adicionais (todos sanitizados). */
    fun event(event: String, fields: Map<String, String>) {
        val safe = LinkedHashMap<String, String>()
        for ((k, v) in fields) {
            val key = k.map { if (it.isLetterOrDigit() || it == '_') it else '_' }.joinToString("").take(24)
            clean(v)?.let { safe[key] = it }
        }
        val name = eventName(event)
        val body = safe.entries.joinToString(" ") { (k, v) -> "$k=$v" }
        publish(name, if (body.isEmpty()) name else "$name $body", safe)
    }

    private fun publish(name: String, line: String, fields: Map<String, String>) {
        runCatching { Log.i(TAG, line) }
        runCatching { PerfMetrics.record("playback.$name", 1L) }
        val entry = Entry(name, line, fields)
        synchronized(recent) {
            recent.addLast(entry)
            while (recent.size > MAX_ENTRIES) recent.removeFirst()
        }
        for (sink in sinks) runCatching { sink(entry) }
    }

    fun audioDecision(
        language: String?,
        reason: String?,
        detail: String? = null,
        source: String? = null,
        preferredLang: String? = null,
        manualLang: String? = null,
        trackId: String? = null,
        availability: String? = null,
        before: String? = null,
        after: String? = null,
        media: String? = null,
        rebuild: Boolean? = null,
        event: String = "audio_decision",
    ) {
        val fields = LinkedHashMap<String, String>()
        clean(language)?.let { fields["active"] = normalizeLangTag(it) ?: "desconhecido" }
        clean(reason)?.let { fields["reason"] = it }
        clean(source)?.let { fields["source"] = it }
        clean(preferredLang)?.let { fields["preferred"] = normalizeLangTag(it) ?: "desconhecido" }
        clean(manualLang)?.let { fields["manual"] = normalizeLangTag(it) ?: "desconhecido" }
        clean(trackId)?.let { fields["track_id"] = it }
        clean(availability)?.let { fields["availability"] = it }
        clean(before)?.let { fields["before"] = normalizeLangTag(it) ?: "desconhecido" }
        clean(after)?.let { fields["after"] = normalizeLangTag(it) ?: "desconhecido" }
        clean(media)?.let { fields["media"] = it }
        rebuild?.let { fields["rebuild"] = it.toString() }
        clean(detail)?.let { fields["detail"] = it }
        event(event, fields)
    }

    fun failover(
        fromLang: String?,
        toLang: String?,
        allowed: Boolean,
        reason: String? = null,
        source: String? = null,
        manualLang: String? = null,
        availability: String? = null,
    ) {
        val fields = LinkedHashMap<String, String>()
        fields["to"] = normalizeLangTag(toLang) ?: "desconhecido"
        fields["reason"] = if (allowed) "allowed" else (reason ?: "blocked")
        fields["from"] = normalizeLangTag(fromLang) ?: "desconhecido"
        clean(source)?.let { fields["source"] = it }
        clean(manualLang)?.let { fields["manual"] = normalizeLangTag(it) ?: "desconhecido" }
        clean(availability)?.let { fields["availability"] = it }
        event("failover", fields)
    }
}
