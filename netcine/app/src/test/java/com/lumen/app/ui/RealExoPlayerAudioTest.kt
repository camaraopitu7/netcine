package com.lumen.app.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.test.utils.FakeRenderer
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.RobolectricUtil
import androidx.test.core.app.ApplicationProvider
import com.lumen.app.AudioLanguagePolicy
import com.lumen.app.AudioPickReason
import com.lumen.app.AudioTrackInfo
import com.lumen.app.ManifestNormalizer
import com.lumen.app.decideAudioSelection
import com.lumen.app.normalizeLangTag
import com.lumen.app.primaryLangCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Testes com o ExoPlayer/Media3 REAIS na JVM (Robolectric), sem emulador:
 * o manifesto passa pelo ManifestNormalizer, é interpretado pelo
 * HlsMediaSource/DashMediaSource de verdade, e a seleção fixada por
 * `decideAudioSelection`/`trackOpts` é aplicada no TrackSelectionParameters do
 * player real. Cobre HLS com LANGUAGE=pob/und+NAME, NAME duplicado entre
 * grupos, DASH multi-período e troca de fonte/recriação do player.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class RealExoPlayerAudioTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private class MemoryDataSource(
        private val data: Map<String, ByteArray>,
        private val trace: MutableList<String>? = null,
    ) : BaseDataSource(false) {
        private var bytes: ByteArray = ByteArray(0)
        private var pos = 0
        private var uri: Uri? = null

        override fun open(dataSpec: DataSpec): Long {
            val key = dataSpec.uri.toString()
            trace?.add(key)
            val all = data[key] ?: throw IOException("404 $key")
            val start = dataSpec.position.toInt().coerceIn(0, all.size)
            bytes = all.copyOfRange(start, all.size)
            pos = 0
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            transferStarted(dataSpec)
            return bytes.size.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= bytes.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, bytes.size - pos)
            System.arraycopy(bytes, pos, buffer, offset, n)
            pos += n
            bytesTransferred(n)
            return n
        }

        override fun getUri(): Uri? = uri
        override fun close() {
            if (uri != null) transferEnded()
        }
    }

    private fun fixture(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun bin(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream(name)!!.use { it.readBytes() }

    private fun text(s: String): ByteArray = s.toByteArray(Charsets.UTF_8)

    private fun mediaPlaylist(uri: String): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-TARGETDURATION:2")
        appendLine("#EXT-X-MEDIA-SEQUENCE:0")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXTINF:1.0,")
        appendLine(uri)
        appendLine("#EXT-X-ENDLIST")
    }

    private fun serving(map: Map<String, ByteArray>, baseUrl: String): Pair<Map<String, ByteArray>, DataSource.Factory> {
        val full = HashMap<String, ByteArray>()
        for ((k, v) in map) full[if (k.startsWith("http")) k else "$baseUrl$k"] = v
        return full to DataSource.Factory { MemoryDataSource(full) }
    }

    private fun buildPlayer(): ExoPlayer {
        val renderers = arrayOf(
            FakeRenderer(C.TRACK_TYPE_AUDIO),
            FakeRenderer(C.TRACK_TYPE_VIDEO),
        )
        return TestExoPlayerBuilder(context)
            .setRenderers(*renderers)
            .setTrackSelector(DefaultTrackSelector(context))
            .build()
    }

    private fun waitForReady(exo: ExoPlayer) {
        RobolectricUtil.runMainLooperUntil(
            { exo.playbackState == Player.STATE_READY || exo.playerError != null },
            TimeUnit.SECONDS.toMillis(15),
            Clock.DEFAULT,
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertNull("player error: ${exo.playerError}", exo.playerError)
        assertEquals(Player.STATE_READY, exo.playbackState)
    }

    private fun applyReconcile(exo: ExoPlayer, audioLang: String, originalLang: String?) {
        val opts = trackOpts(exo.currentTracks, C.TRACK_TYPE_AUDIO, "Áudio", originalLang)
        assertTrue("sem faixas de áudio no player", opts.isNotEmpty())
        val infos = opts.map { o ->
            AudioTrackInfo(
                lang = o.langTag ?: o.langCode(),
                label = o.baseLabel,
                ad = o.ad,
                selected = o.selected,
                key = o.stableKey(),
            )
        }
        val sel = decideAudioSelection(infos, audioLang, originalLang, adWanted = false, manualChoice = null)
        val target = opts.getOrNull(sel.targetIndex ?: -1)
        assertNotNull("sem alvo de áudio", target)
        val params = exo.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages(*AudioLanguagePolicy.preferredLanguageChain(audioLang).toTypedArray())
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setOverrideForType(target!!.selectionOverride())
            .build()
        exo.trackSelectionParameters = params
        RobolectricUtil.runMainLooperUntil(
            {
                exo.playerError != null ||
                    trackOpts(exo.currentTracks, C.TRACK_TYPE_AUDIO, "Áudio", originalLang)
                        .any { it.selected && it.stableKey() == target.stableKey() }
            },
            TimeUnit.SECONDS.toMillis(10),
            Clock.DEFAULT,
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertNull("player error: ${exo.playerError}", exo.playerError)
        val now = trackOpts(exo.currentTracks, C.TRACK_TYPE_AUDIO, "Áudio", originalLang)
            .firstOrNull { it.selected }
        assertEquals("override não fixou o alvo", target.stableKey(), now?.stableKey())
    }

    private fun selectedAudioLang(exo: ExoPlayer): String? {
        for (g in exo.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSelected(i)) continue
                val f = g.getTrackFormat(i)
                return AudioLanguagePolicy.trackTag(f.language, f.label)
            }
        }
        return null
    }

    @Test
    fun realExoPlayerHlsNormalizedMasterExposesPortugueseAndPinSelectsPtBr() {
        val base = "https://cdn.test/hls/heartstopper/"
        val master = fixture("hls/heartstopper_like_master.m3u8")
        val audioSeg = bin("hls/seg_audio.ts")
        val videoSeg = bin("hls/seg_video.ts")
        val map = HashMap<String, ByteArray>()
        map["${base}master.m3u8"] = text(master)
        for (g in listOf("dub", "hq")) {
            for (n in listOf("en", "dublado", "ptbr", "pt", "en-ad")) {
                if (g == "hq" && n !in listOf("en", "dublado")) continue
                map["${base}$g/$n.m3u8"] = text(mediaPlaylist("$n-seg.ts"))
                map["${base}$g/$n-seg.ts"] = audioSeg
            }
        }
        for (v in listOf("360", "720", "1080")) {
            map["${base}video/$v.m3u8"] = text(mediaPlaylist("$v-seg.ts"))
            map["${base}video/$v-seg.ts"] = videoSeg
        }
        val (_, baseFactory) = serving(map, base)
        val wrapped = ManifestNormalizer.wrap(baseFactory, "${base}master.m3u8")
        val source = HlsMediaSource.Factory(wrapped)
            .setAllowChunklessPreparation(true)
            .createMediaSource(MediaItem.fromUri("${base}master.m3u8"))
        val exo = buildPlayer()
        try {
            exo.setMediaSource(source)
            exo.prepare()
            waitForReady(exo)
            val audioFormats = exo.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                .flatMap { g -> (0 until g.length).map { g.getTrackFormat(it) } }
            assertTrue(audioFormats.isNotEmpty())
            // LANGUAGE="pob" e NAME="Dublado"/LANGUAGE="und" foram normalizados
            // antes do Media3 interpretar o master.
            assertTrue(
                "formatos de áudio sem pt-BR: ${audioFormats.map { it.language to it.label }}",
                audioFormats.any { primaryLangCode(it.language) == "pt" },
            )
            // Nenhum TrackGroup pode misturar inglês e português sob o mesmo NAME.
            for (g in exo.currentTracks.groups) {
                if (g.type != C.TRACK_TYPE_AUDIO) continue
                val primaries = (0 until g.length).map {
                    primaryLangCode(AudioLanguagePolicy.trackTag(g.getTrackFormat(it).language, g.getTrackFormat(it).label))
                }.toSet()
                assertFalse("TrackGroup misturou idiomas: $primaries", primaries.size > 1)
            }
            // A seleção real do Media3 começa em inglês (DEFAULT=YES); depois da
            // reconciliação o override no TrackGroup atual fixa pt-BR.
            applyReconcile(exo, "pt", "en")
            val active = selectedAudioLang(exo)
            assertNotNull(active)
            assertEquals("pt", primaryLangCode(active))
        } finally {
            exo.release()
        }
    }

    @Test
    fun realExoPlayerDashManifestNormalizedExposesPtInSecondPeriodAndPinsFallbackInFirst() {
        val base = "https://cdn.test/dash/heartstopper/"
        val mpdUrl = "${base}manifest.mpd"
        val mpd = fixture("dash/heartstopper_like_periods.mpd")
        val media = hashMapOf(
            mpdUrl to text(mpd),
            "v-init.mp4" to bin("dash/v-init.mp4"),
            "v-1.m4s" to bin("dash/v-1.m4s"),
            "v-2.m4s" to bin("dash/v-2.m4s"),
            "a-init.mp4" to bin("dash/a-init.mp4"),
            "a-1.m4s" to bin("dash/a-1.m4s"),
            "a-2.m4s" to bin("dash/a-2.m4s"),
        )
        val (_, baseFactory) = serving(media, base)
        val wrapped = ManifestNormalizer.wrap(baseFactory, mpdUrl)

        // O parser real do Media3 lê o MPD normalizado: P1 só en; P2 tem pt-br
        // por lang e por label (Português/Dublado); P3 tem pt-BR e pt.
        val normalized = ManifestNormalizer.normalizeDashManifest(mpd)
        val manifest = DashManifestParser().parse(
            Uri.parse(mpdUrl),
            normalized.byteInputStream(Charsets.UTF_8),
        )
        assertEquals(3, manifest.getPeriodCount())
        fun audioLangs(period: Int): List<String?> {
            val p = manifest.getPeriod(period)
            return p.adaptationSets.filter { it.type == C.TRACK_TYPE_AUDIO }
                .map { normalizeLangTag(it.representations.firstOrNull()?.format?.language) }
        }
        assertEquals(listOf("en"), audioLangs(0))
        val p2 = audioLangs(1)
        assertTrue("P2 sem pt-br: $p2", p2.any { it == "pt-br" })
        assertTrue("P2 sem pt (Dublado): $p2", p2.any { it == "pt" })
        assertTrue("P3 sem pt/pt-br: ${audioLangs(2)}", audioLangs(2).any { primaryLangCode(it) == "pt" })

        // Player real no P1 (sem pt): escolhe en como fallback determinístico,
        // fixa override e sinaliza PREFERRED_MISSING em vez de ficar sem alvo.
        val source = DashMediaSource.Factory(wrapped)
            .createMediaSource(MediaItem.fromUri(mpdUrl))
        val exo = buildPlayer()
        try {
            exo.setMediaSource(source)
            exo.prepare()
            waitForReady(exo)
            awaitAudioTracks(exo)
            val opts = trackOpts(exo.currentTracks, C.TRACK_TYPE_AUDIO, "Áudio", "en")
            assertTrue("P1 sem faixas de áudio (${exo.currentTracks.groups.size} grupos)", opts.isNotEmpty())
            val infos = opts.map { o ->
                AudioTrackInfo(o.langTag ?: o.langCode(), o.baseLabel, o.ad, o.selected, o.stableKey())
            }
            val sel = decideAudioSelection(infos, "pt", "en", adWanted = false, manualChoice = null)
            assertTrue(
                "P1 deveria sinalizar ausência de pt: $sel / ${infos.map { it.lang to it.label }}",
                sel.pick.preferredMissing || sel.pick.reason == AudioPickReason.PREFERRED_MISSING,
            )
            assertTrue("deveria fixar um alvo mesmo sem pt", sel.pin && sel.targetIndex != null)
            applyReconcile(exo, "pt", "en")
            assertEquals("en", primaryLangCode(selectedAudioLang(exo)))

            // Ao entrar no período 2 (PT2S), o Media3 revela faixas novas
            // (pt-BR/Dublado); a reconciliação precisa fixar pt-BR sem reiniciar.
            exo.seekTo(2_000L)
            RobolectricUtil.runMainLooperUntil(
                {
                    trackOpts(exo.currentTracks, C.TRACK_TYPE_AUDIO, "Áudio", "en").any {
                        primaryLangCode(it.langTag) == "pt"
                    }
                },
                TimeUnit.SECONDS.toMillis(10),
                Clock.DEFAULT,
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertNull("player error ao entrar no P2: ${exo.playerError}", exo.playerError)
            applyReconcile(exo, "pt", "en")
            assertEquals("pt-br", selectedAudioLang(exo))
        } finally {
            exo.release()
        }
    }

    private fun awaitAudioTracks(exo: ExoPlayer) {
        RobolectricUtil.runMainLooperUntil(
            {
                exo.playerError != null ||
                    exo.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
            },
            TimeUnit.SECONDS.toMillis(10),
            Clock.DEFAULT,
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertNull("player error: ${exo.playerError}", exo.playerError)
    }

    @Test
    fun realExoPlayerHlsProtoManifestWithPortugueseLabelAndEnglishCodePinsPortuguese() {
        // Caso MKV/HLS hostil: LANGUAGE="en" (default do extrator) mas NAME humano
        // em português; o rótulo vence e o override fixa a faixa em pt.
        val base = "https://cdn.test/hls/edge/"
        val master = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="en.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Português (Brasil)",LANGUAGE="en",DEFAULT=NO,AUTOSELECT=YES,URI="pt.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,AUDIO="g",CODECS="avc1.4d401f,mp4a.40.2"
            v.m3u8
        """.trimIndent()
        val audioSeg = bin("hls/seg_audio.ts")
        val videoSeg = bin("hls/seg_video.ts")
        val map = mapOf(
            "${base}master.m3u8" to text(master),
            "${base}v.m3u8" to text(mediaPlaylist("v-seg.ts")),
            "${base}v-seg.ts" to videoSeg,
            "${base}en.m3u8" to text(mediaPlaylist("en-seg.ts")),
            "${base}en-seg.ts" to audioSeg,
            "${base}pt.m3u8" to text(mediaPlaylist("pt-seg.ts")),
            "${base}pt-seg.ts" to audioSeg,
        )
        val (_, baseFactory) = serving(map, base)
        val wrapped = ManifestNormalizer.wrap(baseFactory, "${base}master.m3u8")
        val source = HlsMediaSource.Factory(wrapped)
            .setAllowChunklessPreparation(true)
            .createMediaSource(MediaItem.fromUri("${base}master.m3u8"))
        val exo = buildPlayer()
        try {
            exo.setMediaSource(source)
            exo.prepare()
            waitForReady(exo)
            applyReconcile(exo, "pt", "en")
            assertEquals("pt", primaryLangCode(selectedAudioLang(exo)))
        } finally {
            exo.release()
        }
    }
}
