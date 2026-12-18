package com.lumen.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Preferência de som dos trailers, compartilhada por todos os títulos e guardada
 * no aparelho: se a pessoa liga o som em um trailer, os próximos já abrem com som;
 * se desliga, os próximos abrem no mudo. Mexer no volume do aparelho também liga.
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
        enabled = p.getBoolean("trailer_sound", false)
    }

    fun setEnabled(on: Boolean) {
        if (enabled == on) return
        enabled = on
        prefs?.edit()?.putBoolean("trailer_sound", on)?.apply()
    }

    fun toggle() = setEnabled(!enabled)

    fun wake() {
        rev++
        setEnabled(true)
    }
}
