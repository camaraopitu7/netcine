package com.lumen.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings

/** Opções da tela "Configurações do aplicativo" guardadas neste aparelho. */
class AppSettings(context: Context) {
    private val app = context.applicationContext
    private val p = AppPrefs.open(app, "netcine_settings")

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

    /**
     * Audiodescrição ligada neste aparelho. Até a pessoa mexer neste botão no
     * app, segue a opção de acessibilidade do sistema; sem ela, fica desligada.
     * Add-ons extras de audiodescrição só são ativados quando isto está ligado.
     */
    var adDescription: Boolean
        get() = if (p.contains("ad_desc")) p.getBoolean("ad_desc", false) else deviceAudioDescriptionOn(app)
        set(v) { p.edit().putBoolean("ad_desc", v).apply() }

    /** Legendas ligadas por padrão no player (a pessoa ativa em Acessibilidade). */
    var subtitlesOn: Boolean
        get() = p.getBoolean("subs_on", false)
        set(v) { p.edit().putBoolean("subs_on", v).apply() }
}

/** True quando o aparelho já está com a audiodescrição habilitada nas opções de acessibilidade. */
fun deviceAudioDescriptionOn(context: Context): Boolean {
    val cr = context.applicationContext.contentResolver
    // Chave do AOSP (Settings.Secure.ENABLED_ACCESSIBILITY_AUDIO_DESCRIPTION_BY_DEFAULT)
    // e nomes usados por algumas configurações regionais.
    val keys = listOf(
        "enabled_accessibility_audio_description_by_default",
        "audio_description",
        "audio_description_enabled",
    )
    return keys.any { key ->
        val intOn = runCatching { Settings.Secure.getInt(cr, key, 0) == 1 }.getOrDefault(false)
        val text = runCatching { Settings.Secure.getString(cr, key)?.trim()?.lowercase() }.getOrNull()
        intOn || text == "1" || text == "true" || text == "yes" || text == "on"
    }
}

/** True quando a conexão atual é Wi-Fi ou cabo (e não dados móveis). */
fun isOnWifi(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
}
