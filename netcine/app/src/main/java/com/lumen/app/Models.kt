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
    /** Quantidade de avaliações (IMDb/TMDB) quando o add-on informa; sinal de popularidade. */
    val votes: Long = 0L,
    val runtime: String? = null,
    val genres: List<String> = emptyList(),
    val videos: List<Video> = emptyList(),
    val cast: List<String> = emptyList(),
    /** Criadores reais da série (TVmaze "Creator" ou campo explícito do add-on). */
    val creators: List<String> = emptyList(),
    val director: String? = null,
    /** Classificação indicativa (ex.: "16", "TV-MA"), quando o add-on informa. */
    val ageRating: String? = null,
    /** Formato da arte informado pelo add-on ("poster", "landscape"...). */
    val posterShape: String? = null,
    /** Idioma original da obra (código ISO de 2 letras, ex.: "pt", "en", "ko"). */
    val originalLanguage: String? = null,
)

/** Item da aba "Trailers e mais": vídeo de uma fonte de terceiros com rótulo, duração e miniatura. */
data class TrailerClip(
    /** Identificador interno: "dm:<id>" (Dailymotion) ou "ia:<item>:<arquivo>" (Archive.org). */
    val id: String,
    /** Rótulo exibido na lista ("Trailer oficial", "Temporada 2"...). */
    val title: String,
    /** Título original do vídeo na fonte, quando conhecido. */
    val sourceTitle: String? = null,
    /** Descrição do vídeo na fonte (ajuda a confirmar dublagem/idioma quando o título omite). */
    val description: String? = null,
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
    /**
     * Áudio em pt-BR confirmado pela origem (ex.: trailer de canal oficial brasileiro
     * no YouTube, que costuma não escrever "Dublado" no título). Vale como dublado.
     */
    val audioPtBr: Boolean = false,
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
    /** A URL entrega manifesto DASH (.mpd): o player usa o leitor DASH. */
    val dash: Boolean = false,
    /** Fonte torrent: [url] é um ímã (magnet:) reproduzido pelo motor embutido. */
    val torrent: Boolean = false,
    /** A audiodescrição desta fonte está em português do Brasil. */
    val adPortuguese: Boolean = false,
    /** Hash do torrent (40 caracteres hexadecimais), quando [torrent]. */
    val infoHash: String = "",
    /** Índice do arquivo de vídeo dentro do torrent (-1 = escolher o maior). */
    val torrentFileIdx: Int = -1,
    /** Nome do arquivo de vídeo dentro do torrent, quando o add-on informa. */
    val torrentFileName: String = "",
    /** Semeadores conhecidos do torrent; -1 quando o add-on não informa. */
    val seeders: Int = -1,
    /** Idiomas de áudio declarados pelo add-on/fonte (ex.: ["pt-BR", "en"]). */
    val audioLanguages: List<String> = emptyList(),
)

data class SubtitleItem(val lang: String, val url: String)

data class HomeRow(val title: String, val items: List<Meta>)

/** Add-on que aguarda confirmação do usuário antes de ser instalado. */
data class PendingAddonInstall(val url: String, val host: String, val external: Boolean)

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
    /** Legendas já ligadas na abertura (opção de Acessibilidade). */
    val subtitlesOn: Boolean = false,
    /** Canal ao vivo: sem barra de tempo, indicador AO VIVO e buffer curto. */
    val live: Boolean = false,
    /** Classificação indicativa (para o selo do começo do episódio e da tela bloqueada). */
    val ageRating: String? = null,
    /** Fonte HLS: o player escolhe o leitor de playlist em vez do progressivo. */
    val hls: Boolean = false,
    /** Fonte DASH (.mpd): o player escolhe o leitor DASH. */
    val dash: Boolean = false,
    /** Idioma original da obra, para marcar a faixa correspondente no menu de idiomas. */
    val originalLanguage: String? = null,
    /** Idioma preferido efetivo do perfil no momento da abertura. */
    val audioLang: String? = null,
    /** Escolha manual de áudio do espectador, preservada em failover/episódios seguintes. */
    val audioManual: AudioManualChoice? = null,
    /** Identidade do título para o link compartilhado do momento. */
    val metaId: String = "",
    val metaType: String = "",
    /** Nome localizado do título/série, usado no texto e no link do momento. */
    val seriesName: String = "",
    val season: Int = 0,
    val episode: Int = 0,
    /** Capa retrato do título (para a prévia vertical do compartilhamento). */
    val poster: String? = null,
    /** Fonte torrent: o player lê o vídeo pelo motor embutido (libtorrent4j). */
    val torrent: Boolean = false,
    val torrentFileIdx: Int = -1,
    val torrentFileName: String = "",
    /** Recorte compartilhado: quando clipEndMs > clipStartMs, o player toca só esse trecho. */
    val clipStartMs: Long = 0L,
    val clipEndMs: Long = 0L,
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

