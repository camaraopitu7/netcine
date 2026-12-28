package com.lumen.app

import android.content.Context
import android.content.Intent
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Protege extras usados só pelas notificações do próprio app (`install_update`,
 * `open_downloads`). O MainActivity é exportado (launcher/deep links); sem essa
 * marca aleatória guardada em prefs privadas, outro app poderia abri-lo com
 * extras forjados para pular direto ao instalador ou à tela de downloads.
 * O PendingIntent é imutável, então apps externos não conseguem ler esta marca.
 */
object InternalLaunch {
    const val EXTRA_TOKEN = "internal_token"
    private const val PREFS = "netcine_internal_launch"
    private const val KEY_TOKEN = "token"

    @Synchronized
    private fun token(context: Context): String {
        val app = context.applicationContext ?: context
        val prefs = AppPrefs.open(app, PREFS)
        prefs.getString(KEY_TOKEN, null)?.takeIf { it.length >= 32 }?.let { return it }
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val generated = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        // commit(): o token precisa estar no disco antes de ir no PendingIntent da notificação.
        prefs.edit().putString(KEY_TOKEN, generated).commit()
        return generated
    }

    fun putExtra(intent: Intent, context: Context) {
        intent.putExtra(EXTRA_TOKEN, token(context))
    }

    fun isInternal(intent: Intent, context: Context): Boolean {
        val provided = intent.getStringExtra(EXTRA_TOKEN) ?: return false
        return MessageDigest.isEqual(
            provided.toByteArray(Charsets.UTF_8),
            token(context).toByteArray(Charsets.UTF_8),
        )
    }
}
