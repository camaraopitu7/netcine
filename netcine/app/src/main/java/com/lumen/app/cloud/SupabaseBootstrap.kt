package com.lumen.app.cloud

import android.content.Context
import com.lumen.app.BuildConfig

/**
 * Bootstrap opcional do Supabase.
 *
 * A URL do projeto e a chave anon pública vêm do build (variáveis de ambiente
 * `NETCINE_SUPABASE_URL` e `NETCINE_SUPABASE_ANON_KEY`, gravadas em BuildConfig).
 * Sem elas [cloud] devolve null e o app continua 100% local/offline. A chave
 * `service_role` nunca é usada no app: só existe nos testes/CI.
 */
object SupabaseBootstrap {

    fun cloud(context: Context): CloudBackend? {
        val config = SupabaseConfig(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY)
        if (!config.isConfigured) return null
        return try {
            val http = SupabaseHttpClient(config)
            val auth = SupabaseAuthRepository(context, config, http = http)
            CloudBackend(auth, SupabaseCloudGateway(http, auth))
        } catch (_: Throwable) {
            null
        }
    }

    fun isAvailable(context: Context): Boolean = cloud(context) != null

    /**
     * Usado pelos testes/emulador: cria um backend isolado com sessão própria
     * (SharedPreferences por nome) e a mesma configuração pública do servidor local.
     */
    fun cloudFor(context: Context, config: SupabaseConfig, sessionName: String): CloudBackend {
        val http = SupabaseHttpClient(config)
        val auth = SupabaseAuthRepository(context, config, sessionName, http)
        return CloudBackend(auth, SupabaseCloudGateway(http, auth))
    }
}