/** Gêneros e categorias que os add-ons costumam entregar em inglês, em português do Brasil. */
private val GENRES_PT = mapOf(
    "action" to "Ação", "adventure" to "Aventura", "animation" to "Animação", "comedy" to "Comédia",
    "crime" to "Crime", "documentary" to "Documentário", "drama" to "Drama", "family" to "Família",
    "fantasy" to "Fantasia", "history" to "História", "horror" to "Terror", "music" to "Música",
    "musical" to "Musical", "mystery" to "Mistério", "romance" to "Romance", "sci-fi" to "Ficção científica",
    "science fiction" to "Ficção científica", "science-fiction" to "Ficção científica", "thriller" to "Suspense",
    "war" to "Guerra", "western" to "Faroeste", "biography" to "Biografia", "sport" to "Esporte",
    "sports" to "Esporte", "reality-tv" to "Reality show", "reality tv" to "Reality show", "reality" to "Reality show",
    "talk-show" to "Talk show", "talk show" to "Talk show", "news" to "Notícias", "film-noir" to "Noir",
    "film noir" to "Noir", "short" to "Curta", "game-show" to "Programa de jogos", "game show" to "Programa de jogos",
    "adult" to "Adulto", "tv movie" to "Filme para TV", "tv-movie" to "Filme para TV", "kids" to "Infantil",
    "soap" to "Novela", "politics" to "Política", "anime" to "Anime", "animation & anime" to "Animação e Anime",
    "supernatural" to "Sobrenatural", "foreign" to "Estrangeiro", "independent" to "Independente",
    "mini-series" to "Minissérie", "miniseries" to "Minissérie", "action & adventure" to "Ação e Aventura",
    "sci-fi & fantasy" to "Ficção científica e Fantasia", "war & politics" to "Guerra e Política",
    "kids & family" to "Infantil e Família", "music & musical" to "Música e Musical", "mystery & thriller" to "Mistério e Suspense",
    "concert film" to "Show", "stand-up" to "Stand-up", "podcast" to "Podcast", "special" to "Especial",
    "anime series" to "Série de anime", "anime movie" to "Filme de anime", "dorama" to "Dorama", "novela" to "Novela",
)

private val GENRE_SPLIT_RE = Regex("\\s*(?:&|,|/|\\band\\b|\\be\\b)\\s*", RegexOption.IGNORE_CASE)
private val DIGITS_RE = Regex("(\\d+)")
private val ISO_DATE_RE = Regex("^(\\d{4})-(\\d{2})-(\\d{2})")

fun genrePt(g: String): String {
    val raw = g.trim()
    if (raw.isEmpty()) return raw
    val low = raw.lowercase(java.util.Locale.ROOT)
    GENRES_PT[low]?.let { return it }
    GENRES_PT[low.replace('-', ' ')]?.let { return it }
    GENRES_PT[low.replace(' ', '-')]?.let { return it }
    val parts = raw.split(GENRE_SPLIT_RE)
        .map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.size > 1) {
        var changed = false
        val out = parts.map { p ->
            val k = p.lowercase(java.util.Locale.ROOT)
            val tr = GENRES_PT[k] ?: GENRES_PT[k.replace('-', ' ')] ?: GENRES_PT[k.replace(' ', '-')]
            if (tr != null) changed = true
            tr ?: p
        }.distinct()
        if (changed) return if (out.size <= 2) out.joinToString(" e ")
        else out.dropLast(1).joinToString(", ") + " e " + out.last()
    }
    return raw
}

