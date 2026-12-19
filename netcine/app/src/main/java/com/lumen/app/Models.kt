package com.lumen.app

data class CatalogDef(
    val type: String,
    val id: String,
    val name: String,
    val searchable: Boolean,
    val requiredExtras: Set<String>,
    val genres: List<String>,
)

data class ResourceDef(
    val name: String,
    val types: List<String>?,
    val idPrefixes: List<String>?,
)

data class Addon(
    val transportUrl: String,
    val baseUrl: String,
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val logo: String?,
    val types: List<String>,
    val catalogs: List<CatalogDef>,
    val resources: List<ResourceDef>,
    val idPrefixes: List<String>?,
    /** O add-on declara que pode ser personalizado no site. */
    val configurable: Boolean = false,
    /** O add-on só funciona depois de ser configurado no site. */
    val configRequired: Boolean = false,
    /** Preenchido quando o manifest não pôde ser carregado agora (add-on fica visível para tentar de novo). */
    val loadError: String? = null,
    val builtin: Boolean = false,
) {
    /** O add-on atende este recurso (meta/stream/subtitles) para este tipo e id? */
    fun supports(resource: String, type: String, id: String): Boolean {
        val r = resources.firstOrNull { it.name.equals(resource, ignoreCase = true) } ?: return false
        val allowedTypes = (r.types ?: types).filter { it.isNotBlank() }
        if (allowedTypes.isNotEmpty() && allowedTypes.none { it.equals(type, ignoreCase = true) || it == "*" }) return false
        val prefixes = (r.idPrefixes ?: idPrefixes)?.filter { it.isNotBlank() } ?: emptyList()
        if (prefixes.isNotEmpty() && prefixes.none { id.startsWith(it, ignoreCase = true) }) return false
        return true
    }

    fun hasResource(resource: String): Boolean =
        resources.any { it.name.equals(resource, ignoreCase = true) }

    /** Recurso existe para este tipo, mesmo que o id não bata com os prefixos declarados. */
    fun supportsType(resource: String, type: String): Boolean {
        val r = resources.firstOrNull { it.name.equals(resource, ignoreCase = true) } ?: return false
        val allowedTypes = (r.types ?: types).filter { it.isNotBlank() }
        return allowedTypes.isEmpty() || allowedTypes.any { it.equals(type, ignoreCase = true) || it == "*" }
    }
}

data class Video(
    val id: String,
    val title: String,
    val season: Int,
    val episode: Int,
    val released: String?,
    val thumbnail: String?,
    val overview: String? = null,
    val seasonName: String? = null,
    /** Duração do episódio, ex.: "53m", quando o add-on informa. */
    val runtime: String? = null,
)

data class Meta(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val rating: String? = null,
    val runtime: String? = null,
    val genres: List<String> = emptyList(),
    val videos: List<Video> = emptyList(),
    val cast: List<String> = emptyList(),
    val director: String? = null,
    /** Classificação indicativa (ex.: "16", "TV-MA"), quando o add-on informa. */
    val ageRating: String? = null,
    /** Formato da arte informado pelo add-on ("poster", "landscape"...). */
    val posterShape: String? = null,
)

/** Item da aba "Trailers e mais": vídeo de uma fonte de terceiros com rótulo, duração e miniatura. */
data class TrailerClip(
    /** Identificador interno: "dm:<id>" (Dailymotion) ou "ia:<item>:<arquivo>" (Archive.org). */
    val id: String,
    /** Rótulo exibido na lista ("Trailer oficial", "Temporada 2"...). */
    val title: String,
    /** Título original do vídeo na fonte, quando conhecido. */
    val sourceTitle: String? = null,
    val duration: String? = null,
    /** Duração em segundos, usada para descartar vídeos longos que não são trailers. */
    val durationSeconds: Int = 0,
    val season: Int? = null,
    /** Miniatura entregue pela própria fonte. */
    val poster: String? = null,
    /** Nome legível da fonte ("Dailymotion", "Internet Archive"). */
    val source: String = "",
    /** Endereço MP4 direto quando a fonte já fornece (Internet Archive). */
    val directUrl: String? = null,
    /** Idioma declarado pela fonte (ex.: "pt"), para priorizar trailers em português. */
    val language: String? = null,
    /** Canal que publicou o vídeo (ex.: "AdoroCinema"), usado para preferir fontes confiáveis. */
    val owner: String? = null,
    /** O canal é verificado na fonte, sinal de trailer oficial em vez de reupload. */
    val verified: Boolean = false,
    /** Visualizações na fonte, usadas como sinal de qualidade/popularidade. */
    val views: Long = 0,
    /** A fonte indica vídeo de canal/criador (pede inscrição/like), não trailer puro. */
    val spam: Boolean = false,
)

