package com.lumen.app

import java.util.Locale

/**
 * Tabela canônica de idiomas. Tudo no app (faixas, perfil, fontes, nuvem e
 * rótulos de HLS/DASH) passa por aqui: códigos ISO 639-1/2/3, BCP 47
 * (idioma-escrita-região) e nomes em português/inglês/nativos. Nenhum par de
 * letras arbitrário vira idioma: "PB", "AD", "CC" ou "xx" são rejeitados.
 */
private val ISO_639_1: Set<String> = setOf(
    "aa", "ab", "ae", "af", "ak", "am", "an", "ar", "as", "av", "ay", "az",
    "ba", "be", "bg", "bh", "bi", "bm", "bn", "bo", "br", "bs",
    "ca", "ce", "ch", "co", "cr", "cs", "cu", "cv", "cy",
    "da", "de", "dv", "dz", "ee", "el", "en", "eo", "es", "et", "eu",
    "fa", "ff", "fi", "fj", "fo", "fr", "fy",
    "ga", "gd", "gl", "gn", "gu", "gv", "ha", "he", "hi", "ho", "hr", "ht", "hu", "hy", "hz",
    "ia", "id", "ie", "ig", "ii", "ik", "io", "is", "it", "iu", "ja", "jv",
    "ka", "kg", "ki", "kj", "kk", "kl", "km", "kn", "ko", "kr", "ks", "ku", "kv", "kw", "ky",
    "la", "lb", "lg", "li", "ln", "lo", "lt", "lu", "lv",
    "mg", "mh", "mi", "mk", "ml", "mn", "mr", "ms", "mt", "my",
    "na", "nb", "nd", "ne", "ng", "nl", "nn", "no", "nr", "nv", "ny",
    "oc", "oj", "om", "or", "os", "pa", "pi", "pl", "ps", "pt", "qu",
    "rm", "rn", "ro", "ru", "rw", "sa", "sc", "sd", "se", "sg", "si", "sk", "sl", "sm", "sn", "so", "sq", "sr", "ss", "st", "su", "sv", "sw",
    "ta", "te", "tg", "th", "ti", "tk", "tl", "tn", "to", "tr", "ts", "tt", "tw", "ty",
    "ug", "uk", "ur", "uz", "ve", "vi", "vo", "wa", "wo", "xh", "yi", "yo", "za", "zh", "zu",
)

