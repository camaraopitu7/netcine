package com.lumen.app

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment

/** Baixa o vídeo para assistir sem internet. Funciona com links diretos (mp4 e similares). */
class Downloads(private val context: Context) {
    private val prefs = context.getSharedPreferences("lumen_dl", Context.MODE_PRIVATE)
    private val settings = AppSettings(context)
    private val dm get() = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    /** Inicia o download e devolve true se foi aceito pelo sistema. */
    fun start(key: String, title: String, s: StreamItem): Boolean {
        val u = Uri.parse(s.url)
        if (u.scheme != "http" && u.scheme != "https") return false
        if (s.url.substringBefore('?').endsWith(".m3u8", true)) return false // fluxo HLS não vira um arquivo só
        return try {
            val r = DownloadManager.Request(u)
                .setTitle(title)
                .setNotificationVisibility(
                    if (settings.notifications) DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    else DownloadManager.Request.VISIBILITY_HIDDEN,
                )
                .setAllowedNetworkTypes(
                    if (settings.wifiOnlyDownload) DownloadManager.Request.NETWORK_WIFI
                    else DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE,
                )
                .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_MOVIES, "lumen_" + key.hashCode().toString().replace('-', 'n') + ".mp4")
            s.headers.forEach { (k, v) -> r.addRequestHeader(k, v) }
            if (s.headers.keys.none { it.equals("User-Agent", true) }) {
                r.addRequestHeader("User-Agent", Http.PLAYER_UA)
            }
            prefs.edit().putLong("dl_$key", dm.enqueue(r)).apply()
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Endereço do arquivo baixado, se o download terminou. */
    fun localUri(key: String): String? {
        val id = prefs.getLong("dl_$key", -1L)
        if (id < 0) return null
        return try {
            dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
                if (c != null && c.moveToFirst()) {
                    val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    if (st == DownloadManager.STATUS_SUCCESSFUL) c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)) else null
                } else null
            }
        } catch (e: Exception) {
            null
        }
    }

    fun isStarted(key: String) = prefs.getLong("dl_$key", -1L) >= 0

    /** Baixar só quando estiver no Wi-Fi, para não gastar os dados do celular. */
    var wifiOnly: Boolean
        get() = settings.wifiOnlyDownload
        set(value) { settings.wifiOnlyDownload = value }

    /** Prefere a versão mais leve da fonte, para ocupar menos espaço. */
    var saver: Boolean
        get() = settings.saver
        set(value) { settings.saver = value }
}
