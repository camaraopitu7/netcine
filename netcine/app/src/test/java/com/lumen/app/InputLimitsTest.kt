package com.lumen.app

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputLimitsTest {
    @Test
    fun payloadLimitCountsCharacters() {
        val max = 10
        assertFalse(InputLimits.isPayloadTooLarge("1234567890", max))
        assertTrue(InputLimits.isPayloadTooLarge("12345678901", max))
        assertFalse(InputLimits.isPayloadTooLarge("x".repeat(InputLimits.MAX_JNI_JSON_CHARS)))
        assertTrue(InputLimits.isPayloadTooLarge("x".repeat(InputLimits.MAX_JNI_JSON_CHARS + 1)))
    }

    @Test
    fun boundedIoReadsUpToLimitAndRejectsOversize() {
        val data = "olá".toByteArray(Charsets.UTF_8)
        assertEquals("olá", BoundedIo.readUtf8(ByteArrayInputStream(data), data.size.toLong()))

        val over = ByteArray(33) { 'a'.code.toByte() }
        val err = runCatching { BoundedIo.readUtf8(ByteArrayInputStream(over), 32) }.exceptionOrNull()
        assertTrue(err is IOException)
    }

    @Test
    fun emptyStreamReturnsEmpty() {
        assertEquals("", BoundedIo.readUtf8(ByteArrayInputStream(ByteArray(0)), 10))
    }

    @Test
    fun nativeCoreRejectsOversizeBeforeAnyParsing() {
        val huge = "x".repeat(InputLimits.MAX_JNI_JSON_CHARS + 1)
        assertEquals("[]", NativeCore.rankStreams(huge))
        assertEquals("[]", NativeCore.dedupeMetas(huge))
    }
}
