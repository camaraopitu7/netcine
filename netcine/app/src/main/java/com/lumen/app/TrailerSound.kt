package com.lumen.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Som dos trailers durante a sessão: fica compartilhado entre os títulos e ligado
 * enquanto o app continua aberto (inclusive em segundo plano). Ao voltar para o
 * app, o trailer retoma do mesmo ponto com o som que a pessoa deixou. Quando o app
 * é fechado de verdade, o estado em memória volta a ficar desligado (e um processo
 * novo já começa no mudo), então os trailers voltam mudos até a pessoa ativar
 * manualmente. Mexer no volume do aparelho também liga.
 */
object TrailerSound {
    private var prefs: SharedPreferences? = null

    /** Avisa os clipes (aba Trailers) para saírem do mudo quando o volume é mexido. */
    var rev by mutableIntStateOf(0)
        private set

    var enabled by mutableStateOf(false)
        private set

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = AppPrefs.open(ctx.applicationContext, "netcine_settings")
        prefs = p
        // Versões antigas guardavam o som ligado no aparelho; essa preferência não
        // vale mais entre execuções: cada abertura começa com o som desligado.
        if (p.contains("trailer_sound")) p.edit().remove("trailer_sound").apply()
        enabled = false
    }

    fun change(on: Boolean) {
        if (enabled == on) return
        enabled = on
    }

    fun toggle() = change(!enabled)

    /** Ao fechar o aplicativo de verdade: o próximo trailer começa no mudo. */
    fun reset() {
        if (enabled) enabled = false
    }

    fun wake() {
        rev++
        change(true)
    }
}
