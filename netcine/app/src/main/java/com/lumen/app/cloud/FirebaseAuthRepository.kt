package com.lumen.app.cloud

import com.google.firebase.FirebaseApiNotAvailableException
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Conta Firebase Auth (somente e-mail/senha). Nenhuma senha, e-mail ou token é
 * registrado em log nem incluído nas mensagens de erro devolvidas à interface.
 */
class FirebaseAuthRepository(private val app: FirebaseApp) : CloudAuthRepository {

    // Instância preguiçosa: o construtor nunca lança por falta de configuração.
    private val auth: FirebaseAuth? by lazy {
        runCatching { FirebaseAuth.getInstance(app) }.getOrNull()
    }

    override val available: Boolean
        get() = auth != null

    override fun currentSession(): CloudSession? = sessionOf(auth?.currentUser)

    override fun addSessionListener(listener: (CloudSession?) -> Unit): () -> Unit {
        val firebaseAuth = auth ?: return {}
        val stateListener = FirebaseAuth.AuthStateListener { updated ->
            listener(sessionOf(updated.currentUser))
        }
        firebaseAuth.addAuthStateListener(stateListener)
        return {
            try {
                firebaseAuth.removeAuthStateListener(stateListener)
            } catch (_: Throwable) {
                // Remoção idempotente: se o listener já não existe, nada a fazer.
            }
        }
    }

    override suspend fun register(email: String, password: String) {
        val clean = requireEmail(email)
        val result = mapped { requireAuth().createUserWithEmailAndPassword(clean, password) }
        result.user ?: throw CloudException("auth_error", MSG_GENERIC)
        // O envio do e-mail de verificação é feito uma única vez pelo CloudManager,
        // que informa com honestidade se o envio falhou (nada de sucesso presumido).
    }

    override suspend fun signIn(email: String, password: String) {
        val clean = requireEmail(email)
        mapped { requireAuth().signInWithEmailAndPassword(clean, password) }
    }

    override suspend fun signOut() {
        requireAuth().signOut()
    }

    override suspend fun sendPasswordReset(email: String) {
        val clean = requireEmail(email)
        try {
            awaitTask(requireAuth().sendPasswordResetEmail(clean))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Anti-enumeração: e-mail inexistente responde como sucesso.
            if (e is FirebaseAuthException && e.errorCode == CODE_USER_NOT_FOUND) return
            throw mapAuthError(e)
        }
    }

    override suspend fun sendVerificationEmail() {
        val user = requireAuth().currentUser ?: throw CloudException("not_signed_in", MSG_NOT_SIGNED_IN)
        mapped { user.sendEmailVerification() }
    }

    override suspend fun reloadSession(): CloudSession? {
        val firebaseAuth = requireAuth()
        val user = firebaseAuth.currentUser ?: return null
        mapped { user.reload() }
        val refreshed = firebaseAuth.currentUser
        if (refreshed?.isEmailVerified == true) {
            // Força um token novo para que as claims (email_verified) reflitam a
            // verificação imediatamente nas próximas chamadas ao Firestore.
            runCatching { awaitTask(refreshed.getIdToken(true)) }
        }
        return sessionOf(refreshed)
    }

    override suspend fun reauthenticate(email: String, password: String) {
        val clean = requireEmail(email)
        val user = requireAuth().currentUser ?: throw CloudException("not_signed_in", MSG_NOT_SIGNED_IN)
        val credential = EmailAuthProvider.getCredential(clean, password)
        mapped { user.reauthenticate(credential) }
    }

    override suspend fun deleteAuthUser() {
        val user = requireAuth().currentUser ?: throw CloudException("not_signed_in", MSG_NOT_SIGNED_IN)
        mapped { user.delete() }
    }

    // ------------------------------------------------------------ interno

    private fun requireAuth(): FirebaseAuth =
        auth ?: throw CloudException("unavailable", MSG_UNAVAILABLE)

    private fun sessionOf(user: FirebaseUser?): CloudSession? = user?.let {
        CloudSession(uid = it.uid, email = it.email, emailVerified = it.isEmailVerified)
    }

    /** Validação básica de e-mail; não altera maiúsculas/minúsculas do endereço. */
    private fun requireEmail(raw: String): String {
        val clean = raw.trim()
        if (!EMAIL_RE.matches(clean)) throw CloudException("invalid_email", MSG_INVALID_EMAIL)
        return clean
    }

