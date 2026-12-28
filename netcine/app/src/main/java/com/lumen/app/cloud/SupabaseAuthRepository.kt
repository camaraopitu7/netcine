package com.lumen.app.cloud

import android.content.Context
import android.content.SharedPreferences
import com.lumen.app.AppPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Conta Supabase Auth via REST do GoTrue: cadastro/login por e-mail e senha, confirmação
 * e recuperação por código OTP de 6 dígitos, Google OAuth com PKCE e OTP por e-mail
 * para exclusão.
 *
 * - Nenhuma senha, e-mail, código, token ou verificador PKCE é registrado em log nem
 *   incluído nas mensagens de erro devolvidas à interface.
 * - A sessão (access token, refresh token, expiração e dados públicos do usuário)
 *   fica em SharedPreferences privado do app com os valores sensíveis cifrados pelo
 *   Android Keystore; o access token é renovado sob demanda com um único refresh por vez.
 * - O verificador PKCE fica no mesmo armazenamento privado, só pelo tempo do fluxo.
 * - Suporta servidor com ou sem confirmação de e-mail: quando o cadastro por senha não
 *   devolve sessão, o e-mail pendente é guardado para permitir reenvio.
 * - Exclusão do usuário Auth usa a RPC `cloud_delete_account` (o GoTrue não expõe
 *   autoexclusão pública); o próprio banco remove `auth.users` e os dados em cascata.
 */
