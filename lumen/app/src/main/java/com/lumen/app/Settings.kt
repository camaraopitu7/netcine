package com.lumen.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** Opções da tela "Configurações do aplicativo" guardadas neste aparelho. */
class AppSettings(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("lumen_settings", Context.MODE_PRIVATE)

    /** Só reproduz quando estiver no Wi-Fi (ou rede cabeada). */
    var wifiOnlyPlay: Boolean
        get() = p.getBoolean("wifi_play", false)
        set(v) { p.edit().putBoolean("wifi_play", v).apply() }

    /** Só baixa quando estiver no Wi-Fi. */
    var wifiOnlyDownload: Boolean
        get() = p.getBoolean("wifi_dl", true)
        set(v) { p.edit().putBoolean("wifi_dl", v).apply() }

    /** Prefere a versão mais leve da fonte, para ocupar menos espaço. */
    var saver: Boolean
        get() = p.getBoolean("saver", false)
        set(v) { p.edit().putBoolean("saver", v).apply() }

    /** Mostra a notificação dos downloads. */
    var notifications: Boolean
        get() = p.getBoolean("notif", true)
        set(v) { p.edit().putBoolean("notif", v).apply() }
}

/** True quando a conexão atual é Wi-Fi ou cabo (e não dados móveis). */
fun isOnWifi(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
}
