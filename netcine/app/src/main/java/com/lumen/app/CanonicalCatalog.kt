package com.lumen.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Catálogo editorial canônico (fase 5): um JSON estático, gerado diariamente por
 * um workflow, com títulos populares em pt-BR e IDs IMDB/TMDB. Entra como
 * primeiras fileiras da Home e funciona mesmo sem nenhum add-on respondendo.
 */
object CanonicalCatalog {
    const val ASSET_NAME = "canonical_catalog.json"
    const val CACHE_FILE = "canonical_catalog_cache.json"
    const val REMOTE_URL =
        "https://raw.githubusercontent.com/camaraopitu7/netcine/main/catalog/canonical_catalog.json"
    const val REFRESH_AFTER_MS = 6 * 3600_000L

    private fun str(o: JSONObject, key: String): String? {
        if (!o.has(key) || o.isNull(key)) return null
        return o.optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }
    }

    private fun strings(o: JSONObject, key: String): List<String> {
        val arr = o.optJSONArray(key) ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            if (arr.isNull(i)) continue
            val v = arr.optString(i).trim()
            if (v.isNotEmpty()) out += v
        }
        return out
    }

    /** Lê o JSON canônico; qualquer arquivo inválido ou vazio vira lista vazia. */
    fun parse(raw: String): List<HomeRow> = runCatching {
        val root = JSONObject(raw)
        val rows = root.optJSONArray("rows") ?: return emptyList()
        val out = ArrayList<HomeRow>()
        for (i in 0 until rows.length()) {
            val r = rows.optJSONObject(i) ?: continue
            val title = str(r, "title") ?: continue
            val arr = r.optJSONArray("items") ?: continue
            val rowType = str(r, "type")
            val items = ArrayList<Meta>(arr.length())
            for (j in 0 until arr.length()) {
                val o = arr.optJSONObject(j) ?: continue
                val id = str(o, "id") ?: continue
                val name = str(o, "name") ?: continue
                val rawType = (str(o, "type") ?: rowType ?: "movie").lowercase()
                val type = when (rawType) {
                    "series", "show", "tv", "serie" -> "series"
                    else -> "movie"
                }
                items += Meta(
                    id = id,
                    type = type,
                    name = name,
                    poster = str(o, "poster"),
                    background = str(o, "background"),
                    description = str(o, "description"),
                    releaseInfo = str(o, "releaseInfo"),
                    rating = str(o, "rating") ?: str(o, "imdbRating"),
                    genres = strings(o, "genres"),
                )
            }
            val clean = dedupeMetas(items)
            if (clean.isNotEmpty()) out += HomeRow(title, clean)
        }
        out
    }.getOrDefault(emptyList())

    /**
     * Coloca as fileiras editoriais no topo e mescla com as dos add-ons. Títulos
     * repetidos ficam só na primeira vez (a versão editorial, que já vem com
     * cartaz e sinopse em pt-BR) e as fileiras vazias somem.
     */
    fun mergeInto(editorial: List<HomeRow>, addonRows: List<HomeRow>): List<HomeRow> {
        if (editorial.isEmpty()) return addonRows
        if (addonRows.isEmpty()) return dedupeHomeRows(editorial)
        return dedupeHomeRows(editorial + addonRows)
    }

    /** Converte uma lista qualquer em JSON no formato canônico (útil para testes/ferramentas). */
    fun toJson(rows: List<HomeRow>, updated: String = ""): String {
        val root = JSONObject()
        root.put("version", 1)
        if (updated.isNotBlank()) root.put("updated", updated)
        val arr = JSONArray()
        for (row in rows) {
            val r = JSONObject()
            r.put("title", row.title)
            val items = JSONArray()
            for (m in row.items) {
                val o = JSONObject()
                o.put("id", m.id)
                o.put("type", m.type)
                o.put("name", m.name)
                m.poster?.let { o.put("poster", it) }
                m.background?.let { o.put("background", it) }
                m.description?.let { o.put("description", it) }
                m.releaseInfo?.let { o.put("releaseInfo", it) }
                m.rating?.let { o.put("rating", it) }
                if (m.genres.isNotEmpty()) o.put("genres", JSONArray(m.genres))
                items.put(o)
            }
            r.put("items", items)
            arr.put(r)
        }
        root.put("rows", arr)
        return root.toString()
    }
}
