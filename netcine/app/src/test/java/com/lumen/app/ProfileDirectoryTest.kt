package com.lumen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileDirectoryTest {
    private val id1 = "00000000-0000-4000-8000-000000000001"
    private val id2 = "00000000-0000-4000-8000-000000000002"

    @Test
    fun addFindsByNameIgnoringCaseAndSpaces() {
        val dir = ProfileDirectory()
        assertTrue(dir.add(id1, "  Ana   Maria "))
        assertEquals(id1, dir.idFor("ana maria"))
        assertEquals(id1, dir.idFor(" Ana  Maria "))
        assertEquals("Ana Maria", dir.nameFor(id1))
        assertEquals(1, dir.size())
        assertFalse(dir.add(id2, "ANA MARIA"))
        assertFalse(dir.add("inválido", "Beto"))
        assertFalse(dir.add(id2, "   "))
        assertTrue(dir.add(id1, "Ana Maria")) // mesmo id e mesmo nome é idempotente
    }

    @Test
    fun renameKeepsIdAndBlocksDuplicateNames() {
        val dir = ProfileDirectory()
        assertTrue(dir.add(id1, "Ana"))
        assertTrue(dir.add(id2, "Beto"))
        assertTrue(dir.rename(id1, "Carla"))
        assertEquals(id1, dir.idFor("carla"))
        assertNull(dir.idFor("ana"))
        assertEquals("Carla", dir.nameFor(id1))
        assertFalse(dir.rename(id1, "beto"))
        assertFalse(dir.rename("00000000-0000-4000-8000-000000000009", "Duda"))
        assertFalse(dir.rename(id1, "   "))
        // Renomear para o mesmo nome continua válido.
        assertTrue(dir.rename(id1, "Carla"))
    }

    @Test
    fun removeFreesNameAndDropsId() {
        val dir = ProfileDirectory()
        dir.add(id1, "Ana")
        assertEquals("Ana", dir.remove(id1))
        assertNull(dir.idFor("Ana"))
        assertNull(dir.nameFor(id1))
        assertNull(dir.remove(id1))
        assertTrue(dir.add(id2, "Ana"))
        assertEquals(id2, dir.idFor("ana"))
    }

    @Test
    fun snapshotIsOrderedByNameAndInitialListIsLoaded() {
        val dir = ProfileDirectory(
            listOf(
                ProfileMigration.ProfileRef(id2, "Beto"),
                ProfileMigration.ProfileRef(id1, "Ana"),
                ProfileMigration.ProfileRef("inválido", "Ignorado"),
            ),
        )
        assertEquals(2, dir.size())
        assertEquals(
            listOf(ProfileMigration.ProfileRef(id1, "Ana"), ProfileMigration.ProfileRef(id2, "Beto")),
            dir.snapshot(),
        )
        dir.clear()
        assertEquals(0, dir.size())
        assertNull(dir.idFor("Ana"))
    }
}