internal class SupabaseAuthRepository(
    private val prefs: SharedPreferences,
    private val config: SupabaseConfig,
    private val http: SupabaseHttpClient = SupabaseHttpClient(config),
    private val googleRedirectUri: String = GOOGLE_REDIRECT_URI,
    private val clock: () -> Long = System::currentTimeMillis,
    private val secretCipher: SecretCipher = PlainSecretCipher,
) : CloudAuthRepository {

    constructor(
        context: Context,
        config: SupabaseConfig,
        sessionName: String = PREFS_NAME,
        http: SupabaseHttpClient = SupabaseHttpClient(config),
    ) : this(
        prefs = AppPrefs.open(context.applicationContext ?: context, sessionName),
        config = config,
        http = http,
        secretCipher = KeystoreSecretCipher(),
    )

    private val stateLock = Any()
    private val refreshMutex = Mutex()
    private val listeners = CopyOnWriteArrayList<(CloudSession?) -> Unit>()

    @Volatile
    private var data: SessionData? = loadSession()

    override val available: Boolean
        get() = config.isConfigured

    override fun currentSession(): CloudSession? = data?.session

    override val pendingVerificationEmail: String?
        get() = synchronized(stateLock) {
            readSecret(KEY_PENDING_EMAIL)?.takeIf { it.isNotBlank() }
        }

    private fun readSecret(key: String): String? {
        val raw = prefs.getString(key, null) ?: return null
        return secretCipher.decrypt(raw)
    }

    private fun writeSecret(editor: SharedPreferences.Editor, key: String, value: String) {
        editor.putString(key, secretCipher.encrypt(value))
    }

    override fun addSessionListener(listener: (CloudSession?) -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    override suspend fun register(email: String, password: String) {
        requireAvailable()
        val clean = requireEmail(email)
        val res = http.authRequest(
            "POST",
            "auth/v1/signup",
            query = listOf("redirect_to" to EMAIL_AUTH_REDIRECT_URI),
            json = JSONObject().put("email", clean).put("password", password),
        )
        if (!res.ok) throw mapAuthError(res)
        val body = res.json() ?: throw CloudException("auth_error", MSG_GENERIC)
        val token = body.optString("access_token", "")
        if (token.isNotEmpty()) {
            val parsed = parseSession(body)
            adoptSession(parsed, notify = true)
            return
        }
        // Confirmação de e-mail ativa no servidor: o GoTrue criou o usuário e disparou
        // o e-mail de confirmação, mas não devolveu sessão.
        val user = body.optJSONObject("user") ?: body
        val uid = user.optString("id").ifEmpty { user.optString("sub") }
        if (uid.isEmpty()) throw CloudException("auth_error", MSG_GENERIC)
        // Com confirmação ativa o GoTrue pode responder 200 com um usuário "fictício"
        // (identities vazio) para um e-mail já cadastrado, sem enviar e-mail. O app
        // mantém o comportamento anterior: informa que o e-mail já está cadastrado.
        val identities = user.optJSONArray("identities")
        if (identities != null && identities.length() == 0) {
            throw CloudException("email_in_use", MSG_EMAIL_IN_USE)
        }
        synchronized(stateLock) {
            val editor = prefs.edit()
            writeSecret(editor, KEY_PENDING_EMAIL, clean)
            editor.apply()
        }
    }

    override suspend fun signIn(email: String, password: String) {
        requireAvailable()
        val clean = requireEmail(email)
        val res = http.authRequest(
            "POST",
            "auth/v1/token",
            query = listOf("grant_type" to "password"),
            json = JSONObject().put("email", clean).put("password", password),
        )
        if (!res.ok) {
            val error = mapAuthError(res)
            if (error.code == "email_not_confirmed") {
                // Mantém o e-mail pendente para a tela oferecer o reenvio do código.
                synchronized(stateLock) {
                    val editor = prefs.edit()
                    writeSecret(editor, KEY_PENDING_EMAIL, clean)
                    editor.apply()
                }
            }
            throw error
        }
        val body = res.json() ?: throw CloudException("auth_error", MSG_GENERIC)
        val parsed = parseSession(body)
        adoptSession(parsed, notify = true)
    }

    // ---------------------------------------------------------------- OTP por e-mail (sem senha)

    override suspend fun sendEmailCode(email: String, createUser: Boolean) {
        requireAvailable()
        val clean = requireEmail(email)
        val res = http.authRequest(
            "POST",
            "auth/v1/otp",
            json = JSONObject()
                .put("email", clean)
                .put("create_user", createUser),
        )
        if (!res.ok) throw mapAuthError(res)
    }

    override suspend fun verifyEmailCode(email: String, code: String) {
        verifyOtp(email, code, expectedUid = null)
    }

    override suspend fun reauthenticateWithEmailCode(email: String, code: String) {
        requireAvailable()
        val current = data ?: throw CloudException("not_signed_in", MSG_NOT_SIGNED_IN)
        verifyOtp(email, code, expectedUid = current.uid)
    }

    private suspend fun verifyOtp(rawEmail: String, rawCode: String, expectedUid: String?) {
        verifyEmailToken(rawEmail, rawCode, "email", expectedUid)
    }

    override suspend fun verifySignupCode(email: String, code: String) {
        verifyEmailToken(email, code, "signup", expectedUid = null)
    }

    override suspend fun verifyRecoveryCode(email: String, code: String) {
        verifyEmailToken(email, code, "recovery", expectedUid = null)
    }

    private suspend fun verifyEmailToken(
        rawEmail: String,
        rawCode: String,
        type: String,
        expectedUid: String?,
    ) {
        requireAvailable()
        val clean = requireEmail(rawEmail)
        val token = rawCode.trim().filter { !it.isWhitespace() && it != '-' }
        if (token.length != OTP_LENGTH || !token.all { it.isDigit() }) {
            throw CloudException("invalid_code", MSG_INVALID_CODE)
        }
        val res = http.authRequest(
            "POST",
            "auth/v1/verify",
            json = JSONObject()
                .put("type", type)
                .put("email", clean)
                .put("token", token),
        )
        if (!res.ok) throw mapOtpError(res)
        val body = res.json() ?: throw CloudException("auth_error", MSG_GENERIC)
        val parsed = parseSession(body)
        if (expectedUid != null && parsed.uid != expectedUid) {
            throw CloudException("invalid_credentials", MSG_VERIFY_OTHER_ACCOUNT)
        }
        adoptSession(parsed, notify = true)
    }

    // ---------------------------------------------------------------- Google OAuth (PKCE)

    override suspend fun isGoogleEnabled(): Boolean = authSettings().googleEnabled

    override suspend fun authSettings(): CloudAuthSettings {
        if (!config.isConfigured) return CloudAuthSettings()
        return try {
            val res = http.authRequest("GET", "auth/v1/settings")
            if (!res.ok) return CloudAuthSettings()
            val json = res.json() ?: return CloudAuthSettings()
            CloudAuthSettings(
                googleEnabled = json.optJSONObject("external")?.optBoolean("google", false) == true,
                // `mailer_autoconfirm=true` desliga temporariamente a confirmação de e-mail:
                // o cadastro por senha já devolve sessão confirmada.
                emailConfirmationRequired = !json.optBoolean("mailer_autoconfirm", false),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            CloudAuthSettings()
        }
    }

    override suspend fun signInWithGoogleIdToken(idToken: String) {
        requireAvailable()
        val token = idToken.trim()
        if (token.isEmpty()) throw CloudException("google_error", MSG_GOOGLE_ERROR)
        val res = http.authRequest(
            "POST",
            "auth/v1/token",
            query = listOf("grant_type" to "id_token"),
            json = JSONObject().put("provider", "google").put("id_token", token),
        )
        if (!res.ok) {
            if (res.code in 400..499) throw CloudException("google_error", MSG_GOOGLE_ERROR)
            throw mapAuthError(res)
        }
        val body = res.json() ?: throw CloudException("auth_error", MSG_GENERIC)
        val parsed = parseSession(body)
        adoptSession(parsed, notify = true)
    }

    override suspend fun startGoogleSignIn(): String {
        requireAvailable()
        val base = config.url.trim().trimEnd('/').toHttpUrlOrNull()
            ?: throw CloudException("unavailable", MSG_UNAVAILABLE)
        val verifier = randomUrlSafe(PKCE_VERIFIER_BYTES)
        val challenge = pkceChallengeS256(verifier)
        synchronized(stateLock) {
            val editor = prefs.edit()
            writeSecret(editor, KEY_PKCE_VERIFIER, verifier)
            editor.putLong(KEY_PKCE_CREATED_AT, clock()).apply()
        }
        return base.newBuilder()
            .addPathSegments("auth/v1/authorize")
            .addQueryParameter("provider", "google")
            .addQueryParameter("redirect_to", googleRedirectUri)
            .addQueryParameter("code_challenge", challenge)
            .addQueryParameter("code_challenge_method", "s256")
            .build()
            .toString()
    }

    override suspend fun completeGoogleSignIn(callbackUrl: String) {
        requireAvailable()
        val params = parseCallbackParams(callbackUrl)
        val error = params["error"] ?: params["error_code"]
        if (!error.isNullOrBlank()) {
            val desc = params["error_description"].orEmpty()
            val cancelled = error == "access_denied" || desc.contains("cancel", ignoreCase = true)
            if (cancelled) clearPkce()
            throw CloudException(
                if (cancelled) "google_cancelled" else "google_error",
                if (cancelled) MSG_GOOGLE_CANCELLED else MSG_GOOGLE_ERROR,
            )
        }
        val authCode = params["code"]?.takeIf { it.isNotBlank() }
            ?: throw CloudException("google_error", MSG_GOOGLE_ERROR)
        val verifier: String
        val createdAt: Long
        synchronized(stateLock) {
            verifier = readSecret(KEY_PKCE_VERIFIER).orEmpty()
            createdAt = prefs.getLong(KEY_PKCE_CREATED_AT, 0L)
        }
        if (verifier.isBlank() || createdAt <= 0L || clock() - createdAt > PKCE_TTL_MS) {
            clearPkce()
            throw CloudException("google_expired", MSG_GOOGLE_EXPIRED)
        }
        val res = http.authRequest(
            "POST",
            "auth/v1/token",
            query = listOf("grant_type" to "pkce"),
            json = JSONObject()
                .put("auth_code", authCode)
                .put("code_verifier", verifier),
        )
        if (!res.ok) {
            if (res.code in 400..499) {
                clearPkce()
                throw CloudException("google_error", MSG_GOOGLE_ERROR)
            }
            throw mapAuthError(res)
        }
        val body = res.json() ?: throw CloudException("auth_error", MSG_GENERIC)
        val parsed = parseSession(body)
        clearPkce()
        adoptSession(parsed, notify = true)
    }

    override suspend fun signOut() {
        val current = data
        clearSession(notify = true)
        if (current != null && config.isConfigured) {
            // Revogação no servidor é best-effort: a sessão local já foi apagada.
            runCatching {
                http.authRequest(
                    "POST",
                    "auth/v1/logout",
                    json = JSONObject(),
                    bearer = current.accessToken,
                )
            }
        }
    }

    override suspend fun sendPasswordReset(email: String) {
        requireAvailable()
        val clean = requireEmail(email)
        val res = http.authRequest(
            "POST",
            "auth/v1/recover",
            query = listOf("redirect_to" to EMAIL_AUTH_REDIRECT_URI),
            json = JSONObject().put("email", clean),
        )
        if (res.ok) {
            storePendingReset(clean)
            return
        }
        // Anti-enumeração: conta inexistente responde como sucesso.
        val code = errorCode(res)
        if (res.code == 404 || code == "user_not_found" || code == "email_not_found") {
            storePendingReset(clean)
            return
        }
        throw mapAuthError(res)
    }

    private fun storePendingReset(email: String) {
        synchronized(stateLock) {
            val editor = prefs.edit()
            writeSecret(editor, KEY_PENDING_RESET, email.trim().lowercase())
            editor.apply()
        }
    }

    override suspend fun sendVerificationEmail() {
        requireAvailable()
        val email = data?.session?.email?.takeIf { it.isNotBlank() }
            ?: pendingVerificationEmail
            ?: throw CloudException("not_signed_in", MSG_NOT_SIGNED_IN)
        val res = http.authRequest(
            "POST",
            "auth/v1/resend",
            query = listOf("redirect_to" to EMAIL_AUTH_REDIRECT_URI),
            json = JSONObject().put("type", "signup").put("email", email),
        )
        if (!res.ok) throw mapAuthError(res)
    }

    override fun clearPendingVerificationEmail() {
        synchronized(stateLock) {
            prefs.edit().remove(KEY_PENDING_EMAIL).apply()
        }
    }

    // ---------------------------------------------------------------- e-mail + senha

    override suspend fun lookupAccount(email: String): CloudAccountLookup {
        requireAvailable()
        val clean = requireEmail(email)
        val res = http.authRequest(
            "POST",
            "functions/v1/account-exists",
            json = JSONObject().put("email", clean),
        )
        if (res.code == 429) throw CloudException("too_many_requests", MSG_TOO_MANY)
        if (res.code in 500..599) throw CloudException("unavailable", MSG_UNAVAILABLE)
        if (!res.ok) {
            val code = errorCode(res)
            if (res.code == 400 || code == "invalid_email") {
                throw CloudException("invalid_email", MSG_INVALID_EMAIL)
            }
            throw CloudException("auth_error", MSG_GENERIC)
        }
        val body = res.json() ?: throw CloudException("auth_error", MSG_GENERIC)
        return CloudAccountLookup(
            exists = body.optBoolean("exists", false),
            hasPassword = body.optBoolean("has_password", true),
            hasGoogle = body.optBoolean("has_google", false),
        )
    }

    override suspend fun completeEmailAuthLink(callbackUrl: String): EmailAuthLinkKind {
        requireAvailable()
        if (!callbackUrl.startsWith(EMAIL_AUTH_REDIRECT_URI, ignoreCase = true)) {
            throw CloudException("link_expired", MSG_LINK_EXPIRED)
        }
        val params = parseCallbackParams(callbackUrl)
        if (!params["error"].isNullOrBlank() || !params["error_code"].isNullOrBlank() ||
            !params["error_description"].isNullOrBlank()
        ) {
            throw CloudException("link_expired", MSG_LINK_EXPIRED)
        }
        val kind = when (params["type"].orEmpty().lowercase()) {
            "signup" -> EmailAuthLinkKind.SIGNUP
            "recovery" -> EmailAuthLinkKind.RECOVERY
            else -> throw CloudException("link_expired", MSG_LINK_EXPIRED)
        }
        val access = params["access_token"].orEmpty()
        val refresh = params["refresh_token"].orEmpty()
        if (access.isEmpty() || refresh.isEmpty()) {
            throw CloudException("link_expired", MSG_LINK_EXPIRED)
        }
        // Valida o token de acesso antes de adotar a sessão; links expirados/adulterados falham aqui.
        val res = http.authRequest("GET", "auth/v1/user", bearer = access)
        if (!res.ok) {
            if (res.code in 400..499) throw CloudException("link_expired", MSG_LINK_EXPIRED)
            throw mapAuthError(res)
        }
        val user = res.json() ?: throw CloudException("link_expired", MSG_LINK_EXPIRED)
        val uid = user.optString("id", "").ifEmpty { user.optString("sub", "") }
        if (uid.isEmpty()) throw CloudException("link_expired", MSG_LINK_EXPIRED)
        // O esquema netcine://auth-callback é interceptável por outro app. Além de validar
        // o token no servidor, o link só é aceito se pertencer à mesma conta já conectada
        // (nunca troca a sessão ativa) e ao e-mail que pediu recuperação/confirmação neste
        // aparelho — impede que um link de terceiros prenda a sessão errada no app.
        val existing = data
        if (existing != null && existing.session.uid != uid) {
            throw CloudException("link_other_account", MSG_LINK_OTHER_ACCOUNT)
        }
        val email = user.optString("email", "").trim().takeIf { it.isNotEmpty() }
        val cleanEmail = email?.lowercase()
        val expected = when (kind) {
            EmailAuthLinkKind.RECOVERY ->
                readSecret(KEY_PENDING_RESET)?.trim()?.lowercase()
            EmailAuthLinkKind.SIGNUP ->
                pendingVerificationEmail?.trim()?.lowercase()
                    ?: existing?.session?.email?.trim()?.lowercase()
        }
        if (cleanEmail.isNullOrBlank() || expected.isNullOrBlank() || expected != cleanEmail) {
            throw CloudException("link_other_account", MSG_LINK_OTHER_ACCOUNT)
        }
        val expiresIn = params["expires_in"]?.toLongOrNull()?.coerceAtLeast(30L) ?: 3600L
        val session = CloudSession(uid = uid, email = email, emailVerified = isEmailVerified(user))
        val next = SessionData(access, refresh, clock() + expiresIn * 1000L, session)
        clearPkce()
        adoptSession(next, notify = true)
        if (kind == EmailAuthLinkKind.RECOVERY) {
            synchronized(stateLock) { prefs.edit().remove(KEY_PENDING_RESET).apply() }
        } else {
            clearPendingVerificationEmail()
        }
        return kind
    }

    override suspend fun updatePassword(password: String) {
        requireAvailable()
        if (data == null) throw CloudException("not_signed_in", MSG_NOT_SIGNED_IN)
        if (password.length < 6) throw CloudException("weak_password", MSG_WEAK_PASSWORD)
        val res = authorizedRequest { token ->
            http.authRequest(
                "PUT",
                "auth/v1/user",
                json = JSONObject().put("password", password),
                bearer = token,
            )
        }
        if (!res.ok) throw mapAuthError(res)
    }

    override suspend fun reloadSession(): CloudSession? {
        requireAvailable()
        val current = data ?: return null
        val res = authorizedRequest { token ->
            http.authRequest("GET", "auth/v1/user", bearer = token)
        }
        if (res.code == 401 || res.code == 403 || res.code == 404) {
            clearSession(notify = true)
            return null
        }
        if (!res.ok) throw mapAuthError(res)
        val user = res.json() ?: throw CloudException("auth_error", MSG_GENERIC)
        val uid = user.optString("id").ifEmpty { user.optString("sub") }
        if (uid.isEmpty() || uid != current.uid) {
            clearSession(notify = true)
            return null
        }
        val email = user.optString("email", "").takeIf { it.isNotEmpty() } ?: current.session.email
        val verified = isEmailVerified(user)
        val updated = current.copy(session = current.session.copy(email = email, emailVerified = verified))
        if (updated != current) adoptSession(updated, notify = true)
        return updated.session
    }

    override suspend fun reauthenticate(email: String, password: String) {
        requireAvailable()
        val current = data ?: throw CloudException("not_signed_in", MSG_NOT_SIGNED_IN)
        val clean = requireEmail(email)
        val res = http.authRequest(
            "POST",
            "auth/v1/token",
            query = listOf("grant_type" to "password"),
            json = JSONObject().put("email", clean).put("password", password),
        )
        if (!res.ok) throw mapAuthError(res)
        val body = res.json() ?: throw CloudException("auth_error", MSG_GENERIC)
        val fresh = parseSession(body)
        // Credenciais de outra conta nunca substituem a sessão atual.
        if (fresh.uid != current.uid) throw CloudException("invalid_credentials", MSG_BAD_CREDENTIALS)
        adoptSession(fresh, notify = true)
    }

    override suspend fun deleteAuthUser() {
        requireAvailable()
        val current = data ?: throw CloudException("not_signed_in", MSG_NOT_SIGNED_IN)
        val res = authorizedRpc("cloud_delete_account", JSONObject())
        if (res.code == 401) {
            clearSession(notify = true)
            throw CloudException("session_expired", MSG_SESSION_EXPIRED)
        }
        if (!res.ok) throw mapRestError(res)
        if (data?.uid == current.uid) clearSession(notify = true)
    }

    // ---------------------------------------------------------------- tokens (gateway)

    /**
     * Executa uma chamada REST autenticada com o access token atual; em 401 renova o
     * token uma vez e repete. Se a sessão não puder mais ser renovada, encerra a sessão
     * local e lança `session_expired`.
     */
    internal suspend fun authorizedRequest(block: suspend (String) -> HttpResult): HttpResult {
        requireAvailable()
        val token = accessToken(forceRefresh = false)
        val first = block(token)
        if (first.code != 401) return first
        val refreshed = try {
            accessToken(forceRefresh = true, staleToken = token)
        } catch (e: CloudException) {
            if (e.code == "network" || e.code == "unavailable" || e.code == "too_many_requests") throw e
            clearSession(notify = true)
            throw CloudException("session_expired", MSG_SESSION_EXPIRED)
        }
        if (refreshed == token) {
            clearSession(notify = true)
            throw CloudException("session_expired", MSG_SESSION_EXPIRED)
        }
        val second = block(refreshed)
        if (second.code == 401) {
            clearSession(notify = true)
            throw CloudException("session_expired", MSG_SESSION_EXPIRED)
        }
        return second
    }

    private suspend fun authorizedRpc(name: String, body: JSONObject): HttpResult =
        authorizedRequest { token ->
            http.restRequest(
                "POST",
                "rest/v1/rpc/$name",
                accessToken = token,
                json = body,
                hasBody = true,
            )
        }

    private suspend fun accessToken(forceRefresh: Boolean, staleToken: String? = null): String {
        val current = data ?: throw CloudException("session_expired", MSG_SESSION_EXPIRED)
        val now = System.currentTimeMillis()
        if (!forceRefresh && current.expiresAt > now + REFRESH_MARGIN_MS) return current.accessToken
        return refreshMutex.withLock {
            val latest = data ?: throw CloudException("session_expired", MSG_SESSION_EXPIRED)
            if (forceRefresh && staleToken != null && latest.accessToken != staleToken) {
                return@withLock latest.accessToken
            }
            if (!forceRefresh && latest.expiresAt > System.currentTimeMillis() + REFRESH_MARGIN_MS) {
                return@withLock latest.accessToken
            }
            refreshTokens(latest)
        }
    }

    private suspend fun refreshTokens(latest: SessionData): String {
        if (latest.refreshToken.isEmpty()) {
            clearSession(notify = true)
            throw CloudException("session_expired", MSG_SESSION_EXPIRED)
        }
        val res = http.authRequest(
            "POST",
            "auth/v1/token",
            query = listOf("grant_type" to "refresh_token"),
            json = JSONObject().put("refresh_token", latest.refreshToken),
        )
        if (!res.ok) {
            val code = errorCode(res)
            // Token de refresh inválido/revogado/expirado: sessão acabou.
            if (res.code == 400 || res.code == 401 || res.code == 403 || res.code == 404 ||
                code == "invalid_grant" || code == "refresh_token_not_found" ||
                code == "refresh_token_already_used" || code == "session_not_found"
            ) {
                clearSession(notify = true)
                throw CloudException("session_expired", MSG_SESSION_EXPIRED)
            }
            throw mapAuthError(res)
        }
        val body = res.json() ?: throw CloudException("auth_error", MSG_GENERIC)
        val parsed = parseSession(body)
        if (parsed.uid != latest.uid) {
            clearSession(notify = true)
            throw CloudException("session_expired", MSG_SESSION_EXPIRED)
        }
        adoptSession(parsed, notify = true)
        return parsed.accessToken
    }

    // ---------------------------------------------------------------- sessão

    private fun requireAvailable() {
        if (!config.isConfigured) throw CloudException("unavailable", MSG_UNAVAILABLE)
    }

    /** Validação básica de e-mail; não altera maiúsculas/minúsculas do endereço. */
    private fun requireEmail(raw: String): String {
        val clean = raw.trim()
        if (!EMAIL_RE.matches(clean)) throw CloudException("invalid_email", MSG_INVALID_EMAIL)
        return clean
    }

    private fun parseSession(body: JSONObject): SessionData {
        val access = body.optString("access_token", "")
        val refresh = body.optString("refresh_token", "")
        val user = body.optJSONObject("user") ?: body.optJSONObject("session")?.optJSONObject("user")
            ?: throw CloudException("auth_error", MSG_GENERIC)
        val uid = user.optString("id", "").ifEmpty { user.optString("sub", "") }
        if (access.isEmpty() || refresh.isEmpty() || uid.isEmpty()) {
            throw CloudException("auth_error", MSG_GENERIC)
        }
        val email = user.optString("email", "").takeIf { it.isNotEmpty() }
        val expiresIn = body.optLong("expires_in", 3600L).coerceAtLeast(30L)
        val expiresAtSec = body.optLong("expires_at", 0L)
        val expiresAt = if (expiresAtSec > 0L) expiresAtSec * 1000L
        else System.currentTimeMillis() + expiresIn * 1000L
        val session = CloudSession(uid = uid, email = email, emailVerified = isEmailVerified(user))
        return SessionData(access, refresh, expiresAt, session)
    }

    private fun isEmailVerified(user: JSONObject): Boolean {
        val confirmed = user.opt("email_confirmed_at") as? String
            ?: user.opt("confirmed_at") as? String
        return !confirmed.isNullOrBlank()
    }

    private fun adoptSession(next: SessionData, notify: Boolean) {
        synchronized(stateLock) {
            data = next
            val editor = prefs.edit()
            writeSecret(editor, KEY_ACCESS, next.accessToken)
            writeSecret(editor, KEY_REFRESH, next.refreshToken)
            editor.putLong(KEY_EXPIRES_AT, next.expiresAt)
            writeSecret(editor, KEY_UID, next.uid)
            editor.putBoolean(KEY_VERIFIED, next.session.emailVerified)
            editor.remove(KEY_PENDING_EMAIL)
            val email = next.session.email
            if (email != null) writeSecret(editor, KEY_EMAIL, email) else editor.remove(KEY_EMAIL)
            editor.apply()
        }
        if (notify) notifyListeners(next.session)
    }

    private fun clearSession(notify: Boolean) {
        val had = data != null
        synchronized(stateLock) {
            data = null
            prefs.edit()
                .remove(KEY_ACCESS)
                .remove(KEY_REFRESH)
                .remove(KEY_EXPIRES_AT)
                .remove(KEY_UID)
                .remove(KEY_EMAIL)
                .remove(KEY_VERIFIED)
                .remove(KEY_PENDING_EMAIL)
                .remove(KEY_PKCE_VERIFIER)
                .remove(KEY_PKCE_CREATED_AT)
                .apply()
        }
        if (notify && had) notifyListeners(null)
    }

    private fun clearPkce() {
        synchronized(stateLock) {
            prefs.edit()
                .remove(KEY_PKCE_VERIFIER)
                .remove(KEY_PKCE_CREATED_AT)
                .apply()
        }
    }

    private fun notifyListeners(session: CloudSession?) {
        for (listener in listeners) {
            runCatching { listener(session) }
        }
    }

    private fun loadSession(): SessionData? {
        val access = readSecret(KEY_ACCESS).orEmpty()
        val refresh = readSecret(KEY_REFRESH).orEmpty()
        val uid = readSecret(KEY_UID).orEmpty()
        if (access.isEmpty() || refresh.isEmpty() || uid.isEmpty()) return null
        val session = CloudSession(
            uid = uid,
            email = readSecret(KEY_EMAIL),
            emailVerified = prefs.getBoolean(KEY_VERIFIED, false),
        )
        return SessionData(
            accessToken = access,
            refreshToken = refresh,
            expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L),
            session = session,
        )
    }

    // ---------------------------------------------------------------- erros HTTP

    private fun errorCode(res: HttpResult): String {
        val json = res.json() ?: return ""
        val errorCode = json.optString("error_code", "")
        if (errorCode.isNotEmpty()) return errorCode
        val error = json.optString("error", "")
        if (error.isNotEmpty() && error != "invalid_grant") return error
        val code = json.optString("code", "")
        return if (code.all { it.isDigit() }) error else code
    }

    private fun errorText(res: HttpResult): String {
        val json = res.json() ?: return ""
        return listOf("msg", "error_description", "message")
            .mapNotNull { json.optString(it, "").takeIf { s -> s.isNotBlank() } }
            .joinToString(" ")
    }

    private fun mapAuthError(res: HttpResult): CloudException {
        val code = errorCode(res)
        val text = errorText(res)
        val raw = (code + " " + text).lowercase()
        if (res.code == 429 || raw.contains("rate_limit") || raw.contains("rate limit") ||
            raw.contains("too many")
        ) {
            return CloudException("too_many_requests", MSG_TOO_MANY)
        }
        if (res.code in 500..599) return CloudException("unavailable", MSG_UNAVAILABLE)
        return when {
            code == "invalid_credentials" || code == "invalid_grant" ||
                text.contains("invalid login credentials", ignoreCase = true) ->
                CloudException("invalid_credentials", MSG_BAD_CREDENTIALS)
            code == "email_not_confirmed" || raw.contains("email not confirmed") ->
                CloudException("email_not_confirmed", MSG_EMAIL_NOT_CONFIRMED)
            code == "user_already_exists" || code == "email_exists" ||
                raw.contains("already registered") || raw.contains("already been registered") ->
                CloudException("email_in_use", MSG_EMAIL_IN_USE)
            code == "weak_password" || raw.contains("password should be") ->
                CloudException("weak_password", MSG_WEAK_PASSWORD)
            code == "email_address_invalid" ||
                (code == "validation_failed" && raw.contains("email")) ||
                raw.contains("unable to validate email") ->
                CloudException("invalid_email", MSG_INVALID_EMAIL)
            code == "signup_disabled" || code == "email_provider_disabled" ||
                code == "provider_disabled" || code == "otp_disabled" ->
                CloudException("operation_not_allowed", MSG_OPERATION_NOT_ALLOWED)
            code == "user_banned" -> CloudException("user_disabled", MSG_USER_DISABLED)
            code == "reauthentication_needed" -> CloudException("requires_recent_login", MSG_RECENT_LOGIN)
            code == "session_not_found" || res.code == 401 ||
                raw.contains("jwt expired") || raw.contains("invalid claim") ->
                CloudException("session_expired", MSG_SESSION_EXPIRED)
            code == "user_not_found" -> CloudException("auth_error", MSG_GENERIC)
            else -> CloudException("auth_error", MSG_GENERIC)
        }
    }

    /** Erros de verificação de código nunca viram `session_expired`: o código é que falhou. */
    private fun mapOtpError(res: HttpResult): CloudException {
        val code = errorCode(res)
        val text = errorText(res)
        val raw = (code + " " + text).lowercase()
        if (res.code == 429 || raw.contains("rate_limit") || raw.contains("rate limit") ||
            raw.contains("too many")
        ) {
            return CloudException("too_many_requests", MSG_TOO_MANY)
        }
        if (res.code in 500..599) return CloudException("unavailable", MSG_UNAVAILABLE)
        if (code == "otp_disabled" || code == "email_provider_disabled" || code == "signup_disabled") {
            return CloudException("operation_not_allowed", MSG_OPERATION_NOT_ALLOWED)
        }
        if (code == "email_address_invalid" || raw.contains("unable to validate email")) {
            return CloudException("invalid_email", MSG_INVALID_EMAIL)
        }
        return CloudException("invalid_code", MSG_INVALID_CODE)
    }

    private fun mapRestError(res: HttpResult): CloudException {
        val json = res.json()
        val message = json?.optString("message", "").orEmpty()
        val code = json?.optString("code", "").orEmpty()
        return when {
            res.code == 429 -> CloudException("too_many_requests", MSG_TOO_MANY)
            message == "permission_denied" || code == "42501" || res.code == 403 ->
                CloudException("permission_denied", MSG_PERMISSION_DENIED)
            message == "invalid_data" -> CloudException("invalid_data", MSG_INVALID_DATA)
            message == "remote_schema" -> CloudException("remote_schema", MSG_UNKNOWN_SCHEMA)
            message == "invalid_profile" -> CloudException("invalid_profile", MSG_INVALID_PROFILE)
            message == "invalid_device" -> CloudException("invalid_device", MSG_INVALID_DEVICE)
            res.code == 401 -> CloudException("session_expired", MSG_SESSION_EXPIRED)
            else -> CloudException("server_error", MSG_GENERIC)
        }
    }

    private data class SessionData(
        val accessToken: String,
        val refreshToken: String,
        val expiresAt: Long,
        val session: CloudSession,
    ) {
        val uid: String get() = session.uid
    }

    companion object {
        const val PREFS_NAME = "netcine_supabase_session"
        const val GOOGLE_REDIRECT_URI = "netcine://auth-callback"
        const val EMAIL_AUTH_REDIRECT_URI = "netcine://auth-callback"
        const val OTP_LENGTH = 6

        private const val KEY_ACCESS = "access_token"
        private const val KEY_REFRESH = "refresh_token"
        private const val KEY_EXPIRES_AT = "expires_at"
        private const val KEY_UID = "uid"
        private const val KEY_EMAIL = "email"
        private const val KEY_VERIFIED = "email_verified"
        private const val KEY_PENDING_EMAIL = "pending_email"
        private const val KEY_PENDING_RESET = "pending_reset_email"
        private const val KEY_PKCE_VERIFIER = "pkce_verifier"
        private const val KEY_PKCE_CREATED_AT = "pkce_created_at"

        private const val REFRESH_MARGIN_MS = 60_000L
        private const val PKCE_VERIFIER_BYTES = 64
        private const val PKCE_TTL_MS = 10 * 60_000L

        val EMAIL_RE = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

        const val MSG_GENERIC = "Não foi possível concluir a operação. Tente novamente."
        const val MSG_UNAVAILABLE = "Conta na nuvem indisponível neste aparelho."
        const val MSG_NOT_SIGNED_IN = "Entre na sua conta primeiro."
        const val MSG_INVALID_EMAIL = "E-mail inválido."
        const val MSG_BAD_CREDENTIALS = "E-mail ou senha incorretos."
        const val MSG_EMAIL_IN_USE = "Este e-mail já está cadastrado."
        const val MSG_WEAK_PASSWORD = "Senha muito fraca. Use pelo menos 6 caracteres."
        const val MSG_EMAIL_NOT_CONFIRMED =
            "Confirme seu e-mail antes de entrar. Abra o link ou digite o código de 6 dígitos enviado para sua caixa de entrada."
        const val MSG_INVALID_CODE =
            "Código inválido ou expirado. Confira o código ou peça um novo."
        const val MSG_VERIFY_OTHER_ACCOUNT =
            "Este código pertence a outra conta. Entre com o e-mail correto."
        const val MSG_GOOGLE_CANCELLED = "Entrada com o Google cancelada."
        const val MSG_GOOGLE_ERROR = "Não foi possível continuar com o Google. Tente novamente."
        const val MSG_GOOGLE_EXPIRED =
            "A tentativa de entrar com o Google expirou. Tente novamente."
        const val MSG_LINK_EXPIRED =
            "O link expirou ou já foi usado. Peça um novo e-mail e tente novamente."
        const val MSG_LINK_OTHER_ACCOUNT =
            "Este link pertence a outra conta ou não foi pedido neste aparelho. Peça um novo e-mail."
        const val MSG_TOO_MANY = "Muitas tentativas. Aguarde alguns minutos e tente novamente."
        const val MSG_RECENT_LOGIN = "Faça login novamente para continuar."
        const val MSG_OPERATION_NOT_ALLOWED = "Operação não permitida no momento."
        const val MSG_NETWORK = "Sem conexão com a internet. Tente novamente."
        const val MSG_USER_DISABLED = "Esta conta está desativada."
        const val MSG_SESSION_EXPIRED = "Sua sessão expirou. Entre novamente para continuar."
        const val MSG_PERMISSION_DENIED = "Sem permissão para acessar os dados desta conta."
        const val MSG_INVALID_DATA = "Dados locais inválidos para sincronizar."
        const val MSG_UNKNOWN_SCHEMA =
            "Há dados da conta em um formato mais novo ou inválido. Atualize o app; nada foi sobrescrito."
        const val MSG_INVALID_PROFILE = "Perfil inválido."
        const val MSG_INVALID_DEVICE = "Dados do dispositivo inválidos."

        internal fun pkceChallengeS256(verifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(verifier.toByteArray(Charsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        private fun randomUrlSafe(bytes: Int): String {
            val buf = ByteArray(bytes)
            SecureRandom().nextBytes(buf)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(buf)
        }

        /**
         * Links de confirmação/recuperação (tokens no fragmento), usados temporariamente
         * enquanto o projeto hospedado envia links (templates OTP exigem SMTP próprio).
         * O token é validado em `/auth/v1/user` antes de adotar a sessão. Google usa
         * query `code` + PKCE e não entra aqui.
         */
        internal fun isEmailAuthLink(raw: String): Boolean {
            val hash = raw.indexOf('#')
            if (hash < 0 || hash == raw.length - 1) return false
            return raw.substring(hash + 1).split('&').any { part ->
                val key = part.substringBefore('=')
                key == "access_token" || key == "refresh_token" || key == "type" ||
                    key == "error_code" || key == "error_description"
            }
        }

        private fun parseCallbackParams(raw: String): Map<String, String> {
            val uri = runCatching { URI(raw) }.getOrNull()
            val out = HashMap<String, String>()
            fun decode(part: String): String =
                runCatching { URLDecoder.decode(part, "UTF-8") }.getOrDefault(part)
            fun addQuery(q: String?) {
                if (q.isNullOrBlank()) return
                for (part in q.split('&')) {
                    if (part.isEmpty()) continue
                    val i = part.indexOf('=')
                    val k = decode(if (i >= 0) part.substring(0, i) else part)
                    val v = if (i >= 0) decode(part.substring(i + 1)) else ""
                    out[k] = v
                }
            }
            addQuery(uri?.rawQuery)
            addQuery(uri?.rawFragment)
            return out
        }
    }
}
