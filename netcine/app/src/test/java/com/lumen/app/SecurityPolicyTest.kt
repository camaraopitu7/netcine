package com.lumen.app

import com.lumen.app.cast.CastHeaderPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regressões da Fase 1: URLs de add-on, cabeçalhos do proxy de Cast e PIN. */
class SecurityPolicyTest {

    @Test
    fun addonUrlRejectsCleartextAndLocalTargets() {
        val rejected = listOf(
            "http://example.com/manifest.json",
            "https://localhost/manifest.json",
            "https://127.0.0.1/manifest.json",
            "https://10.0.0.5/manifest.json",
            "https://172.16.0.10/manifest.json",
            "https://192.168.0.10/manifest.json",
            "https://169.254.169.254/latest/meta-data",
            "https://[::1]/manifest.json",
            "https://[fd00::1]/manifest.json",
            "https://printer.local/manifest.json",
            "https://100.64.0.1/manifest.json",
            "not a url",
        )
        for (url in rejected) {
            val failed = runCatching { AddonUrlPolicy.validateHttpUrl(url) }.isFailure
            assertTrue("deveria recusar $url", failed)
        }
    }

    @Test
    fun addonUrlAcceptsPublicHttps() {
        assertEquals(
            "https://example.com/manifest.json",
            AddonUrlPolicy.validateHttpUrl("https://example.com/manifest.json"),
        )
        assertEquals("example.com", AddonUrlPolicy.hostOf("https://example.com/manifest.json?x=1"))
    }

    @Test
    fun castHeadersNeverLeakCredentialsToOtherHosts() {
        val headers = mapOf(
            "User-Agent" to "Player",
            "Cookie" to "session=abc",
            "Authorization" to "Bearer x",
            "Referer" to "https://site.example/player",
            "Origin" to "https://site.example",
            "Host" to "evil",
            "Range" to "bytes=0-",
        )
        val sameHost = CastHeaderPolicy.filter(headers, "cdn.example", "cdn.example")
        assertEquals("session=abc", sameHost["Cookie"])
        assertEquals("Bearer x", sameHost["Authorization"])
        assertFalse(sameHost.containsKey("Host"))
        assertFalse(sameHost.containsKey("Range"))

        val otherHost = CastHeaderPolicy.filter(headers, "segments.other.example", "cdn.example")
        assertEquals("Player", otherHost["User-Agent"])
        assertFalse(otherHost.containsKey("Cookie"))
        assertFalse(otherHost.containsKey("Authorization"))
        assertFalse(otherHost.containsKey("Referer"))
        assertFalse(otherHost.containsKey("Origin"))
    }

    @Test
    fun pinUsesPbkdf2AndVerifiesWrongPin() {
        val salt = PinHasher.newSalt()
        val encoded = PinHasher.encode("1234", salt, iterations = 1_000)
        assertTrue(encoded.startsWith("pbkdf2-sha256\$1000\$"))
        assertTrue(PinHasher.verify(encoded, salt, "1234").ok)
        assertFalse(PinHasher.verify(encoded, salt, "4321").ok)
        // Formato antigo continua entrando e pede migração.
        val legacy = PinHasher.legacyHash(salt, "1234")
        val legacyCheck = PinHasher.verify(legacy, salt, "1234")
        assertTrue(legacyCheck.ok)
        assertTrue(legacyCheck.needsUpgrade)
    }
}
