package com.lumen.app.cloud

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.lumen.app.BuildConfig

/** Seletor nativo (Credential Manager) indisponível: o chamador pode cair no OAuth web. */
class GoogleNativeUnavailableException(cause: Throwable? = null) : Exception(cause)

/** Obtém o ID token do Google sem sair do aplicativo (injetável nos testes). */
interface GoogleIdTokenProvider {
    /** true quando o seletor nativo pode ser usado neste aparelho/contexto. */
    fun isAvailable(context: Context): Boolean

    /**
     * Abre o seletor de contas do Google e devolve o ID token.
     * Devolve null quando a pessoa cancela o seletor (não deve abrir o navegador).
     * Lança [GoogleNativeUnavailableException] quando o seletor nativo não está disponível.
     */
    suspend fun getIdToken(context: Context): String?
}

internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

class AndroidGoogleIdTokenProvider(
    private val serverClientId: String = BuildConfig.GOOGLE_WEB_CLIENT_ID,
) : GoogleIdTokenProvider {

    override fun isAvailable(context: Context): Boolean {
        if (serverClientId.isBlank()) return false
        val activity = context.findActivity() ?: return false
        return runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity) ==
                ConnectionResult.SUCCESS
        }.getOrDefault(false)
    }

    override suspend fun getIdToken(context: Context): String? {
        val activity = context.findActivity() ?: throw GoogleNativeUnavailableException()
        if (!isAvailable(activity)) throw GoogleNativeUnavailableException()
        val option = GetGoogleIdOption.Builder()
            .setServerClientId(serverClientId)
            .setFilterByAuthorizedAccounts(false)
            .setAutoSelectEnabled(false)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()
        return try {
            val response = CredentialManager.create(activity).getCredential(activity, request)
            val credential = response.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                GoogleIdTokenCredential.createFrom(credential.data).idToken
            } else {
                null
            }
        } catch (e: GetCredentialCancellationException) {
            // Cancelou o seletor: não abrir o navegador nem mostrar erro.
            null
        } catch (e: NoCredentialException) {
            throw GoogleNativeUnavailableException(e)
        } catch (e: GetCredentialUnsupportedException) {
            throw GoogleNativeUnavailableException(e)
        } catch (e: GetCredentialException) {
            throw e
        }
    }
}
