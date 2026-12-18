package com.lumen.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Avisa os players de trailer/clipe que a pessoa mexeu no volume do aparelho.
 * Quem estiver em mudo sai do mudo na hora, sem precisar achar o botão de som.
 */
object TrailerSound {
    var rev by mutableIntStateOf(0)
        private set

    fun wake() {
        rev++
    }
}
