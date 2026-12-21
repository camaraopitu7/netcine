package com.lumen.app

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fonte embutida: filmes de domínio público e acervos livres do archive.org.
 * Funciona como um add-on interno, então já vem com vídeo para assistir.
 */
object ArchiveSource {
    const val ID = "netcine.archive"
    private const val PAGE = 40

    private fun cat(id: String, name: String) =
        CatalogDef("movie", id, name, searchable = true, requiredExtras = emptySet(), genres = emptyList())

    val addon = Addon(
        transportUrl = "builtin://archive",
        baseUrl = "",
        id = ID,
        name = "Internet Archive",
        description = "Filmes de domínio público e acervos livres, direto do archive.org.",
        version = "1.0",
        logo = null,
        types = listOf("movie"),
        catalogs = listOf(
            cat("ia_popular", "Domínio público · populares"),
            cat("ia_scifi", "Ficção científica clássica"),
            cat("ia_horror", "Terror clássico"),
            cat("ia_comedy", "Comédias antigas"),
            cat("ia_animation", "Animação e cartoons"),
            cat("ia_ad", "Audiodescrição"),
        ),
        resources = listOf(
            ResourceDef("catalog", null, null),
            ResourceDef("meta", null, listOf("ia:")),
            ResourceDef("stream", null, listOf("ia:")),
        ),
        idPrefixes = listOf("ia:"),
        builtin = true,
    )

    private val queries = mapOf(
        "ia_popular" to "collection:feature_films AND mediatype:movies",
        "ia_scifi" to "collection:feature_films AND mediatype:movies AND subject:\"science fiction\"",
        "ia_horror" to "collection:feature_films AND mediatype:movies AND subject:horror",
        "ia_comedy" to "collection:feature_films AND mediatype:movies AND subject:comedy",
        "ia_animation" to "collection:animationandcartoons AND mediatype:movies",
        "ia_ad" to "mediatype:(movies OR software) AND (title:(audiodescri* OR audiodescrito OR \"audio description\" OR \"audio descriptions\" OR \"áudio descrição\" OR \"audio descrição\" OR \"audiodescrição\" OR \"audiodescricao\" OR \"descriptive audio\" OR \"descriptive video\" OR \"audio described\" OR \"descriptive version\" OR \"described video\") OR subject:(audiodescri* OR \"audio description\" OR \"audio descriptions\" OR \"áudio descrição\" OR \"descriptive audio\" OR \"descriptive video\" OR \"described video\"))",
    )

    private fun poster(ident: String) = "https://archive.org/services/img/${Uri.encode(ident)}"

    private fun plain(v: Any?): String? {
        val raw: String = when (v) {
            null -> return null
            JSONObject.NULL -> return null
            is JSONArray -> if (v.length() > 0) v.optString(0) else return null
            else -> v.toString()
        }
        return raw.replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim().take(700).ifEmpty { null }
    }

    suspend fun catalog(catalogId: String, search: String?, skip: Int): List<Meta> =
        withContext(Dispatchers.Default) {
            val base = queries[catalogId] ?: queries.getValue("ia_popular")
            val clean = search?.replace(Regex("[^\\p{L}\\p{N} ]"), " ")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            val q = when {
                clean.isEmpty() -> base
                catalogId == "ia_ad" -> "$base AND title:($clean)"
                else -> "collection:feature_films AND mediatype:movies AND title:($clean)"
            }
            val url = "https://archive.org/advancedsearch.php?q=${Uri.encode(q)}" +
                "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=year&fl%5B%5D=description" +
                "&rows=$PAGE&page=${skip / PAGE + 1}" +
                "&sort%5B%5D=${Uri.encode("downloads desc")}&output=json"
            val docs = JSONObject(Http.get(url)).optJSONObject("response")?.optJSONArray("docs")
                ?: return@withContext emptyList()
            val out = ArrayList<Meta>()
            for (i in 0 until docs.length()) {
                val d = docs.optJSONObject(i) ?: continue
                val ident = d.str("identifier") ?: continue
                out += Meta(
                    id = "ia:$ident",
                    type = "movie",
                    name = plain(d.opt("title")) ?: ident,
                    poster = poster(ident),
                    description = plain(d.opt("description")),
                    releaseInfo = plain(d.opt("year")),
                )
            }
            out
        }

