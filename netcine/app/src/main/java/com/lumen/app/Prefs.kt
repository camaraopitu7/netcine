package com.lumen.app

import android.content.Context
import android.content.SharedPreferences

/**
 * Abre as preferências do app. Na primeira abertura depois da troca de nome,
 * copia os dados guardados no arquivo antigo para o novo, para perfis,
 * add-ons, histórico, ajustes e downloads continuarem iguais.
 */
object AppPrefs {
    private val legacy = mapOf(
        "netcine" to "lumen",
        "netcine_dl" to "lumen_dl",
        "netcine_users" to "lumen_users",
        "netcine_profile_prefs" to "lumen_profile_prefs",
        "netcine_settings" to "lumen_settings",
        "netcine_tr" to "lumen_tr",
        "netcine_trailers" to "lumen_trailers",
        "netcine_picker" to "lumen_picker",
    )

    fun open(context: Context, name: String): SharedPreferences {
        val app = context.applicationContext ?: context
        val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        val oldName = legacy[name] ?: return prefs
        if (prefs.all.isNotEmpty()) return prefs
        val old = app.getSharedPreferences(oldName, Context.MODE_PRIVATE)
        val all = old.all
        if (all.isNotEmpty()) {
            val e = prefs.edit()
            for ((k, v) in all) {
                when (v) {
                    is String -> e.putString(k, v)
                    is Boolean -> e.putBoolean(k, v)
                    is Int -> e.putInt(k, v)
                    is Long -> e.putLong(k, v)
                    is Float -> e.putFloat(k, v)
                    is Set<*> -> {
                        @Suppress("UNCHECKED_CAST")
                        e.putStringSet(k, v as Set<String>)
                    }
                }
            }
            if (!e.commit()) return prefs
        }
        app.deleteSharedPreferences(oldName)
        return prefs
    }
}
