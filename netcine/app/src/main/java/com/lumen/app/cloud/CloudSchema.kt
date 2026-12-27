package com.lumen.app.cloud

import java.security.MessageDigest

/**
 * Contrato versionado da nuvem. Alterações incompatíveis exigem subir [VERSION]
 * e migrar/ajustar as validações do servidor e do cliente correspondentes.
 */
object CloudSchema {
    const val VERSION = 1L

    const val USERS = "users"
    const val PROFILES = "profiles"
    const val HISTORY = "history"
    const val SAVED = "saved"
    const val RATINGS = "ratings"
    const val TRAILERS = "trailers"
    const val PREFERENCES = "preferences"
    const val DEVICES = "devices"

    /**
     * Únicas preferências de perfil que saem do aparelho. PIN, hash, salt, avatar,
     * foto, histórico de ícones e qualquer dado de mídia/download ficam SEMPRE locais.
     */
    val PREFERENCE_KEYS: Set<String> = linkedSetOf(
        "autonext",
        "autopreview",
        "audio",
        "sub",
        "subsize",
        "substyle",
        "gameid",
        "parental",
        "displang",
        "adtitles",
        "adofftitles",
    )

    /** Chaves com conteúdo maior (listas de títulos com audiodescrição ligada/desligada). */
    val LARGE_PREFERENCE_KEYS: Set<String> = setOf("adtitles", "adofftitles")

    const val SIMPLE_PREF_MAX = 64
    const val LARGE_PREF_MAX = 8192
    const val MAX_KEY_LEN = 300
    const val MAX_NAME_LEN = 200
    const val MAX_URL_LEN = 800
    const val MAX_GENRES = 20
    const val MAX_GENRE_LEN = 60
    const val MAX_DEVICE_LABEL = 60
    const val MAX_TITLE_ID = 200
    const val MAX_EP_TITLE = 200
    const val MAX_VIDEO_ID = 200

    /** Marcador de fingerprint para item excluído (tombstone). Nunca colide com SHA-256 hex. */
    const val FINGERPRINT_TOMBSTONE = "TOMBSTONE"

    fun isPreferenceKey(key: String): Boolean = key in PREFERENCE_KEYS

    fun preferenceMax(key: String): Int =
        if (key in LARGE_PREFERENCE_KEYS) LARGE_PREF_MAX else SIMPLE_PREF_MAX

    fun defaultPreference(key: String): String = when (key) {
        "autonext" -> "true"
        "autopreview" -> "true"
        "audio" -> "pt"
        "sub" -> "pt"
        "subsize" -> "medium"
        "substyle" -> "default"
        "gameid" -> ""
        "parental" -> "free"
        "displang" -> "pt"
        "adtitles", "adofftitles" -> ""
        else -> ""
    }

    /**
     * Mesma validação de enums/tamanhos das regras da nuvem
     * (`validPreferenceValue`): impede que um valor local corrompido envenene o push.
     */
    fun isValidPreferenceValue(key: String, value: String): Boolean {
        if (!isPreferenceKey(key)) return false
        if (key in LARGE_PREFERENCE_KEYS) return value.length <= LARGE_PREF_MAX
        if (value.length > SIMPLE_PREF_MAX) return false
        return when (key) {
            "autonext", "autopreview" -> value == "true" || value == "false"
            "audio", "displang" -> value in setOf("pt", "en", "es")
            "sub" -> value in setOf("pt", "en", "es", "off")
            "subsize" -> value in setOf("small", "medium", "large")
            "substyle" -> value in setOf("default", "box", "yellow")
            "gameid" -> value.length <= 20
            "parental" -> value in setOf("free", "10", "12", "14", "16", "18")
            else -> false
        }
    }

    /** ID de documento estável para um item lógico (nunca contém `/`, `.` ou `..`). */
    fun docIdFor(key: String): String = sha256Hex(key)

    fun sha256Hex(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xff
            out.append("0123456789abcdef"[v ushr 4])
            out.append("0123456789abcdef"[v and 0x0f])
        }
        return out.toString()
    }
}
