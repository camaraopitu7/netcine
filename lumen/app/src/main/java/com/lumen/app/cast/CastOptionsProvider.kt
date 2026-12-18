package com.lumen.app.cast

import android.content.Context
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider

/**
 * Configuração do Google Cast. O "Default Media Receiver" é o receptor público do
 * Google: toca MP4, HLS e DASH direto na TV sem precisar publicar um receptor.
 */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions =
        CastOptions.Builder()
            .setReceiverApplicationId(APP_ID)
            .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null

    companion object {
        /** Receptor padrão do Google Cast, aberto a qualquer aplicativo. */
        const val APP_ID = "CC1AD845"
    }
}
