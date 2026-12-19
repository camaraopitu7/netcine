package com.lumen.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Som dos trailers, compartilhado por todos os títulos durante a sessão: se a
 * pessoa liga o som em um trailer, os títulos seguintes já abrem com som, sem
 * precisar ligar de novo a cada troca. Ao sair do aplicativo o estado em memória
 * é desligado (e não fica guardado no aparelho), então ao abrir de novo os
 * trailers voltam no mudo até a pessoa ativar manualmente. Mexer no volume do
 * aparelho também liga.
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

    /** Ao sair do aplicativo: o próximo trailer (mesmo ao reabrir) começa no mudo. */
    fun reset() {
        if (enabled) enabled = false
    }

    fun wake() {
        rev++
        change(true)
    }
}
