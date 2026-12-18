package com.lumen.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

/**
 * "Voltar" que sempre fecha o teclado primeiro: com o teclado aberto, o gesto
 * ou botão só fecha o teclado; o próximo é que executa a navegação normal.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ImeBackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val imeVisible = WindowInsets.isImeVisible
    BackHandler(enabled = enabled) {
        if (imeVisible) {
            keyboard?.hide()
            focus.clearFocus(force = true)
        } else {
            onBack()
        }
    }
}
