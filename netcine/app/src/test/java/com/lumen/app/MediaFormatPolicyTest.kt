package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Classificação única de HLS/DASH, MIME de legenda e containers de torrent. */
class MediaFormatPolicyTest {
    @Test
    fun dashRequiresManifestOrExplicitTechnicalField() {
        assertTrue(MediaFormatPolicy.isDash("https://cdn.example/filme/manifest.mpd?token=1"))
        assertTrue(MediaFormatPolicy.isDash("https://cdn.example/video", mimeType = "application/dash+xml"))
        assertTrue(MediaFormatPolicy.isDash("https://cdn.example/video", type = "dash"))
        // "dash" no caminho, no nome, no título ou na descrição não é DASH.
        assertFalse(MediaFormatPolicy.isDash("https://cdn.example/filme-dash-1080p.mp4"))
        assertFalse(
            MediaFormatPolicy.isDash(
                url = "https://cdn.example/stream",
                mimeType = "video/mp4",
                type = "video",
            ),
        )
    }

    @Test
    fun hlsRecognizesExtensionAndKnownExtensionlessPaths() {
        assertTrue(MediaFormatPolicy.isHls("https://cdn.example/playlist.m3u8?token=1"))
        assertTrue(MediaFormatPolicy.isHls("https://cdn.example/video/m", "", ""))
        assertTrue(MediaFormatPolicy.isHls("https://cdn.example/filme", "Fonte HLS", ""))
        assertFalse(MediaFormatPolicy.isHls("https://cdn.example/video.mp4", "1080p", "Dublado"))
    }

    @Test
    fun subtitleMimeIgnoresQueryAndFragment() {
        assertEquals("text/vtt", MediaFormatPolicy.subtitleMime("https://cdn.example/legenda.VTT?token=1#pt"))
        assertEquals("text/vtt", MediaFormatPolicy.subtitleMime("https://cdn.example/legenda.vtt#/pt"))
        assertEquals("application/x-subrip", MediaFormatPolicy.subtitleMime("https://cdn.example/legenda.srt?token=1"))
        assertEquals("text/x-ssa", MediaFormatPolicy.subtitleMime("https://cdn.example/legenda.ass#1"))
        assertEquals("application/x-subrip", MediaFormatPolicy.subtitleMime("https://cdn.example/legenda.srt#vtt"))
    }

    @Test
    fun torrentUrisAndSupportedContainersAreSeparatedFromHttp() {
        assertTrue(MediaFormatPolicy.isTorrentUri("magnet:?xt=urn:btih:abc"))
        assertTrue(MediaFormatPolicy.isTorrentUri("MAGNET:?xt=urn:btih:abc"))
        assertFalse(MediaFormatPolicy.isTorrentUri("https://cdn.example/video.mkv"))
        assertFalse(MediaFormatPolicy.isTorrentUri("magnet-video.mp4"))

        assertTrue(MediaFormatPolicy.isSupportedTorrentVideo("/filmes/Video.MKV"))
        assertTrue(MediaFormatPolicy.isSupportedTorrentVideo("video.mp4"))
        assertFalse(MediaFormatPolicy.isSupportedTorrentVideo("video.avi"))
        assertFalse(MediaFormatPolicy.isSupportedTorrentVideo("video.wmv"))
        assertTrue(MediaFormatPolicy.isKnownUnsupportedTorrentVideo("video.AVI"))
        assertTrue(MediaFormatPolicy.isKnownUnsupportedTorrentVideo("video.mpeg"))
        assertFalse(MediaFormatPolicy.isKnownUnsupportedTorrentVideo("video.mkv"))
    }
}
