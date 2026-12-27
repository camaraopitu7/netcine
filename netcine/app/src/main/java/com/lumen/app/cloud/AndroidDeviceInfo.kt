package com.lumen.app.cloud

import android.content.Context
import android.os.Build
import android.provider.Settings

/** Identificação legível do aparelho para o aviso de novo login. */
internal data class AndroidDeviceIdentity(
    /** Nome configurado em Configurações > Sobre o telefone (editável); fallback: modelo. */
    val name: String,
    /** Modelo real: fabricante + [Build.MODEL] (não é editável pelo usuário). */
    val model: String,
)

internal object AndroidDeviceInfo {

    fun read(context: Context): AndroidDeviceIdentity {
        val app = context.applicationContext ?: context
        val configured = runCatching {
            Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME)
        }.getOrNull()
        val model = DeviceInfoFormat.formatModel(Build.MANUFACTURER, Build.MODEL)
        val name = DeviceInfoFormat.sanitize(configured).ifBlank { model }
        return AndroidDeviceIdentity(name = name, model = model)
    }
}
