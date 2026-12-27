package com.lumen.app

/**
 * Capas oficiais e nítidas: os add-ons mandam a mesma arte em tamanhos e hosts
 * diferentes (MetaHub pequeno, JustWatch 332 px, TMDB original gigante). Aqui a
 * URL é ajustada para o tamanho certo de cada uso, sem trocar o título original.
 * Quando uma fonte falha, o app tenta outras oficiais do mesmo título (MetaHub
 * claro, MetaHub escuro, MetaHub grande) antes de mostrar o aviso.
 */
object Artwork {
    private val TMDB = Regex("^(?:https?:)?//image\\.tmdb\\.org/t/p/[^/]+/(.+)$")
    private val METAHUB = Regex("^(?:https?:)?//(?:images|live)\\.metahub\\.space/(poster|background|logo)/(?:small|medium|large)/([^/]+)/img.*$")
    private val JUSTWATCH = Regex("^(?:https?:)?//images\\.justwatch\\.com/((?:poster|backdrop)/[^/]+)/s\\d+(/.*)?$")
    private val IMDB = Regex("^tt\\d{5,}$")

    /** Geometria do cartão de capa: canal de TV usa 16:9; o resto, pôster 2:3. */
    fun isChannel(m: Meta): Boolean =
        m.type == "tv" || m.id.startsWith("kc-tv:", true) || m.posterShape.equals("landscape", true)

    fun isLive(id: String?, type: String? = null): Boolean =
        type == "tv" || id?.startsWith("kc-tv:", true) == true || id?.startsWith("tv:", true) == true

    fun poster(url: String?): String? = normalize(url, "poster")
    fun background(url: String?): String? = normalize(url, "background")
    fun logo(url: String?): String? = normalize(url, "logo")
    /** Miniatura 16:9 (episódios, busca, continuar assistindo): não baixa arte em tamanho de fundo. */
    fun thumb(url: String?): String? = normalize(url, "thumb")

    /** Id do IMDb dentro do id do título (tt1234567) ou do episódio (tt1234567:2:5). */
    fun imdbId(id: String?): String? {
        val i = id?.trim() ?: return null
        if (IMDB.matches(i)) return i
        val head = i.substringBefore(':').trim()
        return if (IMDB.matches(head)) head else null
    }

    /** Capas oficiais de reserva (MetaHub/IMDb), da mais leve para a mais nítida. */
    fun posterFallbacks(id: String?): List<String> {
        val tt = imdbId(id) ?: return emptyList()
        return listOf(
            "https://images.metahub.space/poster/medium/$tt/img",
            "https://live.metahub.space/poster/medium/$tt/img",
            "https://images.metahub.space/poster/large/$tt/img",
        )
    }

    fun backgroundFallbacks(id: String?): List<String> {
        val tt = imdbId(id) ?: return emptyList()
        return listOf(
            "https://live.metahub.space/background/medium/$tt/img",
            "https://images.metahub.space/background/medium/$tt/img",
            "https://live.metahub.space/poster/medium/$tt/img",
            "https://images.metahub.space/poster/medium/$tt/img",
        )
    }

    fun logoFallbacks(id: String?): List<String> {
        val tt = imdbId(id) ?: return emptyList()
        return listOf(
            "https://images.metahub.space/logo/medium/$tt/img",
            "https://live.metahub.space/logo/medium/$tt/img",
        )
    }

    /** Capa reserva (MetaHub/IMDb) para quando a imagem do add-on falhar. */
    fun fallbackPoster(id: String?): String? = posterFallbacks(id).firstOrNull()

    fun fallbackBackground(id: String?): String? = backgroundFallbacks(id).firstOrNull()

    /** Lista pronta para o Coil: arte do add-on, reserva informada e reservas do IMDb. */
    fun chain(url: String?, fallbackUrl: String? = null, id: String? = null, kind: String = "poster"): List<String> {
        val out = ArrayList<String>()
        fun add(raw: String?) {
            val v = normalize(raw, kind) ?: return
            if (v.isNotBlank() && v !in out) out.add(v)
        }
        add(url)
        add(fallbackUrl)
        val list = when (kind) {
            "background", "thumb" -> backgroundFallbacks(id)
            "logo" -> logoFallbacks(id)
            else -> posterFallbacks(id)
        }
        list.forEach { add(it) }
        return out
    }

    internal fun normalize(raw: String?, kind: String, tv: Boolean = BuildConfig.TV): String? {
        var u = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (u.startsWith("//")) u = "https:$u"
        else if (u.startsWith("http://", true)) u = "https://" + u.substring(7)

        val wide = kind == "background"
        val thumb = kind == "thumb"
        TMDB.matchEntire(u)?.let { m ->
            // Tamanho conforme o destino: miniatura/capa w500 no celular e w780 na TV,
            // fundo w1280. Evita baixar e decodificar originais enormes.
            val size = when {
                wide -> "w1280"
                thumb -> if (tv) "w780" else "w500"
                tv -> "w780"
                else -> "w500"
            }
            return "https://image.tmdb.org/t/p/$size/${m.groupValues[1]}"
        }
        METAHUB.matchEntire(u)?.let { m ->
            val id = m.groupValues[2]
            val path = m.groupValues[1]
            // Fundos no live.metahub.space pesam ~120 KB (contra ~1 MB no images): abrem bem mais rápido.
            // Na televisão usa o tamanho grande das capas e dos fundos, para não pixelar na tela grande.
            return when {
                path == "background" ->
                    if (tv) "https://live.metahub.space/background/large/$id/img"
                    else "https://live.metahub.space/background/medium/$id/img"
                path == "logo" -> "https://images.metahub.space/logo/medium/$id/img"
                else ->
                    if (tv) "https://images.metahub.space/poster/large/$id/img"
                    else "https://images.metahub.space/poster/medium/$id/img"
            }
        }
        JUSTWATCH.matchEntire(u)?.let { m ->
            // s332 era o que vinha no catálogo; capas/backdrops maiores só quando o destino pede.
            val tail = m.groupValues[2].ifBlank { "/img" }
            val size = if (wide || tv) "s718" else "s592"
            return "https://images.justwatch.com/${m.groupValues[1]}/$size$tail"
        }
        return u
    }
}
