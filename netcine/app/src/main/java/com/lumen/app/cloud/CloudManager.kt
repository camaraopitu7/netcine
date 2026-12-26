package com.lumen.app.cloud

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lumen.app.ProfileIdentity
import com.lumen.app.ProfilePrefs
import com.lumen.app.UserData
import com.lumen.app.UserStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Orquestra conta (Firebase Auth), dispositivos e sincronização contínua/incremental dos
 * perfis vinculados. Não conhece a UI nem o `AppViewModel`: comunica-se por callbacks,
 * sempre chamados na thread principal (o escopo recebido é o `viewModelScope`).
 *
 * Regras de ouro:
 * - PIN/hash/salt/avatar/foto, buscas e mídia nunca saem do aparelho (ver [CloudCodec]);
 * - sessão deslogada NÃO apaga dados locais nem vínculos;
 * - exclusão de conta reautentica → apaga dados remotos → apaga usuário Auth; falha no meio
 *   mantém a sessão para repetir;
 * - sync roda no máximo uma vez a cada [DEBOUNCE_MS] por perfil (nunca a cada segundo) e
 *   tenta de novo com backoff em falhas de rede;
 * - perfil remoto apagado apenas desvincula; perfil local apagado vira tombstone remoto.
 */
class CloudManager(
    context: Context,
    private val users: UserStore,
    private val scope: CoroutineScope,
    private val currentProfileId: () -> String? = { null },
    private val cloudProvider: (Context) -> FirebaseCloud? = { FirebaseBootstrap.cloud(it) },
    private val onProfileApplied: (profileId: String) -> Unit = {},
    private val onProfileDetached: (profileId: String) -> Unit = {},
    private val onProfileImported: (profileId: String) -> Unit = {},
    private val onProfilesChanged: () -> Unit = {},
    private val onNotice: (String) -> Unit = {},
) {
    private val appContext: Context = context.applicationContext ?: context
    private val storage = AndroidCloudStorage(appContext)
    private val service = CloudProfileSyncService(users, storage)
    private val cloud: FirebaseCloud? = runCatching { cloudProvider(appContext) }.getOrNull()
    private val mutex = Mutex()
    /** ID aleatório desta instalação (doc devices/{deviceId}); preenchido fora da thread principal. */
    var localDeviceId by mutableStateOf(""); private set
    /** Cache em memória dos perfis vinculados à conta atual (evita disco na thread principal). */
    private var linkedCache: Set<String> = emptySet()

    // ---------------------------------------------------------------- estado observável (Compose)

    var available by mutableStateOf(false); private set
    var session by mutableStateOf<CloudSession?>(null); private set
    var syncing by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var lastSyncAt by mutableLongStateOf(0L); private set
    var statusMessage by mutableStateOf<String?>(null); private set
    var errorMessage by mutableStateOf<String?>(null); private set
    var remoteProfiles by mutableStateOf<List<CloudRecord>>(emptyList()); private set
    var devices by mutableStateOf<List<CloudDevice>>(emptyList()); private set
    var pendingCount by mutableIntStateOf(0); private set
    var conflictCount by mutableIntStateOf(0); private set

    // ---------------------------------------------------------------- trabalho em segundo plano

    private val debounceLock = Any()
    private val debounceJobs = HashMap<String, Job>()
    private var foregroundJob: Job? = null
    private var retryJob: Job? = null
    private var retryAttempt = 0
    private var removeSessionListener: (() -> Unit)? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    init {
        val c = cloud
        available = c != null && runCatching { c.auth.available }.getOrDefault(false)
        // ensureDeviceId lê o disco em Dispatchers.IO e atribui o estado de volta na main.
        scope.launch { ensureDeviceId() }
        if (c != null) {
            val initial = runCatching { c.auth.currentSession() }.getOrNull()
            if (initial != null) {
                session = initial
                scope.launch { onAccountActive(initial) }
            }
            removeSessionListener = runCatching {
                c.auth.addSessionListener { newSession ->
                    scope.launch { applySession(newSession) }
                }
            }.getOrNull()
            registerNetworkCallback()
        }
    }

    private suspend fun ensureDeviceId(): String {
        localDeviceId.takeIf { it.isNotBlank() }?.let { return it }
        val id = withContext(Dispatchers.IO) {
            runCatching { storage.deviceId() }.getOrDefault("")
        }
        if (id.isNotBlank()) localDeviceId = id
        return id
    }

    private suspend fun refreshCounts(uid: String?) {
        val counts = withContext(Dispatchers.IO) {
            val conflicts = runCatching { storage.conflictCount() }.getOrDefault(0)
            val pending = if (uid.isNullOrBlank()) 0
            else runCatching { storage.pendingDeletions(uid).size }.getOrDefault(0)
            conflicts to pending
        }
        conflictCount = counts.first
        pendingCount = counts.second
    }

    // ---------------------------------------------------------------- sessão e vínculos

    private suspend fun applySession(newSession: CloudSession?) {
        val old = session
        if (newSession == null) {
            session = null
            linkedCache = emptySet()
            if (old != null) {
                cancelAllSyncJobs()
                remoteProfiles = emptyList()
                devices = emptyList()
                refreshCounts(null)
                if (errorMessage == null && statusMessage == null) {
                    statusMessage = "Você saiu da conta. Seus dados continuam neste aparelho."
                }
            }
            return
        }
        // Mesma conta: só atualiza os dados da sessão, sem disparar outro ciclo de sync.
        if (old != null && old.uid == newSession.uid) {
            session = newSession
            return
        }
        session = newSession
        errorMessage = null
        statusMessage = null
        remoteProfiles = emptyList()
        devices = emptyList()
        linkedCache = emptySet()
        retryAttempt = 0
        cancelAllSyncJobs()
        onAccountActive(newSession)
    }

    private suspend fun onAccountActive(s: CloudSession) {
        val c = cloud ?: return
        val activeId = runCatching { currentProfileId() }.getOrNull()?.takeIf { ProfileIdentity.isValidId(it) }
        try {
            withContext(Dispatchers.IO) { ensureInitialLinks(s.uid, activeId) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        }
        if (session?.uid != s.uid) return
        linkedCache = withContext(Dispatchers.IO) {
            runCatching { storage.linkedProfiles(s.uid) }.getOrDefault(emptySet())
        }
        refreshCounts(s.uid)
        scope.launch { tryRefreshRemote(c, s.uid) }
        scope.launch { tryRefreshDevices(c, s.uid) }
        requestSyncAll(0L)
    }

    /**
     * Primeiro login sem nenhuma conta jamais vinculada neste aparelho: vincula somente o
     * perfil ATIVO (já desbloqueado). Os demais perfis locais — em especial os protegidos
     * por PIN — nunca são enviados automaticamente: cada um precisa ser desbloqueado e
     * vinculado explicitamente pela ação "Vincular este perfil à conta".
     */
    private fun ensureInitialLinks(uid: String, activeProfileId: String?) {
        val firstEver = !storage.everLinked() && storage.knownAccounts().none { it != uid }
        storage.markAccountSeen(uid)
        if (!firstEver) return
        val target = activeProfileId ?: return
        if (target !in users.knownIds()) return
        if (storage.linkedAccountsForProfile(target).isEmpty()) storage.linkProfile(uid, target)
    }

    /**
     * Vincula o perfil ativo (já desbloqueado) à conta conectada. Recusa perfis de outra
     * conta (isolamento). O sync incremental sobe os dados locais no próximo ciclo.
     */
    fun linkCurrentProfile(profileId: String) {
        if (cloud == null || session == null) { errorMessage = "Entre na sua conta primeiro."; return }
        if (!ProfileIdentity.isValidId(profileId)) { errorMessage = "Perfil inválido."; return }
        val active = runCatching { currentProfileId() }.getOrNull()
        if (active == null || active != profileId) {
            errorMessage = "Abra e desbloqueie este perfil para vinculá-lo à conta."
            return
        }
        if (busy) return
        errorMessage = null
        scope.launch {
            busy = true
            try {
                val uid = session?.uid ?: return@launch
                val exists = withContext(Dispatchers.IO) { users.nameFor(profileId) != null }
                if (!exists) {
                    errorMessage = "Perfil não encontrado neste aparelho."
                    return@launch
                }
                val linked = withContext(Dispatchers.IO) { storage.linkProfile(uid, profileId) }
                if (!linked) {
                    errorMessage = "Este perfil já está vinculado a outra conta neste aparelho."
                    return@launch
                }
                if (session?.uid != uid) return@launch
                linkedCache = linkedCache + profileId
                statusMessage = "Perfil vinculado à conta. Sincronizando..."
                refreshCounts(uid)
                onProfilesChanged()
                requestSyncAll(0L)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível vincular este perfil agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    fun isRemoteProfileLinked(profileId: String): Boolean {
        val uid = session?.uid ?: return false
        return profileId in linkedCache
    }

    // ---------------------------------------------------------------- conta (auth)

    fun signIn(email: String, password: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (busy) return
        val mail = email.trim()
        if (!validEmail(mail)) { errorMessage = "Digite um e-mail válido."; return }
        if (password.isEmpty()) { errorMessage = "Digite sua senha."; return }
        errorMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.auth.signIn(mail, password) }
                val current = withContext(Dispatchers.IO) { runCatching { c.auth.currentSession() }.getOrNull() }
                if (current != null) applySession(current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível entrar agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    fun register(email: String, password: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (busy) return
        val mail = email.trim()
        if (!validEmail(mail)) { errorMessage = "Digite um e-mail válido."; return }
        if (password.length < 6) { errorMessage = "A senha precisa ter pelo menos 6 caracteres."; return }
        errorMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    c.auth.register(mail, password)
                    val justIn = runCatching { c.auth.currentSession() }.getOrNull()
                    if (justIn != null && !justIn.emailVerified) {
                        runCatching { c.auth.sendVerificationEmail() }
                    }
                }
                val current = withContext(Dispatchers.IO) { runCatching { c.auth.currentSession() }.getOrNull() }
                if (current != null) {
                    applySession(current)
                    if (!current.emailVerified) {
                        statusMessage = "Conta criada. Enviamos um e-mail de verificação para $mail."
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível criar a conta agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    fun signOutAccount() {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (busy) return
        errorMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.auth.signOut() }
                applySession(null)
                if (session == null) {
                    statusMessage = "Você saiu da conta. Seus dados continuam guardados neste aparelho."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível sair da conta agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    fun sendPasswordReset(email: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (busy) return
        val mail = email.trim()
        if (!validEmail(mail)) { errorMessage = "Digite um e-mail válido."; return }
        errorMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.auth.sendPasswordReset(mail) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Anti-enumeração: resposta idêntica exista ou não a conta.
            } finally {
                statusMessage = GENERIC_RESET_MESSAGE
                busy = false
            }
        }
    }

    fun resendVerification() {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (session == null) { errorMessage = "Entre na sua conta primeiro."; return }
        if (busy) return
        errorMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.auth.sendVerificationEmail() }
                statusMessage = "E-mail de verificação reenviado. Confira também a caixa de spam."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível reenviar o e-mail agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    fun refreshSession() {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val current = session ?: run { errorMessage = "Entre na sua conta primeiro."; return }
        if (busy) return
        errorMessage = null
        scope.launch {
            busy = true
            try {
                val s = withContext(Dispatchers.IO) { c.auth.reloadSession() }
                val next = s ?: current
                session = next
                if (next.emailVerified) {
                    statusMessage = "E-mail verificado."
                    requestSyncAll(0L)
                } else {
                    statusMessage = "Ainda não verificamos seu e-mail. Abra o link enviado e toque de novo aqui."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível verificar seu e-mail agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    fun deleteAccount(password: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { errorMessage = "Entre na sua conta primeiro."; return }
        val mail = s.email
        if (mail.isNullOrBlank()) {
            errorMessage = "Esta conta não tem e-mail para confirmar a exclusão."
            return
        }
        if (password.isEmpty()) {
            errorMessage = "Digite sua senha para confirmar a exclusão."
            return
        }
        if (busy) return
        errorMessage = null
        scope.launch {
            busy = true
            var authDeleteStarted = false
            try {
                withContext(Dispatchers.IO) {
                    c.auth.reauthenticate(mail, password)
                    c.gateway.deleteAccountData(s.uid)
                    authDeleteStarted = true
                    c.auth.deleteAuthUser()
                }
                finishAccountDeleted(s.uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val still = if (authDeleteStarted) {
                    withContext(Dispatchers.IO) { runCatching { c.auth.currentSession() }.getOrNull() }
                } else {
                    s
                }
                if (authDeleteStarted && still == null) {
                    finishAccountDeleted(s.uid)
                } else {
                    // Falha parcial (ou senha errada): mantém a sessão para repetir.
                    if (still != null) session = still
                    errorMessage = friendly(
                        e,
                        "Não foi possível excluir a conta agora. Sua sessão foi mantida para você tentar de novo.",
                    )
                }
            } finally {
                busy = false
            }
        }
    }

    private suspend fun finishAccountDeleted(uid: String) {
        withContext(Dispatchers.IO) { storage.purgeAccount(uid) }
        cancelAllSyncJobs()
        session = null
        remoteProfiles = emptyList()
        devices = emptyList()
        refreshCounts(null)
        errorMessage = null
        statusMessage = "Conta excluída. Seus dados neste aparelho continuam guardados, sem vínculo com a nuvem."
        onProfilesChanged()
    }

    // ---------------------------------------------------------------- dispositivos

    fun refreshDevices() {
        val c = cloud ?: return
        val s = session ?: return
        scope.launch {
            try {
                refreshDevicesInternal(c, s.uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (session?.uid == s.uid) {
                    errorMessage = friendly(e, "Não foi possível carregar os dispositivos agora.")
                }
            }
        }
    }

    fun revokeDevice(deviceId: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { errorMessage = "Entre na sua conta primeiro."; return }
        if (deviceId.isBlank() || busy) return
        errorMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.gateway.revokeDevice(s.uid, deviceId) }
                if (deviceId == ensureDeviceId()) {
                    // Revogou o próprio aparelho: sai da conta com aviso. Publica o estado
                    // de revogação antes do signOut para o listener de sessão não competir.
                    signedOutByRevocation()
                    withContext(Dispatchers.IO) { runCatching { c.auth.signOut() } }
                } else {
                    statusMessage = "Dispositivo desconectado da conta."
                    tryRefreshDevices(c, s.uid)
                    refreshCounts(s.uid)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível revogar o dispositivo agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    fun removeDevice(deviceId: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { errorMessage = "Entre na sua conta primeiro."; return }
        if (deviceId.isBlank() || busy) return
        errorMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.gateway.removeDevice(s.uid, deviceId) }
                statusMessage = "Dispositivo removido."
                tryRefreshDevices(c, s.uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível remover o dispositivo agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    private suspend fun tryRefreshDevices(c: FirebaseCloud, uid: String) {
        try {
            refreshDevicesInternal(c, uid)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        }
    }

    private suspend fun refreshDevicesInternal(c: FirebaseCloud, uid: String) {
        val list = withContext(Dispatchers.IO) { c.gateway.listDevices(uid) }
        if (session?.uid != uid) return
        devices = list.sortedBy { it.createdAt }
    }

    // ---------------------------------------------------------------- perfis remotos e exportação

    fun refreshRemoteProfiles() {
        val c = cloud ?: return
        val s = session ?: return
        scope.launch {
            try {
                refreshRemoteProfilesInternal(c, s.uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (session?.uid == s.uid) {
                    errorMessage = friendly(e, "Não foi possível carregar os perfis da nuvem agora.")
                }
            }
        }
    }

    private suspend fun tryRefreshRemote(c: FirebaseCloud, uid: String) {
        try {
            refreshRemoteProfilesInternal(c, uid)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        }
    }

    private suspend fun refreshRemoteProfilesInternal(c: FirebaseCloud, uid: String) {
        val list = withContext(Dispatchers.IO) { c.gateway.listProfiles(uid) }
        if (session?.uid != uid) return
        remoteProfiles = list.filter { !it.deleted && it.payload is CloudPayload.ProfileName }
    }

    /**
     * Importa (ou atualiza) um perfil remoto mantendo o UUID. Cria um registro local vazio
     * com o UUID remoto e roda o motor de sync; se o sync falhar, desfaz o registro criado.
     * Recusa UUID já vinculado a outra conta neste aparelho.
     */
    fun importProfile(remoteId: String, activeProfileId: String? = runCatching { currentProfileId() }.getOrNull()) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { errorMessage = "Entre na sua conta para importar perfis."; return }
        if (!ProfileIdentity.isValidId(remoteId)) { errorMessage = "Perfil remoto inválido."; return }
        if (busy) return
        scope.launch {
            busy = true
            errorMessage = null
            val uid = s.uid
            var createdName: String? = null
            try {
                val owners = withContext(Dispatchers.IO) { storage.linkedAccountsForProfile(remoteId) }
                if (owners.any { it != uid }) {
                    errorMessage = "Este perfil já está vinculado a outra conta neste aparelho."
                    return@launch
                }
                mutex.withLock {
                    if (session?.uid != uid) return@withLock
                    var localName = withContext(Dispatchers.IO) { users.nameFor(remoteId) }
                    var createdNow = false
                    // Um perfil local existente protegido por PIN só pode receber dados da
                    // nuvem quando ELE é o perfil ativo (desbloqueado) — nunca por outro perfil.
                    if (localName != null && ProfilePrefs.hasPin(localName) &&
                        (!ProfileIdentity.isValidId(activeProfileId) || activeProfileId != remoteId)
                    ) {
                        errorMessage = "Desbloqueie esse perfil para importar os dados da nuvem nele."
                        return@withLock
                    }
                    if (localName == null) {
                        val rec = withContext(Dispatchers.IO) {
                            val list = runCatching { c.gateway.listProfiles(uid) }.getOrNull()
                            list?.firstOrNull { it.ref.key == remoteId && !it.deleted }
                                ?: c.gateway.pullProfile(uid, remoteId).profile?.takeIf { !it.deleted }
                        }
                        if (rec == null) {
                            errorMessage = "Não encontrei esse perfil na nuvem."
                            return@withLock
                        }
                        val remoteName = (rec.payload as? CloudPayload.ProfileName)?.name
                            ?.let { ProfileIdentity.normalizeName(it) }.orEmpty()
                        if (ProfileIdentity.nameError(remoteName) != null) {
                            errorMessage = "O nome desse perfil na nuvem não é válido neste aparelho."
                            return@withLock
                        }
                        if (withContext(Dispatchers.IO) { users.knownIds().size } >= UserStore.MAX_PROFILES) {
                            errorMessage = "Você já tem 5 perfis neste aparelho. Exclua um perfil antes de importar."
                            return@withLock
                        }
                        val clash = withContext(Dispatchers.IO) {
                            val target = ProfileIdentity.nameKey(remoteName)
                            users.knownUsers().any { ProfileIdentity.nameKey(it) == target }
                        }
                        if (clash) {
                            errorMessage = "Já existe neste aparelho um perfil chamado “$remoteName”. Renomeie-o antes de importar."
                            return@withLock
                        }
                        val ok = withContext(Dispatchers.IO) {
                            users.importProfile(remoteId, remoteName, UserData(name = remoteName, profileId = remoteId))
                        }
                        if (!ok) {
                            errorMessage = "Não foi possível criar o perfil neste aparelho."
                            return@withLock
                        }
                        localName = remoteName
                        createdName = remoteName
                        createdNow = true
                    }
                    val res = try {
                        service.syncProfile(c.gateway, uid, remoteId, "device")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (createdNow) rollbackImport(uid, remoteId, createdName)
                        createdName = null
                        errorMessage = friendly(e, "Não foi possível importar o perfil agora. Tente novamente.")
                        return@withLock
                    }
                    if (res == null || res.outcome.detached) {
                        if (createdNow) rollbackImport(uid, remoteId, createdName)
                        createdName = null
                        errorMessage = if (res?.outcome?.detached == true) {
                            "Esse perfil foi removido da nuvem."
                        } else {
                            "Não foi possível importar o perfil agora."
                        }
                        return@withLock
                    }
                    val linked = withContext(Dispatchers.IO) { storage.linkProfile(uid, remoteId) }
                    if (!linked) {
                        if (createdNow) rollbackImport(uid, remoteId, createdName)
                        createdName = null
                        errorMessage = "Este perfil já está vinculado a outra conta neste aparelho."
                        return@withLock
                    }
                    createdName = null
                    linkedCache = linkedCache + remoteId
                    val tally = SyncTally()
                    handleResult(uid, res, tally)
                    lastSyncAt = maxOf(lastSyncAt, System.currentTimeMillis())
                    retryAttempt = 0
                    errorMessage = null
                    refreshCounts(uid)
                    if (createdNow) {
                        onProfileImported(remoteId)
                        onNotice("Perfil importado da nuvem.")
                    } else if (res.applied) {
                        onNotice("Perfil atualizado pela nuvem.")
                    }
                    onProfilesChanged()
                    statusMessage = if (tally.pushed == 0 && tally.pulled == 0) {
                        "Tudo sincronizado."
                    } else {
                        "Sincronizado: ${tally.pushed} enviado(s), ${tally.pulled} recebido(s)."
                    }
                }
                tryRefreshRemote(c, uid)
                tryRefreshDevices(c, uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val pendingName = createdName
                if (pendingName != null) {
                    val stillLinked = withContext(Dispatchers.IO) {
                        runCatching { remoteId in storage.linkedProfiles(uid) }.getOrDefault(false)
                    }
                    if (!stillLinked) rollbackImport(uid, remoteId, pendingName)
                }
                errorMessage = friendly(e, "Não foi possível importar o perfil agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    private suspend fun rollbackImport(uid: String, profileId: String, name: String?) {
        withContext(Dispatchers.IO) {
            storage.unlinkProfile(uid, profileId)
            storage.remove(uid, profileId)
            storage.removePendingDeletion(uid, profileId)
            storage.removeBackup(profileId)
            if (name != null) {
                val id = runCatching { users.idFor(name) }.getOrNull()
                if (id == profileId) {
                    runCatching { ProfilePrefs.clear(name) }
                    runCatching { users.delete(name) }
                }
            }
        }
        linkedCache = linkedCache - profileId
    }

    /**
     * Exporta em JSON o perfil ATIVO ((ou o [profileId] informado) vinculado à conta atual,
     * os perfis remotos e os conflitos arquivados. Nunca inclui PIN/hash/salt, avatar/foto,
     * buscas, mídia ou dados de outros perfis locais (que podem ter PIN).
     */
    fun exportJson(profileId: String? = null): String {
        val s = session
        val active = (profileId ?: runCatching { currentProfileId() }.getOrNull())
            ?.takeIf { ProfileIdentity.isValidId(it) }
        val root = JSONObject()
        root.put("schemaVersion", CloudSchema.VERSION)
        root.put("exportedAt", System.currentTimeMillis())
        if (s != null) {
            root.put("account", JSONObject().put("uid", s.uid).put("email", s.email ?: ""))
        }
        val localArr = JSONArray()
        val uids: List<String> = if (s != null) listOf(s.uid) else storage.knownAccounts().toList()
        val seen = LinkedHashSet<String>()
        if (active != null) {
            for (uid in uids) {
                for (pid in storage.linkedProfiles(uid)) {
                    if (pid != active || !seen.add(pid)) continue
                    val name = users.nameFor(pid) ?: continue
                    val data = users.loadById(pid) ?: continue
                    val o = JSONObject()
                    o.put("profileId", pid)
                    o.put("name", name)
                    o.put("userData", AndroidCloudStorage.userDataForExport(data).toJson())
                    val prefs = JSONObject()
                    for ((k, v) in ProfilePrefs.syncablePrefs(pid)) {
                        if (k in CloudSchema.PREFERENCE_KEYS) prefs.put(k, v)
                    }
                    o.put("prefs", prefs)
                    localArr.put(o)
                }
            }
        }
        root.put("localProfiles", localArr)
        val remoteArr = JSONArray()
        for (rec in remoteProfiles) {
            val o = JSONObject()
            o.put("kind", rec.ref.kind.name)
            o.put("key", rec.ref.key)
            o.put("updatedAt", rec.updatedAt)
            o.put("deleted", rec.deleted)
            val p = rec.payload
            o.put("payload", if (rec.deleted || p == null) JSONObject.NULL else AndroidCloudStorage.payloadJson(p))
            remoteArr.put(o)
        }
        root.put("remoteProfiles", remoteArr)
        root.put("conflicts", storage.conflictsJson())
        return root.toString(2)
    }

    // ---------------------------------------------------------------- sincronização

    /** Chamado pela UI (botão "Sincronizar agora"): força lista remota e todos os perfis. */
    fun syncNow() {
        if (cloud == null) { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (session == null) { errorMessage = "Entre na sua conta para sincronizar."; return }
        retryAttempt = 0
        retryJob?.cancel()
        retryJob = null
        scope.launch { performSync(manual = true, refreshRemote = true) }
    }

    /** Chamado ao voltar para o app (MainActivity onStart/onResume). */
    fun onForeground() {
        if (cloud == null || session == null) return
        retryAttempt = 0
        retryJob?.cancel()
        retryJob = null
        requestSyncAll(350L)
    }

    /**
     * Alteração local (UserData ou prefs allowlist) de um perfil. Só agenda sync se o perfil
     * estiver vinculado à conta atual; debounce de [DEBOUNCE_MS] por perfil.
     */
    fun onLocalDataChanged(profileId: String) {
        if (profileId.isBlank()) return
        if (cloud == null) return
        val uid = session?.uid ?: return
        if (profileId !in linkedCache) return
        synchronized(debounceLock) {
            debounceJobs.remove(profileId)?.cancel()
            debounceJobs[profileId] = scope.launch {
                delay(DEBOUNCE_MS)
                syncSingleProfile(uid, profileId)
            }
        }
    }

    /**
     * Perfil local excluído: tira o vínculo e enfileira a exclusão remota (tombstone do
     * perfil inteiro) na próxima sincronização de cada conta vinculada.
     */
    fun onLocalProfileDeleted(profileId: String) {
        if (profileId.isBlank()) return
        synchronized(debounceLock) {
            debounceJobs.remove(profileId)?.cancel()
        }
        linkedCache = linkedCache - profileId
        if (cloud == null) return
        // Persistência da fila de tombstones em Dispatchers.IO (nunca commit de disco na
        // thread principal) e antes de agendar o sync seguinte.
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { storage.onLocalProfileDeleted(profileId) } }
            refreshCounts(session?.uid)
            if (session != null) requestSyncAll(150L)
        }
    }

    private fun requestSyncAll(delayMs: Long = 0L) {
        if (cloud == null || session == null) return
        foregroundJob?.cancel()
        foregroundJob = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (session != null) performSync(manual = false, refreshRemote = false)
        }
    }

    /** Falhas transitórias (rede/serviço) merecem retentativa com backoff; erros de dados/permissão não. */
    private fun isTransientSyncError(e: Throwable): Boolean {
        val code = (e as? CloudException)?.code ?: return false
        return code in TRANSIENT_SYNC_ERRORS
    }

    private suspend fun scheduleRetry() {
        val currentJob = currentCoroutineContext()[Job]
        // Se fomos chamados de dentro do próprio retryJob, não cancelamos a nós mesmos.
        if (retryJob !== currentJob) retryJob?.cancel()
        val idx = retryAttempt.coerceIn(0, RETRY_DELAYS.size - 1)
        val wait = RETRY_DELAYS[idx]
        if (retryAttempt < RETRY_DELAYS.size - 1) retryAttempt++
        retryJob = scope.launch {
            delay(wait)
            if (session != null) performSync(manual = false, refreshRemote = false)
        }
    }

    private class SyncTally {
        var pushed: Int = 0
        var pulled: Int = 0
        var applied: Boolean = false
    }

    private suspend fun handleResult(uid: String, res: AppliedSyncResult, tally: SyncTally) {
        if (res.outcome.detached) {
            withContext(Dispatchers.IO) {
                storage.unlinkProfile(uid, res.profileId)
                storage.remove(uid, res.profileId)
                storage.removePendingDeletion(uid, res.profileId)
            }
            linkedCache = linkedCache - res.profileId
            tally.applied = true
            onProfileDetached(res.profileId)
            onNotice("Um perfil foi removido da nuvem e ficou guardado apenas neste aparelho.")
            return
        }
        tally.pushed += res.outcome.pushed
        tally.pulled += res.outcome.pulled
        if (res.applied) {
            tally.applied = true
            onProfileApplied(res.profileId)
        }
        res.warning?.let { onNotice(it) }
    }

    private suspend fun syncSingleProfile(uid: String, profileId: String) {
        val c = cloud ?: return
        if (session?.uid != uid) return
        mutex.withLock {
            if (session?.uid != uid) return
            val linked = withContext(Dispatchers.IO) { profileId in storage.linkedProfiles(uid) }
            if (!linked) return
            if (withContext(Dispatchers.IO) { users.nameFor(profileId) } == null) return
            // Revogação deste aparelho também é aplicada no sync incremental (debounce).
            if (!syncDevicesAndCheckRevoked(c, uid)) return
            if (session?.uid != uid) return
            syncing = true
            try {
                val res = service.syncProfile(c.gateway, uid, profileId, "device") ?: return
                val tally = SyncTally()
                handleResult(uid, res, tally)
                if (tally.applied) onProfilesChanged()
                lastSyncAt = maxOf(lastSyncAt, System.currentTimeMillis())
                refreshCounts(uid)
                errorMessage = null
                retryAttempt = 0
                val currentJob = currentCoroutineContext()[Job]
                if (retryJob !== currentJob) retryJob?.cancel()
                retryJob = null
                statusMessage = if (tally.pushed == 0 && tally.pulled == 0) {
                    "Tudo sincronizado."
                } else {
                    "Sincronizado: ${tally.pushed} enviado(s), ${tally.pulled} recebido(s)."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (session?.uid == uid) {
                    val msg = (e as? CloudException)?.userMessage
                    if (msg != null) errorMessage = msg
                    statusMessage = OFFLINE_MESSAGE
                    refreshCounts(uid)
                    if (isTransientSyncError(e)) {
                        scheduleRetry()
                    } else {
                        retryJob?.cancel()
                        retryJob = null
                    }
                }
            } finally {
                syncing = false
            }
        }
    }

    private suspend fun performSync(manual: Boolean, refreshRemote: Boolean) {
        val c = cloud ?: return
        val s = session ?: return
        val uid = s.uid
        mutex.withLock {
            if (session?.uid != uid) return
            syncing = true
            if (manual) errorMessage = null
            try {
                if (!syncDevicesAndCheckRevoked(c, uid)) return
                val tally = SyncTally()
                // 1) Exclusões pendentes primeiro (tombstone remoto do perfil inteiro).
                val pending = withContext(Dispatchers.IO) { storage.pendingDeletions(uid) }
                for (pid in pending) {
                    if (session?.uid != uid) return
                    processPendingDeletion(c, uid, pid)
                }
                // 2) Perfis vinculados à conta.
                val linked = withContext(Dispatchers.IO) { storage.linkedProfiles(uid) }
                for (pid in linked) {
                    if (session?.uid != uid) return
                    if (withContext(Dispatchers.IO) { users.nameFor(pid) } == null) {
                        // Perfil local já não existe: enfileira o tombstone para o próximo ciclo.
                        withContext(Dispatchers.IO) {
                            storage.unlinkProfile(uid, pid)
                            storage.addPendingDeletion(uid, pid)
                        }
                        continue
                    }
                    val res = service.syncProfile(c.gateway, uid, pid, "device")
                    if (res == null) {
                        withContext(Dispatchers.IO) {
                            storage.unlinkProfile(uid, pid)
                            storage.addPendingDeletion(uid, pid)
                        }
                        continue
                    }
                    handleResult(uid, res, tally)
                }
                // Exclusões enfileiradas durante o ciclo (perfis locais ausentes).
                val pendingAfter = withContext(Dispatchers.IO) { storage.pendingDeletions(uid) }
                for (pid in pendingAfter - pending) {
                    if (session?.uid != uid) return
                    processPendingDeletion(c, uid, pid)
                }
                if (tally.applied) onProfilesChanged()
                lastSyncAt = maxOf(lastSyncAt, System.currentTimeMillis())
                refreshCounts(uid)
                if (refreshRemote) tryRefreshRemote(c, uid)
                errorMessage = null
                retryAttempt = 0
                val currentJob = currentCoroutineContext()[Job]
                if (retryJob !== currentJob) retryJob?.cancel()
                retryJob = null
                statusMessage = if (tally.pushed == 0 && tally.pulled == 0) {
                    "Tudo sincronizado."
                } else {
                    "Sincronizado: ${tally.pushed} enviado(s), ${tally.pulled} recebido(s)."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (session?.uid == uid) {
                    val msg = (e as? CloudException)?.userMessage
                    if (msg != null) errorMessage = msg
                    statusMessage = OFFLINE_MESSAGE
                    refreshCounts(uid)
                    if (isTransientSyncError(e)) {
                        scheduleRetry()
                    } else {
                        retryJob?.cancel()
                        retryJob = null
                    }
                }
            } finally {
                syncing = false
            }
        }
    }

    private suspend fun processPendingDeletion(c: FirebaseCloud, uid: String, profileId: String) {
        val removed = service.deleteRemoteProfile(c.gateway, uid, profileId, "device")
        withContext(Dispatchers.IO) {
            storage.removePendingDeletion(uid, profileId)
            storage.unlinkProfile(uid, profileId)
            if (!removed) storage.remove(uid, profileId)
        }
        linkedCache = linkedCache - profileId
    }

    /**
     * Atualiza a lista de dispositivos, verifica se ESTE aparelho foi revogado (se sim,
     * desloga com aviso) e registra/atualiza o dispositivo atual (no máximo a cada 24 h).
     * Retorna false quando a sessão foi encerrada por revogação.
     */
    private suspend fun syncDevicesAndCheckRevoked(c: FirebaseCloud, uid: String): Boolean {
        val devs = withContext(Dispatchers.IO) { c.gateway.listDevices(uid) }
        if (session?.uid != uid) return false
        devices = devs.sortedBy { it.createdAt }
        val myId = ensureDeviceId()
        if (myId.isNotBlank() && devs.any { it.deviceId == myId && it.revoked }) {
            // Publica sessão/aviso antes de chamar signOut(): o listener de sessão do
            // CloudManager reage à queda da sessão cancelando jobs em segundo plano, o
            // que cancelaria este próprio job de debounce antes de propagar REVOKED_MESSAGE.
            signedOutByRevocation()
            withContext(Dispatchers.IO) { runCatching { c.auth.signOut() } }
            return false
        }
        if (myId.isBlank()) return true
        val label = withContext(Dispatchers.IO) { storage.deviceLabel() }
        val platform = withContext(Dispatchers.IO) { storage.platform() }
        val existing = devs.firstOrNull { it.deviceId == myId }
        val now = System.currentTimeMillis()
        val stale = existing == null || existing.label != label || existing.platform != platform ||
            now - existing.updatedAt > DEVICE_REFRESH_MS
        if (stale) {
            val d = CloudDevice(
                deviceId = myId,
                label = label,
                platform = platform,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
                revoked = false,
            )
            withContext(Dispatchers.IO) { c.gateway.upsertDevice(uid, d) }
            if (session?.uid == uid) {
                devices = (devs.filterNot { it.deviceId == myId } + d).sortedBy { it.createdAt }
            }
        }
        return true
    }

    private suspend fun signedOutByRevocation() {
        // Pode ser chamado de dentro do próprio job de debounce (sync incremental):
        // não podemos cancelar o job corrente antes de publicar estado/aviso, sob pena
        // de a CancellationException interromper refreshCounts e pular errorMessage.
        val currentJob = currentCoroutineContext()[Job]
        cancelAllSyncJobs(except = currentJob)
        session = null
        linkedCache = emptySet()
        remoteProfiles = emptyList()
        devices = emptyList()
        errorMessage = REVOKED_MESSAGE
        statusMessage = null
        refreshCounts(null)
        onNotice(REVOKED_MESSAGE)
    }

    private fun cancelBackgroundSync(except: Job? = null) {
        // Se fomos chamados de dentro do próprio retry/debounce, não cancelamos o job
        // corrente: ele precisa terminar de publicar o estado (ex.: revogação) sem
        // CancellationException no próximo ponto de suspensão.
        if (retryJob !== except) retryJob?.cancel()
        retryJob = null
        synchronized(debounceLock) {
            debounceJobs.values.forEach { if (it !== except) it.cancel() }
            debounceJobs.clear()
        }
    }

    private fun cancelAllSyncJobs(except: Job? = null) {
        cancelBackgroundSync(except = except)
        if (foregroundJob !== except) {
            foregroundJob?.cancel()
            foregroundJob = null
        }
    }

    /** Libera listener de sessão, callback de rede e jobs pendentes (chamar em onCleared). */
    fun release() {
        linkedCache = emptySet()
        try {
            removeSessionListener?.invoke()
        } catch (_: Throwable) {
        }
        removeSessionListener = null
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val cb = networkCallback
            if (cm != null && cb != null) cm.unregisterNetworkCallback(cb)
        } catch (_: Throwable) {
        }
        networkCallback = null
        cancelAllSyncJobs()
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                retryAttempt = 0
                scope.launch {
                    if (session != null) requestSyncAll(300L)
                }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onSuccess { networkCallback = cb }
    }

    fun clearError() {
        errorMessage = null
    }

    fun clearMessages() {
        errorMessage = null
        statusMessage = null
    }

    private fun validEmail(raw: String): Boolean {
        if (raw.length !in 3..254) return false
        if (raw.any { it.isWhitespace() }) return false
        val at = raw.indexOf('@')
        if (at <= 0 || at != raw.lastIndexOf('@')) return false
        val domain = raw.substring(at + 1)
        return domain.contains('.') && !domain.startsWith('.') && !domain.endsWith('.')
    }

    private fun friendly(e: Throwable, fallback: String): String =
        (e as? CloudException)?.userMessage?.takeIf { it.isNotBlank() } ?: fallback

    companion object {
        /** Debounce mínimo entre alterações locais e o sync do perfil (nunca por segundo). */
        const val DEBOUNCE_MS = 4_000L
        private const val DEVICE_REFRESH_MS = 24L * 60L * 60L * 1000L
        const val UNAVAILABLE_MESSAGE = "Conta na nuvem indisponível neste build."
        const val REVOKED_MESSAGE = "Este aparelho foi desconectado da conta. Entre novamente para continuar sincronizando."
        const val GENERIC_RESET_MESSAGE =
            "Se houver uma conta com esse e-mail, enviaremos as instruções para redefinir a senha."
        private const val OFFLINE_MESSAGE =
            "Sem conexão ou serviço indisponível. As alterações continuam salvas neste aparelho e serão sincronizadas depois."
        private val TRANSIENT_SYNC_ERRORS = setOf(
            "network",
            "unavailable",
            "too_many_requests",
            "firestore_error",
        )
        private val RETRY_DELAYS = longArrayOf(15_000L, 30_000L, 60_000L, 120_000L, 300_000L)
    }
}
