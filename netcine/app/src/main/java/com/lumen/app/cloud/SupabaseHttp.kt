package com.lumen.app.cloud

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Configuração pública do projeto Supabase (URL + chave anon; nunca service_role). */
data class SupabaseConfig(
    val url: String,
    val anonKey: String,
) {
    val isConfigured: Boolean get() = url.isNotBlank() && anonKey.isNotBlank()
}

internal data class HttpResult(val code: Int, val body: String) {
    val ok: Boolean get() = code in 200..299
    fun json(): JSONObject? = runCatching { if (body.isBlank()) null else JSONObject(body) }.getOrNull()
    fun jsonArray(): JSONArray? = runCatching { if (body.isBlank()) null else JSONArray(body) }.getOrNull()
}

/**
 * Identificador estável enviado no header `User-Agent` das chamadas de Auth.
 * Formato combinado com o gatilho SQL de aviso de novo login:
 * `Netcine/<versão> (Android Phone|TV; <id aleatório da instalação>; name=<b64url>; model=<b64url>)`
 * onde `name` é o nome configurado nas configurações do aparelho e `model` é o modelo
 * real (fabricante + Build.MODEL), em UTF-8 + base64url sem padding. Sem nome/modelo
 * (versões antigas ou testes), mantém o formato curto sem os dois campos.
 * Nunca inclui e-mail, IP, token ou qualquer dado pessoal.
 */
internal fun netcineUserAgent(
    versionName: String,
    isTv: Boolean,
    deviceId: String,
    deviceName: String = "",
    deviceModel: String = "",
): String {
    val version = versionName.trim()
        .filter { it.isLetterOrDigit() || it in "._+-" }
        .take(32)
        .ifBlank { "0" }
    val id = deviceId.trim()
        .filter { it.isLetterOrDigit() || it == '-' }
        .take(64)
        .ifBlank { "00000000-0000-0000-0000-000000000000" }
    val base = "Netcine/$version (Android ${if (isTv) "TV" else "Phone"}; $id"
    val name = encodeUserAgentField(deviceName)
    val model = encodeUserAgentField(deviceModel)
    if (name.isEmpty() && model.isEmpty()) return "$base)"
    return "$base; name=$name; model=$model)"
}

internal fun encodeUserAgentField(raw: String?): String {
    val clean = DeviceInfoFormat.sanitize(raw)
    if (clean.isBlank()) return ""
    return Base64.getUrlEncoder().withoutPadding()
        .encodeToString(clean.toByteArray(Charsets.UTF_8))
}

internal class SupabaseHttpClient(
    config: SupabaseConfig,
    private val http: OkHttpClient = defaultClient(),
    private val userAgentProvider: () -> String? = { null },
) {
    private val baseUrl: HttpUrl = requireNotNull(config.url.trim().trimEnd('/').toHttpUrlOrNull()) {
        "URL do Supabase inválida"
    }
    private val apiKey: String = config.anonKey.trim()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun authRequest(
        method: String,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        json: JSONObject? = null,
        bearer: String? = null,
        hasBody: Boolean = json != null,
    ): HttpResult {
        val builder = Request.Builder()
            .url(url(path, query))
            .header("apikey", apiKey)
            .header("Authorization", "Bearer " + (bearer ?: apiKey))
            .header("Accept", "application/json")
        userAgentProvider()?.takeIf { it.isNotBlank() }?.let { builder.header("User-Agent", it) }
        applyBody(builder, method, json, hasBody, jsonMedia)
        return execute(builder.build())
    }

    suspend fun restRequest(
        method: String,
        path: String,
        accessToken: String,
        query: List<Pair<String, String>> = emptyList(),
        json: JSONObject? = null,
        hasBody: Boolean = json != null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpResult {
        val builder = Request.Builder()
            .url(url(path, query))
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
        for ((k, v) in extraHeaders) builder.header(k, v)
        applyBody(builder, method, json, hasBody, jsonMedia)
        return execute(builder.build())
    }

    private fun applyBody(
        builder: Request.Builder,
        method: String,
        json: JSONObject?,
        hasBody: Boolean,
        media: okhttp3.MediaType,
    ) {
        when {
            hasBody -> {
                // RPCs sem argumentos usam `{}`; método POST é obrigatório para corpo.
                builder.method(method, (json?.toString() ?: "{}").toByteArray(Charsets.UTF_8).toRequestBody(media))
            }
            method == "GET" || method == "HEAD" -> builder.method(method, null)
            method == "POST" || method == "PUT" || method == "PATCH" -> builder.method(method, ByteArray(0).toRequestBody(null))
            else -> builder.method(method, null)
        }
    }

    private fun url(path: String, query: List<Pair<String, String>>): HttpUrl {
        val builder = baseUrl.newBuilder().addPathSegments(path.trim('/'))
        for ((k, v) in query) builder.addQueryParameter(k, v)
        return builder.build()
    }

    private suspend fun execute(request: Request): HttpResult = suspendCancellableCoroutine { cont ->
        val call: Call = http.newCall(request)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    cont.resumeWithException(CloudException("network", MSG_NETWORK, e))
                }
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { HttpResult(it.code, it.body?.string().orEmpty()) }
                } catch (e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(CloudException("network", MSG_NETWORK, e))
                    }
                    return
                }
                if (cont.isActive) cont.resume(result)
            }
        })
    }

    companion object {
        const val MSG_NETWORK = "Sem conexão com a internet. Tente novamente."

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
