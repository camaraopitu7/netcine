package com.lumen.app

import com.lumen.app.ui.ProfileIntroController
import com.lumen.app.ui.ProfileIntroTimeline
import com.lumen.app.ui.ProfileOrigin
import com.lumen.app.ui.profileDestinationFor
import com.lumen.app.ui.profileOriginFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Geometria e linha do tempo da animação de entrada/troca de perfil: origem por
 * posição do perfil (1º..5º), avatar chegando ao centro no fim da entrada, fundo
 * preto puro na pausa central e saída sincronizada até o avatar da barra.
 */
class ProfileIntroTest {
    private val w = 1080f
    private val h = 2400f
    private val base = 234f // 78dp a 3x
    private val cx = w / 2f
    private val cy = h * 0.46f
    private val destX = w - 48f - 250f
    private val destY = h - 96f
    private val destScale = 27f / 78f

    @Test
    fun originFollowsProfilePosition() {
        assertEquals(ProfileOrigin.Left, profileOriginFor(0))
        assertEquals(ProfileOrigin.UpLeft, profileOriginFor(1))
        assertEquals(ProfileOrigin.Top, profileOriginFor(2))
        assertEquals(ProfileOrigin.UpRight, profileOriginFor(3))
        assertEquals(ProfileOrigin.Right, profileOriginFor(4))
        assertEquals(ProfileOrigin.Right, profileOriginFor(9))
        assertEquals(ProfileOrigin.Left, profileOriginFor(-1))
    }

    @Test
    fun avatarStartsOffScreenOnItsSideAndArrivesAtCenterScaled() {
        val centerAt = ProfileIntroTimeline.EnterEnd
        for (i in 0..4) {
            val origin = profileOriginFor(i)
            val start = ProfileIntroTimeline.flight(
                0f, cx, cy, w, h, base, origin, destX, destY, destScale,
            )
            // Começa fora da tela, do lado da origem (metade do avatar já grande).
            val half = base * ProfileIntroTimeline.MidScale * 0.5f
            val left = start.cx - half
            val right = start.cx + half
            val top = start.cy - half
            val bottom = start.cy + half
            when (origin) {
                ProfileOrigin.Left -> assertTrue(right <= 0.5f)
                ProfileOrigin.Right -> assertTrue(left >= w - 0.5f)
                ProfileOrigin.Top -> assertTrue(bottom <= 0.5f)
                ProfileOrigin.UpLeft -> assertTrue(right <= 0.5f || bottom <= 0.5f)
                ProfileOrigin.UpRight -> assertTrue(left >= w - 0.5f || bottom <= 0.5f)
            }
            // No fim da entrada está exatamente no centro, grande e opaco.
            val centered = ProfileIntroTimeline.flight(
                centerAt - 0.0001f, cx, cy, w, h, base, origin, destX, destY, destScale,
            )
            assertEquals(cx, centered.cx, 2f)
            assertEquals(cy, centered.cy, 2f)
            assertEquals(ProfileIntroTimeline.MidScale, centered.scale, 0.01f)
            assertEquals(1f, centered.alpha, 0.0001f)
        }
    }

    @Test
    fun scrimIsPureBlackAroundCenteredAvatarAndRevealsAppAtTheEnd() {
        assertEquals(0f, ProfileIntroTimeline.scrim(0f), 0.001f)
        // Na pausa central o fundo é preto puro.
        val mid = (ProfileIntroTimeline.EnterEnd + ProfileIntroTimeline.ExitStart) / 2f
        assertEquals(1f, ProfileIntroTimeline.scrim(mid), 0.001f)
        assertEquals(1f, ProfileIntroTimeline.scrim(ProfileIntroTimeline.ExitStart), 0.001f)
        // No fim da saída o app está totalmente revelado e o avatar da barra assume.
        assertEquals(0f, ProfileIntroTimeline.scrim(1f), 0.001f)
        val end = ProfileIntroTimeline.flight(1f, cx, cy, w, h, base, ProfileOrigin.Left, destX, destY, destScale)
        assertEquals(destX, end.cx, 0.5f)
        assertEquals(destY, end.cy, 0.5f)
        assertEquals(destScale, end.scale, 0.001f)
        assertEquals(0f, end.alpha, 0.001f)
    }

