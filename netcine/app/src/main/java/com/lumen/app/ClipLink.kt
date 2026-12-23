package com.lumen.app

import android.net.Uri

/**
 * Link de um momento (recorte) do Netcine.
 *
 * Formato: https://camaraopitu7.github.io/netcine/#/assistir/<type>/<id>?v=<videoId>&inicio=<ms>&fim=<ms>&titulo=<texto>
 *
 * O link viaja sem URL de fonte nem cabeçalhos do add-on: quem abre no aplicativo
 * resolve os metadados e as fontes de novo, com os add-ons da própria pessoa, e
 * toca exatamente o trecho [startMs]..[endMs]. Os campos de temporada/episódio
 * são opcionais e só ajudam quando o id do vídeo muda entre add-ons.
 */
data class ClipLink(
    val type: String,
    val id: String,
    val videoId: String,
    val startMs: Long,
    val endMs: Long,
    val title: String,
    val season: Int = 0,
    val episode: Int = 0,
) {
    companion object {
        const val HOST = "camaraopitu7.github.io"
        const val PATH_PREFIX = "/netcine"

        /** Título legível do momento, como na tela de compartilhar: "Dark | T2:E6" ou o nome do filme. */
        fun momentTitle(req: PlayRequest): String {
            val name = req.seriesName.ifBlank { req.title }
            return if (req.metaType == "series" && req.season > 0 && req.episode > 0) {
                "$name | T${req.season}:E${req.episode}"
            } else {
                name
            }
        }

        /** Tempo no formato dos cartões do recorte e do compartilhamento (05:36 / 1:05:36). */
        fun time(ms: Long): String {
            val sec = (ms / 1000L).coerceAtLeast(0L)
            val h = sec / 3600L
            val m = (sec % 3600L) / 60L
            val s = sec % 60L
            return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
        }

        fun duration(ms: Long): String = time(ms)

        fun build(req: PlayRequest, startMs: Long, endMs: Long): String {
            val type = req.metaType.ifBlank { "movie" }
            val id = req.metaId.ifBlank { req.key }
            val q = ArrayList<String>(6)
            if (!req.currentVideoId.isNullOrBlank()) q += "v=${Uri.encode(req.currentVideoId)}"
            q += "inicio=${startMs.coerceAtLeast(0L)}"
            q += "fim=${endMs.coerceAtLeast(startMs + 1L)}"
            q += "titulo=${Uri.encode(momentTitle(req))}"
            if (req.season > 0) q += "temporada=${req.season}"
            if (req.episode > 0) q += "episodio=${req.episode}"
            return "https://$HOST$PATH_PREFIX/#/assistir/${Uri.encode(type)}/${Uri.encode(id)}?${q.joinToString("&")}"
        }

        /** Devolve null quando não é um link de momento válido do Netcine. */
        fun parse(url: String): ClipLink? {
            val raw = url.trim()
            if (raw.isEmpty()) return null
            val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", true) || !uri.host.equals(HOST, true)) return null
            val path = uri.path.orEmpty()
            if (path != PATH_PREFIX && !path.startsWith("$PATH_PREFIX/")) return null
            val frag = uri.fragment ?: return null
            val f = runCatching { Uri.parse(frag) }.getOrNull() ?: return null
            val segs = f.pathSegments
            if (segs.size < 3 || segs[0] != "assistir") return null
            val type = segs[1]
            val id = segs[2]
            if (type != "movie" && type != "series") return null
            if (id.isBlank()) return null
            val start = f.getQueryParameter("inicio")?.toLongOrNull() ?: return null
            val end = f.getQueryParameter("fim")?.toLongOrNull() ?: return null
            if (start < 0L || end <= start) return null
            return ClipLink(
                type = type,
                id = id,
                videoId = f.getQueryParameter("v").orEmpty(),
                startMs = start,
                endMs = end,
                title = f.getQueryParameter("titulo").orEmpty(),
                season = f.getQueryParameter("temporada")?.toIntOrNull() ?: 0,
                episode = f.getQueryParameter("episodio")?.toIntOrNull() ?: 0,
            )
        }
    }
}
