package com.lumen.app

import java.util.Locale

/**
 * Normaliza códigos e nomes de idioma para um código ISO de duas letras
 * (ex.: "pt-BR", "por", "Português" -> "pt"). Usado para reconhecer a faixa
 * original e casar idiomas de áudio/legenda independentemente do formato
 * declarado pelo add-on ou pelo arquivo.
 */
internal fun primaryLangCode(raw: String?): String? {
    val s = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (s.isEmpty() || s == "und" || s == "unknown" || s == "null" || s == "n/a") return null
    val base = s.replace('_', '-').substringBefore('-')
    return when (base) {
        "pt", "por", "portuguese", "portugues", "português" -> "pt"
        "en", "eng", "english", "ingles", "inglês" -> "en"
        "es", "spa", "spanish", "espanhol", "español", "castellano" -> "es"
        "fr", "fra", "fre", "french", "frances", "francês" -> "fr"
        "it", "ita", "italian", "italiano" -> "it"
        "de", "deu", "ger", "german", "alemao", "alemão" -> "de"
        "ja", "jpn", "japanese", "japones", "japonês" -> "ja"
        "ko", "kor", "korean", "coreano" -> "ko"
        "zh", "zho", "chi", "chinese", "mandarim", "chines", "chinês" -> "zh"
        "ru", "rus", "russian", "russo" -> "ru"
        "ar", "ara", "arabic", "arabe", "árabe" -> "ar"
        "hi", "hin", "hindi" -> "hi"
        "tr", "tur", "turkish", "turco" -> "tr"
        "nl", "nld", "dut", "dutch", "holandes", "holandês" -> "nl"
        "pl", "pol", "polish", "polones", "polonês" -> "pl"
        "sv", "swe", "swedish", "sueco" -> "sv"
        "no", "nor", "norwegian", "noruegues", "norueguês" -> "no"
        "da", "dan", "danish", "dinamarques", "dinamarquês" -> "da"
        "fi", "fin", "finnish", "finlandes", "finlandês" -> "fi"
        "el", "ell", "gre", "greek", "grego" -> "el"
        "he", "heb", "hebrew", "hebraico" -> "he"
        "th", "tha", "thai", "tailandes", "tailandês" -> "th"
        "id", "ind", "indonesian", "indonesio", "indonésio" -> "id"
        "vi", "vie", "vietnamese", "vietnamita" -> "vi"
        "uk", "ukr", "ukrainian", "ucraniano" -> "uk"
        "ro", "ron", "rum", "romanian", "romeno" -> "ro"
        "cs", "ces", "cze", "czech", "tcheco" -> "cs"
        "hu", "hun", "hungarian", "hungaro", "húngaro" -> "hu"
        else -> if (Regex("^[a-z]{2}$").matches(base)) base else null
    }
}
