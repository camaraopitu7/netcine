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
    if (s.isEmpty() || s in setOf("und", "unknown", "null", "n/a", "none", "default", "auto", "mul", "zxx", "mis")) return null
    val normalized = s.replace('_', '-')
    if (normalized == "pob" || normalized == "ptbr") return "pt"
    val base = normalized.substringBefore('-')
    return when (base) {
        "pob", "pt", "por", "portuguese", "portugues", "português" -> "pt"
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


/**
 * Tag canônico de idioma (BCP-47 simplificado, minúsculo) para comparar faixas
 * e preferências sem confundir "pt-BR", "pt", "pt-PT" e "pob". Devolve null
 * quando o metadado não identifica idioma (und/unknown/vazio).
 */
internal fun normalizeLangTag(raw: String?): String? {
    val s = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (s.isEmpty() || s in setOf("und", "unknown", "null", "n/a", "none", "default", "auto", "mul", "zxx", "mis")) return null
    val cleaned = s.replace('_', '-')
    when (cleaned) {
        "pob", "ptbr", "pt-br" -> return "pt-br"
        "pt-pt", "ptpt" -> return "pt-pt"
        "por", "pt", "portuguese", "portugues", "português" -> return "pt"
        "eng", "english", "ingles", "inglês" -> return "en"
        "spa", "spanish", "espanhol", "español", "castellano" -> return "es"
        "rus", "russian", "russo" -> return "ru"
    }
    if (cleaned.contains("portug")) {
        return when {
            Regex("brasil|brazil|(?:^|[^a-z])br(?:$|[^a-z])").containsMatchIn(cleaned) -> "pt-br"
            cleaned.contains("portugal") || Regex("(?:^|[^a-z])pt(?:$|[^a-z])").containsMatchIn(cleaned) -> "pt-pt"
            else -> "pt"
        }
    }
    if (cleaned.startsWith("english")) return "en"
    if (cleaned.startsWith("spanish")) return "es"
    val base = cleaned.substringBefore('-')
    val code = primaryLangCode(base) ?: primaryLangCode(cleaned) ?: return null
    val region = cleaned.substringAfter('-', "").substringBefore('-')
    if (code == "pt") {
        return when (region) {
            "br", "ptbr" -> "pt-br"
            "pt", "ptpt" -> "pt-pt"
            else -> "pt"
        }
    }
    return if (region.isNotEmpty() && Regex("^[a-z]{2}$|^[0-9]{3}$").matches(region)) "$code-$region" else code
}

internal fun isPortugueseLang(raw: String?): Boolean {
    val tag = normalizeLangTag(raw) ?: return false
    return tag == "pt" || tag.startsWith("pt-")
}

internal fun isPortugueseTag(raw: String?): Boolean = isPortugueseLang(raw)

/** Idioma efetivo do perfil para áudio: nunca inventa valor; normaliza o que estiver salvo. */
internal fun normalizeProfileAudioLang(raw: String?): String {
    val tag = normalizeLangTag(raw) ?: return "pt"
    return primaryLangCode(tag) ?: "pt"
}

/** Idioma efetivo de legenda do perfil: "off" ou código primário ("pt", "en", "es"). */
internal fun normalizeProfileSubLang(raw: String?): String {
    val v = raw?.trim().orEmpty()
    if (v.isEmpty()) return "pt"
    if (v.equals("off", ignoreCase = true)) return "off"
    return primaryLangCode(v) ?: "pt"
}

/**
 * Valor canônico de uma preferência sincronizável de idioma. Devolve null para
 * valores inválidos (não converte lixo em "pt" silenciosamente).
 */
internal fun canonicalSyncPreference(key: String, raw: String): String? = when (key) {
    "audio" -> normalizeLangTag(raw)?.let { primaryLangCode(it) }?.takeIf { it in setOf("pt", "en", "es") }
    "sub" -> if (raw.trim().equals("off", ignoreCase = true)) {
        "off"
    } else {
        primaryLangCode(raw)?.takeIf { it in setOf("pt", "en", "es") }
    }
    else -> raw
}

/** 0 = pt-BR, 1 = pt genérico, 2 = pt-PT, 3 = outra variante pt; null = não é português. */
internal fun portugueseVariantRank(tag: String?): Int? {
    val n = normalizeLangTag(tag) ?: return null
    if (!n.startsWith("pt")) return null
    return when (n) {
        "pt-br" -> 0
        "pt" -> 1
        "pt-pt" -> 2
        else -> 3
    }
}

/** Nome legível do idioma, com variante distinguida quando declarada. */
internal fun languageTagDisplay(tag: String?): String? {
    val n = normalizeLangTag(tag) ?: return null
    return when (n) {
        "pt-br" -> "Português (Brasil)"
        "pt-pt" -> "Português (Portugal)"
        "pt" -> "Português"
        "en" -> "Inglês"
        "es" -> "Espanhol"
        "fr" -> "Francês"
        "it" -> "Italiano"
        "de" -> "Alemão"
        "ja" -> "Japonês"
        "ko" -> "Coreano"
        "zh" -> "Chinês"
        "ru" -> "Russo"
        "ar" -> "Árabe"
        "hi" -> "Híndi"
        "tr" -> "Turco"
        "nl" -> "Holandês"
        "pl" -> "Polonês"
        "sv" -> "Sueco"
        "no" -> "Norueguês"
        "da" -> "Dinamarquês"
        "fi" -> "Finlandês"
        "el" -> "Grego"
        "he" -> "Hebraico"
        "th" -> "Tailandês"
        "id" -> "Indonésio"
        "vi" -> "Vietnamita"
        "uk" -> "Ucraniano"
        "ro" -> "Romeno"
        "cs" -> "Tcheco"
        "hu" -> "Húngaro"
        else -> primaryLangCode(n)?.let { code ->
            val loc = runCatching { Locale.forLanguageTag(n) }.getOrNull()
            val name = loc?.getDisplayLanguage(Locale("pt", "BR"))?.trim().orEmpty()
            if (name.isNotBlank() && !name.equals(code, true) && !Regex("^[a-z]{2,3}$").matches(name)) name else code
        }
    }
}
