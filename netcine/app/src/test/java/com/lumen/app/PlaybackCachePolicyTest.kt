package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cache de legendas e validade da fonte lembrada. */
class PlaybackCachePolicyTest {
    private val now = 1_700_000_000_000L

    private fun sub(lang: String, url: String = "https://subs.example/$lang.vtt") = SubtitleItem(lang, url)

    @Test
    fun freshSubtitlesAreKeptWithoutCopyingWhenAllAreValid() {
        val items = listOf(sub("pt"), sub("en"))
        val out = SubtitleCachePolicy.usable(items, cachedAt = now - 60_000L, now = now)
        assertEquals(items, out)
        assertTrue(items === out)
    }

    @Test
    fun expiredSignedSubtitleUrlsAreDroppedFromTheCache() {
        val expired = "https://subs.example/pt.vtt?expires=${now / 1000 - 60}"
        val valid = "https://subs.example/en.vtt?expires=${now / 1000 + 600}"
        val items = listOf(sub("pt", expired), sub("en", valid))
        val out = SubtitleCachePolicy.usable(items, cachedAt = now - 60_000L, now = now)
        assertEquals(listOf(sub("en", valid)), out)
        // Se todas venceram, o resultado fica vazio e o cache é descartado.
        assertTrue(SubtitleCachePolicy.usable(listOf(sub("pt", expired)), now - 1_000L, now).isEmpty())
    }

    @Test
    fun subtitleCacheExpiresAndNeedsAKnownTimestamp() {
        val items = listOf(sub("pt"))
        val boundary = now - SubtitleCachePolicy.MAX_AGE_MS
        assertEquals(items, SubtitleCachePolicy.usable(items, cachedAt = boundary, now = now))
        assertTrue(SubtitleCachePolicy.usable(items, cachedAt = boundary - 1, now = now).isEmpty())
        assertTrue(SubtitleCachePolicy.usable(items, cachedAt = 0L, now = now).isEmpty())
        // Relógio para trás não invalida o cache, mas a URL assinada continua valendo.
        assertEquals(items, SubtitleCachePolicy.usable(items, cachedAt = now + 60_000L, now = now))
    }

    @Test
    fun mediaDiskCacheOnlyCoversMainHttpVodPlayback() {
        val url = "https://cdn.example/video.m3u8?token=abc"
        assertTrue(MediaCachePolicy.eligible(url, live = false, torrent = false, mainPlayer = true))
        assertTrue(MediaCachePolicy.eligible("http://local.example/v.mp4", live = false, torrent = false, mainPlayer = true))
        // Nada de live, torrent, arquivo local, prévia ou exportação de clipe.
        assertFalse(MediaCachePolicy.eligible(url, live = true, torrent = false, mainPlayer = true))
        assertFalse(MediaCachePolicy.eligible("magnet:?xt=urn:btih:abc", live = false, torrent = true, mainPlayer = true))
        assertFalse(MediaCachePolicy.eligible("file:///storage/emulated/0/Download/a.mp4", live = false, torrent = false, mainPlayer = true))
        assertFalse(MediaCachePolicy.eligible("content://media/external/video/1", live = false, torrent = false, mainPlayer = true))
        assertFalse(MediaCachePolicy.eligible(url, live = false, torrent = false, mainPlayer = false))
    }

    @Test
    fun rememberedDirectSourceExpiresMuchEarlierThanTorrent() {
        assertEquals(RememberedSourcePolicy.DIRECT_TTL_MS, RememberedSourcePolicy.ttlMs(torrent = false))
        assertEquals(RememberedSourcePolicy.TORRENT_TTL_MS, RememberedSourcePolicy.ttlMs(torrent = true))
        assertTrue(RememberedSourcePolicy.TORRENT_TTL_MS > RememberedSourcePolicy.DIRECT_TTL_MS)
        assertTrue(RememberedSourcePolicy.DIRECT_TTL_MS <= 45 * 60_000L)
        assertTrue(RememberedSourcePolicy.isFresh(RememberedSourcePolicy.DIRECT_TTL_MS, torrent = false))
        assertFalse(RememberedSourcePolicy.isFresh(RememberedSourcePolicy.DIRECT_TTL_MS + 1, torrent = false))
        assertTrue(RememberedSourcePolicy.isFresh(RememberedSourcePolicy.DIRECT_TTL_MS + 1, torrent = true))
        assertTrue(RememberedSourcePolicy.isFresh(RememberedSourcePolicy.TORRENT_TTL_MS, torrent = true))
        assertFalse(RememberedSourcePolicy.isFresh(RememberedSourcePolicy.TORRENT_TTL_MS + 1, torrent = true))
        assertTrue(RememberedSourcePolicy.isFresh(-5_000L, torrent = false))
    }
}