    private suspend fun <T> mapped(block: () -> com.google.android.gms.tasks.Task<T>): T {
        return try {
            awaitTask(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: CloudException) {
            throw e
        } catch (e: Throwable) {
            throw mapAuthError(e)
        }
    }

    private suspend fun <T> awaitTask(task: com.google.android.gms.tasks.Task<T>): T =
        suspendCancellableCoroutine { cont ->
            task.addOnCompleteListener { done ->
                if (!cont.isActive) return@addOnCompleteListener
                val error = done.exception
                if (error != null) {
                    cont.resumeWithException(error)
                } else if (done.isCanceled) {
                    cont.resumeWithException(CloudException("auth_error", MSG_GENERIC))
                } else {
                    cont.resume(done.result)
                }
            }
        }

    private fun mapAuthError(error: Throwable): CloudException {
        if (error is CloudException) return error
        if (error is FirebaseNetworkException) return CloudException("network", MSG_NETWORK)
        if (error is FirebaseTooManyRequestsException) return CloudException("too_many_requests", MSG_TOO_MANY)
        if (error is FirebaseApiNotAvailableException) return CloudException("unavailable", MSG_UNAVAILABLE)
        if (error is FirebaseAuthException) {
            return when (error.errorCode) {
                CODE_INVALID_EMAIL -> CloudException("invalid_email", MSG_INVALID_EMAIL)
                // Anti-enumeração: não revela se o e-mail existe.
                CODE_WRONG_PASSWORD,
                CODE_USER_NOT_FOUND,
                CODE_INVALID_CREDENTIAL,
                CODE_INVALID_LOGIN_CREDENTIALS -> CloudException("invalid_credentials", MSG_BAD_CREDENTIALS)
                CODE_EMAIL_ALREADY_IN_USE -> CloudException("email_in_use", MSG_EMAIL_IN_USE)
                CODE_WEAK_PASSWORD -> CloudException("weak_password", MSG_WEAK_PASSWORD)
                CODE_TOO_MANY_REQUESTS -> CloudException("too_many_requests", MSG_TOO_MANY)
                CODE_REQUIRES_RECENT_LOGIN -> CloudException("requires_recent_login", MSG_RECENT_LOGIN)
                CODE_OPERATION_NOT_ALLOWED -> CloudException("operation_not_allowed", MSG_OPERATION_NOT_ALLOWED)
                CODE_USER_DISABLED -> CloudException("user_disabled", MSG_USER_DISABLED)
                CODE_USER_TOKEN_EXPIRED,
                CODE_INVALID_USER_TOKEN,
                CODE_USER_MISMATCH -> CloudException("session_expired", MSG_SESSION_EXPIRED)
                CODE_NETWORK_REQUEST_FAILED -> CloudException("network", MSG_NETWORK)
                else -> CloudException("auth_error", MSG_GENERIC)
            }
        }
        if (error is FirebaseException && error.cause is java.io.IOException) {
            return CloudException("network", MSG_NETWORK)
        }
        return CloudException("auth_error", MSG_GENERIC)
    }

    private companion object {
        val EMAIL_RE = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

        const val MSG_GENERIC = "Não foi possível concluir a operação. Tente novamente."
        const val MSG_UNAVAILABLE = "Conta na nuvem indisponível neste aparelho."
        const val MSG_NOT_SIGNED_IN = "Entre na sua conta primeiro."
        const val MSG_INVALID_EMAIL = "E-mail inválido."
        const val MSG_BAD_CREDENTIALS = "E-mail ou senha incorretos."
        const val MSG_EMAIL_IN_USE = "Este e-mail já está cadastrado."
        const val MSG_WEAK_PASSWORD = "Senha muito fraca. Use pelo menos 6 caracteres."
        const val MSG_TOO_MANY = "Muitas tentativas. Aguarde alguns minutos e tente novamente."
        const val MSG_RECENT_LOGIN = "Faça login novamente para continuar."
        const val MSG_OPERATION_NOT_ALLOWED = "Operação não permitida no momento."
        const val MSG_NETWORK = "Sem conexão com a internet. Tente novamente."
        const val MSG_USER_DISABLED = "Esta conta está desativada."
        const val MSG_SESSION_EXPIRED = "Sua sessão expirou. Entre novamente para continuar."

        const val CODE_INVALID_EMAIL = "ERROR_INVALID_EMAIL"
        const val CODE_WRONG_PASSWORD = "ERROR_WRONG_PASSWORD"
        const val CODE_USER_NOT_FOUND = "ERROR_USER_NOT_FOUND"
        const val CODE_INVALID_CREDENTIAL = "ERROR_INVALID_CREDENTIAL"
        const val CODE_INVALID_LOGIN_CREDENTIALS = "ERROR_INVALID_LOGIN_CREDENTIALS"
        const val CODE_EMAIL_ALREADY_IN_USE = "ERROR_EMAIL_ALREADY_IN_USE"
        const val CODE_WEAK_PASSWORD = "ERROR_WEAK_PASSWORD"
        const val CODE_TOO_MANY_REQUESTS = "ERROR_TOO_MANY_REQUESTS"
        const val CODE_REQUIRES_RECENT_LOGIN = "ERROR_REQUIRES_RECENT_LOGIN"
        const val CODE_OPERATION_NOT_ALLOWED = "ERROR_OPERATION_NOT_ALLOWED"
        const val CODE_USER_DISABLED = "ERROR_USER_DISABLED"
        const val CODE_USER_TOKEN_EXPIRED = "ERROR_USER_TOKEN_EXPIRED"
        const val CODE_INVALID_USER_TOKEN = "ERROR_INVALID_USER_TOKEN"
        const val CODE_USER_MISMATCH = "ERROR_USER_MISMATCH"
        const val CODE_NETWORK_REQUEST_FAILED = "ERROR_NETWORK_REQUEST_FAILED"
    }
}
