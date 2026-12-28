package com.lumen.app.cloud

import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Testes determinísticos do cliente Supabase Auth (OTP sem senha, Google OAuth com PKCE,
 * User-Agent de dispositivo e tradução de erros) com MockWebServer.
 */
class SupabaseAuthRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var prefs: InMemoryPrefs
    private var now = 1_000_000_000L
    private var userAgent: String? = UA

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        prefs = InMemoryPrefs()
        now = 1_000_000_000L
        userAgent = UA
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private object PrefixCipher : SecretCipher {
        override fun encrypt(plain: String): String =
            if (plain.startsWith("enc:")) plain else "enc:$plain"

        override fun decrypt(value: String): String? =
            if (value.startsWith("enc:")) value.removePrefix("enc:") else value
    }

    private fun newRepo(secretCipher: SecretCipher = PlainSecretCipher): SupabaseAuthRepository {
        val config = SupabaseConfig(server.url("/").toString().trimEnd('/'), API_KEY)
        val http = SupabaseHttpClient(
            config,
            OkHttpClient.Builder().build(),
            userAgentProvider = { userAgent },
        )
        return SupabaseAuthRepository(
            prefs = prefs,
            config = config,
            http = http,
            clock = { now },
            secretCipher = secretCipher,
        )
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse()
            .setResponseCode(code)
            .setHeader("Content-Type", "application/json")
            .setBody(body)

    private fun sessionJson(
        uid: String = UID,
        email: String = EMAIL,
        verified: Boolean = true,
        access: String = "access-token-1",
        refresh: String = "refresh-token-1",
    ): String {
        val user = JSONObject()
            .put("id", uid)
            .put("email", email)
        if (verified) user.put("email_confirmed_at", "2026-12-27T12:00:00Z")
        return JSONObject()
            .put("access_token", access)
            .put("refresh_token", refresh)
            .put("expires_in", 3600)
            .put("user", user)
            .toString()
    }

    private fun expectError(block: suspend () -> Unit): CloudException {
        try {
            runBlocking { block() }
        } catch (e: CloudException) {
            return e
        }
        throw AssertionError("Esperava CloudException, mas a operação concluiu sem erro.")
    }

    // ---------------------------------------------------------------- user agent

    @Test
    fun userAgentFollowsAgreedFormatWithoutPersonalData() {
        val id = "11111111-2222-4333-8444-555555555555"
        assertEquals("Netcine/1.2.5 (Android Phone; $id)", netcineUserAgent("1.2.5", false, id))
        assertEquals("Netcine/0.4.5 (Android TV; $id)", netcineUserAgent("0.4.5", true, id))
        assertEquals(
            "Netcine/0 (Android Phone; 00000000-0000-0000-0000-000000000000)",
            netcineUserAgent(" \u0000 ", false, " "),
        )
        assertEquals(
            "Netcine/1.2.3-betadrop (Android Phone; abc-123)",
            netcineUserAgent("1.2.3-beta; drop", false, "abc-123"),
        )
    }

    @Test
    fun userAgentIncludesConfiguredDeviceNameAndRealModelEncoded() {
        val id = "11111111-2222-4333-8444-555555555555"
        val name = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("POCO X7 Pro".toByteArray(Charsets.UTF_8))
        val model = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("Xiaomi 2412DPC0AG".toByteArray(Charsets.UTF_8))
        assertEquals(
            "Netcine/1.2.5 (Android Phone; $id; name=$name; model=$model)",
            netcineUserAgent("1.2.5", false, id, "POCO X7 Pro", "Xiaomi 2412DPC0AG"),
        )

        // TV: plataforma continua explícita no User-Agent.
        val tv = netcineUserAgent("0.4.3", true, "tv-1", "Sala", "TCL 55C655")
        assertTrue(tv.startsWith("Netcine/0.4.3 (Android TV; tv-1; name="))
        assertTrue(tv.contains("; model=") && tv.endsWith(")"))

        // Nome editado com Unicode, quebra de linha e espaços extras é normalizado antes do base64url.
        val ua = netcineUserAgent("1.2.3", false, id, "  Meu\nCelular 🎬  ", "Xiaomi 2412DPC0AG")
        val encodedName = Regex("name=([A-Za-z0-9_-]*)").find(ua)!!.groupValues[1]
        assertEquals(
            "Meu Celular 🎬",
            String(java.util.Base64.getUrlDecoder().decode(encodedName), Charsets.UTF_8),
        )
        assertFalse(ua.contains("\n"))
        assertTrue("User-Agent deve ser ASCII imprimível", ua.all { it.code in 32..126 })
    }

    @Test
    fun userAgentWithOnlyModelStillUsesNewFormatAndOldCallersStayCompatible() {
        val id = "abc-123"
        val model = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("SmartTV 4K".toByteArray(Charsets.UTF_8))
        assertEquals(
            "Netcine/1.2.3 (Android TV; $id; name=; model=$model)",
            netcineUserAgent("1.2.3", true, id, " ", "SmartTV 4K"),
        )
        assertEquals(
            "Netcine/1.2.3 (Android Phone; $id)",
            netcineUserAgent("1.2.3", false, id, " ", " "),
        )
    }

    // ---------------------------------------------------------------- OTP

    @Test
    fun sendEmailCodePostsOtpWithDeviceUserAgent() {
        server.enqueue(jsonResponse(200, "{}"))
        val repo = newRepo()

        runBlocking { repo.sendEmailCode("  Ana@Example.com  ") }

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/auth/v1/otp", req.path)
        assertEquals(API_KEY, req.getHeader("apikey"))
        assertEquals("Bearer $API_KEY", req.getHeader("Authorization"))
        assertEquals(UA, req.getHeader("User-Agent"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("Ana@Example.com", body.getString("email"))
        assertTrue(body.getBoolean("create_user"))

        assertEquals("invalid_email", expectError { repo.sendEmailCode("sem-arroba") }.code)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun verifyEmailCodeAdoptsSessionAndStoresItPrivately() {
        server.enqueue(jsonResponse(200, sessionJson()))
        val repo = newRepo()
        val events = CopyOnWriteArrayList<CloudSession?>()
        repo.addSessionListener { events += it }

        runBlocking { repo.verifyEmailCode("ana@example.com", "123-456") }

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/auth/v1/verify", req.path)
        assertEquals(UA, req.getHeader("User-Agent"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("email", body.getString("type"))
        assertEquals("ana@example.com", body.getString("email"))
        assertEquals("123456", body.getString("token"))

        val session = repo.currentSession()
        assertNotNull(session)
        assertEquals(UID, session!!.uid)
        assertEquals(EMAIL, session.email)
        assertTrue(session.emailVerified)
        assertEquals("access-token-1", prefs.getString("access_token", null))
        assertEquals("refresh-token-1", prefs.getString("refresh_token", null))
        assertEquals(UID, prefs.getString("uid", null))
        assertEquals(listOf<CloudSession?>(session), events)
    }

    @Test
    fun verifyRejectsMalformedCodeBeforeCallingServer() {
        val repo = newRepo()
        val short = expectError { repo.verifyEmailCode(EMAIL, "12345") }
        assertEquals("invalid_code", short.code)
        assertEquals(SupabaseAuthRepository.MSG_INVALID_CODE, short.userMessage)
        val letters = expectError { repo.verifyEmailCode(EMAIL, "12ab56") }
        assertEquals("invalid_code", letters.code)
        assertEquals(0, server.requestCount)
        assertNull(repo.currentSession())
    }

    @Test
    fun verifyTranslatesExpiredCodeAndRateLimit() {
        val repo = newRepo()
        server.enqueue(
            jsonResponse(
                403,
                JSONObject()
                    .put("error_code", "otp_expired")
                    .put("msg", "Token has expired or is invalid")
                    .toString(),
            ),
        )
        val expired = expectError { repo.verifyEmailCode(EMAIL, "123456") }
        assertEquals("invalid_code", expired.code)
        assertEquals(SupabaseAuthRepository.MSG_INVALID_CODE, expired.userMessage)
        assertFalse(expired.userMessage.contains("123456"))
        assertNull(repo.currentSession())

        server.enqueue(jsonResponse(429, JSONObject().put("error_code", "over_request_rate_limit").toString()))
        val limited = expectError { repo.verifyEmailCode(EMAIL, "123456") }
        assertEquals("too_many_requests", limited.code)
        assertEquals(SupabaseAuthRepository.MSG_TOO_MANY, limited.userMessage)
        assertNull(repo.currentSession())
    }

    @Test
    fun sendEmailCodeMapsServerErrorsWithoutLeakingEmail() {
        server.enqueue(jsonResponse(500, "{}"))
        val repo = newRepo()
        val down = expectError { repo.sendEmailCode(EMAIL) }
        assertEquals("unavailable", down.code)
        assertFalse(down.userMessage.contains(EMAIL))

        server.enqueue(
            jsonResponse(
                422,
                JSONObject().put("error_code", "email_provider_disabled").toString(),
            ),
        )
        val disabled = expectError { repo.sendEmailCode(EMAIL) }
        assertEquals("operation_not_allowed", disabled.code)
    }

    @Test
    fun reauthenticateWithEmailCodeRejectsCodeFromAnotherAccount() {
        server.enqueue(jsonResponse(200, sessionJson(uid = "uid-a", access = "access-a", refresh = "refresh-a")))
        val repo = newRepo()
        runBlocking { repo.verifyEmailCode(EMAIL, "111111") }
        assertEquals("uid-a", repo.currentSession()!!.uid)

        server.enqueue(jsonResponse(200, sessionJson(uid = "uid-b", access = "access-b", refresh = "refresh-b")))
        val wrong = expectError { repo.reauthenticateWithEmailCode(EMAIL, "222222") }
        assertEquals("invalid_credentials", wrong.code)
        assertEquals(SupabaseAuthRepository.MSG_VERIFY_OTHER_ACCOUNT, wrong.userMessage)
        assertEquals("uid-a", repo.currentSession()!!.uid)
        assertEquals("access-a", prefs.getString("access_token", null))

        server.enqueue(jsonResponse(200, sessionJson(uid = "uid-a", access = "access-a2", refresh = "refresh-a2")))
        runBlocking { repo.reauthenticateWithEmailCode(EMAIL, "333333") }
        assertEquals("uid-a", repo.currentSession()!!.uid)
        assertEquals("access-a2", prefs.getString("access_token", null))

        server.takeRequest()
        server.takeRequest()
        val req = server.takeRequest()
        assertEquals("/auth/v1/verify", req.path)
        assertEquals("email", JSONObject(req.body.readUtf8()).getString("type"))
    }

    @Test
    fun sessionSecretsUseCipherWhileLegacyPlaintextStillLoads() {
        // Sessão gravada por versão anterior em texto puro continua carregando.
        prefs.edit()
            .putString("access_token", "legacy-access")
            .putString("refresh_token", "legacy-refresh")
            .putString("uid", UID)
            .putString("email", EMAIL)
            .putBoolean("email_verified", true)
            .putLong("expires_at", now + 3_600_000L)
            .commit()
        val repo = newRepo(PrefixCipher)
        assertNotNull(repo.currentSession())
        assertEquals(UID, repo.currentSession()!!.uid)

        // Novo login grava os valores sensíveis cifrados.
        server.enqueue(jsonResponse(200, sessionJson(access = "cipher-access", refresh = "cipher-refresh")))
        runBlocking { repo.verifyEmailCode(EMAIL, "123456") }
        assertEquals("enc:cipher-access", prefs.getString("access_token", null))
        assertEquals("enc:cipher-refresh", prefs.getString("refresh_token", null))
        assertEquals("enc:$UID", prefs.getString("uid", null))
        assertEquals("enc:$EMAIL", prefs.getString("email", null))
        assertNull(prefs.getString("pending_email", null))

        // Outra instância recarrega e decifra a sessão com o mesmo cofre.
        val reopened = newRepo(PrefixCipher)
        assertEquals(UID, reopened.currentSession()!!.uid)
        assertEquals(EMAIL, reopened.currentSession()!!.email)
        assertTrue(reopened.currentSession()!!.emailVerified)
    }

    // ---------------------------------------------------------------- e-mail + senha

    @Test
    fun registerSendsEmailRedirectAndKeepsPendingVerification() {
        server.enqueue(
            jsonResponse(
                200,
                JSONObject()
                    .put("id", UID)
                    .put("email", EMAIL)
                    .put("identities", org.json.JSONArray().put(JSONObject().put("id", "identity-1")))
                    .toString(),
            ),
        )
        val repo = newRepo()

        runBlocking { repo.register("  Ana@Example.com ", "senha-forte") }

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/auth/v1/signup", req.requestUrl!!.encodedPath)
        assertEquals(
            "Link de confirmação volta para o app enquanto os templates usam link",
            SupabaseAuthRepository.EMAIL_AUTH_REDIRECT_URI,
            req.requestUrl!!.queryParameter("redirect_to"),
        )
        val body = JSONObject(req.body.readUtf8())
        assertEquals("Ana@Example.com", body.getString("email"))
        assertEquals("senha-forte", body.getString("password"))
        assertNull(repo.currentSession())
        assertEquals("Ana@Example.com", repo.pendingVerificationEmail)

        repo.clearPendingVerificationEmail()
        assertNull(repo.pendingVerificationEmail)
    }

    @Test
    fun passwordResetAndResendUseEmailRedirect() {
        val repo = newRepo()
        server.enqueue(jsonResponse(200, "{}"))
        runBlocking { repo.sendPasswordReset("  Ana@Example.com ") }
        val recover = server.takeRequest()
        assertEquals("POST", recover.method)
        assertEquals("/auth/v1/recover", recover.requestUrl!!.encodedPath)
        assertEquals(
            SupabaseAuthRepository.EMAIL_AUTH_REDIRECT_URI,
            recover.requestUrl!!.queryParameter("redirect_to"),
        )
        assertEquals("Ana@Example.com", JSONObject(recover.body.readUtf8()).getString("email"))

        prefs.edit().putString("pending_email", EMAIL).commit()
        server.enqueue(jsonResponse(200, "{}"))
        runBlocking { repo.sendVerificationEmail() }
        val resend = server.takeRequest()
        assertEquals("POST", resend.method)
        assertEquals("/auth/v1/resend", resend.requestUrl!!.encodedPath)
        assertEquals(
            SupabaseAuthRepository.EMAIL_AUTH_REDIRECT_URI,
            resend.requestUrl!!.queryParameter("redirect_to"),
        )
        val body = JSONObject(resend.body.readUtf8())
        assertEquals("signup", body.getString("type"))
        assertEquals(EMAIL, body.getString("email"))
    }

    @Test
    fun completeEmailAuthLinkValidatesTokenAndAdoptsRecoverySession() {
        val repo = newRepo()
        server.enqueue(jsonResponse(200, "{}"))
        runBlocking { repo.sendPasswordReset(EMAIL) }
        assertEquals("/auth/v1/recover", server.takeRequest().requestUrl!!.encodedPath)

        server.enqueue(
            jsonResponse(
                200,
                JSONObject()
                    .put("id", UID)
                    .put("email", EMAIL)
                    .put("email_confirmed_at", "2026-12-27T12:00:00Z")
                    .toString(),
            ),
        )

        val kind = runBlocking {
            repo.completeEmailAuthLink(
                "netcine://auth-callback#access_token=rec-access&refresh_token=rec-refresh" +
                    "&expires_in=3600&type=recovery",
            )
        }

        assertEquals(EmailAuthLinkKind.RECOVERY, kind)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/auth/v1/user", req.path)
        assertEquals("Bearer rec-access", req.getHeader("Authorization"))
        val session = repo.currentSession()
        assertNotNull(session)
        assertEquals(UID, session!!.uid)
        assertEquals(EMAIL, session.email)
        assertTrue(session.emailVerified)
        assertEquals("rec-access", prefs.getString("access_token", null))
        assertEquals("rec-refresh", prefs.getString("refresh_token", null))
        assertNull(prefs.getString("pending_reset_email", null))
    }

    @Test
    fun completeEmailAuthLinkRejectsUnexpectedAccountOrUnrequestedEmail() {
        val repo = newRepo()
        // Recuperação sem pedido neste aparelho: valida o token, mas não adota a sessão.
        server.enqueue(
            jsonResponse(
                200,
                JSONObject().put("id", UID).put("email", EMAIL)
                    .put("email_confirmed_at", "2026-12-27T12:00:00Z").toString(),
            ),
        )
        val unrequested = expectError {
            repo.completeEmailAuthLink(
                "netcine://auth-callback#access_token=a&refresh_token=b&type=recovery",
            )
        }
        assertEquals("link_other_account", unrequested.code)
        assertEquals(SupabaseAuthRepository.MSG_LINK_OTHER_ACCOUNT, unrequested.userMessage)
        assertNull(repo.currentSession())
        server.takeRequest()

        // Cadastro pendente para outro e-mail: não adota.
        prefs.edit().putString("pending_email", "outro@example.com").commit()
        server.enqueue(
            jsonResponse(
                200,
                JSONObject().put("id", UID).put("email", EMAIL)
                    .put("email_confirmed_at", "2026-12-27T12:00:00Z").toString(),
            ),
        )
        val otherSignup = expectError {
            repo.completeEmailAuthLink(
                "netcine://auth-callback#access_token=a&refresh_token=b&type=signup",
            )
        }
        assertEquals("link_other_account", otherSignup.code)
        assertNull(repo.currentSession())
        server.takeRequest()

        // Já conectado em outra conta: um link de fora nunca troca a sessão ativa.
        prefs.edit()
            .putString("access_token", "sessao-access")
            .putString("refresh_token", "sessao-refresh")
            .putString("uid", "uid-atual")
            .putString("email", "atual@example.com")
            .putBoolean("email_verified", true)
            .putLong("expires_at", now + 3_600_000L)
            .commit()
        val active = newRepo()
        assertEquals("uid-atual", active.currentSession()!!.uid)
        prefs.edit().putString("pending_email", EMAIL).commit()
        server.enqueue(
            jsonResponse(
                200,
                JSONObject().put("id", UID).put("email", EMAIL)
                    .put("email_confirmed_at", "2026-12-27T12:00:00Z").toString(),
            ),
        )
        val outsider = expectError {
            active.completeEmailAuthLink(
                "netcine://auth-callback#access_token=a&refresh_token=b&type=signup",
            )
        }
        assertEquals("link_other_account", outsider.code)
        assertEquals("uid-atual", active.currentSession()!!.uid)
        assertEquals("sessao-access", prefs.getString("access_token", null))
        server.takeRequest()
    }

    @Test
    fun completeEmailAuthLinkAcceptsSignupLinkForPendingEmail() {
        val repo = newRepo()
        prefs.edit().putString("pending_email", EMAIL).commit()
        server.enqueue(
            jsonResponse(
                200,
                JSONObject().put("id", UID).put("email", EMAIL)
                    .put("email_confirmed_at", "2026-12-27T12:00:00Z").toString(),
            ),
        )
        val kind = runBlocking {
            repo.completeEmailAuthLink(
                "netcine://auth-callback#access_token=s-access&refresh_token=s-refresh&type=signup",
            )
        }
        assertEquals(EmailAuthLinkKind.SIGNUP, kind)
        assertEquals(UID, repo.currentSession()!!.uid)
        assertNull(prefs.getString("pending_email", null))
        server.takeRequest()
    }

    @Test
    fun completeEmailAuthLinkRejectsExpiredOrMalformedLinkWithoutSession() {
        val repo = newRepo()
        server.enqueue(jsonResponse(401, "{}"))
        val expired = expectError {
            repo.completeEmailAuthLink(
                "netcine://auth-callback#access_token=velho&refresh_token=r&type=signup",
            )
        }
        assertEquals("link_expired", expired.code)
        assertEquals(SupabaseAuthRepository.MSG_LINK_EXPIRED, expired.userMessage)
        assertNull(repo.currentSession())
        assertEquals(1, server.requestCount)

        val invalid = expectError {
            repo.completeEmailAuthLink(
                "netcine://auth-callback#access_token=a&refresh_token=b&type=other",
            )
        }
        assertEquals("link_expired", invalid.code)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun lookupAccountUsesEdgeFunctionAndMapsResultAndErrors() {
        val repo = newRepo()
        server.enqueue(
            jsonResponse(
                200,
                JSONObject()
                    .put("exists", true)
                    .put("has_password", false)
                    .put("has_google", true)
                    .toString(),
            ),
        )

        val found = runBlocking { repo.lookupAccount("  Ana@Example.com  ") }
        assertTrue(found.exists)
        assertFalse(found.hasPassword)
        assertTrue(found.hasGoogle)

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/functions/v1/account-exists", req.path)
        assertEquals(API_KEY, req.getHeader("apikey"))
        assertEquals("Bearer $API_KEY", req.getHeader("Authorization"))
        assertEquals(UA, req.getHeader("User-Agent"))
        assertEquals("Ana@Example.com", JSONObject(req.body.readUtf8()).getString("email"))

        server.enqueue(jsonResponse(200, JSONObject().put("exists", false).toString()))
        val missing = runBlocking { repo.lookupAccount("novo@example.com") }
        assertFalse(missing.exists)
        assertFalse(missing.hasGoogle)
        server.takeRequest()

        val invalid = expectError { repo.lookupAccount("sem-arroba") }
        assertEquals("invalid_email", invalid.code)
        assertEquals(2, server.requestCount)

        server.enqueue(jsonResponse(429, JSONObject().put("error", "too_many_requests").toString()))
        val limited = expectError { repo.lookupAccount(EMAIL) }
        assertEquals("too_many_requests", limited.code)
        assertEquals(SupabaseAuthRepository.MSG_TOO_MANY, limited.userMessage)

        server.enqueue(jsonResponse(503, JSONObject().put("error", "lookup_unavailable").toString()))
        val down = expectError { repo.lookupAccount(EMAIL) }
        assertEquals("unavailable", down.code)
        assertFalse(down.userMessage.contains(EMAIL))
    }

    @Test
    fun verifySignupCodePostsSignupTypeAndAdoptsVerifiedSession() {
        val repo = newRepo()
        val events = CopyOnWriteArrayList<CloudSession?>()
        repo.addSessionListener { events += it }
        server.enqueue(jsonResponse(200, sessionJson(access = "signup-access", refresh = "signup-refresh")))

        runBlocking { repo.verifySignupCode("  Ana@Example.com ", "123-456") }

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/auth/v1/verify", req.path)
        assertEquals(UA, req.getHeader("User-Agent"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("signup", body.getString("type"))
        assertEquals("Ana@Example.com", body.getString("email"))
        assertEquals("123456", body.getString("token"))

        val session = repo.currentSession()
        assertNotNull(session)
        assertEquals(UID, session!!.uid)
        assertEquals(EMAIL, session.email)
        assertTrue(session.emailVerified)
        assertEquals("signup-access", prefs.getString("access_token", null))
        assertEquals("signup-refresh", prefs.getString("refresh_token", null))
        assertEquals(listOf<CloudSession?>(session), events)
    }

    @Test
    fun verifyRecoveryCodeRejectsInvalidCodeWithoutAdoptingSessionAndAcceptsValidOne() {
        val repo = newRepo()
        val shortCode = expectError { repo.verifyRecoveryCode(EMAIL, "12345") }
        assertEquals("invalid_code", shortCode.code)
        assertEquals(0, server.requestCount)

        server.enqueue(
            jsonResponse(
                403,
                JSONObject()
                    .put("error_code", "otp_expired")
                    .put("msg", "Token has expired or is invalid")
                    .toString(),
            ),
        )
        val expired = expectError { repo.verifyRecoveryCode(EMAIL, "654321") }
        assertEquals("invalid_code", expired.code)
        assertEquals(SupabaseAuthRepository.MSG_INVALID_CODE, expired.userMessage)
        val rejected = server.takeRequest()
        assertEquals("POST", rejected.method)
        assertEquals("/auth/v1/verify", rejected.path)
        val rejectedBody = JSONObject(rejected.body.readUtf8())
        assertEquals("recovery", rejectedBody.getString("type"))
        assertEquals(EMAIL, rejectedBody.getString("email"))
        assertEquals("654321", rejectedBody.getString("token"))
        assertNull(repo.currentSession())

        server.enqueue(jsonResponse(200, sessionJson(access = "rec-access", refresh = "rec-refresh")))
        runBlocking { repo.verifyRecoveryCode(EMAIL, "654321") }
        val req = server.takeRequest()
        assertEquals("recovery", JSONObject(req.body.readUtf8()).getString("type"))
        assertEquals("rec-access", prefs.getString("access_token", null))
        assertEquals("rec-refresh", prefs.getString("refresh_token", null))
        assertTrue(repo.currentSession()!!.emailVerified)
    }

    @Test
    fun updatePasswordRequiresSessionAndPutsToUserEndpoint() {
        val repo = newRepo()
        val noSession = expectError { repo.updatePassword("nova-senha") }
        assertEquals("not_signed_in", noSession.code)
        assertEquals(0, server.requestCount)

        server.enqueue(jsonResponse(200, sessionJson()))
        runBlocking { repo.signIn(EMAIL, "senha-atual") }
        server.takeRequest()

        val weak = expectError { repo.updatePassword("12345") }
        assertEquals("weak_password", weak.code)
        assertEquals(SupabaseAuthRepository.MSG_WEAK_PASSWORD, weak.userMessage)
        assertEquals(1, server.requestCount)

        server.enqueue(
            jsonResponse(
                200,
                JSONObject().put("id", UID).put("email", EMAIL).toString(),
            ),
        )
        runBlocking { repo.updatePassword("nova-senha-forte") }
        val req = server.takeRequest()
        assertEquals("PUT", req.method)
        assertEquals("/auth/v1/user", req.path)
        assertEquals("Bearer access-token-1", req.getHeader("Authorization"))
        assertEquals("nova-senha-forte", JSONObject(req.body.readUtf8()).getString("password"))
        assertEquals(UID, repo.currentSession()!!.uid)
    }

    @Test
    fun emailAuthLinkRoutingIsSeparateFromGoogleQueryCallback() {
        assertFalse(
            SupabaseAuthRepository.isEmailAuthLink("netcine://auth-callback?code=abc&state=x"),
        )
        assertFalse(
            SupabaseAuthRepository.isEmailAuthLink("netcine://auth-callback?error=access_denied"),
        )
        assertTrue(
            SupabaseAuthRepository.isEmailAuthLink(
                "netcine://auth-callback#access_token=a&refresh_token=b&type=signup",
            ),
        )
        assertTrue(
            SupabaseAuthRepository.isEmailAuthLink(
                "netcine://auth-callback#error=access_denied&error_code=otp_expired",
            ),
        )
    }

    // ---------------------------------------------------------------- Google / PKCE

    @Test
    fun googleAvailabilityComesFromAuthSettings() {
        val repo = newRepo()
        server.enqueue(jsonResponse(200, JSONObject().put("external", JSONObject().put("google", true)).toString()))
        assertTrue(runBlocking { repo.isGoogleEnabled() })
        assertEquals("/auth/v1/settings", server.takeRequest().path)

        server.enqueue(jsonResponse(200, JSONObject().put("external", JSONObject().put("google", false)).toString()))
        assertFalse(runBlocking { repo.isGoogleEnabled() })

        server.enqueue(jsonResponse(500, "{}"))
        assertFalse(runBlocking { repo.isGoogleEnabled() })
    }

    @Test
    fun authSettingsReportsGoogleAndEmailConfirmationMode() {
        val repo = newRepo()
        server.enqueue(
            jsonResponse(
                200,
                JSONObject()
                    .put("external", JSONObject().put("google", true))
                    .put("mailer_autoconfirm", true)
                    .toString(),
            ),
        )
        val open = runBlocking { repo.authSettings() }
        assertTrue(open.googleEnabled)
        assertFalse(open.emailConfirmationRequired)
        assertEquals("/auth/v1/settings", server.takeRequest().path)

        server.enqueue(
            jsonResponse(
                200,
                JSONObject()
                    .put("external", JSONObject().put("google", true))
                    .put("mailer_autoconfirm", false)
                    .toString(),
            ),
        )
        val confirm = runBlocking { repo.authSettings() }
        assertTrue(confirm.googleEnabled)
        assertTrue(confirm.emailConfirmationRequired)
        server.takeRequest()

        server.enqueue(jsonResponse(500, "{}"))
        val fallback = runBlocking { repo.authSettings() }
        assertFalse(fallback.googleEnabled)
        assertFalse(fallback.emailConfirmationRequired)
    }

    @Test
    fun googleIdTokenSignInExchangesTokenForSessionWithoutNonce() {
        server.enqueue(jsonResponse(200, sessionJson(uid = "google-uid", email = "ana@gmail.com")))
        val repo = newRepo()
        prefs.edit().putString("pending_email", "antigo@example.com").commit()

        runBlocking { repo.signInWithGoogleIdToken("google-id-token") }

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/auth/v1/token", req.requestUrl!!.encodedPath)
        assertEquals("id_token", req.requestUrl!!.queryParameter("grant_type"))
        assertEquals(UA, req.getHeader("User-Agent"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("google", body.getString("provider"))
        assertEquals("google-id-token", body.getString("id_token"))
        assertFalse(body.has("nonce"))
        val session = repo.currentSession()
        assertNotNull(session)
        assertEquals("google-uid", session!!.uid)
        assertEquals("ana@gmail.com", session.email)
        assertTrue(session.emailVerified)
        assertNull(repo.pendingVerificationEmail)
    }

    @Test
    fun googleIdTokenRejectsInvalidTokenAsGoogleError() {
        val repo = newRepo()
        server.enqueue(
            jsonResponse(
                400,
                JSONObject().put("error", "invalid_request").put("msg", "Bad ID token").toString(),
            ),
        )
        val error = expectError { repo.signInWithGoogleIdToken("bad-token") }
        assertEquals("google_error", error.code)
        assertEquals(SupabaseAuthRepository.MSG_GOOGLE_ERROR, error.userMessage)
        assertNull(repo.currentSession())
        assertEquals("id_token", server.takeRequest().requestUrl!!.queryParameter("grant_type"))
    }

    @Test
    fun googleFlowUsesPkceAndExchangesCodeForSession() {
        server.enqueue(jsonResponse(200, sessionJson(uid = "google-uid", email = "ana@gmail.com")))
        val repo = newRepo()

        val url = runBlocking { repo.startGoogleSignIn() }.toHttpUrl()
        assertEquals("google", url.queryParameter("provider"))
        assertEquals("netcine://auth-callback", url.queryParameter("redirect_to"))
        assertEquals("s256", url.queryParameter("code_challenge_method"))
        val verifier = prefs.getString("pkce_verifier", null)
        assertNotNull(verifier)
        assertEquals(SupabaseAuthRepository.pkceChallengeS256(verifier!!), url.queryParameter("code_challenge"))

        runBlocking {
            repo.completeGoogleSignIn("netcine://auth-callback?code=code-123&state=x")
        }

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/auth/v1/token", req.requestUrl!!.encodedPath)
        assertEquals("pkce", req.requestUrl!!.queryParameter("grant_type"))
        assertEquals(UA, req.getHeader("User-Agent"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("code-123", body.getString("auth_code"))
        assertEquals(verifier, body.getString("code_verifier"))

        val session = repo.currentSession()
        assertEquals("google-uid", session!!.uid)
        assertEquals("ana@gmail.com", session.email)
        assertNull(prefs.getString("pkce_verifier", null))
        assertNull(prefs.getLong("pkce_created_at", 0L).takeIf { it > 0L })
    }

    @Test
    fun googleCallbackHandlesCancelExpiryAndServerError() {
        val repo = newRepo()
        val cancelled = expectError {
            repo.completeGoogleSignIn("netcine://auth-callback?error=access_denied&error_description=User+cancelled")
        }
        assertEquals("google_cancelled", cancelled.code)
        assertEquals(SupabaseAuthRepository.MSG_GOOGLE_CANCELLED, cancelled.userMessage)

        val missing = expectError { repo.completeGoogleSignIn("netcine://auth-callback?state=x") }
        assertEquals("google_error", missing.code)
        assertEquals(SupabaseAuthRepository.MSG_GOOGLE_ERROR, missing.userMessage)

        runBlocking { repo.startGoogleSignIn() }
        now += 10 * 60_000L + 1
        val expired = expectError { repo.completeGoogleSignIn("netcine://auth-callback?code=abc") }
        assertEquals("google_expired", expired.code)
        assertEquals(SupabaseAuthRepository.MSG_GOOGLE_EXPIRED, expired.userMessage)
        assertNull(prefs.getString("pkce_verifier", null))

        now += 1_000_000L
        runBlocking { repo.startGoogleSignIn() }
        server.enqueue(jsonResponse(400, JSONObject().put("error", "invalid_grant").toString()))
        val failed = expectError { repo.completeGoogleSignIn("netcine://auth-callback?code=abc") }
        assertEquals("google_error", failed.code)
        assertNull(prefs.getString("pkce_verifier", null))
        assertEquals(1, server.requestCount)

        // Código de autorização duplicado/inválido nunca vira "sessão expirada" de uma sessão alheia.
        assertNull(repo.currentSession())
    }

    companion object {
        private const val API_KEY = "sb_publishable_test_key"
        private const val UID = "11111111-1111-4111-8111-111111111111"
        private const val EMAIL = "ana@example.com"
        private const val UA = "Netcine/1.2.5 (Android Phone; 11111111-2222-4333-8444-555555555555)"
    }
}

/** SharedPreferences em memória para os testes JVM (sem Android). */
internal class InMemoryPrefs : SharedPreferences {
    private val values = LinkedHashMap<String, Any?>()
    private val listeners = LinkedHashSet<SharedPreferences.OnSharedPreferenceChangeListener>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(values)

    override fun getString(key: String, defValue: String?): String? =
        values[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue

    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue

    override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        values[key] as? Boolean ?: defValue

    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val staged = LinkedHashMap<String, Any?>()
        private val removed = LinkedHashSet<String>()
        private var clearAll = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
            staged[key] = value
            removed.remove(key)
        }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            staged[key] = values?.toSet()
            removed.remove(key)
        }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
            staged[key] = value
            removed.remove(key)
        }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
            staged[key] = value
            removed.remove(key)
        }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
            staged[key] = value
            removed.remove(key)
        }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
            staged[key] = value
            removed.remove(key)
        }

        override fun remove(key: String): SharedPreferences.Editor = apply {
            removed.add(key)
            staged.remove(key)
        }

        override fun clear(): SharedPreferences.Editor = apply {
            clearAll = true
            staged.clear()
            removed.clear()
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            val changed = LinkedHashSet<String>()
            if (clearAll) {
                changed.addAll(values.keys)
                values.clear()
            }
            for (k in removed) {
                if (values.remove(k) != null) changed.add(k)
            }
            for ((k, v) in staged) {
                if (values[k] != v) changed.add(k)
                if (v == null) values.remove(k) else values[k] = v
            }
            for (listener in listeners.toList()) {
                for (k in changed) listener.onSharedPreferenceChanged(this@InMemoryPrefs, k)
            }
        }
    }

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        if (listener != null) listeners.add(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        listeners.remove(listener)
    }
}