    @Test
    fun timelineIsMonotonicAndScrimNeverDipsDuringExit() {
        var lastScrim = -1f
        var lastCx = Float.NaN
        var i = 0
        while (i <= 400) {
            val t = i / 400f
            val scrim = ProfileIntroTimeline.scrim(t)
            assertTrue(scrim in 0f..1f)
            // Depois que o preto some, ele não volta; na saída só cai.
            if (t >= ProfileIntroTimeline.ExitStart) assertTrue(scrim <= lastScrim + 0.0001f)
            lastScrim = scrim
            val f = ProfileIntroTimeline.flight(t, cx, cy, w, h, base, ProfileOrigin.Left, destX, destY, destScale)
            if (t >= ProfileIntroTimeline.ExitStart) {
                // Saindo para a direita: o avatar só avança até a barra.
                if (!lastCx.isNaN()) assertTrue(f.cx >= lastCx - 0.01f)
                assertTrue(f.cx <= destX + 0.01f)
                lastCx = f.cx
            }
            assertTrue(f.scale > 0f)
            assertTrue(f.alpha in 0f..1f)
            i++
        }
    }

    @Test
    fun destinationMatchesTheRealAvatarInPhoneNavBarAndTvTopBar() {
        // Celular: 4º item da barra (largura - 32dp de margem, 8dp de padding interno,
        // 4 itens) e avatar centralizado na coluna (27dp + 3dp + 13dp de rótulo em 52dp).
        val unit = 3f
        val navBottom = 60f
        val phone = profileDestinationFor(1080f, 2400f, navBottom, unit, tv = false)
        assertEquals(1080f * 0.875f - 15f * unit, phone.x, 0.5f)
        assertEquals(2400f - navBottom - 47f * unit, phone.y, 0.5f)
        assertEquals(27f / ProfileIntroTimeline.AvatarDp, phone.scale, 0.0001f)

        // TV: barra superior com margem de 48dp, item com 16dp/8dp e avatar de 30dp.
        val tv = profileDestinationFor(1920f, 1080f, 0f, unit, tv = true)
        assertEquals((48f + 16f + 15f) * unit, tv.x, 0.5f)
        assertEquals((16f + 8f + 15f) * unit, tv.y, 0.5f)
        assertEquals(30f / ProfileIntroTimeline.AvatarDp, tv.scale, 0.0001f)
    }

    @Test
    fun withoutHostEntryRunsSynchronouslyAndReportsResult() {
        val intro = ProfileIntroController()
        var done = 0
        var cancelled = 0
        intro.play("Ana", 0, enter = { true }, onDone = { done++ }, onCancelled = { cancelled++ })
        assertEquals(1, done)
        assertEquals(0, cancelled)

        intro.play("Ana", 0, enter = { false }, onDone = { done++ }, onCancelled = { cancelled++ })
        assertEquals(1, done)
        assertEquals(1, cancelled)
        assertNull(intro.request)
    }

    @Test
    fun secondPlayWhileOneIsPendingCancelsOnlyTheNewcomer() {
        val intro = ProfileIntroController()
        intro.attached = true
        var firstCancelled = 0
        var secondCancelled = 0
        intro.play("Ana", 0, enter = { true }, onCancelled = { firstCancelled++ })
        assertTrue(intro.active)
        intro.play("Bia", 1, enter = { true }, onCancelled = { secondCancelled++ })
        // A primeira animação continua no comando; a segunda é recusada na hora.
        assertEquals("Ana", intro.request?.name)
        assertEquals(0, firstCancelled)
        assertEquals(1, secondCancelled)
        assertFalse(intro.entered)
    }
}
