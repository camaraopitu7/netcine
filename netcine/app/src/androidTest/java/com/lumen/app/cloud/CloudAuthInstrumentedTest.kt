package com.lumen.app.cloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Conta Firebase Auth (e-mail/senha) contra o Auth Emulator: cadastro, login, logout,
 * verificação, redefinição de senha (sem enumeração), sessão persistida e listener.
 */
@RunWith(AndroidJUnit4::class)
class CloudAuthInstrumentedTest {

    private lateinit var app: FirebaseApp
    private lateinit var cloud: FirebaseCloud
    private lateinit var repo: CloudAuthRepository

    @Before
    fun setUp() {
        CloudEmu.resetLocalState()
        app = CloudEmu.newApp("auth")
        cloud = CloudEmu.cloudFor(app)
        repo = cloud.auth
    }

    @After
    fun tearDown() {
        // setUp pode falhar antes de inicializar app; não mascara o erro original.
        if (::app.isInitialized) CloudEmu.closeApp(app)
    }

    @Test
    fun registerSignInResetVerificationReloadAndSignOut() {
        val email = CloudEmu.uniqueEmail("auth")
        val pass = CloudEmu.defaultPassword()

        // Validação local: e-mail inválido nem chega ao Firebase.
        assertEquals("invalid_email", CloudEmu.expectCloudError { repo.register("sem-arroba", pass) }.code)
        assertEquals("invalid_email", CloudEmu.expectCloudError { repo.signIn(" ", pass) }.code)

        // Senha fraca é rejeitada pelo Auth Emulator e traduzida sem expor dados.
        val weak = CloudEmu.expectCloudError { repo.register(email, "123") }
        assertEquals("weak_password", weak.code)

        // Cadastro entra automaticamente e cria a sessão da conta.
        runBlocking { repo.register(email, pass) }
        val created = repo.currentSession()
        assertNotNull("cadastro deve iniciar sessão", created)
        created!!
        assertTrue(created.uid.isNotBlank())
        assertEquals(email, created.email)
        assertFalse("emulador não marca e-mail como verificado sozinho", created.emailVerified)

        // Mesmo e-mail em outro cadastro: erro específico e sem vazar a senha.
        runBlocking { repo.signOut() }
        assertNull(repo.currentSession())
        val dup = CloudEmu.expectCloudError { repo.register(email, pass) }
        assertEquals("email_in_use", dup.code)
        assertFalse(dup.userMessage.contains(pass))

        // Login com senha errada e com e-mail inexistente devolvem a MESMA mensagem
        // genérica (anti-enumeração).
        val wrongPass = CloudEmu.expectCloudError { repo.signIn(email, "OutraSenha123") }
        val unknownUser = CloudEmu.expectCloudError {
            repo.signIn(CloudEmu.uniqueEmail("fantasma"), pass)
        }
        assertEquals("invalid_credentials", wrongPass.code)
        assertEquals("invalid_credentials", unknownUser.code)
        assertEquals(wrongPass.userMessage, unknownUser.userMessage)
        assertFalse(wrongPass.userMessage.contains(email))
        assertFalse(wrongPass.userMessage.contains("OutraSenha123"))

        // Login correto restaura a mesma conta (mesmo UID).
        runBlocking { repo.signIn(email, pass) }
        val signedIn = repo.currentSession()
        assertNotNull(signedIn)
        assertEquals(created.uid, signedIn!!.uid)
        assertEquals(email, signedIn.email)

        // Redefinição de senha responde igual para conta existente e inexistente.
        runBlocking { repo.sendPasswordReset(email) }
        runBlocking { repo.sendPasswordReset(CloudEmu.uniqueEmail("nao-existe")) }

        // Reenvio de verificação e recarga da sessão funcionam no emulador.
        runBlocking { repo.sendVerificationEmail() }
        val reloaded = runBlocking { repo.reloadSession() }
        assertNotNull(reloaded)
        assertEquals(created.uid, reloaded!!.uid)

        // Sair encerra a sessão do Auth sem tocar em dados locais.
        runBlocking { repo.signOut() }
        assertNull(repo.currentSession())
        assertNull(runBlocking { repo.reloadSession() })
        assertEquals(
            "not_signed_in",
            CloudEmu.expectCloudError { repo.sendVerificationEmail() }.code,
        )
    }

    @Test
    fun sessionListenerFollowsSignInAndSignOutAndCanBeRemoved() {
        val events = CopyOnWriteArrayList<CloudSession?>()
        val remove = repo.addSessionListener { events += it }
        val email = CloudEmu.uniqueEmail("listener")
        val pass = CloudEmu.defaultPassword()

        runBlocking { repo.register(email, pass) }
        CloudEmu.awaitUntil("listener recebe sessão após cadastro") {
            events.any { it != null && it.email == email }
        }
        val uid = repo.currentSession()!!.uid

        runBlocking { repo.signOut() }
        CloudEmu.awaitUntil("listener recebe null após logout") {
            events.isNotEmpty() && events.lastOrNull() == null
        }

        // Remover o listener impede novos eventos.
        CloudEmu.onMain { remove() }
        val countWhenRemoved = events.size
        runBlocking { repo.signIn(email, pass) }
        assertEquals(uid, repo.currentSession()!!.uid)
        Thread.sleep(500)
        assertEquals("listener removido não deve receber novos eventos", countWhenRemoved, events.size)
    }
}
