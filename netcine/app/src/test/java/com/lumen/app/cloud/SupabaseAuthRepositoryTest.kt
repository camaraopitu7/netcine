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

    private fun newRepo(): SupabaseAuthRepository {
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
        assertEquals("Netcine/1.2.2 (Android Phone; $id)", netcineUserAgent("1.2.2", false, id))
        assertEquals("Netcine/0.4.2 (Android TV; $id)", netcineUserAgent("0.4.2", true, id))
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
            "Netcine/1.2.2 (Android Phone; $id; name=$name; model=$model)",
            netcineUserAgent("1.2.2", false, id, "POCO X7 Pro", "Xiaomi 2412DPC0AG"),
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
        private const val UA = "Netcine/1.2.2 (Android Phone; 11111111-2222-4333-8444-555555555555)"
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
