package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Data de expiração lida do próprio link assinado (segundos ou milissegundos). */
class SignedUrlExpiryPolicyTest {
    @Test
    fun readsSecondsAndMillisecondsFromCommonParameters() {
        assertEquals(1_700_000_000_000L, SignedUrlExpiryPolicy.expiresAt("https://cdn.example/v.mp4?Expires=1700000000&Signature=abc"))
        assertEquals(1_700_000_000_000L, SignedUrlExpiryPolicy.expiresAt("https://cdn.example/v.mp4?expires=1700000000000"))
        assertEquals(1_700_000_000_000L, SignedUrlExpiryPolicy.expiresAt("https://cdn.example/v.mp4?token=1&exp=1700000000#t=10"))
        assertEquals(1_700_000_000_000L, SignedUrlExpiryPolicy.expiresAt("https://cdn.example/v.mp4?valid_until=1700000000"))
    }

    @Test
    fun marksExpiredOnlyAfterTheInformedInstant() {
        val url = "https://cdn.example/v.mp4?expires=1700000000"
        assertFalse(SignedUrlExpiryPolicy.isExpired(url, now = 1_699_999_999_000L))
        assertFalse(SignedUrlExpiryPolicy.isExpired(url, now = 1_699_999_999L))
        assertTrue(SignedUrlExpiryPolicy.isExpired(url, now = 1_700_000_000_000L))
        assertTrue(SignedUrlExpiryPolicy.isExpired(url, now = 1_700_000_001_000L))
    }

    @Test
    fun ignoresUrlsWithoutAbsoluteExpiry() {
        assertNull(SignedUrlExpiryPolicy.expiresAt("https://cdn.example/v.mp4"))
        assertNull(SignedUrlExpiryPolicy.expiresAt("https://cdn.example/v.mp4?token=abc123"))
        // Valor pequeno é duração/contador, não data: não pode virar "expirou em 1970".
        assertNull(SignedUrlExpiryPolicy.expiresAt("https://cdn.example/v.mp4?expires=3600"))
        assertFalse(SignedUrlExpiryPolicy.isExpired("https://cdn.example/v.mp4?expires=3600", now = 1_800_000_000_000L))
        // Token opaco não é data.
        assertNull(SignedUrlExpiryPolicy.expiresAt("https://cdn.example/v.mp4?exp=deadbeef"))
    }

    @Test
    fun picksTheEarliestExpiryWhenMoreThanOneIsPresent() {
        val url = "https://cdn.example/v.mp4?exp=1700000500&Expires=1700000000"
        assertEquals(1_700_000_000_000L, SignedUrlExpiryPolicy.expiresAt(url))
    }

    @Test
    fun decodesEscapedParameterNamesAndValues() {
        assertEquals(1_700_000_000_000L, SignedUrlExpiryPolicy.expiresAt("https://cdn.example/v.mp4?expires_at=1700000000"))
        assertNull(SignedUrlExpiryPolicy.expiresAt("https://cdn.example/v.mp4?other=1700000000"))
    }
}
