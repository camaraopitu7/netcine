package com.lumen.app.cloud

/**
 * Normalização pura dos dados do aparelho usados no User-Agent e no aviso de novo
 * login. Não contém dados pessoais: só nome configurado e modelo técnico.
 */
internal object DeviceInfoFormat {
    const val MAX_CHARS = 64

    private val controlChars = Regex("[\\p{Cntrl}]")
    private val whitespace = Regex("\\s+")

    /** Remove caracteres de controle, colapsa espaços e limita o tamanho. */
    fun sanitize(raw: String?, maxChars: Int = MAX_CHARS): String {
        if (raw.isNullOrEmpty() || maxChars <= 0) return ""
        return raw
            .replace(controlChars, " ")
            .replace(whitespace, " ")
            .trim()
            .take(maxChars)
    }

    /** Modelo real no formato "Fabricante Modelo", sem repetir a marca. */
    fun formatModel(manufacturer: String?, model: String?, maxChars: Int = MAX_CHARS): String {
        val maker = sanitize(manufacturer, maxChars)
        val rawModel = sanitize(model, maxChars)
        if (rawModel.isBlank()) return maker
        if (maker.isBlank() || rawModel.startsWith(maker, ignoreCase = true)) return rawModel
        return sanitize("$maker $rawModel", maxChars)
    }
}
