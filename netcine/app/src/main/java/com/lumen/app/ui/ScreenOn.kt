package com.lumen.app.ui

import android.app.Activity
import android.view.Window
import android.view.WindowManager

/**
 * Mantém a tela acesa enquanto algo estiver reproduzindo (player principal,
 * trailers nos detalhes, clipes e miniaturas em reprodução). Vários players
 * podem coexistir durante a transição entre telas; a flag FLAG_KEEP_SCREEN_ON
 * só sai quando o último solta, para a tela nunca apagar durante a reprodução.
 */
internal object ScreenOn {
    private val holders = HashSet<Any>()
    private var window: Window? = null

    fun hold(activity: Activity?, token: Any) {
        if (activity != null) window = activity.window
        if (holders.add(token)) apply()
    }

    fun release(token: Any) {
        if (holders.remove(token)) apply()
    }

    private fun apply() {
        val w = window ?: return
        if (holders.isEmpty()) w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}