    suspend fun meta(id: String): Meta? = withContext(Dispatchers.Default) {
        val ident = id.removePrefix("ia:")
        val m = JSONObject(Http.get("https://archive.org/metadata/${Uri.encode(ident)}"))
            .optJSONObject("metadata") ?: return@withContext null
        val subjects = when (val s = m.opt("subject")) {
            is JSONArray -> s.strList()
            is String -> s.split(";").map { it.trim() }.filter { it.isNotEmpty() }
            else -> emptyList()
        }
        Meta(
            id = id,
            type = "movie",
            name = plain(m.opt("title")) ?: ident,
            poster = poster(ident),
            background = poster(ident),
            description = plain(m.opt("description")),
            releaseInfo = plain(m.opt("year")) ?: plain(m.opt("date"))?.take(4),
            genres = subjects.take(4),
        )
    }

    private data class IaFile(val name: String, val size: Long, val format: String, val ad: Boolean)

    private val adRe = Regex(
        "audio ?-?descri|áudio ?-?descri|audiodescri|descriptive (audio|video)|described video|descri[çc][aã]o de [aá]udio|\\bdvs\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Texto que identifica um arquivo/item com audiodescrição (nome, título, descrição ou assunto). */
    private fun hasAdMark(values: List<String?>): Boolean =
        values.any { v -> !v.isNullOrBlank() && adRe.containsMatchIn(v) }

    suspend fun streams(id: String): List<JSONObject> = withContext(Dispatchers.Default) {
        val ident = id.removePrefix("ia:")
        val root = JSONObject(Http.get("https://archive.org/metadata/${Uri.encode(ident)}"))
        val meta = root.optJSONObject("metadata")
        val files = root.optJSONArray("files") ?: return@withContext emptyList()
        val itemText = listOfNotNull(
            meta?.opt("title")?.let { plain(it) },
            meta?.opt("description")?.let { plain(it) },
            meta?.opt("subject")?.let { s ->
                (s as? JSONArray)?.strList()?.joinToString(" ") ?: s.toString()
            },
        )
        val itemAd = hasAdMark(itemText)
        val allowed = setOf("mp4", "m4v", "mkv", "webm")
        val found = ArrayList<IaFile>()
        for (i in 0 until files.length()) {
            val f = files.optJSONObject(i) ?: continue
            val name = f.str("name") ?: continue
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext !in allowed) continue
            val size = f.optString("size").toLongOrNull() ?: 0L
            val fileAd = itemAd || hasAdMark(listOf(name, f.str("title"), f.str("description")))
            found += IaFile(name, size, f.str("format") ?: ext.uppercase(), fileAd)
        }
        // mp4/m4v de até 2,5 GB tocam melhor no celular; depois os maiores, webm e o resto.
        fun isMp4(f: IaFile) = f.name.substringAfterLast('.', "").lowercase().let { it == "mp4" || it == "m4v" }
        fun rank(f: IaFile): Int = when {
            isMp4(f) && f.size in 1L..2_500_000_000L -> 0
            isMp4(f) -> 1
            f.name.substringAfterLast('.', "").lowercase() == "webm" -> 2
            else -> 3
        }
        found.sortedWith(compareBy<IaFile>({ rank(it) }, { -it.size })).map { f ->
            JSONObject()
                .put("addon", "Internet Archive")
                .put("name", "Internet Archive")
                .put("title", "${f.name} · ${f.format} · ${humanSize(f.size)}" + if (f.ad) " · Audiodescrição" else "")
                .put("url", "https://archive.org/download/${Uri.encode(ident)}/${Uri.encode(f.name, "/")}")
                .put("headers", JSONObject())
                .put("notWebReady", false)
                .put("audioDescription", f.ad)
        }
    }

    private fun humanSize(bytes: Long): String = when {
        bytes <= 0 -> "tamanho desconhecido"
        bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1_000_000_000.0)
        else -> "${bytes / 1_000_000} MB"
    }
}