/** Códigos ISO 639-2/3 e legados reconhecidos, além de nomes de idioma (minúsculos). */
private val LANG_ALIASES: Map<String, String> = buildMap {
    fun alias(code: String, vararg keys: String) {
        keys.forEach { put(it, code) }
    }
    alias("pt", "pt", "por", "portuguese", "portugues", "português", "portugueis")
    alias("en", "en", "eng", "english", "ingles", "inglês")
    alias("es", "es", "spa", "spanish", "espanhol", "español", "castellano", "castelhano")
    alias("fr", "fr", "fra", "fre", "french", "frances", "francês", "français")
    alias("it", "it", "ita", "italian", "italiano")
    alias("de", "de", "deu", "ger", "german", "alemao", "alemão", "deutsch")
    alias("ja", "ja", "jpn", "japanese", "japones", "japonês", "日本語", "japonais")
    alias("ko", "ko", "kor", "korean", "coreano", "한국어")
    alias("zh", "zh", "zho", "chi", "chinese", "mandarim", "chines", "chinês", "中文")
    alias("ru", "ru", "rus", "russian", "russo", "русский")
    alias("ar", "ar", "ara", "arabic", "arabe", "árabe", "العربية")
    alias("hi", "hi", "hin", "hindi", "híndi", "हिन्दी")
    alias("tr", "tr", "tur", "turkish", "turco", "türkçe")
    alias("nl", "nl", "nld", "dut", "dutch", "holandes", "holandês", "nederlands")
    alias("pl", "pl", "pol", "polish", "polones", "polonês", "polski")
    alias("sv", "sv", "swe", "swedish", "sueco", "svenska")
    alias("no", "no", "nor", "nob", "nno", "norwegian", "noruegues", "norueguês", "norsk")
    alias("da", "da", "dan", "danish", "dinamarques", "dinamarquês", "dansk")
    alias("fi", "fi", "fin", "finnish", "finlandes", "finlandês", "suomi")
    alias("el", "el", "ell", "gre", "greek", "grego", "ελληνικά")
    alias("he", "he", "heb", "iw", "hebrew", "hebraico", "עברית")
    alias("th", "th", "tha", "thai", "tailandes", "tailandês", "ไทย")
    alias("id", "id", "ind", "in", "indonesian", "indonesio", "indonésio", "bahasa indonesia")
    alias("vi", "vi", "vie", "vietnamese", "vietnamita", "tiếng việt")
    alias("uk", "uk", "ukr", "ukrainian", "ucraniano", "українська")
    alias("ro", "ro", "ron", "rum", "mo", "romanian", "romeno", "română")
    alias("cs", "cs", "ces", "cze", "czech", "tcheco", "čeština")
    alias("hu", "hu", "hun", "hungarian", "hungaro", "húngaro", "magyar")
    alias("bg", "bg", "bul", "bulgarian", "bulgaro", "búlgaro", "български")
    alias("sr", "sr", "srp", "serbian", "servio", "sérvio", "српски")
    alias("hr", "hr", "hrv", "croatian", "croata", "hrvatski")
    alias("bs", "bs", "bos", "bosnian", "bosnio", "bósnio")
    alias("sk", "sk", "slk", "slo", "slovak", "eslovaco", "slovenčina")
    alias("sl", "sl", "slv", "slovenian", "esloveno", "slovenščina")
    alias("lt", "lt", "lit", "lithuanian", "lituano", "lietuvių")
    alias("lv", "lv", "lav", "latvian", "letao", "letão", "latviešu")
    alias("et", "et", "est", "estonian", "estonio", "estoniano", "eesti")
    alias("is", "is", "isl", "ice", "icelandic", "islandes", "islandês", "íslenska")
    alias("ga", "ga", "gle", "irish", "irlandes", "irlandês", "gaeilge")
    alias("cy", "cy", "cym", "wel", "welsh", "gales", "galês", "cymraeg")
    alias("eu", "eu", "eus", "baq", "basque", "basco", "euskara")
    alias("gl", "gl", "glg", "galician", "galego", "galego")
    alias("ca", "ca", "cat", "catalan", "catalao", "catalão", "català")
    alias("af", "af", "afr", "afrikaans", "africano", "afrikaans")
    alias("ur", "ur", "urd", "urdu", "urdu")
    alias("bn", "bn", "ben", "bengali", "bengali", "বাংলা")
    alias("ta", "ta", "tam", "tamil", "tamil", "தமிழ்")
    alias("te", "te", "tel", "telugu", "telugu", "తెలుగు")
    alias("ml", "ml", "mal", "malayalam", "malaiala", "മലയാളം")
    alias("mr", "mr", "mar", "marathi", "marata", "मराठी")
    alias("gu", "gu", "guj", "gujarati", "guzerate", "ગુજરાતી")
    alias("kn", "kn", "kan", "kannada", "canarim", "ಕನ್ನಡ")
    alias("pa", "pa", "pan", "punjabi", "panjabi", "ਪੰਜਾਬੀ")
    alias("sw", "sw", "swa", "swahili", "suaíli", "kiswahili")
    alias("am", "am", "amh", "amharic", "amárico", "አማርኛ")
    alias("fil", "fil", "tagalog", "tl", "tgl", "filipino")
    alias("sq", "sq", "sqi", "alb", "albanian", "albanes", "albanês", "shqip")
    alias("mk", "mk", "mkd", "mac", "macedonian", "macedonio", "macedônio", "македонски")
    alias("hy", "hy", "hye", "arm", "armenian", "armênio", "հայերեն")
    alias("az", "az", "aze", "azerbaijani", "azerbaijano", "azərbaycan")
    alias("kk", "kk", "kaz", "kazakh", "cazaque", "қазақ")
    alias("uz", "uz", "uzb", "uzbek", "uzbeque", "oʻzbek")
    alias("fa", "fa", "fas", "per", "pes", "persian", "farsi", "persa", "فارسی")
    alias("ku", "ku", "kur", "kmr", "ckb", "kurdish", "curdo", "kurdî")
    alias("si", "si", "sin", "sinhala", "cingalês", "සිංහල")
    alias("ne", "ne", "nep", "nepali", "nepalês", "नेपाली")
    alias("km", "km", "khm", "khmer", "khmer", "ខ្មែរ")
    alias("lo", "lo", "lao", "lao", "laosiano", "ລາວ")
    alias("my", "my", "mya", "bur", "burmese", "birmanês", "မြန်မာ")
    alias("bo", "bo", "bod", "tib", "tibetan", "tibetano", "བོད་སྐད")
    alias("dz", "dz", "dzo", "dzongkha", "dzongkha", "རྫོང་ཁ")
}

