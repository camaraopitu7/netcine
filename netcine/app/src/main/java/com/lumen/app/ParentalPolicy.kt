package com.lumen.app

/**
 * Controle parental por classificação indicativa.
 *
 * A classificação vem do add-on (`ageRating`). Quando o título não informa
 * classificação, ele não é bloqueado (não há como adivinhar); quando informa,
 * o limite do perfil vale para catálogos, busca, detalhes, reprodução e downloads.
 */
object ParentalPolicy {
    /** "free" (sem limite) ou "10", "12", "14", "16", "18"; devolve a idade máxima ou null. */
    fun limitAge(setting: String?): Int? = when (setting?.trim()?.lowercase()) {
        null, "", "free" -> null
        else -> setting.trim().toIntOrNull()?.takeIf { it in 0..18 }
    }

    /** Converte as classificações mais comuns (Brasil, EUA, TV) em idade mínima. */
    fun ageFromRating(rating: String?): Int? {
        val raw = rating?.trim()?.uppercase()?.replace("_", "-") ?: return null
        if (raw.isEmpty()) return null
        // Classificações brasileiras e numéricas ("12", "12 anos", "BR:14").
        val digits = Regex("""\d{1,2}""").find(raw)?.value?.toIntOrNull()
        if (digits != null) return digits.coerceIn(0, 18)
        return when (raw) {
            "L", "LIVRE", "G", "TV-G", "TV-Y", "TV-Y7", "ALL", "GERAL" -> 0
            "PG", "TV-PG", "APTA" -> 10
            "PG-13" -> 13
            "R", "TV-14", "MA", "M", "TV-MA", "NC-17", "AO", "18" -> 18
            "14", "16" -> raw.toInt()
            else -> null
        }
    }

    /** O título pode aparecer/tocar neste perfil? Sem classificação, sim. */
    fun allows(setting: String?, rating: String?): Boolean {
        val limit = limitAge(setting) ?: return true
        val age = ageFromRating(rating) ?: return true
        return age <= limit
    }
}
