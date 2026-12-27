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

    private fun defaultUserAgent(app: Context): () -> String {
        val storage = AndroidCloudStorage(app)
        val identity = runCatching { AndroidDeviceInfo.read(app) }
            .getOrDefault(AndroidDeviceIdentity(name = "", model = ""))
        return {
            val device = runCatching { storage.deviceId() }
                .getOrDefault("00000000-0000-0000-0000-000000000000")
            netcineUserAgent(
                BuildConfig.VERSION_NAME,
                BuildConfig.TV,
                device,
                identity.name,
                identity.model,
            )
        }
    }

    fun cloud(context: Context): CloudBackend? {
        val config = SupabaseConfig(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY)
        if (!config.isConfigured) return null
        return try {
            val app = context.applicationContext ?: context
            val http = SupabaseHttpClient(config, userAgentProvider = defaultUserAgent(app))
            val auth = SupabaseAuthRepository(app, config, http = http)
            CloudBackend(auth, SupabaseCloudGateway(http, auth))
        } catch (_: Throwable) {
            null
        }
    }

    fun isAvailable(context: Context): Boolean = cloud(context) != null

    /**
     * Usado pelos testes/emulador: cria um backend isolado com sessão própria
     * (SharedPreferences por nome) e a mesma configuração pública do servidor local.
     * [userAgent] permite simular aparelhos diferentes no aviso de novo login.
     */
    fun cloudFor(
        context: Context,
        config: SupabaseConfig,
        sessionName: String,
        userAgent: String? = null,
    ): CloudBackend {
        val app = context.applicationContext ?: context
        val baseProvider = defaultUserAgent(app)
        val http = SupabaseHttpClient(
            config,
            userAgentProvider = { userAgent?.takeIf { it.isNotBlank() } ?: baseProvider() },
        )
        val auth = SupabaseAuthRepository(app, config, sessionName, http)
        return CloudBackend(auth, SupabaseCloudGateway(http, auth))
    }
}