private val UNKNOWN_LANG = setOf(
    "und", "unknown", "null", "n/a", "na", "none", "default", "auto", "mul", "zxx", "mis", "qaa", "und ", "-",
)

private val AUDIO_PREFIX = Regex(
    "^(?:dublado|dublada|dublagem|dubbed|dub|audio|áudio|faixa|track|language|idioma|lang)[\\s:._-]+",
)
private val AUDIO_SUFFIX = Regex(
    "[\\s:._-]+(?:original|dub|dubbed|dublado|dublada|audio|áudio|faixa|track|stereo|5\\.1|2\\.0|ac3|aac|eac3|dts)$",
)

private fun aliasPrimary(key: String): String? {
    if (key in ISO_639_1) return key
    return LANG_ALIASES[key]
}

/**
 * Normaliza código/nome de idioma para tag BCP-47 simplificado, minúsculo:
 * "pt-BR"/"pob"/"Português (Brasil)" -> "pt-br"; "pt-PT" -> "pt-pt";
 * "en-US" -> "en-us"; "pt-Latn-BR" -> "pt-br". Devolve null quando não há
 * idioma reconhecível (und, vazio, "PB", "AD", nomes de arquivo etc.).
 */
internal fun normalizeLangTag(raw: String?): String? {
    var s = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (s.isEmpty() || s in UNKNOWN_LANG) return null
    // "Dublado pt-BR" -> "pt-br"; "Dublado" isolado é português (rótulo de faixa).
    while (true) {
        val m = AUDIO_PREFIX.find(s) ?: break
        val rest = s.substring(m.range.last + 1).trim()
        if (rest.isEmpty()) {
            return if (Regex("dublado|dublada|dublagem|dubbed|dub").matches(s)) "pt" else null
        }
        s = rest
    }
    var cleaned = s.replace('_', '-').replace(Regex("\\s+"), " ").trim()
    if (cleaned.isEmpty()) return null
    when (cleaned) {
        "pob", "ptbr", "pt-br", "pt-br ", "ptbr." -> return "pt-br"
        "pt-pt", "ptpt" -> return "pt-pt"
        "dublado", "dublada", "dublagem", "dubbed" -> return "pt"
    }
    // Tira sufixos técnicos repetidos: "English Original" -> "english".
    while (true) {
        val m = AUDIO_SUFFIX.find(cleaned) ?: break
        val rest = cleaned.substring(0, m.range.first).trim()
        if (rest.isEmpty()) break
        cleaned = rest
    }
    if (cleaned.isEmpty()) return null

    // Código BCP 47 / ISO (2-3 letras + subtags). Rejeita nomes com espaço aqui.
    if (Regex("^[a-z]{2,3}(?:-[a-z0-9]{2,8})*$").matches(cleaned)) {
        val parts = cleaned.split('-')
        val first = parts.first()
        val code = aliasPrimary(first) ?: return null
        var region: String? = null
        for (p in parts.drop(1)) {
            if (p.length == 4 && p.all { it in 'a'..'z' }) continue // script (Latn, Hans...)
            if (Regex("^[a-z]{2}$|^[0-9]{3}$").matches(p)) {
                region = p
                break
            }
        }
        return formatTag(code, region)
    }

    // Nome humano, possivelmente com região entre parênteses: "Português (Brasil)".
    val paren = Regex("^(.*?)\\(([^)]*)\\)\\s*$").find(cleaned)
    var baseName = (paren?.groupValues?.get(1) ?: cleaned).trim()
    val regionWord = paren?.groupValues?.get(2)?.trim().orEmpty()
    baseName = baseName.replace(Regex("\\s+"), " ").trim()
    // Nomes compostos conhecidos.
    when {
        baseName == "brazilian portuguese" || baseName == "portuguese brazil" || baseName == "português brasil" -> return "pt-br"
        baseName == "european portuguese" || baseName == "portuguese portugal" || baseName == "português portugal" -> return "pt-pt"
        baseName == "latin spanish" || baseName == "spanish latin" -> return "es-419"
        baseName == "british english" -> return "en-gb"
        baseName == "american english" -> return "en-us"
    }
    var code = aliasPrimary(baseName)
    if (code == null && baseName.endsWith("s")) code = aliasPrimary(baseName.dropLast(1))
    if (code == null) {
        // Alguns provedores escrevem "Portuguese - Brazilian"; tenta prefixos exatos.
        val head = baseName.substringBefore(" - ").trim()
        if (head != baseName) {
            code = aliasPrimary(head)
            if (code == "pt") {
                return if (Regex("brazil|brasil|br\\b").containsMatchIn(baseName)) "pt-br"
                else if (Regex("portugal|europeu|europe").containsMatchIn(baseName)) "pt-pt" else "pt"
            }
        }
    }
    if (code == null) return null
    if (regionWord.isNotEmpty()) {
        val region = when (regionWord) {
            "brasil", "brazil", "br" -> "br"
            "portugal", "pt" -> "pt"
            "espanha", "españa", "spain", "es" -> "es"
            "estados unidos", "united states", "usa", "eua", "us" -> "us"
            "reino unido", "united kingdom", "uk", "gb", "inglaterra", "england" -> "gb"
            "canada", "canadá", "ca" -> "ca"
            "mexico", "méxico", "mx" -> "mx"
            "argentina", "ar" -> "ar"
            "australia", "austrália", "au" -> "au"
            "china", "cn" -> "cn"
            "japao", "japão", "japan", "jp" -> "jp"
            "coreia", "korea", "kr" -> "kr"
            "taiwan", "tw" -> "tw"
            "holanda", "netherlands", "nl" -> "nl"
            "franca", "frança", "france", "fr" -> "fr"
            "alemanha", "germany", "de" -> "de"
            "italia", "itália", "italy", "it" -> "it"
            "russia", "rus", "ru" -> "ru"
            "india", "índia", "in" -> "in"
            else -> regionWord.takeIf { Regex("^[a-z]{2}$|^[0-9]{3}$").matches(it) }
        }
        if (region != null) return formatTag(code, region)
    }
    return formatTag(code, null)
}

