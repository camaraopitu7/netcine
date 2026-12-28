package com.lumen.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Portões do AppViewModel: nenhum perfil é carregado sozinho, deep link/open_downloads
 * espera autenticação, criação protegida exige PIN de responsável e o controle
 * parental é fail-closed sem perfil autenticado.
 */
@RunWith(AndroidJUnit4::class)
class ProfileGateInstrumentedTest {
    private lateinit var app: Application

    private fun cleanPrefs() {
        AppPrefs.open(app, UserStore.USERS_PREFS).edit().clear().commit()
        AppPrefs.open(app, UserStore.PROFILE_PREFS).edit().clear().commit()
        AppPrefs.open(app, "netcine").edit().clear().commit()
        ProfilePrefs.bindDirectory(ProfileDirectory())
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        cleanPrefs()
        ProfilePrefs.init(app)
    }

    @After
    fun tearDown() {
        cleanPrefs()
    }

    private fun waitProfiles(vm: AppViewModel) {
        val deadline = System.currentTimeMillis() + 10_000L
        while (!vm.profilesLoaded && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertTrue("perfis deveriam carregar do armazenamento v2", vm.profilesLoaded)
    }

    private fun newVm(): AppViewModel = AppViewModel(app).also { waitProfiles(it) }

    @Test
    fun noAutoLoginParentalFailClosedAndDeepLinkWaitsForProfile() {
        val vm = newVm()
        assertNull("init nunca carrega perfil sozinho", vm.user)
        assertEquals("18", vm.parentalSetting())
        val adult = Meta("tt1", "movie", "Filme", ageRating = "L")
        assertFalse(vm.allowsMeta(adult))
        assertFalse(vm.downloadsOpen)

        // Deep link/aviso antes de escolher perfil: fica pendente, não abre atrás do seletor.
        vm.requestOpenDownloads()
        assertFalse(vm.downloadsOpen)
        assertFalse(vm.enterProfile("Ana"))

        assertTrue(vm.createProfile("Ana"))
        // Ainda não entrou: continua sem usuário e sem abrir Downloads.
        assertNull(vm.user)
        assertFalse(vm.downloadsOpen)
        assertTrue(vm.enterProfile("Ana"))
        assertEquals("Ana", vm.user?.name)
        // Pendência consumida só depois do perfil autenticado.
        assertTrue(vm.downloadsOpen)

        // Controle parental do perfil: classificação ausente/inválida bloqueia.
        ProfilePrefs.setParental("Ana", "12")
        assertEquals("12", vm.parentalSetting())
        assertTrue(vm.allowsMeta(adult))
        assertTrue(vm.allowsMeta(Meta("tt2", "movie", "Infantil", ageRating = "L")))
        assertFalse(vm.allowsMeta(Meta("tt3", "movie", "Sem classificação")))
        assertFalse(vm.allowsMeta(Meta("tt4", "movie", "Inválida", ageRating = "???")))
        // Setting inválida vira teto (18) e bloqueia tudo abaixo de 18.
        ProfilePrefs.setParental("Ana", "abc")
        assertFalse(vm.allowsMeta(Meta("tt5", "movie", "14 anos", ageRating = "14")))
        ProfilePrefs.setParental("Ana", "12")

        vm.signOut()
        assertNull(vm.user)
        vm.requestOpenDownloads()
        assertFalse(vm.downloadsOpen)
    }

    @Test
    fun deepLinkPendingRequiresPinBeforeOpeningAndCreationRequiresGuardianPin() {
        val vm = newVm()
        assertTrue(vm.createProfile("Ana"))
        ProfilePrefs.setPin("Ana", "1234")

        vm.signOut()
        vm.requestOpenDownloads()
        assertFalse(vm.downloadsOpen)
        assertFalse(vm.enterProfile("Ana", "0000"))
        assertNull(vm.user)
        assertFalse(vm.downloadsOpen)
        assertTrue(vm.enterProfile("Ana", "1234"))
        assertEquals("Ana", vm.user?.name)
        assertTrue(vm.downloadsOpen)

        vm.signOut()
        assertEquals(ParentalPolicy.CreateGuard.RequireGuardianPin, vm.createGuard())
        assertFalse(vm.createProfile("Bia"))
        assertFalse(vm.createProfile("Bia", "0000"))
        assertFalse(vm.profiles.contains("Bia"))
        assertTrue(vm.createProfile("Bia", "1234"))
        assertTrue(vm.profiles.contains("Bia"))

        // Sem PIN em nenhum perfil, mas com controle parental: criação bloqueada até
        // configurar um responsável (novo PIN).
        ProfilePrefs.setPin("Ana", null)
        ProfilePrefs.setParental("Ana", "12")
        assertEquals(ParentalPolicy.CreateGuard.BlockedNoGuardian, vm.createGuard())
        val before = vm.profiles.size
        assertFalse(vm.createProfile("Carla"))
        assertFalse(vm.createProfile("Carla", "1234"))
        assertEquals(before, vm.profiles.size)
    }

    @Test
    fun biometricEntryAndSwitchRequirePinFlagAndRespectLockout() {
        val vm = newVm()
        assertTrue(vm.createProfile("Ana"))
        ProfilePrefs.setPin("Ana", "1234")

        // Sem digital ligada, biometria não entra e não cria atalho para pular o PIN.
        assertFalse(vm.profileCanUseBiometric("Ana"))
        assertFalse(vm.enterProfileWithBiometric("Ana"))
        assertFalse(vm.enterProfileWithBiometric("NaoExiste"))
        assertNull(vm.user)

        assertTrue(ProfilePrefs.setBiometric("Ana", true))
        assertTrue(vm.profileCanUseBiometric("Ana"))

        // O bloqueio progressivo do PIN também bloqueia a biometria.
        repeat(PinLockout.FREE_ATTEMPTS) { vm.verifyProfilePin("Ana", "0000") }
        assertTrue(vm.pinLockedMs("Ana") > 0L)
        assertFalse(vm.profileCanUseBiometric("Ana"))
        assertFalse(vm.enterProfileWithBiometric("Ana"))
        assertNull(vm.user)

        // Redefinir o PIN mantém a digital e zera o bloqueio; aí sim entra por biometria.
        ProfilePrefs.setPin("Ana", "1234")
        assertTrue(vm.profileCanUseBiometric("Ana"))
        assertTrue(vm.enterProfileWithBiometric("Ana"))
        assertEquals("Ana", vm.user?.name)

        assertTrue(vm.createProfile("Bia", "1234"))
        ProfilePrefs.setPin("Bia", "4321")
        // Bia ainda sem digital: a troca por biometria é recusada e o perfil atual permanece.
        assertFalse(vm.switchProfileWithBiometric("Bia"))
        assertEquals("Ana", vm.user?.name)
        assertTrue(ProfilePrefs.setBiometric("Bia", true))
        assertTrue(vm.switchProfileWithBiometric("Bia"))
        assertEquals("Bia", vm.user?.name)

        // Perfil sem PIN não usa a política biométrica (o caminho normal continua sem PIN).
        assertTrue(vm.createProfile("Carla", "1234"))
        assertFalse(vm.switchProfileWithBiometric("Carla"))
        assertEquals("Bia", vm.user?.name)

        // Remover o PIN de Bia desliga a digital: não entra mais por biometria.
        vm.signOut()
        ProfilePrefs.setPin("Bia", null)
        assertFalse(vm.profileCanUseBiometric("Bia"))
        assertFalse(vm.enterProfileWithBiometric("Bia"))
        assertNull(vm.user)
    }

    @Test
    fun verifyProfilePinReportsLockoutAfterFiveFailures() {
        val vm = newVm()
        assertTrue(vm.createProfile("Ana"))
        ProfilePrefs.setPin("Ana", "4321")
        repeat(PinLockout.FREE_ATTEMPTS - 1) {
            assertTrue(vm.verifyProfilePin("Ana", "0000") == PinResult.Wrong)
        }
        val fifth = vm.verifyProfilePin("Ana", "0000")
        assertTrue(fifth is PinResult.Locked)
        assertTrue(vm.pinLockedMs("Ana") > 0L)
        assertTrue(vm.verifyProfilePin("Ana", "4321") is PinResult.Locked)
        assertFalse(vm.profileUnlocked("Ana", "4321"))
        assertNotNull(vm.pinLockedText((fifth as PinResult.Locked).remainingMs))
        assertTrue(vm.pinLockedText(fifth.remainingMs).contains("Muitas tentativas"))
        // Perfil sem PIN continua liberado; PIN de conta não é usado como senha de conta.
        assertTrue(vm.verifyProfilePin("NaoExiste", null) == PinResult.Ok)
    }
}
