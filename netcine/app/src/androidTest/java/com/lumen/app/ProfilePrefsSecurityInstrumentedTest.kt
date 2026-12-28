package com.lumen.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** PIN de perfil (bloqueio local, não autenticação de conta) com lockout persistente por UUID. */
@RunWith(AndroidJUnit4::class)
class ProfilePrefsSecurityInstrumentedTest {
    private lateinit var ctx: Context
    private lateinit var store: UserStore

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        AppPrefs.open(ctx, UserStore.USERS_PREFS).edit().clear().commit()
        AppPrefs.open(ctx, UserStore.PROFILE_PREFS).edit().clear().commit()
        ProfilePrefs.init(ctx)
        store = UserStore(ctx)
        store.prepare()
        ProfilePrefs.bindDirectory(store.directory)
    }

    @After
    fun tearDown() {
        AppPrefs.open(ctx, UserStore.USERS_PREFS).edit().clear().commit()
        AppPrefs.open(ctx, UserStore.PROFILE_PREFS).edit().clear().commit()
        ProfilePrefs.bindDirectory(ProfileDirectory())
    }

    @Test
    fun progressiveLockoutPersistsAndResetsAfterSuccessOrPinChange() {
        store.create("Ana")
        ProfilePrefs.setPin("Ana", "1234")
        assertTrue(ProfilePrefs.hasPin("Ana"))
        assertTrue(ProfilePrefs.checkPinResult("Ana", "1234", 1_000L) == PinResult.Ok)

        val t0 = 10_000_000L
        repeat(PinLockout.FREE_ATTEMPTS - 1) {
            assertTrue(ProfilePrefs.checkPinResult("Ana", "0000", t0) == PinResult.Wrong)
        }
        val fifth = ProfilePrefs.checkPinResult("Ana", "0000", t0)
        assertTrue(fifth is PinResult.Locked)
        fifth as PinResult.Locked
        assertEquals(PinLockout.BASE_LOCK_MS, fifth.remainingMs)
        assertEquals(fifth.remainingMs, ProfilePrefs.pinLockedRemainingMs("Ana", t0))

        // Durante o bloqueio, nem o PIN correto entra.
        val during = ProfilePrefs.checkPinResult("Ana", "1234", t0 + 1_000L)
        assertTrue(during is PinResult.Locked)

        // Passado o bloqueio, nova falha dobra o tempo (persistido por UUID).
        val after = t0 + PinLockout.BASE_LOCK_MS + 1
        val second = ProfilePrefs.checkPinResult("Ana", "0000", after)
        assertTrue(second is PinResult.Locked)
        assertEquals(PinLockout.BASE_LOCK_MS * 2, (second as PinResult.Locked).remainingMs)

        // Acerto depois do bloqueio zera contador e atraso.
        val late = after + second.remainingMs + 1
        assertTrue(ProfilePrefs.checkPinResult("Ana", "1234", late) == PinResult.Ok)
        assertTrue(ProfilePrefs.checkPinResult("Ana", "0000", late + 1) == PinResult.Wrong)

        // Redefinir o PIN também zera o bloqueio.
        repeat(PinLockout.FREE_ATTEMPTS) { ProfilePrefs.checkPinResult("Ana", "0000", late + 100) }
        assertTrue(ProfilePrefs.checkPinResult("Ana", "0000", late + 100) is PinResult.Locked)
        ProfilePrefs.setPin("Ana", "5678")
        assertEquals(0L, ProfilePrefs.pinLockedRemainingMs("Ana", late + 101))
        assertTrue(ProfilePrefs.checkPinResult("Ana", "5678", late + 102) == PinResult.Ok)
    }

    @Test
    fun guardianPinAcceptsAnyProtectedProfileAndBlocksAllOnFailures() {
        store.create("Ana")
        store.create("Bia")
        ProfilePrefs.setPin("Ana", "1111")
        ProfilePrefs.setPin("Bia", "2222")
        val names = listOf("Ana", "Bia")

        assertTrue(ProfilePrefs.checkGuardianPin(names, "1111", 1_000L) == PinResult.Ok)
        assertTrue(ProfilePrefs.checkGuardianPin(names, "2222", 2_000L) == PinResult.Ok)

        val t0 = 5_000_000L
        repeat(PinLockout.FREE_ATTEMPTS - 1) {
            assertTrue(ProfilePrefs.checkGuardianPin(names, "9999", t0) == PinResult.Wrong)
        }
        val locked = ProfilePrefs.checkGuardianPin(names, "9999", t0)
        assertTrue(locked is PinResult.Locked)
        assertEquals(PinLockout.BASE_LOCK_MS, (locked as PinResult.Locked).remainingMs)
        // Todos os perfis com PIN ficam bloqueados, inclusive com PIN correto.
        assertTrue(ProfilePrefs.checkGuardianPin(names, "1111", t0 + 10) is PinResult.Locked)
        assertTrue(ProfilePrefs.checkGuardianPin(names, "2222", t0 + 10) is PinResult.Locked)
        // Depois do prazo, o acerto zera o contador de todos.
        val ok = ProfilePrefs.checkGuardianPin(names, "1111", t0 + PinLockout.BASE_LOCK_MS + 1)
        assertTrue(ok is PinResult.Ok)
        assertEquals(0L, ProfilePrefs.pinLockedRemainingMs("Ana", t0 + PinLockout.BASE_LOCK_MS + 2))
        assertEquals(0L, ProfilePrefs.pinLockedRemainingMs("Bia", t0 + PinLockout.BASE_LOCK_MS + 2))
    }

    @Test
    fun biometricFlagRequiresPinStaysLocalAndClearsWhenPinIsRemoved() {
        store.create("Ana")
        // Sem PIN não há desbloqueio biométrico nem como ativar a flag.
        assertFalse(ProfilePrefs.biometricEnabled("Ana"))
        assertFalse(ProfilePrefs.setBiometric("Ana", true))
        assertFalse(ProfilePrefs.biometricEnabled("Ana"))

        ProfilePrefs.setPin("Ana", "1234")
        assertTrue(ProfilePrefs.setBiometric("Ana", true))
        assertTrue(ProfilePrefs.biometricEnabled("Ana"))

        // Trocar o PIN do mesmo perfil preserva a digital...
        ProfilePrefs.setPin("Ana", "5678")
        assertTrue(ProfilePrefs.biometricEnabled("Ana"))

        // ...mas remover o PIN desliga a digital.
        ProfilePrefs.setPin("Ana", null)
        assertFalse(ProfilePrefs.biometricEnabled("Ana"))
        assertFalse(ProfilePrefs.setBiometric("Ana", true))

        // Flag órfã gravada à mão sem PIN não libera nada (fail-closed).
        val id = store.idFor("Ana")!!
        AppPrefs.open(ctx, UserStore.PROFILE_PREFS).edit().putBoolean("$id|bio", true).commit()
        assertFalse(ProfilePrefs.biometricEnabled("Ana"))

        // A digital fica só no aparelho: nunca entra nas preferências sincronizadas.
        ProfilePrefs.setPin("Ana", "1234")
        assertTrue(ProfilePrefs.setBiometric("Ana", true))
        assertFalse(ProfilePrefs.syncablePrefs(id).containsKey("bio"))

        // Desligar volta ao PIN apenas, e a flag não vaza para outro perfil.
        assertTrue(ProfilePrefs.setBiometric("Ana", false))
        assertFalse(ProfilePrefs.biometricEnabled("Ana"))
        store.create("Bia")
        ProfilePrefs.setPin("Bia", "1111")
        assertFalse(ProfilePrefs.biometricEnabled("Bia"))
        assertTrue(ProfilePrefs.setBiometric("Bia", true))
        assertFalse(ProfilePrefs.biometricEnabled("Ana"))
    }

    @Test
    fun renameIsNoOpAndCorruptSaltFailsClosed() {
        store.create("Ana")
        ProfilePrefs.setPin("Ana", "1234")
        ProfilePrefs.setParental("Ana", "14")
        ProfilePrefs.rename("Ana", "Outro")
        assertTrue(store.rename("Ana", "Carla"))
        ProfilePrefs.bindDirectory(store.directory)
        assertTrue(ProfilePrefs.hasPin("Carla"))
        assertEquals("14", ProfilePrefs.parental("Carla"))
        assertTrue(ProfilePrefs.checkPin("Carla", "1234"))

        // Sem salt confiável, o PIN salvo nunca aceita (fail-closed).
        val id = store.idFor("Carla")!!
        AppPrefs.open(ctx, UserStore.PROFILE_PREFS).edit().remove("$id|salt").commit()
        assertTrue(ProfilePrefs.checkPinResult("Carla", "1234") == PinResult.Wrong)
    }
}
