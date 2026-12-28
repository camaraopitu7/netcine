package com.lumen.app

import androidx.compose.ui.geometry.Rect
import com.lumen.app.ui.ProfileIntroController
import com.lumen.app.ui.ProfileIntroTimeline
import com.lumen.app.ui.ProfileStart
import com.lumen.app.ui.profileDestinationFor
import com.lumen.app.ui.toProfileStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Geometria e linha do tempo da animação de entrada/troca de perfil: o avatar parte
 * exatamente de onde está o avatar real tocado (tamanho e centro), cresce até o centro,
 * o fundo fica preto puro na pausa central e a saída termina no avatar da barra.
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
    fun avatarStartsExactlyAtTheTappedProfileBoundsAndGrowsToCenter() {
        val starts = listOf(
            ProfileStart(189f, 1800f, base), // tile do seletor (78dp)
            ProfileStart(300f, 1950f, base * 66f / 78f), // folha/aba (66dp)
            ProfileStart(540f, 1300f, base * 88f / 78f), // tela de perfis (88dp)
            ProfileStart(960f, 1500f, base * 58f / 78f), // folha com 5 perfis (58dp)
        )
        val centerAt = ProfileIntroTimeline.EnterEnd
        for (s in starts) {
            val begin = ProfileIntroTimeline.flight(0f, cx, cy, s, base, destX, destY, destScale)
            // Começa exatamente no centro e no tamanho do avatar real: sem salto nem cópia.
            assertEquals(s.cx, begin.cx, 0.01f)
            assertEquals(s.cy, begin.cy, 0.01f)
            assertEquals(s.sizePx / base, begin.scale, 0.001f)
            assertEquals(1f, begin.alpha, 0.0001f)

            // No fim da entrada está exatamente no centro, grande e opaco.
            val centered = ProfileIntroTimeline.flight(
                centerAt - 0.0001f, cx, cy, s, base, destX, destY, destScale,
            )
            assertEquals(cx, centered.cx, 2f)
            assertEquals(cy, centered.cy, 2f)
            assertEquals(ProfileIntroTimeline.MidScale, centered.scale, 0.01f)
            assertEquals(1f, centered.alpha, 0.0001f)
        }
    }

    @Test
    fun realAvatarRectBecomesTheFlightStart() {
        val start = Rect(100f, 200f, 334f, 434f).toProfileStart()
        assertEquals(217f, start.cx, 0.01f)
        assertEquals(317f, start.cy, 0.01f)
        assertEquals(234f, start.sizePx, 0.01f)
    }

    @Test
    fun scrimIsPureBlackAroundCenteredAvatarAndRevealsAppAtTheEnd() {
        val start = ProfileStart(300f, 1900f, base * 66f / 78f)
        assertEquals(0f, ProfileIntroTimeline.scrim(0f), 0.001f)
        // Na pausa central o fundo é preto puro.
        val mid = (ProfileIntroTimeline.EnterEnd + ProfileIntroTimeline.ExitStart) / 2f
        assertEquals(1f, ProfileIntroTimeline.scrim(mid), 0.001f)
        assertEquals(1f, ProfileIntroTimeline.scrim(ProfileIntroTimeline.ExitStart), 0.001f)
        // No fim da saída o app está totalmente revelado e o avatar da barra assume.
        assertEquals(0f, ProfileIntroTimeline.scrim(1f), 0.001f)
        val end = ProfileIntroTimeline.flight(1f, cx, cy, start, base, destX, destY, destScale)
        assertEquals(destX, end.cx, 0.5f)
        assertEquals(destY, end.cy, 0.5f)
        assertEquals(destScale, end.scale, 0.001f)
        assertEquals(0f, end.alpha, 0.001f)
    }

    @Test
    fun scrimStaysClearWhileAvatarLiftsFromTheTappedProfile() {
        // No começo do voo o perfil tocado continua visível: o preto só entra
        // depois que o avatar descolou, então não há corte para "avatar no meio".
        val early = ProfileIntroTimeline.EnterEnd * 0.10f
        assertEquals(0f, ProfileIntroTimeline.scrim(early), 0.0001f)
        val lifting = ProfileIntroTimeline.EnterEnd * 0.20f
        assertTrue(ProfileIntroTimeline.scrim(lifting) < 0.35f)
        // Meio da entrada: já escurecendo, mas ainda longe de preto total.
        val half = ProfileIntroTimeline.EnterEnd * 0.5f
        assertTrue(ProfileIntroTimeline.scrim(half) in 0.05f..0.95f)
        // Fim da entrada: preto puro para a pausa central.
        assertEquals(1f, ProfileIntroTimeline.scrim(ProfileIntroTimeline.EnterEnd), 0.0001f)
        // O fundo nunca volta a clarear durante a pausa nem no começo da saída.
        val exitMid = ProfileIntroTimeline.ExitStart + (1f - ProfileIntroTimeline.ExitStart) * 0.2f
        assertTrue(ProfileIntroTimeline.scrim(exitMid) >= 0.95f)
    }

    @Test
    fun phasesAreLongEnoughToReadAsContinuousMotion() {
        assertTrue(ProfileIntroTimeline.EnterMs >= 450)
        assertTrue(ProfileIntroTimeline.HoldMs >= 200)
        assertTrue(ProfileIntroTimeline.ExitMs >= 600)
        assertEquals(
            ProfileIntroTimeline.TotalMs.toFloat(),
            (ProfileIntroTimeline.EnterMs + ProfileIntroTimeline.HoldMs + ProfileIntroTimeline.ExitMs).toFloat(),
            0.0001f,
        )
    }

    @Test
    fun realDestinationBoundsMeasuredByTheNavBarDriveTheLanding() {
        val intro = ProfileIntroController()
        assertNull(intro.destinationBounds)
        val rect = Rect(800f, 2250f, 881f, 2331f)
        intro.noteDestination(rect)
        assertEquals(rect, intro.destinationBounds)
        // Atualizações equivalentes (subpixel) não disparam recomposição.
        intro.noteDestination(Rect(800.1f, 2250.1f, 881.1f, 2331.1f))
        assertEquals(rect, intro.destinationBounds)
        intro.noteDestination(Rect(10f, 20f, 100f, 110f))
        assertEquals(Rect(10f, 20f, 100f, 110f), intro.destinationBounds)
        intro.clearDestination()
        assertNull(intro.destinationBounds)
    }

    @Test
    fun timelineMovesFromTappedAvatarToCenterThenToBarWithoutGoingBack() {
        val start = ProfileStart(300f, 1900f, base * 66f / 78f)
        val startScale = start.sizePx / base
        var lastScrim = -1f
        var lastScale = startScale
        var lastCx = start.cx
        var lastCy = start.cy
        var i = 0
        while (i <= 400) {
            val t = i / 400f
            val scrim = ProfileIntroTimeline.scrim(t)
            assertTrue(scrim in 0f..1f)
            // Depois que o preto some, ele não volta; na saída só cai.
            if (t >= ProfileIntroTimeline.ExitStart) assertTrue(scrim <= lastScrim + 0.0001f)
            lastScrim = scrim
            val f = ProfileIntroTimeline.flight(t, cx, cy, start, base, destX, destY, destScale)
            when {
                t <= ProfileIntroTimeline.EnterEnd -> {
                    // Entrada: sobe do avatar até o centro sem recuar e só cresce.
                    assertTrue(f.cx >= lastCx - 0.02f)
                    assertTrue(f.cy <= lastCy + 0.02f)
                    assertTrue(f.scale >= lastScale - 0.001f)
                    assertTrue(f.scale <= ProfileIntroTimeline.MidScale * 1.03f)
                }
                t < ProfileIntroTimeline.ExitStart -> {
                    // Pausa central: parado no centro, só com a respiração leve.
                    assertEquals(cx, f.cx, 0.01f)
                    assertEquals(cy, f.cy, 0.01f)
                    assertTrue(f.scale in ProfileIntroTimeline.MidScale..(ProfileIntroTimeline.MidScale * 1.03f))
                }
                else -> {
                    // Saída: desce do centro até o avatar da barra, sem passar dele.
                    assertTrue(f.cx >= lastCx - 0.02f)
                    assertTrue(f.cy >= lastCy - 0.02f)
                    assertTrue(f.cx <= destX + 0.05f)
                    assertTrue(f.cy <= destY + 0.05f)
                }
            }
            assertTrue(f.alpha in 0f..1f)
            lastScale = f.scale
            lastCx = f.cx
            lastCy = f.cy
            i++
        }
        val end = ProfileIntroTimeline.flight(1f, cx, cy, start, base, destX, destY, destScale)
        assertEquals(destX, end.cx, 0.5f)
        assertEquals(destY, end.cy, 0.5f)
        assertEquals(destScale, end.scale, 0.001f)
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
        intro.play("Ana", start = ProfileStart(100f, 200f, base), enter = { true }, onDone = { done++ }, onCancelled = { cancelled++ })
        assertEquals(1, done)
        assertEquals(0, cancelled)

        intro.play("Ana", start = ProfileStart(100f, 200f, base), enter = { false }, onDone = { done++ }, onCancelled = { cancelled++ })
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
        intro.play("Ana", start = ProfileStart(111f, 222f, 333f), enter = { true }, onCancelled = { firstCancelled++ })
        assertTrue(intro.active)
        intro.play("Bia", start = ProfileStart(1f, 2f, 3f), enter = { true }, onCancelled = { secondCancelled++ })
        // A primeira animação continua no comando; a segunda é recusada na hora.
        assertEquals("Ana", intro.request?.name)
        assertEquals(ProfileStart(111f, 222f, 333f), intro.request?.start)
        assertEquals(0, firstCancelled)
        assertEquals(1, secondCancelled)
        assertFalse(intro.entered)
    }
}