data class StreamItem(
    val source: String,
    val name: String,
    val title: String,
    val url: String,
    val quality: String,
    val dubbed: Boolean,
    val headers: Map<String, String>,
    val audioDescription: Boolean = false,
    /** Identidade do servidor/mirror dentro do add-on, usada para lembrar fontes ruins. */
    val provider: String = "",
    /** A URL entrega playlist HLS (mesmo quando o caminho não termina em .m3u8). */
    val hls: Boolean = false,
)

data class SubtitleItem(val lang: String, val url: String)

data class HomeRow(val title: String, val items: List<Meta>)

data class PlayRequest(
    val url: String,
    /** Texto do topo do player: nome do filme, ou T2:E5 "Nome" nas séries. */
    val title: String,
    val headers: Map<String, String>,
    val subtitles: List<SubtitleItem> = emptyList(),
    /** Chave do título ou episódio, para guardar e retomar o progresso. */
    val key: String = "",
    val startMs: Long = 0L,
    /** Duração já conhecida (do histórico), para a barra aparecer certa antes do vídeo carregar. */
    val durMs: Long = 0L,
    /** Episódios de todas as temporadas (vazio nos filmes). */
    val episodes: List<Video> = emptyList(),
    val currentVideoId: String? = null,
    /** Arte larga do título, usada nas miniaturas dos episódios sem imagem própria. */
    val art: String? = null,
    val hasNext: Boolean = false,
    val adOn: Boolean = false,
    /** Canal ao vivo: sem barra de tempo, indicador AO VIVO e buffer curto. */
    val live: Boolean = false,
    /** Classificação indicativa (para o selo do começo do episódio e da tela bloqueada). */
    val ageRating: String? = null,
    /** Fonte HLS: o player escolhe o leitor de playlist em vez do progressivo. */
    val hls: Boolean = false,
)

/** Add-on listado no catálogo público do Stremio. */
data class DirEntry(
    val name: String,
    val description: String,
    val logo: String?,
    val url: String,
    val types: List<String>,
    val resources: List<String>,
    val configurable: Boolean = false,
    val configRequired: Boolean = false,
)

fun typeLabel(type: String): String = when (type) {
    "movie" -> "Filmes"
    "series" -> "Séries"
    else -> type.replaceFirstChar { it.uppercase() }
}

fun typeLabelSingular(type: String): String = when (type) {
    "movie" -> "Filme"
    "series" -> "Série"
    else -> type.replaceFirstChar { it.uppercase() }
}

/** Gêneros que os add-ons costumam entregar em inglês, em português do Brasil. */
private val GENRES_PT = mapOf(
    "action" to "Ação", "adventure" to "Aventura", "animation" to "Animação", "comedy" to "Comédia",
    "crime" to "Crime", "documentary" to "Documentário", "drama" to "Drama", "family" to "Família",
    "fantasy" to "Fantasia", "history" to "História", "horror" to "Terror", "music" to "Música",
    "musical" to "Musical", "mystery" to "Mistério", "romance" to "Romance", "sci-fi" to "Ficção científica",
    "science fiction" to "Ficção científica", "thriller" to "Suspense", "war" to "Guerra", "western" to "Faroeste",
    "biography" to "Biografia", "sport" to "Esporte", "sports" to "Esporte", "reality-tv" to "Reality",
    "reality" to "Reality", "talk-show" to "Talk show", "news" to "Notícias", "film-noir" to "Film noir",
    "short" to "Curta", "game-show" to "Game show", "adult" to "Adulto", "tv movie" to "Filme para TV",
    "kids" to "Infantil", "soap" to "Novela", "politics" to "Política",
)

fun genrePt(g: String): String = GENRES_PT[g.trim().lowercase()] ?: g

/** "53 min" / "53" / "1h 5min" / "1 h 5 min" -> "53m" / "1h 5m". */
fun runtimeShort(r: String?): String? {
    val raw = r?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val n = Regex("(\\d+)").findAll(raw).map { it.value.toInt() }.toList()
    if (n.isEmpty()) return raw
    val low = raw.lowercase()
    return when {
        low.contains('h') && n.size >= 2 -> "${n[0]}h ${n[1]}m"
        low.contains('h') -> "${n[0]}h"
        else -> "${n[0]}m"
    }
}

/** "2020-06-27" vira "27/06/2020". */
fun dateBr(iso: String?): String? {
    if (iso == null) return null
    val m = Regex("^(\\d{4})-(\\d{2})-(\\d{2})").find(iso) ?: return iso
    return "${m.groupValues[3]}/${m.groupValues[2]}/${m.groupValues[1]}"
}
