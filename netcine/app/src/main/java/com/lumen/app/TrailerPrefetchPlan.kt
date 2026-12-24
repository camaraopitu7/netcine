package com.lumen.app

import java.net.URI

/**
 * Plano de pré-carga de um HLS/trailer: qual variante baixar primeiro (a de
 * menor banda, que o ExoPlayer também tende a escolher ao abrir), o mapa de
 * inicialização (fMP4) e os primeiros segmentos. É só leitura de texto puro,
 * para ficar testável fora do Android.
 */
object TrailerPrefetchPlan {
    data class Plan(
        val variantUrl: String? = null,
        val audioPlaylistUrl: String? = null,
        val mapUrl: String? = null,
        val segments: List<String> = emptyList(),
        val isMaster: Boolean = false,
    )

    private fun resolve(baseUrl: String, ref: String): String? {
        val r = ref.trim()
        if (r.isEmpty()) return null
        if (r.startsWith("http://", true) || r.startsWith("https://", true)) return r
        return runCatching { URI(baseUrl).resolve(r).toString() }.getOrNull()
    }

    fun parse(text: String, baseUrl: String): Plan {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val variants = ArrayList<Pair<String, Long>>()
        var pendingBandwidth: Long? = null
        var audioPlaylist: String? = null
        var mapUrl: String? = null
        val segments = ArrayList<String>()
        var isMaster = false
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-STREAM-INF:", true) -> {
                    isMaster = true
                    pendingBandwidth = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()
                }
                line.startsWith("#EXT-X-MEDIA:", true) && line.contains("TYPE=AUDIO", true) -> {
                    if (audioPlaylist == null) {
                        val m = Regex("URI=\"([^\"]+)\"").find(line)
                        audioPlaylist = m?.groupValues?.getOrNull(1)?.let { resolve(baseUrl, it) }
                    }
                }
                line.startsWith("#EXT-X-MAP:", true) -> {
                    if (mapUrl == null) {
                        val m = Regex("URI=\"([^\"]+)\"").find(line)
                        mapUrl = m?.groupValues?.getOrNull(1)?.let { resolve(baseUrl, it) }
                    }
                }
                line.startsWith("#") -> Unit
                pendingBandwidth != null -> {
                    resolve(baseUrl, line)?.let { uri -> variants += uri to (pendingBandwidth ?: Long.MAX_VALUE) }
                    pendingBandwidth = null
                }
                !isMaster -> resolve(baseUrl, line)?.let { segments += it }
            }
        }
        if (isMaster) {
            val best = variants.minByOrNull { it.second }?.first
            return Plan(
                variantUrl = best,
                audioPlaylistUrl = audioPlaylist,
                isMaster = true,
            )
        }
        return Plan(
            mapUrl = mapUrl,
            segments = segments.take(4),
            isMaster = false,
        )
    }
}