private fun formatTag(code: String, region: String?): String {
    if (code == "pt") {
        return when (region) {
            null -> "pt"
            "br" -> "pt-br"
            "pt" -> "pt-pt"
            else -> "pt-$region"
        }
    }
    return if (region != null) "$code-$region" else code
}

/** Código primário ISO 639-1 de um tag/nome; sempre parte do mesmo parser canônico. */
internal fun primaryLangCode(raw: String?): String? =
    normalizeLangTag(raw)?.substringBefore('-')

internal fun isPortugueseLang(raw: String?): Boolean {
    val tag = normalizeLangTag(raw) ?: return false
    return tag == "pt" || tag.startsWith("pt-")
}

internal fun isPortugueseTag(raw: String?): Boolean = isPortugueseLang(raw)

/** Idioma efetivo do perfil para áudio: contrato pt/en/es; o resto cai no padrão pt. */
internal fun normalizeProfileAudioLang(raw: String?): String {
    val primary = primaryLangCode(raw) ?: return "pt"
    return if (primary in setOf("pt", "en", "es")) primary else "pt"
}

/** Idioma efetivo de legenda do perfil: "off" ou código primário ("pt", "en", "es"). */
internal fun normalizeProfileSubLang(raw: String?): String {
    val v = raw?.trim().orEmpty()
    if (v.isEmpty()) return "pt"
    if (v.equals("off", ignoreCase = true)) return "off"
    // Antes de rejeitar, tenta reconhecer nomes como "English (US)" -> en.
    val primary = primaryLangCode(v) ?: return "pt"
    return if (primary in setOf("pt", "en", "es")) primary else "pt"
}

/**
 * Valor canônico de uma preferência sincronizável de idioma. Devolve null para
 * valores inválidos (não converte lixo em "pt" silenciosamente).
 */
internal fun canonicalSyncPreference(key: String, raw: String): String? = when (key) {
    "audio" -> primaryLangCode(raw)?.takeIf { it in setOf("pt", "en", "es") }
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
    if (n != "pt" && !n.startsWith("pt-")) return null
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
        "en-us" -> "Inglês (EUA)"
        "en-gb" -> "Inglês (Reino Unido)"
        "es" -> "Espanhol"
        "es-419" -> "Espanhol (Latino-americano)"
        "es-es" -> "Espanhol (Espanha)"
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
