package com.lumen.app

import android.util.Log

/**
 * Diagnóstico sanitizado das decisões de áudio/failover: só registra códigos e
 * rótulos técnicos (idioma normalizado, motivo), nunca URL, cabeçalhos, título
 * ou qualquer dado pessoal. Serve para explicar em log por que uma faixa foi
 * escolhida ou um failover bloqueado, sem vazar conteúdo do usuário.
 */
object PlaybackDiagnostics {
    private const val TAG = "NetcineAudio"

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
        val name = event.map { if (it.isLetterOrDigit() || it == '_' || it == '.') it else '_' }
            .joinToString("")
            .take(40)
        return if (parts.isEmpty()) name else "$name ${parts.joinToString(" ")}"
    }

    fun event(event: String, language: String? = null, reason: String? = null, detail: String? = null) {
        val line = format(event, language, reason, detail)
        runCatching { Log.i(TAG, line) }
        runCatching { PerfMetrics.record("playback.$event", 1L) }
    }

    fun audioDecision(language: String?, reason: String?, detail: String? = null) =
        event("audio_decision", language, reason, detail)

    fun failover(fromLang: String?, toLang: String?, allowed: Boolean, reason: String? = null) =
        event(
            "failover",
            toLang,
            if (allowed) "allowed" else (reason ?: "blocked"),
            "from=${normalizeLangTag(fromLang) ?: "desconhecido"}",
        )
}
