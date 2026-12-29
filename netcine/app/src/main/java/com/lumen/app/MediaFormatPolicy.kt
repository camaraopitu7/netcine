package com.lumen.app

/**
 * Regras puras de classificação de mídia usadas pelo player, downloads e Cast.
 *
 * Ficam num único lugar para que a mesma URL receba o mesmo leitor em todos os
 * caminhos. Em especial, "dash" no nome/título/descrição de uma fonte não pode
 * transformar um MP4 comum em DASH: só o endereço (.mpd) ou um campo técnico
 * explícito (mimeType/type) identificam DASH.
 */
object MediaFormatPolicy {
    private val EXTRACTOR_VIDEO_EXTENSIONS = listOf(
        ".mkv", ".mp4", ".m4v", ".mov", ".webm", ".ts", ".m2ts",
    )
    private val UNSUPPORTED_VIDEO_EXTENSIONS = listOf(
        ".avi", ".wmv", ".mpg", ".mpeg", ".flv", ".3gp", ".ogv", ".rmvb",
    )
    private val MIME_DASH = "application/dash+xml"
    private val DASH_TOKEN = Regex("""(?:^|[^a-z])dash(?:[^a-z]|$)""")

    /** Caminho sem query/fragmento e sem barras finais, para comparar extensões. */
    fun cleanPath(url: String): String =
        url.substringBefore('?').substringBefore('#').trim().trimEnd('/')

    /** HLS reconhecido pelo próprio endereço (sem depender de texto livre). */
    fun isHlsUrl(url: String): Boolean {
        val path = cleanPath(url)
        return path.endsWith("/m", ignoreCase = true) ||
            path.endsWith(".m3u8", ignoreCase = true) ||
            path.endsWith("/mast", ignoreCase = true) ||
            path.contains("/hls", ignoreCase = true)
    }

    /**
     * HLS para add-ons: alguns servem playlists em caminhos sem extensão e só
     * avisam pelo nome/título ("HLS"). Mantém a heurística antiga apenas para
     * HLS, que já era usada pelo player.
     */
    fun isHls(url: String, name: String = "", title: String = ""): Boolean {
        if (isHlsUrl(url)) return true
        return (name + " " + title).lowercase().contains("hls")
    }

    /** DASH reconhecido pelo endereço .mpd. */
    fun isDashUrl(url: String): Boolean = cleanPath(url).endsWith(".mpd", ignoreCase = true)

    /**
     * DASH para add-ons: endereço .mpd ou campos técnicos explícitos
     * (mimeType/type). Nome, título e descrição são texto de exibição e não
     * classificam o formato.
     */
    fun isDash(
        url: String,
        mimeType: String = "",
        type: String = "",
    ): Boolean {
        if (isDashUrl(url)) return true
        val technical = (mimeType + " " + type).trim().lowercase()
        if (technical.isEmpty()) return false
        return MIME_DASH in technical || DASH_TOKEN.containsMatchIn(technical)
    }

    /**
     * MIME de legenda externa. Consulta e fragmento não mudam o formato:
     * `filme.vtt#pt` continua sendo WebVTT, e `legenda.srt?token=...` continua
     * sendo SubRip.
     */
    fun subtitleMime(url: String): String {
        val path = cleanPath(url).lowercase()
        return when {
            path.endsWith(".vtt") -> "text/vtt"
            path.endsWith(".ass") || path.endsWith(".ssa") -> "text/x-ssa"
            else -> "application/x-subrip"
        }
    }

    /** URI de torrent (magnet) só pode ir para o leitor de torrent, nunca ao cliente HTTP. */
    fun isTorrentUri(uri: String): Boolean = uri.trim().startsWith("magnet:", ignoreCase = true)

    /** Arquivo de vídeo em container que o Media3 (com decodificadores do app) abre. */
    fun isSupportedTorrentVideo(path: String): Boolean =
        EXTRACTOR_VIDEO_EXTENSIONS.any { path.endsWith(it, ignoreCase = true) }

    /** Container de vídeo comum que o player do app não desempacota (ex.: AVI/WMV/MPEG-PS). */
    fun isKnownUnsupportedTorrentVideo(path: String): Boolean =
        UNSUPPORTED_VIDEO_EXTENSIONS.any { path.endsWith(it, ignoreCase = true) }

    fun extensionOf(path: String): String =
        path.substringAfterLast('/').substringAfterLast('\\').substringAfterLast('.', "")
            .lowercase()
}