private val CATALOG_NAMES_PT = mapOf(
    "popular" to "Populares", "new" to "Novidades", "featured" to "Destaques",
    "last videos" to "Últimos episódios", "calendar videos" to "Calendário de episódios",
    "top" to "Mais populares", "trending" to "Em alta", "year" to "Por ano", "language" to "Por idioma",
    "in theaters" to "Em cartaz", "now playing" to "Em cartaz", "airing today" to "Exibidas hoje",
    "top rated" to "Mais bem avaliados", "most trending" to "Em alta", "new releases" to "Lançamentos",
    "high demand" to "Mais procuradas", "christmas selections" to "Seleção de Natal",
    "most trending" to "Em alta",
    "imdb top 250 hotlist" to "Top 250 do IMDb",
    "all time box office hotlist" to "Bilheterias de todos os tempos",
    "2026 box office hotlist" to "Bilheterias de 2026",
    "new releases 2026" to "Lançamentos de 2026",
    "hot returnings 2026" to "Grandes retornos de 2026",
    "high demand series" to "Séries mais procuradas",
    "high demand movie" to "Filmes mais procurados",
    "christmas selections 2026" to "Seleção de Natal 2026",
    "adult animation" to "Animação adulta", "epic fantasy" to "Fantasia épica", "comedy" to "Comédia",
    "teen romance" to "Romance adolescente", "superhero series" to "Séries de super-heróis",
    "bl story" to "Histórias BL", "action & thriller" to "Ação e Suspense", "gangster" to "Gângster",
    "teen fantasy" to "Fantasia adolescente", "popular movie" to "Filmes populares",
    "popular movies" to "Filmes populares", "popular series" to "Séries populares",
    "korean drama" to "Dorama coreano", "chinese drama" to "Dorama chinês", "anime" to "Anime",
    "action movie" to "Filmes de ação", "action movies" to "Filmes de ação",
    "horror movies" to "Filmes de terror", "romantic movie" to "Filmes de romance",
    "hot short drama" to "Doramas curtos em alta", "hot black shows" to "Séries afro em alta",
    "samurai hotlist" to "Destaques de samurai", "star wars hotlist" to "Destaques de Star Wars",
    "marvel hotlist" to "Destaques da Marvel", "dc hotlist" to "Destaques da DC",
    "movies filter" to "Filtrar filmes", "anime filter" to "Filtrar animes",
    "series filter" to "Filtrar séries",
    "christmas is here" to "É Natal", "trending movies" to "Filmes em alta",
    "trending series" to "Séries em alta", "airing today" to "Exibidas hoje",
    "critically acclaimed movies" to "Filmes aclamados pela crítica",
    "critically acclaimed series" to "Séries aclamadas pela crítica",
    "new and upcoming movies" to "Novos filmes e em breve",
    "new and returning series" to "Séries novas e que retornam",
    "movies by year" to "Filmes por ano", "series by year" to "Séries por ano",
    "movies by language" to "Filmes por idioma", "series by language" to "Séries por idioma",
    "netflix movies" to "Filmes da Netflix", "netflix series" to "Séries da Netflix",
    "disney+ movies" to "Filmes do Disney+", "disney+ series" to "Séries do Disney+",
    "prime video movies" to "Filmes do Prime Video", "prime video series" to "Séries do Prime Video",
    "international cinema" to "Cinema internacional", "international series" to "Séries internacionais",
    "independent & festival picks" to "Independentes e festivais", "limited series" to "Minisséries",
    "documentaries" to "Documentários", "documentary series" to "Séries documentais",
    "family movies" to "Filmes de família", "family series" to "Séries de família",
    "torrentclaw · trending now" to "TorrentClaw · Em alta",
    "torrentclaw · popular" to "TorrentClaw · Populares",
    "torrentclaw · top streaming" to "TorrentClaw · Mais assistidos",
    "torrentclaw · recent" to "TorrentClaw · Recentes",
    "torrentclaw · truespec verified" to "TorrentClaw · Verificados",
    "torrentclaw · anime" to "TorrentClaw · Anime",
    "torrentclaw · collections" to "TorrentClaw · Coleções",
    "torrentclaw · search" to "TorrentClaw · Busca",
    "películas populares" to "Filmes populares",
    "peliculas populares" to "Filmes populares",
    "películas recientes" to "Filmes recentes",
    "peliculas recientes" to "Filmes recentes",
    "películas destacadas" to "Filmes em destaque",
    "peliculas destacadas" to "Filmes em destaque",
    "series populares" to "Séries populares",
    "series recientes" to "Séries recentes",
    "series destacadas" to "Séries em destaque",
)

private val CATALOG_WORDS_PT = listOf(
    "Most Trending" to "Em alta", "Trending" to "Em alta",
    "Movies" to "Filmes", "Movie" to "Filme", "Series" to "Séries", "Serie" to "Série",
    "Popular" to "Populares", "populares" to "populares", "Peliculas" to "Filmes", "Películas" to "Filmes",
    "recientes" to "recentes", "destacadas" to "destaques", "Hotlist" to "Destaques",
    "Now Playing" to "Em cartaz", "Airing Today" to "Exibidas hoje", "Top Rated" to "Mais bem avaliados",
    "New Releases" to "Lançamentos", "High Demand" to "Mais procuradas",
    "Christmas Selections" to "Seleção de Natal", "Christmas Movies" to "Filmes de Natal",
    "Last videos" to "Últimos episódios",
    "Calendar videos" to "Calendário de episódios", "Top" to "Top", "New" to "Novidades",
    "Featured" to "Destaques", "GLOBAL" to "GLOBAL", "LOCAL" to "LOCAL",
)

private val CATALOG_WORD_RES = CATALOG_WORDS_PT.map { (en, pt) ->
    Regex("(?i)(?<![A-Za-zÀ-ÿ])" + Regex.escape(en) + "(?![A-Za-zÀ-ÿ])") to pt
}

/** Nome legível de um catálogo de add-on em pt-BR (ex.: "Popular Series" -> "Séries Populares"). */
fun catalogNamePt(name: String): String {
    val raw = name.trim()
    if (raw.isEmpty()) return raw
    CATALOG_NAMES_PT[raw.lowercase(java.util.Locale.ROOT)]?.let { return it }
    var out = raw
    for ((re, pt) in CATALOG_WORD_RES) {
        out = re.replace(out, pt)
    }
    return out
}

/** "53 min" / "53" / "1h 5min" / "1 h 5 min" -> "53m" / "1h 5m". */
fun runtimeShort(r: String?): String? {
    val raw = r?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val n = DIGITS_RE.findAll(raw).map { it.value.toInt() }.toList()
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
    val m = ISO_DATE_RE.find(iso) ?: return iso
    return "${m.groupValues[3]}/${m.groupValues[2]}/${m.groupValues[1]}"
}
