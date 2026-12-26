package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileIdentityTest {
    @Test
    fun newIdIsLowercaseUuidV4AndValid() {
        val a = ProfileIdentity.newId()
        val b = ProfileIdentity.newId()
        assertTrue(ProfileIdentity.isValidId(a))
        assertTrue(ProfileIdentity.isValidId(b))
        assertEquals(36, a.length)
        assertFalse(a == b)
        val parsed = java.util.UUID.fromString(a)
        assertEquals(4, parsed.version())
        assertEquals(2, parsed.variant())
    }

    @Test
    fun invalidIdsAreRejected() {
        assertFalse(ProfileIdentity.isValidId(null))
        assertFalse(ProfileIdentity.isValidId(""))
        assertFalse(ProfileIdentity.isValidId("Ana"))
        assertFalse(ProfileIdentity.isValidId("ANA"))
        assertFalse(ProfileIdentity.isValidId("00000000-0000-4000-8000-00000000000"))
        assertFalse(ProfileIdentity.isValidId("00000000-0000-4000-8000-00000000000Z"))
        assertTrue(ProfileIdentity.isValidId("123e4567-e89b-12d3-a456-426614174000"))
    }

    @Test
    fun namesAreNormalizedAndValidated() {
        assertEquals("Ana Maria", ProfileIdentity.normalizeName("  Ana   Maria  "))
        assertEquals("ana maria", ProfileIdentity.nameKey(" Ana  Maria "))
        assertNotNull(ProfileIdentity.nameError("   "))
        assertNotNull(ProfileIdentity.nameError("a".repeat(21)))
        assertNull(ProfileIdentity.nameError("a".repeat(20)))
        assertNull(ProfileIdentity.nameError("Beto"))
    }

    @Test
    fun keysAreNamespacedByProfileId() {
        val id = "123e4567-e89b-12d3-a456-426614174000"
        assertEquals("$id|pin", ProfileIdentity.fieldKey(id, "pin"))
        assertEquals("lastsrc::$id::tt123", ProfileIdentity.namespacedKey("lastsrc", id, "tt123"))
    }
}
