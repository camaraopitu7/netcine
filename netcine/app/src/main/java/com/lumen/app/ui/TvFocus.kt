package com.lumen.app.ui

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.dp
import com.lumen.app.BuildConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Destaque de foco da TV: contorno branco de 3dp e um leve realce, para o controle
 * remoto mostrar sempre onde está a seleção. Instalado em LocalIndication, vale para
 * todo clique padrão (listas, abas, cartões, botões e linhas) sem repetir código.
 */
val TvFocusIndication: IndicationNodeFactory = object : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        TvFocusNode(interactionSource)

    override fun hashCode(): Int = -1729

    override fun equals(other: Any?): Boolean = other === this
}

private class TvFocusNode(private val interactionSource: InteractionSource) :
    Modifier.Node(),
    DrawModifierNode {

    private var focused = false
    private var pressed = false
    private var collectJob: Job? = null

    override fun onAttach() {
        focused = false
        pressed = false
        collectJob?.cancel()
        collectJob = coroutineScope.launch {
            var focusCount = 0
            var pressCount = 0
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is FocusInteraction.Focus -> focusCount++
                    is FocusInteraction.Unfocus -> focusCount--
                    is PressInteraction.Press -> pressCount++
                    is PressInteraction.Release -> pressCount--
                    is PressInteraction.Cancel -> pressCount--
                }
                val nowFocused = focusCount > 0
                val nowPressed = pressCount > 0
                if (nowFocused != focused || nowPressed != pressed) {
                    focused = nowFocused
                    pressed = nowPressed
                    invalidateDraw()
                }
            }
        }
    }

    override fun onDetach() {
        collectJob?.cancel()
        collectJob = null
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!focused && !pressed) return
        val stroke = 3.dp.toPx()
        val inset = stroke / 2f
        val w = (size.width - stroke).coerceAtLeast(0f)
        val h = (size.height - stroke).coerceAtLeast(0f)
        val r = CornerRadius(8.dp.toPx())
        if (pressed) {
            drawRoundRect(
                color = Color.White.copy(alpha = 0.18f),
                topLeft = Offset(inset, inset),
                size = Size(w, h),
                cornerRadius = r,
            )
        }
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(inset, inset),
            size = Size(w, h),
            cornerRadius = r,
            style = Stroke(width = stroke),
        )
    }
}

/**
 * Borda branca de foco para controles do Material (Button, TextButton, Switch e menus),
 * que desenham o próprio efeito e não usam LocalIndication. No celular não cria estado.
 */
fun Modifier.tvFocusRing(shape: Shape = RoundedCornerShape(10.dp)): Modifier = composed {
    if (!BuildConfig.TV) return@composed this
    var focused by remember { mutableStateOf(false) }
    this
        .onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(3.dp, Color.White, shape) else Modifier)
}

/**
 * Bloqueia o foco de todo um bloco da interface da TV (inclusive dos botões
 * internos) quando [blocked] é verdadeiro. Sem isso, as setas do controle podem
 * escapar para telas escondidas atrás do player, dos detalhes ou de um pop-up.
 * O bloco volta a ser navegável assim que [blocked] fica falso.
 */
fun Modifier.tvFocusGate(blocked: Boolean): Modifier = composed {
    if (!BuildConfig.TV) return@composed this
    this.focusGroup().focusProperties {
        canFocus = !blocked
        if (blocked) onEnter = { cancelFocusChange() }
    }
}

/**
 * Memória de foco da TV. Guarda o último cartão que recebeu o foco e devolve o foco a ele
 * quando uma tela por cima (detalhes, player) é fechada, em vez de jogar a seleção de volta
 * para o destaque lá no topo. Cada tela cria a sua própria memória com `remember`.
 */
class TvFocusMemory {
    private val requesters = HashMap<String, FocusRequester>()

    /** Chave do último item que ficou em foco (null se ainda não houve nenhum). */
    var lastKey: String? = null

    fun requester(key: String): FocusRequester = requesters.getOrPut(key) { FocusRequester() }

    /** Devolve o foco ao último item. Retorna false se ele não está mais na tela. */
    fun restore(): Boolean {
        val key = lastKey ?: return false
        val r = requesters[key] ?: return false
        return try {
            // Em versões novas do Compose requestFocus() devolve Boolean; nas antigas, Unit.
            val ok: Any = r.requestFocus()
            ok != false
        } catch (e: Exception) {
            false
        }
    }
}
