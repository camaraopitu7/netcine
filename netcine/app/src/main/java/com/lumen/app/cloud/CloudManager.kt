package com.lumen.app.cloud

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lumen.app.BuildConfig
import com.lumen.app.PinResult
import com.lumen.app.ProfileIdentity
import com.lumen.app.ProfilePrefs
import com.lumen.app.UserData
import com.lumen.app.UserStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Orquestra conta (Supabase Auth), dispositivos e sincronização contínua/incremental dos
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
/** Motivo do último ciclo de sync malsucedido, exibido como estado explícito na UI. */
enum class CloudSyncFailure { OFFLINE, ERROR, SESSION_EXPIRED }

class CloudManager(
    context: Context,
    private val users: UserStore,
    private val scope: CoroutineScope,
    private val currentProfileId: () -> String? = { null },
    private val cloudProvider: (Context) -> CloudBackend? = { SupabaseBootstrap.cloud(it) },
    private val googleIdTokenProvider: GoogleIdTokenProvider = AndroidGoogleIdTokenProvider(),
    private val writeGate: CloudProfileWriteGate = CloudProfileWriteGate.DIRECT,
    private val onProfileApplied: (profileId: String) -> Unit = {},
    private val onProfileDetached: (profileId: String) -> Unit = {},
    private val onProfileImported: (profileId: String) -> Unit = {},
    private val onProfilesChanged: () -> Unit = {},
    private val onNotice: (String) -> Unit = {},
) {
    private val appContext: Context = context.applicationContext ?: context
    private val storage = AndroidCloudStorage(appContext)
    private val service = CloudProfileSyncService(users, storage, writeGate)
    private val migrationLocal = AndroidCloudMigrationPort(users, storage, service)
    private val cloud: CloudBackend? = runCatching { cloudProvider(appContext) }.getOrNull()
    private val mutex = Mutex()
    /** ID aleatório desta instalação (doc devices/{deviceId}); preenchido fora da thread principal. */
    var localDeviceId by mutableStateOf(""); private set
    /** Cache em memória dos perfis vinculados à conta atual (evita disco na thread principal). */
    @Volatile
    private var linkedCache: Set<String> = emptySet()
    /** Exclusão de conta em andamento: bloqueia sync/migração concorrentes. */
    @Volatile
    private var deleting: Boolean = false
    /** Perfis com item PENDING de migração (o worker de migração é o dono até concluir). */
    @Volatile
    private var pendingMigrationIds: Set<String> = emptySet()

    // ---------------------------------------------------------------- estado observável (Compose)

    var available by mutableStateOf(false); private set
    var session by mutableStateOf<CloudSession?>(null); private set
    /** E-mail aguardando confirmação depois de um cadastro sem sessão imediata. */
    var pendingVerificationEmail by mutableStateOf<String?>(null); private set
    var syncing by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var lastSyncAt by mutableLongStateOf(0L); private set
    var statusMessage by mutableStateOf<String?>(null); private set
    var errorMessage by mutableStateOf<String?>(null); private set
    /** Último erro de sincronização classificado (sem conexão, erro permanente ou sessão expirada). */
    var syncFailure by mutableStateOf<CloudSyncFailure?>(null); private set
    /** Há alteração local aguardando o debounce/retry do próximo ciclo de sync. */
    var pendingLocalChanges by mutableStateOf(false); private set
    private var localChangeSeq = 0L
    var remoteProfiles by mutableStateOf<List<CloudRecord>>(emptyList()); private set
    var devices by mutableStateOf<List<CloudDevice>>(emptyList()); private set
    var pendingCount by mutableIntStateOf(0); private set
    var conflictCount by mutableIntStateOf(0); private set
    /** Conflitos arquivados do perfil ativo na conta atual (nunca de outro perfil/conta). */
    var conflicts by mutableStateOf<List<CloudConflictView>>(emptyList()); private set
    var remoteProfilesLoading by mutableStateOf(false); private set
    var devicesLoading by mutableStateOf(false); private set

    // ---------------------------------------------------------------- restauração em aparelho sem perfis

    /** Consulta inicial dos perfis da conta para restaurar em um aparelho sem perfis locais. */
    var restoreLoading by mutableStateOf(false); private set
    /** UID cuja lista de perfis restauráveis já foi consultada com sucesso. */
    var restoreLoadedUid by mutableStateOf<String?>(null); private set
    /** Perfis da conta que ainda podem ser restaurados neste aparelho. */
    var restoreCandidates by mutableStateOf<List<CloudRestoreCandidate>>(emptyList()); private set
    /** Restauração em andamento (cria perfis locais e baixa os dados da nuvem). */
    var restoring by mutableStateOf(false); private set
    var restoreError by mutableStateOf<String?>(null); private set
    var restoreNotice by mutableStateOf<String?>(null); private set

    // ---------------------------------------------------------------- migração (estado observável)

    /** Execução (resume) da migração em andamento. */
    var migrating by mutableStateOf(false); private set
    /** Consulta/plano/confirmação de migração em andamento. */
    var migrationLoading by mutableStateOf(false); private set
    var migrationCandidates by mutableStateOf<List<CloudMigrationCandidate>>(emptyList()); private set
    var migrationState by mutableStateOf<CloudMigrationState?>(null); private set
    /** Perfis protegidos por PIN autorizados individualmente nesta sessão/UID (nunca persistido). */
    var migrationUnlockedIds by mutableStateOf<Set<String>>(emptySet()); private set
    var migrationError by mutableStateOf<String?>(null); private set
    var migrationNotice by mutableStateOf<String?>(null); private set
    /** "Agora não" na oferta: apenas em memória, reaberto por [openMigrationOffer]. */
    var migrationOfferDismissed by mutableStateOf(false); private set
    /** UID cuja oferta de migração já foi consultada (usado pelo gate pós-login). */
    var migrationOfferReadyUid by mutableStateOf<String?>(null); private set

    // ---------------------------------------------------------------- entrada (e-mail/senha/Google)

    /** Resultado da última consulta de e-mail (decide entre entrar com senha ou criar senha). */
    var accountCheck by mutableStateOf<CloudAccountCheck?>(null); private set
    /** Aviso global de link de e-mail inválido/expirado (mostrado em diálogo pelo app). */
    var authLinkNotice by mutableStateOf<String?>(null); private set
    /** Recuperação de senha em andamento: exige definir a nova senha antes de usar o app. */
    var passwordResetActive by mutableStateOf(false); private set
    var passwordResetEmail by mutableStateOf<String?>(null); private set
    /** Provedor Google disponível no projeto Supabase (lido de /auth/v1/settings). */
    var googleAvailable by mutableStateOf(false); private set
    /** Servidor exige confirmação de e-mail no cadastro (false quando `mailer_autoconfirm=true`). */
    var emailConfirmationRequired by mutableStateOf(false); private set
    private var googleCheckStarted = false

    // ---------------------------------------------------------------- trabalho em segundo plano

    private val debounceLock = Any()
    private val debounceJobs = HashMap<String, Job>()
    private var foregroundJob: Job? = null
    private var retryJob: Job? = null
    private var retryAttempt = 0
    private var migrationJob: Job? = null
    private var migrationLoadJob: Job? = null
    private var migrationRetryJob: Job? = null
    private var migrationRetryAttempt = 0
    private var restoreLoadJob: Job? = null
    private var restoreJob: Job? = null
    /** Confirmação de migração aberta (somente leitura fora do gerenciador; escrita interna). */
    var migrationConfirming = false
        private set
    private var removeSessionListener: (() -> Unit)? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    init {
        val c = cloud
        available = c != null && runCatching { c.auth.available }.getOrDefault(false)
        // ensureDeviceId lê o disco em Dispatchers.IO e atribui o estado de volta na main.
        scope.launch { ensureDeviceId() }
        if (c != null) {
            pendingVerificationEmail = runCatching { c.auth.pendingVerificationEmail }.getOrNull()
            val initial = runCatching { c.auth.currentSession() }.getOrNull()
            if (initial != null) {
                pendingVerificationEmail = null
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
        refreshGoogleAvailability()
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
        val active = currentProfileId()?.takeIf { ProfileIdentity.isValidId(it) }
        val counts = withContext(Dispatchers.IO) {
            val conflictViews = if (uid.isNullOrBlank() || active == null) emptyList()
            else runCatching { storage.conflictViews(active, uid) }.getOrDefault(emptyList())
            val pending = if (uid.isNullOrBlank()) 0
            else runCatching { storage.pendingDeletions(uid).size }.getOrDefault(0)
            conflictViews to pending
        }
        conflicts = counts.first
        conflictCount = counts.first.size
        pendingCount = counts.second
    }

    // ---------------------------------------------------------------- sessão e vínculos

    private suspend fun applySession(newSession: CloudSession?) {
        val old = session
        if (newSession == null) {
            session = null
            pendingVerificationEmail = null
            accountCheck = null
            passwordResetActive = false
            passwordResetEmail = null
            linkedCache = emptySet()
            remoteProfiles = emptyList()
            devices = emptyList()
            remoteProfilesLoading = false
            devicesLoading = false
            pendingLocalChanges = false
            cancelAllSyncJobs()
            cancelMigrationJobs()
            clearMigrationMemory()
            clearRestoreState()
            refreshCounts(null)
            if (old != null && errorMessage == null && statusMessage == null) {
                statusMessage = "Você saiu da conta. Seus dados continuam neste aparelho."
            }
            return
        }
        // Mesma conta: atualiza os dados da sessão. Se o e-mail acabou de ser verificado,
        // inicia o primeiro ciclo de sync (antes disso, nenhum dado vai para a nuvem).
        if (old != null && old.uid == newSession.uid) {
            val becameVerified = !old.emailVerified && newSession.emailVerified
            session = newSession
            if (becameVerified) scope.launch { onAccountActive(newSession) }
            return
        }
        session = newSession
        pendingVerificationEmail = null
        errorMessage = null
        statusMessage = null
        syncFailure = null
        pendingLocalChanges = false
        remoteProfiles = emptyList()
        devices = emptyList()
        remoteProfilesLoading = false
        devicesLoading = false
        linkedCache = emptySet()
        retryAttempt = 0
        migrationRetryAttempt = 0
        cancelAllSyncJobs()
        cancelMigrationJobs()
        clearMigrationMemory()
        clearRestoreState()
        onAccountActive(newSession)
    }

    /** Confirma que existe sessão com e-mail verificado antes de qualquer leitura/escrita na nuvem. */
    private fun isCloudReady(): Boolean = session?.emailVerified == true

    private fun requireVerifiedForCloud(messages: Boolean = true): Boolean {
        if (isCloudReady()) return true
        if (messages) errorMessage = VERIFY_EMAIL_MESSAGE
        return false
    }

    private suspend fun onAccountActive(s: CloudSession) {
        val c = cloud ?: return
        try {
            withContext(Dispatchers.IO) { storage.markAccountSeen(s.uid) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        }
        if (session?.uid != s.uid) return
        linkedCache = withContext(Dispatchers.IO) {
            runCatching { storage.linkedProfiles(s.uid) }.getOrDefault(emptySet())
        }
        pendingMigrationIds = if (s.emailVerified) {
            withContext(Dispatchers.IO) {
                runCatching {
                    storage.loadMigrationState(s.uid)?.pending?.map { it.profileId }?.toSet()
                }.getOrNull() ?: emptySet()
            }
        } else {
            emptySet()
        }
        refreshCounts(s.uid)
        // Enquanto o e-mail não for confirmado, nada é lido/escrito na nuvem e os dados
        // locais ficam intactos. A UI mostra o cartão de verificação e o estado pendente.
        if (!s.emailVerified) return
        scope.launch { tryRefreshRemote(c, s.uid) }
        scope.launch { tryRefreshDevices(c, s.uid) }
        requestSyncAll(0L)
        // Nunca vincula perfis automaticamente: a oferta de migração é consentida.
        refreshMigrationOffer()
        // Instalação limpa com sessão persistida ou recém-verificada: consulta os perfis
        // da conta para oferecer a restauração (a UI só restaura com confirmação).
        scope.launch {
            val noLocalProfiles = withContext(Dispatchers.IO) {
                runCatching { users.knownIds().isEmpty() }.getOrDefault(false)
            }
            if (noLocalProfiles && session?.uid == s.uid && !deleting) loadRestoreProfiles()
        }
    }

    /**
     * Vincula o perfil ativo (já desbloqueado) à conta conectada pelo mesmo caminho
     * consentido/classificado da migração (backup + gate NEW/SAME; recusa conflito e
     * remoto excluído sem escrever na nuvem). Exige que o perfil esteja ativo e respeita
     * o isolamento entre contas.
     */
    fun linkCurrentProfile(profileId: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { errorMessage = "Entre na sua conta primeiro."; return }
        if (!s.emailVerified) { errorMessage = VERIFY_EMAIL_MESSAGE; return }
        if (!ProfileIdentity.isValidId(profileId)) { errorMessage = "Perfil inválido."; return }
        val active = runCatching { currentProfileId() }.getOrNull()
        if (active == null || active != profileId) {
            errorMessage = "Abra e desbloqueie este perfil para vinculá-lo à conta."
            return
        }
        if (busy) return
        if (migrating || migrationLoading || deleting) {
            errorMessage = "Aguarde a operação em andamento antes de vincular este perfil."
            return
        }
        errorMessage = null
        val uid = s.uid
        scope.launch {
            busy = true
            try {
                mutex.withLock {
                    if (session?.uid != uid || deleting) return@withLock
                    if (!syncDevicesAndCheckRevoked(c, uid)) return@withLock
                    if (session?.uid != uid) return@withLock
                    val activeNow = runCatching { currentProfileId() }.getOrNull()
                    if (activeNow != profileId) {
                        errorMessage = "Abra e desbloqueie este perfil para vinculá-lo à conta."
                        return@withLock
                    }
                    val exists = withContext(Dispatchers.IO) {
                        runCatching { users.nameFor(profileId) }.getOrNull() != null
                    }
                    if (!exists) {
                        errorMessage = "Perfil não encontrado neste aparelho."
                        return@withLock
                    }
                    val unlocked = setOf(profileId)
                    val engine = migrationEngine(c)
                    val existing = withContext(Dispatchers.IO) {
                        runCatching { storage.loadMigrationState(uid) }.getOrNull()
                    }
                    if (session?.uid != uid) return@withLock
                    if (existing != null) {
                        val pendingIds = existing.pending.map { it.profileId }.toSet()
                        if (pendingIds.isNotEmpty()) {
                            if (profileId !in pendingIds) {
                                errorMessage = "Conclua a migração de perfis em andamento antes de vincular este perfil."
                                return@withLock
                            }
                            // Ativo/desbloqueado autoriza apenas este perfil; o lote é retomado.
                            if (profileId !in migrationUnlockedIds) {
                                migrationUnlockedIds = migrationUnlockedIds + profileId
                            }
                            applyMigrationState(uid, existing)
                        } else {
                            errorMessage = "Conclua o resultado da migração de perfis antes de vincular este perfil."
                            return@withLock
                        }
                    } else {
                        val confirmed = try {
                            withContext(Dispatchers.IO) { engine.confirm(uid, setOf(profileId), unlocked) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            if (handleSessionExpired(c, e)) return@withLock
                            errorMessage = friendly(e, "Não foi possível vincular este perfil agora. Tente novamente.")
                            return@withLock
                        }
                        when (confirmed) {
                            is CloudMigrationConfirmResult.Accepted -> {
                                if (session?.uid != uid) return@withLock
                                // O perfil ativo já desbloqueado é autorizado individualmente nesta
                                // sessão (o resume exige o UUID em unlocked para perfis com PIN).
                                if (profileId !in migrationUnlockedIds) {
                                    migrationUnlockedIds = migrationUnlockedIds + profileId
                                }
                                applyMigrationState(uid, confirmed.state)
                            }
                            is CloudMigrationConfirmResult.Rejected -> {
                                errorMessage = migrationRejectionMessage(confirmed.rejections, linking = true)
                                return@withLock
                            }
                            CloudMigrationConfirmResult.PersistenceFailed -> {
                                errorMessage = "Não foi possível salvar o início da migração neste aparelho. Tente novamente."
                                return@withLock
                            }
                        }
                    }
                    val collector = MigrationSyncCollector()
                    val unlockedNow = migrationUnlockedIds.toSet()
                    val res = try {
                        withContext(Dispatchers.IO) {
                            migrationEngine(c, collector).resume(uid, unlockedNow)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (handleSessionExpired(c, e)) return@withLock
                        errorMessage = friendly(e, "Não foi possível vincular este perfil agora. Tente novamente.")
                        null
                    }
                    if (session?.uid != uid) return@withLock
                    linkedCache = withContext(Dispatchers.IO) {
                        runCatching { storage.linkedProfiles(uid) }.getOrDefault(linkedCache)
                    }
                    if (res != null) {
                        pendingMigrationIds = res.state?.pending?.map { it.profileId }?.toSet() ?: emptySet()
                        applyMigrationRun(uid, res, collector, fromLink = true)
                        val item = res.state?.items?.firstOrNull { it.profileId == profileId }
                        when {
                            item == null -> {
                                // Estado não contém o perfil (situação inesperada): não afirmar vínculo.
                                if (profileId in linkedCache) {
                                    statusMessage = "Perfil vinculado à conta."
                                }
                            }
                            item.status == CloudMigrationItemStatus.DONE && !res.pausedOffline -> {
                                errorMessage = null
                                statusMessage = if (collector.pushed == 0 && collector.pulled == 0) {
                                    "Perfil vinculado à conta. Tudo sincronizado."
                                } else {
                                    "Perfil vinculado à conta. Sincronizado: ${collector.pushed} enviado(s), ${collector.pulled} recebido(s)."
                                }
                            }
                            item.status == CloudMigrationItemStatus.DONE && res.pausedOffline -> {
                                errorMessage = null
                                statusMessage = "Perfil vinculado à conta. Os demais perfis continuam quando a conexão voltar."
                            }
                            res.pausedOffline || (item.status == CloudMigrationItemStatus.PENDING && item.lastError == "pin_required") -> {
                                statusMessage = OFFLINE_MESSAGE
                            }
                            item.status == CloudMigrationItemStatus.CONFLICT -> {
                                errorMessage = migrationItemMessage(item)
                            }
                            item.status == CloudMigrationItemStatus.FAILED -> {
                                errorMessage = migrationItemMessage(item)
                            }
                            else -> Unit
                        }
                        if (item?.status == CloudMigrationItemStatus.DONE && !res.pausedOffline) {
                            retryAttempt = 0
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!handleSessionExpired(c, e)) {
                    errorMessage = friendly(e, "Não foi possível vincular este perfil agora. Tente novamente.")
                }
            } finally {
                busy = false
            }
        }
    }

    fun isRemoteProfileLinked(profileId: String): Boolean {
        val uid = session?.uid ?: return false
        return profileId in linkedCache
    }

    // ---------------------------------------------------------------- migração consentida (Fase 5)

    private class MigrationSyncCollector {
        val applied = LinkedHashSet<String>()
        val warnings = ArrayList<String>()
        var pushed = 0
        var pulled = 0
    }

    private fun migrationEngine(
        c: CloudBackend,
        collector: MigrationSyncCollector = MigrationSyncCollector(),
    ): CloudMigrationEngine = CloudMigrationEngine(
        local = migrationLocal,
        gateway = c.gateway,
        sync = { uid, profileId ->
            val res = service.syncProfile(c.gateway, uid, profileId, "migration")
            when {
                res == null -> CloudMigrationSyncResult.LocalMissing
                res.outcome.detached -> CloudMigrationSyncResult.Detached
                else -> {
                    if (res.applied) collector.applied += profileId
                    res.warning?.let { collector.warnings += it }
                    collector.pushed += res.outcome.pushed
                    collector.pulled += res.outcome.pulled
                    CloudMigrationSyncResult.Done(res.outcome.pushed, res.outcome.pulled)
                }
            }
        },
    )

    private fun applyMigrationState(uid: String, state: CloudMigrationState?) {
        if (session?.uid != uid) return
        migrationState = state
        pendingMigrationIds = state?.pending?.map { it.profileId }?.toSet() ?: emptySet()
    }

    private fun clearMigrationMemory() {
        migrationCandidates = emptyList()
        migrationState = null
        migrationUnlockedIds = emptySet()
        migrationError = null
        migrationNotice = null
        migrationOfferDismissed = false
        migrationOfferReadyUid = null
        pendingMigrationIds = emptySet()
        migrationRetryAttempt = 0
    }

    private fun clearRestoreState() {
        restoreLoadJob?.cancel()
        restoreLoadJob = null
        restoreJob?.cancel()
        restoreJob = null
        restoreLoading = false
        restoreLoadedUid = null
        restoreCandidates = emptyList()
        restoring = false
        restoreError = null
        restoreNotice = null
    }

    private fun cancelMigrationJobs(except: Job? = null) {
        if (migrationLoadJob !== except) {
            migrationLoadJob?.cancel()
            migrationLoadJob = null
            migrationLoading = false
            migrationConfirming = false
        }
        if (migrationRetryJob !== except) {
            migrationRetryJob?.cancel()
            migrationRetryJob = null
        }
        if (migrationJob !== except) {
            migrationJob?.cancel()
            migrationJob = null
            migrating = false
        }
    }

    private fun cancelMigrationRetry() {
        migrationRetryJob?.cancel()
        migrationRetryJob = null
    }

    private fun scheduleMigrationRetry() {
        migrationRetryJob?.cancel()
        val idx = migrationRetryAttempt.coerceIn(0, RETRY_DELAYS.size - 1)
        val wait = RETRY_DELAYS[idx]
        if (migrationRetryAttempt < RETRY_DELAYS.size - 1) migrationRetryAttempt++
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            delay(wait)
            if (migrationRetryJob === self) migrationRetryJob = null
            val c = cloud ?: return@launch
            val s = session ?: return@launch
            if (!deleting && !migrating && !migrationLoading && migrationState?.hasPending == true) {
                beginMigrationRun(s.uid, c, clearError = false)
            }
        }
        migrationRetryJob = job
        job.start()
    }

    /**
     * Consulta a nuvem e monta a oferta de migração (perfis locais não vinculados).
     * Sem perfis não vinculados e sem estado, nada de UI extra é exibido. Se houver
     * estado com PENDING, retoma automaticamente (itens com PIN aguardam desbloqueio).
     */
    fun refreshMigrationOffer(clearError: Boolean = true) {
        val c = cloud ?: return
        val s = session ?: return
        if (deleting || migrating || migrationConfirming) return
        if (!s.emailVerified) {
            migrationCandidates = emptyList()
            migrationLoading = false
            migrationOfferReadyUid = null
            return
        }
        val uid = s.uid
        if (clearError) migrationError = null
        migrationLoadJob?.cancel()
        migrationOfferReadyUid = null
        migrationLoading = true
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            var shouldResume = false
            try {
                val stored = withContext(Dispatchers.IO) {
                    runCatching { storage.loadMigrationState(uid) }.getOrNull()
                }
                if (session?.uid != uid || deleting) return@launch
                applyMigrationState(uid, stored)
                // Mesmo que a consulta remota falhe (offline), pendências persistidas
                // continuam válidas e serão retomadas (o retry cuida da rede).
                shouldResume = stored?.hasPending == true
                val offer = withContext(Dispatchers.IO) {
                    migrationEngine(c).plan(uid, migrationUnlockedIds.toSet())
                }
                if (session?.uid != uid || deleting) return@launch
                migrationCandidates = offer.candidates
                applyMigrationState(uid, offer.state ?: stored)
                shouldResume = migrationState?.hasPending == true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!handleSessionExpired(c, e) && session?.uid == uid && !deleting) {
                    migrationError = friendly(
                        e,
                        "Não foi possível verificar os perfis na nuvem agora. Tente novamente.",
                    )
                }
            } finally {
                if (migrationLoadJob === self) {
                    migrationLoadJob = null
                    migrationLoading = false
                    if (session?.uid == uid && !deleting) migrationOfferReadyUid = uid
                }
            }
            if (shouldResume && session?.uid == uid && !deleting && !migrating) {
                resumeMigration()
            }
        }
        migrationLoadJob = job
        job.start()
    }

    /** Confirma a seleção explícita (revalidando o remoto) e inicia a migração. */
    fun startMigration(selectedIds: Set<String>) {
        val c = cloud ?: run { migrationError = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { migrationError = "Entre na sua conta primeiro."; return }
        if (!s.emailVerified) { migrationError = VERIFY_EMAIL_MESSAGE; return }
        if (deleting || migrating || migrationLoading || busy) return
        if (selectedIds.isEmpty()) {
            migrationError = "Selecione pelo menos um perfil para migrar."
            return
        }
        val uid = s.uid
        migrationError = null
        migrationNotice = null
        migrationLoadJob?.cancel()
        migrationLoading = true
        migrationConfirming = true
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            var accepted: CloudMigrationState? = null
            var rejected = false
            try {
                val unlocked = migrationUnlockedIds.toSet()
                val result: CloudMigrationConfirmResult? = mutex.withLock {
                    if (session?.uid != uid || deleting) return@withLock null
                    withContext(Dispatchers.IO) {
                        migrationEngine(c).confirm(uid, selectedIds, unlocked)
                    }
                }
                if (session?.uid != uid || deleting) return@launch
                when (result) {
                    is CloudMigrationConfirmResult.Accepted -> {
                        accepted = result.state
                        applyMigrationState(uid, result.state)
                    }
                    is CloudMigrationConfirmResult.Rejected -> {
                        rejected = true
                        migrationError = migrationRejectionMessage(result.rejections)
                    }
                    CloudMigrationConfirmResult.PersistenceFailed -> {
                        migrationError = "Não foi possível salvar o início da migração neste aparelho. Tente novamente."
                    }
                    null -> return@launch
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!handleSessionExpired(c, e) && session?.uid == uid && !deleting) {
                    migrationError = friendly(
                        e,
                        "Não foi possível verificar os perfis na nuvem agora. Tente novamente.",
                    )
                }
            } finally {
                if (migrationLoadJob === self) {
                    migrationLoadJob = null
                    migrationLoading = false
                    migrationConfirming = false
                }
            }
            if (session?.uid != uid || deleting) return@launch
            if (accepted != null) {
                resumeMigration()
            } else if (rejected) {
                refreshMigrationOffer(clearError = false)
            }
        }
        migrationLoadJob = job
        job.start()
    }

    /** Retoma/continua a execução dos itens PENDING do estado persistido. */
    fun resumeMigration() {
        val c = cloud ?: return
        val s = session ?: return
        if (!s.emailVerified) return
        if (deleting || migrating || migrationLoading || migrationConfirming) return
        migrationRetryAttempt = 0
        cancelMigrationRetry()
        beginMigrationRun(s.uid, c, clearError = true)
    }

    private fun beginMigrationRun(uid: String, c: CloudBackend, clearError: Boolean): Boolean {
        if (migrating || deleting || !isCloudReady()) return false
        migrating = true
        if (clearError) migrationError = null
        val collector = MigrationSyncCollector()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            var run: CloudMigrationRunResult? = null
            var failure: String? = null
            var failedTransient = false
            try {
                mutex.withLock {
                    if (session?.uid != uid || deleting) return@withLock
                    if (!syncDevicesAndCheckRevoked(c, uid)) return@withLock
                    if (session?.uid != uid || deleting) return@withLock
                    val unlocked = migrationUnlockedIds.toSet()
                    val res = withContext(Dispatchers.IO) {
                        migrationEngine(c, collector).resume(uid, unlocked)
                    }
                    run = res
                    if (res != null) {
                        linkedCache = withContext(Dispatchers.IO) {
                            runCatching { storage.linkedProfiles(uid) }.getOrDefault(linkedCache)
                        }
                        pendingMigrationIds = res.state?.pending?.map { it.profileId }?.toSet() ?: emptySet()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (handleSessionExpired(c, e)) {
                    // Sessão encerrada com aviso; não trata como falha transitória.
                } else if (session?.uid == uid && !deleting) {
                    failure = friendly(e, "Não foi possível continuar a migração agora. Tente novamente.")
                    failedTransient = isTransientSyncError(e)
                }
            } finally {
                if (migrationJob === self) {
                    migrationJob = null
                    migrating = false
                }
            }
            val res = run
            if (session?.uid != uid || deleting) return@launch
            if (res != null) {
                applyMigrationRun(uid, res, collector, fromLink = false)
                if (res.pausedOffline) {
                    scheduleMigrationRetry()
                } else {
                    cancelMigrationRetry()
                    migrationRetryAttempt = 0
                }
            } else if (failure != null) {
                migrationError = failure
                if (failedTransient) {
                    scheduleMigrationRetry()
                } else {
                    cancelMigrationRetry()
                    migrationRetryAttempt = 0
                }
            } else {
                cancelMigrationRetry()
                migrationRetryAttempt = 0
            }
        }
        migrationJob = job
        job.start()
        return true
    }

    private fun applyMigrationRun(
        uid: String,
        res: CloudMigrationRunResult,
        collector: MigrationSyncCollector,
        fromLink: Boolean,
    ) {
        if (session?.uid != uid) return
        migrationError = null
        val previous = migrationState
        val next = res.state
        if (next != null) applyMigrationState(uid, next) else {
            migrationState = null
            pendingMigrationIds = emptySet()
        }
        for (pid in collector.applied) onProfileApplied(pid)
        for (w in collector.warnings) onNotice(w)
        val doneAny = next?.items?.any { it.status == CloudMigrationItemStatus.DONE } == true
        if (doneAny) lastSyncAt = maxOf(lastSyncAt, System.currentTimeMillis())
        if (next == null) {
            cancelMigrationRetry()
            migrationRetryAttempt = 0
            return
        }
        val progressed = previous?.pending?.map { it.profileId }?.toSet() !=
            next.pending.map { it.profileId }.toSet()
        val finishedNow = previous?.hasPending == true && !next.hasPending
        if (!next.hasPending) {
            cancelMigrationRetry()
            migrationRetryAttempt = 0
        }
        if (collector.applied.isNotEmpty() || progressed) onProfilesChanged()
        if (finishedNow) {
            val done = next.items.count { it.status == CloudMigrationItemStatus.DONE }
            if (done > 0) {
                migrationNotice = if (done == 1) {
                    "1 perfil migrado para a conta. Os dados locais continuam neste aparelho."
                } else {
                    "$done perfis migrados para a conta. Os dados locais continuam neste aparelho."
                }
                if (!fromLink) onNotice("Migração de perfis concluída.")
            }
        }
        val needRefresh = collector.applied.isNotEmpty() || doneAny
        if (needRefresh) {
            scope.launch {
                if (session?.uid != uid) return@launch
                runCatching { refreshCounts(uid) }
                val c = cloud ?: return@launch
                runCatching { tryRefreshRemote(c, uid) }
                runCatching { tryRefreshDevices(c, uid) }
            }
        }
    }

    /**
     * Autoriza individualmente um perfil protegido por PIN para a migração nesta sessão.
     * Roda a verificação (PBKDF2 + bloqueio progressivo) fora da thread principal, resolve
     * o nome pelo UUID na hora e nunca usa [ProfilePrefs.checkGuardianPin]. O callback
     * [onResult] é chamado na thread principal.
     */
    fun authorizeMigrationProfile(profileId: String, pin: String?, onResult: (PinResult) -> Unit) {
        val s = session
        if (cloud == null || s == null || !ProfileIdentity.isValidId(profileId)) {
            onResult(PinResult.Wrong)
            return
        }
        val uid = s.uid
        scope.launch {
            val name = withContext(Dispatchers.IO) {
                runCatching { users.nameFor(profileId) }.getOrNull()
            }
            if (session?.uid != uid) {
                onResult(PinResult.Wrong)
                return@launch
            }
            if (name.isNullOrBlank()) {
                onResult(PinResult.Wrong)
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (ProfilePrefs.hasPin(name)) {
                        if (pin.isNullOrEmpty()) PinResult.Wrong
                        else ProfilePrefs.checkPinResult(name, pin)
                    } else {
                        // Perfil sem PIN não precisa de autorização, mas não aceita PIN aleatório.
                        if (pin.isNullOrEmpty()) PinResult.Ok else PinResult.Wrong
                    }
                }.getOrDefault(PinResult.Wrong)
            }
            if (session?.uid != uid) {
                onResult(PinResult.Wrong)
                return@launch
            }
            if (result == PinResult.Ok) {
                migrationUnlockedIds = migrationUnlockedIds + profileId
                migrationCandidates = migrationCandidates.map { cand ->
                    if (cand.profileId == profileId) {
                        val eligible = cand.classification == CloudMigrationClass.NEW ||
                            cand.classification == CloudMigrationClass.SAME
                        cand.copy(unlocked = true, selectable = eligible)
                    } else {
                        cand
                    }
                }
                migrationError = null
                val pendingForProfile = migrationState?.pending?.any { it.profileId == profileId } == true
                if (pendingForProfile && !migrating && !migrationLoading && !deleting) {
                    resumeMigration()
                }
            }
            onResult(result)
        }
    }

    /** Cancela apenas itens PENDING (não desfaz vínculos concluídos nem toca dados locais). */
    fun cancelPendingMigration() {
        val s = session ?: return
        if (deleting || migrating || migrationLoading) return
        val uid = s.uid
        cancelMigrationRetry()
        migrationRetryAttempt = 0
        migrationError = null
        scope.launch {
            var updated: CloudMigrationState? = null
            var failed = false
            // Serializa com sync/retomada/vínculo para não intercalar escritas do estado de migração.
            mutex.withLock {
                if (session?.uid != uid || deleting) return@withLock
                updated = try {
                    withContext(Dispatchers.IO) {
                        migrationEngine(cloud ?: return@withContext null).cancelPending(uid)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                if (session?.uid != uid) {
                    updated = null
                    return@withLock
                }
                val state = updated
                if (state == null) {
                    failed = true
                } else {
                    linkedCache = withContext(Dispatchers.IO) {
                        runCatching { storage.linkedProfiles(uid) }.getOrDefault(linkedCache)
                    }
                    applyMigrationState(uid, state)
                    if (state.hasPending) {
                        migrationError = "Não foi possível cancelar todos os perfis agora. Tente novamente."
                    }
                }
            }
            if (session?.uid != uid) return@launch
            if (failed) {
                migrationError = "Não foi possível cancelar a migração agora. Tente novamente."
                return@launch
            }
            if (updated == null) return@launch
            runCatching { refreshCounts(uid) }
            onProfilesChanged()
        }
    }

    /** Limpa o resultado da migração (somente sem PENDING); não desfaz vínculos nem apaga locais. */
    fun dismissMigrationResult() {
        val s = session ?: return
        if (deleting || migrating || migrationLoading) return
        val uid = s.uid
        cancelMigrationRetry()
        migrationRetryAttempt = 0
        scope.launch {
            var ok = false
            // Mesmo mutex da retomada/confirmação: nunca apaga estado enquanto uma execução roda.
            mutex.withLock {
                if (session?.uid != uid || deleting) return@withLock
                ok = try {
                    withContext(Dispatchers.IO) {
                        migrationEngine(cloud ?: return@withContext false).dismiss(uid)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    false
                }
                if (session?.uid != uid) {
                    ok = false
                    return@withLock
                }
                if (ok) {
                    applyMigrationState(uid, null)
                    migrationNotice = null
                    migrationError = null
                }
            }
            if (session?.uid != uid) return@launch
            if (!ok) {
                migrationError = "Ainda há perfis aguardando migração. Retome ou cancele antes de concluir."
                return@launch
            }
            runCatching { refreshCounts(uid) }
            refreshMigrationOffer()
        }
    }

    /** "Agora não" na oferta de migração (apenas nesta sessão). */
    fun dismissMigrationOffer() {
        migrationOfferDismissed = true
        migrationError = null
    }

    /** Troca/saída de perfil local: PIN autorizado para migração não vale para outro perfil. */
    fun onActiveProfileChanged() {
        migrationUnlockedIds = emptySet()
        // Plano em andamento pode ter sido montado com o PIN do perfil anterior: descarta.
        migrationLoadJob?.cancel()
        migrationLoadJob = null
        migrationLoading = false
        migrationConfirming = false
        migrationCandidates = emptyList()
        migrationOfferReadyUid = null
        // Conflitos exibidos são os do perfil ativo: recarrega ao trocar de perfil.
        scope.launch { refreshCounts(session?.uid) }
    }

    /** Reabre a oferta (botão "Migrar perfis locais") e atualiza a classificação. */
    fun openMigrationOffer() {
        migrationOfferDismissed = false
        refreshMigrationOffer()
    }

    private fun migrationRejectionMessage(
        rejections: List<CloudMigrationRejection>,
        linking: Boolean = false,
    ): String {
        val r = rejections.firstOrNull() ?: return "Não foi possível confirmar a migração."
        val who = r.name?.let { "“$it”" } ?: "Um perfil"
        return when (r.code) {
            "conflict" -> "$who já existe na nuvem com dados diferentes. Nada foi alterado para não sobrescrever a nuvem."
            "remote_deleted" -> "$who foi excluído na nuvem e não será restaurado."
            "other_account" -> "$who já está vinculado a outra conta neste aparelho."
            "local_missing" -> "$who não está mais neste aparelho."
            "already_linked" -> "$who já está vinculado a esta conta."
            "pin_required" -> "$who está protegido por PIN. Desbloqueie o perfil para migrá-lo."
            "already_active" -> "Já existe uma migração em andamento. Conclua ou cancele antes de iniciar outra."
            "invalid_profile", "invalid_selection" -> "Selecione pelo menos um perfil válido para migrar."
            else -> if (linking) "Não foi possível vincular este perfil agora. Tente novamente."
            else "Não foi possível iniciar a migração agora. Tente novamente."
        }
    }

    private fun migrationItemMessage(item: CloudMigrationItem): String = when {
        item.status == CloudMigrationItemStatus.CONFLICT || item.lastError == "conflict" ->
            "“${item.name}” já existe na nuvem com dados diferentes. Nada foi alterado para não sobrescrever a nuvem."
        item.lastError == "remote_deleted" ->
            "“${item.name}” foi excluído na nuvem e não será restaurado."
        item.lastError == "local_missing" ->
            "“${item.name}” não está mais neste aparelho."
        item.lastError == "other_account" ->
            "“${item.name}” já está vinculado a outra conta neste aparelho."
        item.lastError == "pin_required" ->
            "“${item.name}” está protegido por PIN. Desbloqueie o perfil para continuar."
        item.lastError == "offline" ->
            "Sem conexão. A migração continua quando a internet voltar."
        else -> "Não foi possível concluir a migração de “${item.name}” agora. Tente novamente."
    }

    // ---------------------------------------------------------------- conta (auth)

    // ---------------------------------------------------------------- entrada (e-mail/senha/Google)

    /** Consulta uma vez por processo a configuração pública do Auth (Google e confirmação de e-mail). */
    fun refreshGoogleAvailability(force: Boolean = false) {
        if (!available) return
        val c = cloud ?: return
        if (googleCheckStarted && !force) return
        googleCheckStarted = true
        scope.launch {
            val settings = withContext(Dispatchers.IO) {
                runCatching { c.auth.authSettings() }.getOrDefault(CloudAuthSettings())
            }
            googleAvailable = settings.googleEnabled
            emailConfirmationRequired = settings.emailConfirmationRequired
        }
    }

    /** Consulta se o e-mail já tem conta e quais métodos de entrada ela aceita. */
    fun checkAccount(email: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (busy) return
        val mail = email.trim()
        if (!validEmail(mail)) { errorMessage = "Digite um e-mail válido."; return }
        errorMessage = null
        statusMessage = null
        accountCheck = null
        scope.launch {
            busy = true
            try {
                val lookup = withContext(Dispatchers.IO) { c.auth.lookupAccount(mail) }
                accountCheck = CloudAccountCheck(mail, lookup)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível verificar o e-mail agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    fun clearAccountCheck() {
        accountCheck = null
    }

    /** Descarta a pendência de confirmação de e-mail (a pessoa quer usar outro endereço). */
    fun clearPendingVerification() {
        cloud?.auth?.clearPendingVerificationEmail()
        pendingVerificationEmail = null
        accountCheck = null
        errorMessage = null
        statusMessage = null
    }

    fun dismissAuthLinkNotice() {
        authLinkNotice = null
    }

    /**
     * Ponto único do deep link `netcine://auth-callback`: Google web/PKCE (query `code`) ou
     * links de e-mail (fragmento) enquanto o projeto hospedado usa templates com link.
     */
    fun handleAuthCallback(callbackUrl: String) {
        if (!SupabaseAuthRepository.isEmailAuthLink(callbackUrl)) {
            completeGoogleSignIn(callbackUrl)
            return
        }
        val c = cloud ?: return
        if (busy) return
        errorMessage = null
        statusMessage = null
        scope.launch {
            busy = true
            try {
                val kind = withContext(Dispatchers.IO) { c.auth.completeEmailAuthLink(callbackUrl) }
                val current = withContext(Dispatchers.IO) {
                    runCatching { c.auth.currentSession() }.getOrNull()
                }
                pendingVerificationEmail = null
                accountCheck = null
                if (kind == EmailAuthLinkKind.RECOVERY) {
                    passwordResetActive = true
                    passwordResetEmail = current?.email
                    errorMessage = null
                    statusMessage = null
                }
                if (current != null) applySession(current)
                if (kind == EmailAuthLinkKind.SIGNUP && current != null) {
                    statusMessage = "E-mail confirmado. Sua conta está ativa."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val message = friendly(
                    e,
                    "Link inválido ou expirado. Peça um novo e-mail e tente novamente.",
                )
                authLinkNotice = message
                errorMessage = message
            } finally {
                busy = false
            }
        }
    }

    /** Salva a nova senha do fluxo de recuperação aberto pelo link e libera o app. */
    fun completePasswordReset(newPassword: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (busy) return
        if (newPassword.length < 6) {
            errorMessage = "A senha precisa ter pelo menos 6 caracteres."
            return
        }
        errorMessage = null
        statusMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.auth.updatePassword(newPassword) }
                passwordResetActive = false
                passwordResetEmail = null
                errorMessage = null
                statusMessage = "Senha atualizada. Você já está conectado à sua conta."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível salvar a nova senha agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    /** Confirma o cadastro com o código OTP enviado para o e-mail (fluxo sem link). */
    fun confirmSignupCode(code: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (busy) return
        val mail = session?.email?.takeIf { it.isNotBlank() } ?: pendingVerificationEmail
        if (mail.isNullOrBlank()) {
            errorMessage = "Entre na sua conta primeiro."
            return
        }
        val clean = code.trim().filter { it.isDigit() }
        if (clean.length != 6) {
            errorMessage = "Digite o código de 6 dígitos."
            return
        }
        errorMessage = null
        statusMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.auth.verifySignupCode(mail, clean) }
                val current = withContext(Dispatchers.IO) {
                    runCatching { c.auth.currentSession() }.getOrNull()
                }
                if (current == null) {
                    errorMessage = "Não foi possível confirmar seu e-mail agora. Tente novamente."
                    return@launch
                }
                pendingVerificationEmail = null
                accountCheck = null
                applySession(current)
                errorMessage = null
                statusMessage = "E-mail confirmado. Sua conta está ativa."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Código inválido ou expirado. Confira o código ou peça um novo.")
            } finally {
                busy = false
            }
        }
    }

    /** Confirma o código de recuperação e salva a nova senha, liberando o app. */
    fun resetPasswordWithCode(code: String, newPassword: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (busy) return
        val mail = passwordResetEmail
        if (mail.isNullOrBlank()) {
            errorMessage = "Peça um novo código de recuperação."
            return
        }
        val clean = code.trim().filter { it.isDigit() }
        if (clean.length != 6) {
            errorMessage = "Digite o código de 6 dígitos."
            return
        }
        if (newPassword.length < 6) {
            errorMessage = "A senha precisa ter pelo menos 6 caracteres."
            return
        }
        errorMessage = null
        statusMessage = null
        scope.launch {
            busy = true
            var verified = false
            try {
                val current = withContext(Dispatchers.IO) {
                    c.auth.verifyRecoveryCode(mail, clean)
                    verified = true
                    c.auth.updatePassword(newPassword)
                    runCatching { c.auth.currentSession() }.getOrNull()
                }
                passwordResetActive = false
                passwordResetEmail = null
                if (current != null) applySession(current)
                errorMessage = null
                statusMessage = "Senha atualizada. Você já está conectado à sua conta."
            } catch (e: CancellationException) {
                if (verified) {
                    withContext(NonCancellable) {
                        withContext(Dispatchers.IO) { runCatching { c.auth.signOut() } }
                        applySession(null)
                    }
                }
                throw e
            } catch (e: Throwable) {
                // O código de recuperação já criou sessão, mas a nova senha não foi salva:
                // não deixe o aparelho conectado pela metade; o usuário pede outro código.
                if (verified) {
                    withContext(NonCancellable) {
                        withContext(Dispatchers.IO) { runCatching { c.auth.signOut() } }
                        applySession(null)
                    }
                }
                errorMessage = friendly(e, "Não foi possível redefinir a senha agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    /** Cancela a recuperação: encerra a sessão criada pelo link de recuperação. */
    fun cancelPasswordReset() {
        val c = cloud ?: return
        if (busy) return
        errorMessage = null
        statusMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { runCatching { c.auth.signOut() } }
                passwordResetActive = false
                passwordResetEmail = null
                applySession(null)
            } finally {
                busy = false
            }
        }
    }

    /**
     * Inicia o login Google. No celular usa o seletor nativo de contas (Credential Manager)
     * e troca o ID token no Supabase; na TV, sem Play Services ou sem Activity usa o
     * OAuth web/PKCE como alternativa (abre o navegador).
     */
    fun startGoogleSignIn(activityContext: Context? = null) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (busy) return
        errorMessage = null
        statusMessage = null
        scope.launch {
            busy = true
            try {
                val nativeContext = activityContext?.takeIf {
                    !BuildConfig.TV && runCatching { googleIdTokenProvider.isAvailable(it) }.getOrDefault(false)
                }
                if (nativeContext != null) {
                    try {
                        val idToken = googleIdTokenProvider.getIdToken(nativeContext)
                        if (idToken == null) {
                            // Cancelou o seletor de contas: não abrir o navegador.
                            return@launch
                        }
                        withContext(Dispatchers.IO) { c.auth.signInWithGoogleIdToken(idToken) }
                        val current = withContext(Dispatchers.IO) {
                            runCatching { c.auth.currentSession() }.getOrNull()
                        }
                        accountCheck = null
                        pendingVerificationEmail = null
                        if (current != null) applySession(current)
                        return@launch
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: GoogleNativeUnavailableException) {
                        // Sem seletor nativo utilizável: segue para o OAuth web abaixo.
                    }
                }
                val url = withContext(Dispatchers.IO) { c.auth.startGoogleSignIn() }
                val intent = android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(url),
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                appContext.startActivity(intent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = if (e is CloudException) e.userMessage
                else "Não foi possível abrir o Google agora. Tente novamente."
            } finally {
                busy = false
            }
        }
    }

    /** Conclui o login Google com o deep link `netcine://auth-callback?...` (PKCE). */
    fun completeGoogleSignIn(callbackUrl: String) {
        val c = cloud ?: return
        if (busy) return
        errorMessage = null
        statusMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.auth.completeGoogleSignIn(callbackUrl) }
                val current = withContext(Dispatchers.IO) { runCatching { c.auth.currentSession() }.getOrNull() }
                accountCheck = null
                pendingVerificationEmail = null
                if (current != null) applySession(current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível continuar com o Google. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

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
                if (e is CloudException && e.code == "email_not_confirmed") {
                    val pending = withContext(Dispatchers.IO) {
                        runCatching { c.auth.pendingVerificationEmail }.getOrNull()
                    }
                    pendingVerificationEmail = pending?.takeIf { it.isNotBlank() } ?: mail
                }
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
                var verificationSent = false
                var confirmationPending = false
                withContext(Dispatchers.IO) {
                    c.auth.register(mail, password)
                    val justIn = runCatching { c.auth.currentSession() }.getOrNull()
                    if (justIn != null && !justIn.emailVerified) {
                        // Envio único: só anunciamos sucesso se o próprio Auth confirmar o envio.
                        verificationSent = runCatching { c.auth.sendVerificationEmail() }.isSuccess
                    } else if (justIn == null) {
                        // Servidor com confirmação de e-mail ativa: conta criada, sessão só após confirmar.
                        confirmationPending = true
                    }
                }
                val current = withContext(Dispatchers.IO) { runCatching { c.auth.currentSession() }.getOrNull() }
                if (current != null) {
                    applySession(current)
                    if (!current.emailVerified) {
                        statusMessage = if (verificationSent) {
                            "Conta criada. Enviamos um link de confirmação para $mail."
                        } else {
                            "Conta criada, mas não foi possível enviar o link agora. Peça um novo e-mail."
                        }
                    }
                } else if (confirmationPending) {
                    pendingVerificationEmail = mail
                    statusMessage = "Conta criada. Enviamos um link de confirmação para $mail. " +
                        "Abra o link neste aparelho para ativar sua conta e entrar."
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
        statusMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.auth.sendPasswordReset(mail) }
                // O repositório já traduz "user-not-found" em sucesso (anti-enumeração).
                // Erros de rede/serviço NÃO são mascarados como sucesso. O gate de nova
                // senha só abre quando o link de recuperação volta para o app.
                statusMessage = GENERIC_RESET_MESSAGE
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível enviar as instruções agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    fun resendVerification() {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (session == null && pendingVerificationEmail.isNullOrBlank()) {
            errorMessage = "Entre na sua conta primeiro."
            return
        }
        if (busy) return
        errorMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.auth.sendVerificationEmail() }
                statusMessage = "Enviamos um novo link de confirmação. Confira também a caixa de spam."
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
                if (s == null) {
                    // A sessão deixou de existir no Auth: encerra localmente sem apagar dados.
                    signedOutByExpiration()
                    return@launch
                }
                val wasVerified = session?.emailVerified == true
                session = s
                if (s.emailVerified) {
                    statusMessage = "E-mail verificado."
                    errorMessage = null
                    if (!wasVerified) {
                        // Primeiro ciclo após verificar: lista remota, dispositivos e perfis.
                        scope.launch { tryRefreshRemote(c, s.uid) }
                        scope.launch { tryRefreshDevices(c, s.uid) }
                        refreshMigrationOffer()
                    }
                    requestSyncAll(0L)
                } else {
                    statusMessage = "Ainda não verificamos seu e-mail. Abra o link enviado neste aparelho ou peça um novo."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!handleSessionExpired(c, e)) {
                    errorMessage = friendly(e, "Não foi possível verificar seu e-mail agora. Tente novamente.")
                }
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
        startDeleteAccount { c.auth.reauthenticate(mail, password) }
    }

    /** Envia um código de 6 dígitos ao e-mail da conta para confirmar a exclusão. */
    fun sendDeleteAccountCode() {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { errorMessage = "Entre na sua conta primeiro."; return }
        val mail = s.email
        if (mail.isNullOrBlank()) {
            errorMessage = "Esta conta não tem e-mail para confirmar a exclusão."
            return
        }
        if (busy) return
        if (deleting || migrating || migrationLoading || migrationConfirming || migrationState?.hasPending == true) {
            errorMessage = "Aguarde a migração de perfis terminar (ou cancele as pendências) antes de excluir a conta."
            return
        }
        errorMessage = null
        statusMessage = null
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { c.auth.sendEmailCode(mail, createUser = false) }
                statusMessage = "Enviamos um código para $mail. Confira também a caixa de spam."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = friendly(e, "Não foi possível enviar o código agora. Tente novamente.")
            } finally {
                busy = false
            }
        }
    }

    /** Exclui a conta depois de confirmar com o código enviado por e-mail (sem senha). */
    fun deleteAccountWithCode(code: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { errorMessage = "Entre na sua conta primeiro."; return }
        val mail = s.email
        if (mail.isNullOrBlank()) {
            errorMessage = "Esta conta não tem e-mail para confirmar a exclusão."
            return
        }
        val clean = code.trim().filter { !it.isWhitespace() && it != '-' }
        if (clean.length != SupabaseAuthRepository.OTP_LENGTH || !clean.all { it.isDigit() }) {
            errorMessage = SupabaseAuthRepository.MSG_INVALID_CODE
            return
        }
        startDeleteAccount { c.auth.reauthenticateWithEmailCode(mail, clean) }
    }

    private fun startDeleteAccount(reauthenticate: suspend () -> Unit) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { errorMessage = "Entre na sua conta primeiro."; return }
        if (busy) return
        if (deleting || migrating || migrationLoading || migrationConfirming || migrationState?.hasPending == true) {
            errorMessage = "Aguarde a migração de perfis terminar (ou cancele as pendências) antes de excluir a conta."
            return
        }
        deleting = true
        errorMessage = null
        statusMessage = null
        // Serializa com sync/migração: cancela jobs em andamento e impede novos enquanto exclui.
        cancelMigrationJobs()
        cancelAllSyncJobs()
        scope.launch {
            busy = true
            var authDeleteStarted = false
            var failed = false
            try {
                mutex.withLock {
                    if (session?.uid != s.uid) {
                        errorMessage = "Sua sessão mudou. Entre novamente para excluir a conta."
                        return@withLock
                    }
                    withContext(Dispatchers.IO) {
                        reauthenticate()
                        c.gateway.deleteAccountData(s.uid)
                        authDeleteStarted = true
                        c.auth.deleteAuthUser()
                    }
                    finishAccountDeleted(s.uid)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val still = if (authDeleteStarted) {
                    withContext(Dispatchers.IO) { runCatching { c.auth.currentSession() }.getOrNull() }
                } else {
                    s
                }
                if (authDeleteStarted && still == null) {
                    mutex.withLock { finishAccountDeleted(s.uid) }
                } else {
                    // Falha parcial (ou código/senha errada): mantém a sessão para repetir.
                    if (still != null) session = still
                    errorMessage = friendly(
                        e,
                        "Não foi possível excluir a conta agora. Sua sessão foi mantida para você tentar de novo.",
                    )
                    statusMessage = null
                    failed = true
                }
            } finally {
                deleting = false
                busy = false
                // Não dispara sync automático imediatamente após falha: ele limparia o erro
                // antes de o usuário conseguir lê-lo. O próximo foreground/alteração retoma.
                if (failed && session != null) cancelBackgroundSync()
            }
        }
    }

    private suspend fun finishAccountDeleted(uid: String) {
        withContext(Dispatchers.IO) { storage.purgeAccount(uid) }
        cancelAllSyncJobs()
        cancelMigrationJobs()
        clearMigrationMemory()
        clearRestoreState()
        linkedCache = emptySet()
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
        if (!s.emailVerified) { errorMessage = VERIFY_EMAIL_MESSAGE; return }
        scope.launch {
            try {
                refreshDevicesInternal(c, s.uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!handleSessionExpired(c, e) && session?.uid == s.uid) {
                    errorMessage = friendly(e, "Não foi possível carregar os dispositivos agora.")
                }
            }
        }
    }

    fun revokeDevice(deviceId: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { errorMessage = "Entre na sua conta primeiro."; return }
        if (!s.emailVerified) { errorMessage = VERIFY_EMAIL_MESSAGE; return }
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
                if (!handleSessionExpired(c, e)) {
                    errorMessage = friendly(e, "Não foi possível revogar o dispositivo agora. Tente novamente.")
                }
            } finally {
                busy = false
            }
        }
    }

    fun removeDevice(deviceId: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { errorMessage = "Entre na sua conta primeiro."; return }
        if (!s.emailVerified) { errorMessage = VERIFY_EMAIL_MESSAGE; return }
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
                if (!handleSessionExpired(c, e)) {
                    errorMessage = friendly(e, "Não foi possível remover o dispositivo agora. Tente novamente.")
                }
            } finally {
                busy = false
            }
        }
    }

    private suspend fun tryRefreshDevices(c: CloudBackend, uid: String) {
        try {
            refreshDevicesInternal(c, uid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            handleSessionExpired(c, e)
        }
    }

    private suspend fun refreshDevicesInternal(c: CloudBackend, uid: String) {
        devicesLoading = true
        try {
            val list = withContext(Dispatchers.IO) { c.gateway.listDevices(uid) }
            if (session?.uid != uid) return
            devices = list.sortedBy { it.createdAt }
        } finally {
            if (session?.uid == uid) devicesLoading = false
        }
    }

    // ---------------------------------------------------------------- perfis remotos e exportação

    fun refreshRemoteProfiles() {
        val c = cloud ?: return
        val s = session ?: return
        if (!s.emailVerified) { errorMessage = VERIFY_EMAIL_MESSAGE; return }
        scope.launch {
            try {
                refreshRemoteProfilesInternal(c, s.uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!handleSessionExpired(c, e) && session?.uid == s.uid) {
                    errorMessage = friendly(e, "Não foi possível carregar os perfis da nuvem agora.")
                }
            }
        }
    }

    private suspend fun tryRefreshRemote(c: CloudBackend, uid: String) {
        try {
            refreshRemoteProfilesInternal(c, uid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            handleSessionExpired(c, e)
        }
    }

    private suspend fun refreshRemoteProfilesInternal(c: CloudBackend, uid: String) {
        remoteProfilesLoading = true
        try {
            val list = withContext(Dispatchers.IO) { c.gateway.listProfiles(uid) }
            if (session?.uid != uid) return
            remoteProfiles = list.filter { !it.deleted && it.payload is CloudPayload.ProfileName }
        } finally {
            if (session?.uid == uid) remoteProfilesLoading = false
        }
    }

    // ---------------------------------------------------------------- restauração em aparelho sem perfis

    /**
     * Consulta a nuvem e monta a lista de perfis da conta que podem ser restaurados neste
     * aparelho (usada quando não há perfis locais, como após uma instalação limpa). Não
     * cria nem vincula nada até [restoreCloudProfiles].
     */
    fun loadRestoreProfiles(force: Boolean = false) {
        val c = cloud ?: return
        val s = session ?: return
        if (!s.emailVerified) return
        if (restoring) return
        val uid = s.uid
        if (!force && (restoreLoading || restoreLoadedUid == uid)) return
        restoreLoadJob?.cancel()
        restoreError = null
        restoreNotice = null
        restoreLoading = true
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                val remote = withContext(Dispatchers.IO) { c.gateway.listProfiles(uid) }
                if (session?.uid != uid || deleting) return@launch
                val localIds = withContext(Dispatchers.IO) {
                    runCatching { users.knownIds().toSet() }.getOrDefault(emptySet())
                }
                if (session?.uid != uid || deleting) return@launch
                restoreCandidates = CloudRestorePlanner.candidates(remote, localIds)
                restoreLoadedUid = uid
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!handleSessionExpired(c, e) && session?.uid == uid && !deleting) {
                    restoreError = friendly(
                        e,
                        "Não foi possível verificar os perfis na nuvem agora. Tente novamente.",
                    )
                }
            } finally {
                if (restoreLoadJob === self) {
                    restoreLoadJob = null
                    if (session?.uid == uid) restoreLoading = false
                }
            }
        }
        restoreLoadJob = job
        job.start()
    }

    /**
     * Restaura da nuvem os perfis indicados (ou todos os candidatos): cria os perfis locais
     * com o mesmo UUID e baixa histórico, lista, avaliações, trailers e preferências.
     * PIN nunca é copiado da nuvem; o perfil restaurado nasce sem PIN.
     */
    fun restoreCloudProfiles(ids: Collection<String> = restoreCandidates.map { it.profileId }) {
        val c = cloud ?: run { restoreError = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { restoreError = "Entre na sua conta para restaurar perfis."; return }
        if (!s.emailVerified) { restoreError = VERIFY_EMAIL_MESSAGE; return }
        if (restoring || busy || restoreLoading) return
        if (deleting || migrating || migrationConfirming || migrationState?.hasPending == true) {
            restoreError = "Aguarde a migração de perfis terminar antes de restaurar."
            return
        }
        val wanted = ids.filter { ProfileIdentity.isValidId(it) }.distinct()
        if (wanted.isEmpty()) {
            restoreError = "Selecione pelo menos um perfil para restaurar."
            return
        }
        val uid = s.uid
        restoreError = null
        restoreNotice = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            busy = true
            restoring = true
            var restored = 0
            val restoredIds = LinkedHashSet<String>()
            val failures = LinkedHashSet<String>()
            var aborted = false
            try {
                mutex.withLock {
                    if (session?.uid != uid || deleting) { aborted = true; return@withLock }
                    // Dispositivo revogado não pode gravar nada (checagem antes de qualquer escrita).
                    if (!syncDevicesAndCheckRevoked(c, uid)) { aborted = true; return@withLock }
                    if (session?.uid != uid || deleting) { aborted = true; return@withLock }
                    for (remoteId in wanted) {
                        if (session?.uid != uid || deleting) { aborted = true; break }
                        when (val outcome = importOneLocked(c, uid, remoteId)) {
                            is ImportOutcome.Done -> {
                                restoredIds += remoteId
                                if (outcome.created) restored++
                                outcome.warning?.let { failures += it }
                            }
                            is ImportOutcome.Failed -> failures += outcome.message
                            ImportOutcome.Aborted -> { aborted = true; break }
                        }
                    }
                    if (!aborted) refreshCounts(uid)
                }
                if (!aborted && session?.uid == uid && !deleting) {
                    tryRefreshRemote(c, uid)
                    tryRefreshDevices(c, uid)
                }
                if (session?.uid == uid && !deleting) {
                    if (restoredIds.isNotEmpty()) {
                        restoreCandidates = restoreCandidates.filterNot { it.profileId in restoredIds }
                    }
                    if (restored > 0) {
                        restoreNotice = if (restored == 1) {
                            "Perfil restaurado da nuvem."
                        } else {
                            "$restored perfis restaurados da nuvem."
                        }
                        statusMessage = restoreNotice
                        onNotice(restoreNotice!!)
                        restoredIds.forEach { onProfileImported(it) }
                        onProfilesChanged()
                    }
                    if (failures.isNotEmpty()) {
                        restoreError = when {
                            restored > 0 -> "Alguns perfis não puderam ser restaurados: ${failures.first()}"
                            failures.size == 1 -> failures.first()
                            else -> "${failures.size} perfis não puderam ser restaurados. ${failures.first()}"
                        }
                        errorMessage = restoreError
                        syncFailure = CloudSyncFailure.ERROR
                    } else if (restored > 0) {
                        errorMessage = null
                        syncFailure = null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!handleSessionExpired(c, e) && session?.uid == uid && !deleting) {
                    restoreError = friendly(e, "Não foi possível restaurar os perfis agora. Tente novamente.")
                    errorMessage = restoreError
                }
            } finally {
                if (restoreJob === self) restoreJob = null
                restoring = false
                busy = false
            }
        }
        restoreJob = job
        job.start()
    }

    private sealed interface ImportOutcome {
        data class Done(
            val created: Boolean,
            val applied: Boolean,
            val pushed: Int,
            val pulled: Int,
            val warning: String?,
        ) : ImportOutcome
        data class Failed(val message: String) : ImportOutcome
        data object Aborted : ImportOutcome
    }

    /**
     * Importa (ou atualiza) um perfil remoto mantendo o UUID. Cria um registro local vazio
     * com o UUID remoto e roda o motor de sync; se o sync falhar, desfaz o registro criado.
     * Recusa UUID já vinculado a outra conta neste aparelho.
     *
     * O chamador precisa estar com [mutex] adquirido e sessão/UID já validados.
     */
    private suspend fun importOneLocked(c: CloudBackend, uid: String, remoteId: String): ImportOutcome {
        if (session?.uid != uid || deleting) return ImportOutcome.Aborted
        val owners = withContext(Dispatchers.IO) { storage.linkedAccountsForProfile(remoteId) }
        if (owners.any { it != uid }) {
            return ImportOutcome.Failed("Este perfil já está vinculado a outra conta neste aparelho.")
        }
        var createdNow = false
        var createdName: String? = null
        try {
            var localName = withContext(Dispatchers.IO) { users.nameFor(remoteId) }
            if (localName != null) {
                if (remoteId in pendingMigrationIds) {
                    return ImportOutcome.Failed("Conclua ou cancele a migração deste perfil antes de importá-lo.")
                }
                // Um perfil local existente protegido por PIN só pode receber dados da
                // nuvem quando ELE é o perfil ativo (desbloqueado) no momento do uso —
                // revalida dentro do mutex, nunca confia em parâmetro capturado.
                if (ProfilePrefs.hasPin(localName) &&
                    runCatching { currentProfileId() }.getOrNull() != remoteId
                ) {
                    return ImportOutcome.Failed("Desbloqueie esse perfil para importar os dados da nuvem nele.")
                }
                // Perfil local existente só é importado quando é logicamente igual ao
                // remoto (SAME). Conflito/exclusão/ausência remota nunca sobrescreve
                // nem cria vínculo silencioso: isso é papel da migração consentida.
                val snap = withContext(Dispatchers.IO) { service.snapshot(remoteId) }
                    ?: return ImportOutcome.Failed("Perfil não encontrado neste aparelho.")
                val localProfile = withContext(Dispatchers.IO) {
                    CloudMigrationLocalProfile(
                        profileId = remoteId,
                        snapshot = snap,
                        hasPin = runCatching { ProfilePrefs.hasPin(snap.name) }.getOrDefault(true),
                        linkedAccounts = runCatching { storage.linkedAccountsForProfile(remoteId) }
                            .getOrDefault(emptySet()),
                    )
                }
                if (localProfile.linkedAccounts.any { it != uid }) {
                    return ImportOutcome.Failed("Este perfil já está vinculado a outra conta neste aparelho.")
                }
                val remoteSnap = withContext(Dispatchers.IO) { c.gateway.pullProfile(uid, remoteId) }
                when (CloudMigrationPlanner.classify(uid, localProfile, remoteSnap)) {
                    CloudMigrationClass.SAME -> Unit
                    CloudMigrationClass.CONFLICT -> {
                        return ImportOutcome.Failed(
                            "Esse perfil já existe neste aparelho com dados diferentes. Nada foi alterado.",
                        )
                    }
                    CloudMigrationClass.REMOTE_DELETED -> {
                        return ImportOutcome.Failed("Esse perfil foi excluído na nuvem e não será restaurado.")
                    }
                    CloudMigrationClass.LINKED_OTHER_ACCOUNT -> {
                        return ImportOutcome.Failed("Este perfil já está vinculado a outra conta neste aparelho.")
                    }
                    CloudMigrationClass.NEW -> {
                        return ImportOutcome.Failed("Não encontrei esse perfil na nuvem.")
                    }
                }
            }
            if (localName == null) {
                val rec = withContext(Dispatchers.IO) {
                    val list = runCatching { c.gateway.listProfiles(uid) }.getOrNull()
                    list?.firstOrNull { it.ref.key == remoteId && !it.deleted }
                        ?: c.gateway.pullProfile(uid, remoteId).profile?.takeIf { !it.deleted }
                } ?: return ImportOutcome.Failed("Não encontrei esse perfil na nuvem.")
                val remoteName = (rec.payload as? CloudPayload.ProfileName)?.name
                    ?.let { ProfileIdentity.normalizeName(it) }.orEmpty()
                if (ProfileIdentity.nameError(remoteName) != null) {
                    return ImportOutcome.Failed("O nome desse perfil na nuvem não é válido neste aparelho.")
                }
                if (withContext(Dispatchers.IO) { users.knownIds().size } >= UserStore.MAX_PROFILES) {
                    return ImportOutcome.Failed(
                        "Você já tem 5 perfis neste aparelho. Exclua um perfil antes de importar.",
                    )
                }
                val clash = withContext(Dispatchers.IO) {
                    val target = ProfileIdentity.nameKey(remoteName)
                    users.knownUsers().any { ProfileIdentity.nameKey(it) == target }
                }
                if (clash) {
                    return ImportOutcome.Failed(
                        "Já existe neste aparelho um perfil chamado “$remoteName”. Renomeie-o antes de importar.",
                    )
                }
                val ok = withContext(Dispatchers.IO) {
                    users.importProfile(remoteId, remoteName, UserData(name = remoteName, profileId = remoteId))
                }
                if (!ok) return ImportOutcome.Failed("Não foi possível criar o perfil neste aparelho.")
                createdName = remoteName
                createdNow = true
            }
            val res = try {
                service.syncProfile(c.gateway, uid, remoteId, "device")
            } catch (e: CancellationException) {
                if (createdNow) {
                    withContext(NonCancellable) { rollbackImport(uid, remoteId, createdName) }
                    createdNow = false
                    createdName = null
                }
                throw e
            } catch (e: Throwable) {
                if (createdNow) {
                    rollbackImport(uid, remoteId, createdName)
                    createdNow = false
                    createdName = null
                }
                if (handleSessionExpired(c, e)) return ImportOutcome.Aborted
                return ImportOutcome.Failed(
                    friendly(e, "Não foi possível importar o perfil agora. Tente novamente."),
                )
            }
            if (res == null || res.outcome.detached) {
                if (createdNow) {
                    rollbackImport(uid, remoteId, createdName)
                    createdNow = false
                    createdName = null
                }
                return ImportOutcome.Failed(
                    if (res?.outcome?.detached == true) {
                        "Esse perfil foi removido da nuvem."
                    } else {
                        "Não foi possível importar o perfil agora."
                    },
                )
            }
            // Não aplicou os dados locais e ainda deixou aviso: é falha, não restauração.
            val warning = res.warning
            if (!res.applied && warning != null) {
                if (createdNow) {
                    rollbackImport(uid, remoteId, createdName)
                    createdNow = false
                    createdName = null
                }
                return ImportOutcome.Failed(warning)
            }
            val linked = withContext(Dispatchers.IO) { storage.linkProfile(uid, remoteId) }
            if (!linked) {
                if (createdNow) {
                    rollbackImport(uid, remoteId, createdName)
                    createdNow = false
                    createdName = null
                }
                return ImportOutcome.Failed("Este perfil já está vinculado a outra conta neste aparelho.")
            }
            val created = createdNow
            createdNow = false
            createdName = null
            linkedCache = linkedCache + remoteId
            val tally = SyncTally()
            handleResult(uid, res, tally)
            lastSyncAt = maxOf(lastSyncAt, System.currentTimeMillis())
            retryAttempt = 0
            return ImportOutcome.Done(
                created = created,
                applied = res.applied,
                pushed = tally.pushed,
                pulled = tally.pulled,
                warning = res.warning,
            )
        } catch (e: CancellationException) {
            if (createdNow) {
                withContext(NonCancellable) {
                    val stillLinked = withContext(Dispatchers.IO) {
                        runCatching { remoteId in storage.linkedProfiles(uid) }.getOrDefault(false)
                    }
                    if (!stillLinked) rollbackImport(uid, remoteId, createdName)
                }
                createdNow = false
                createdName = null
            }
            throw e
        } catch (e: Throwable) {
            if (createdNow) {
                val stillLinked = withContext(Dispatchers.IO) {
                    runCatching { remoteId in storage.linkedProfiles(uid) }.getOrDefault(false)
                }
                if (!stillLinked) rollbackImport(uid, remoteId, createdName)
            }
            if (handleSessionExpired(c, e)) return ImportOutcome.Aborted
            return ImportOutcome.Failed(friendly(e, "Não foi possível importar o perfil agora. Tente novamente."))
        }
    }

    /**
     * Importa (ou atualiza) um perfil remoto mantendo o UUID. Cria um registro local vazio
     * com o UUID remoto e roda o motor de sync; se o sync falhar, desfaz o registro criado.
     * Recusa UUID já vinculado a outra conta neste aparelho.
     */
    fun importProfile(remoteId: String) {
        val c = cloud ?: run { errorMessage = UNAVAILABLE_MESSAGE; return }
        val s = session ?: run { errorMessage = "Entre na sua conta para importar perfis."; return }
        if (!s.emailVerified) { errorMessage = VERIFY_EMAIL_MESSAGE; return }
        if (!ProfileIdentity.isValidId(remoteId)) { errorMessage = "Perfil remoto inválido."; return }
        if (busy) return
        if (deleting || migrating || migrationConfirming) {
            errorMessage = "Aguarde a migração de perfis terminar antes de importar."
            return
        }
        scope.launch {
            busy = true
            errorMessage = null
            val uid = s.uid
            try {
                mutex.withLock {
                    if (session?.uid != uid || deleting) return@withLock
                    // Dispositivo revogado não pode importar/gravar nada (checagem antes de qualquer escrita).
                    if (!syncDevicesAndCheckRevoked(c, uid)) return@withLock
                    if (session?.uid != uid || deleting) return@withLock
                    when (val outcome = importOneLocked(c, uid, remoteId)) {
                        is ImportOutcome.Done -> {
                            refreshCounts(uid)
                            val applyWarning = outcome.warning
                            if (applyWarning != null) {
                                errorMessage = applyWarning
                                syncFailure = CloudSyncFailure.ERROR
                                statusMessage = null
                            } else {
                                errorMessage = null
                                syncFailure = null
                                statusMessage = if (outcome.pushed == 0 && outcome.pulled == 0) {
                                    "Tudo sincronizado."
                                } else {
                                    "Sincronizado: ${outcome.pushed} enviado(s), ${outcome.pulled} recebido(s)."
                                }
                            }
                            if (outcome.created) {
                                onProfileImported(remoteId)
                                onNotice("Perfil importado da nuvem.")
                            } else if (outcome.applied) {
                                onNotice("Perfil atualizado pela nuvem.")
                            }
                            onProfilesChanged()
                        }
                        is ImportOutcome.Failed -> errorMessage = outcome.message
                        ImportOutcome.Aborted -> Unit
                    }
                }
                if (session?.uid == uid && !deleting) {
                    tryRefreshRemote(c, uid)
                    tryRefreshDevices(c, uid)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!handleSessionExpired(c, e)) {
                    errorMessage = friendly(e, "Não foi possível importar o perfil agora. Tente novamente.")
                }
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
        // Só o perfil ativo pode ser exportado; se um chamador pedir outro UUID, nada local
        // desse perfil (nem conflitos) é incluído.
        val current = runCatching { currentProfileId() }.getOrNull()
        // Sem perfil ativo não há exportação de perfil (nem por UUID arbitrário do chamador).
        val active = (profileId ?: current)
            ?.takeIf { current != null && ProfileIdentity.isValidId(it) && it == current }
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
        // Apenas conflitos arquivados do perfil ativo (nunca de outros perfis/contas).
        root.put("conflicts", if (active != null) storage.conflictsJson(active, s?.uid) else JSONArray())
        return root.toString(2)
    }

    /**
     * Atualiza os perfis remotos (quando online) e gera a exportação com leitura fresca.
     * Deve ser chamado na thread principal; a gravação pesada roda em [Dispatchers.IO].
     * Falha de rede não impede exportar o que já está local/cacheado.
     */
    suspend fun exportJsonFresh(profileId: String? = null): String {
        val c = cloud
        val uid = session?.uid
        if (c != null && uid != null && !deleting && isCloudReady()) {
            runCatching { tryRefreshRemote(c, uid) }
        }
        return withContext(Dispatchers.IO) { exportJson(profileId) }
    }

    // ---------------------------------------------------------------- sincronização

    /** Chamado pela UI (botão "Sincronizar agora"): força lista remota e todos os perfis. */
    fun syncNow() {
        if (cloud == null) { errorMessage = UNAVAILABLE_MESSAGE; return }
        if (session == null) { errorMessage = "Entre na sua conta para sincronizar."; return }
        if (!requireVerifiedForCloud()) return
        if (deleting) return
        retryAttempt = 0
        retryJob?.cancel()
        retryJob = null
        foregroundJob?.cancel()
        foregroundJob = scope.launch { performSync(manual = true) }
    }

    /** Chamado ao voltar para o app (MainActivity onStart/onResume). */
    fun onForeground() {
        if (cloud == null || session == null) return
        if (!isCloudReady()) return
        retryAttempt = 0
        retryJob?.cancel()
        retryJob = null
        requestSyncAll(350L)
        if (migrationState?.hasPending == true && !migrating && !migrationLoading && !migrationConfirming) {
            resumeMigration()
        }
    }

    /**
     * Alteração local (UserData ou prefs allowlist) de um perfil. Só agenda sync se o perfil
     * estiver vinculado à conta atual; debounce de [DEBOUNCE_MS] por perfil. Perfis com
     * migração PENDING são do worker de migração (não dispara sync avulso).
     */
    fun onLocalDataChanged(profileId: String) {
        if (profileId.isBlank()) return
        if (cloud == null) return
        if (!isCloudReady()) return
        val uid = session?.uid ?: return
        if (profileId in pendingMigrationIds) return
        if (profileId !in linkedCache) return
        localChangeSeq++
        pendingLocalChanges = true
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
     * perfil inteiro) na próxima sincronização de cada conta vinculada. Se o perfil tinha
     * migração PENDING, o item é marcado FAILED/local_missing (nunca fica pendurado).
     */
    fun onLocalProfileDeleted(profileId: String) {
        if (profileId.isBlank()) return
        synchronized(debounceLock) {
            debounceJobs.remove(profileId)?.cancel()
        }
        linkedCache = linkedCache - profileId
        val c = cloud
        val uid = session?.uid
        scope.launch {
            if (c != null && uid != null && profileId in pendingMigrationIds) {
                val updated = mutex.withLock {
                    runCatching { migrationEngine(c).markLocalMissing(uid, profileId) }.getOrNull()
                }
                if (updated != null && session?.uid == uid) {
                    applyMigrationState(uid, updated)
                    onProfilesChanged()
                    if (!deleting && !migrating && !migrationLoading) {
                        refreshMigrationOffer(clearError = false)
                    }
                }
            }
            // Persistência da fila de tombstones em Dispatchers.IO (nunca commit de disco na
            // thread principal), serializada com exclusão de conta e antes de agendar o sync.
            withContext(Dispatchers.IO) {
                mutex.withLock {
                    if (!deleting) runCatching { storage.onLocalProfileDeleted(profileId) }
                }
            }
            refreshCounts(session?.uid)
            if (c != null && session != null && !deleting) requestSyncAll(150L)
        }
    }

    private fun requestSyncAll(delayMs: Long = 0L) {
        if (cloud == null || session == null || deleting) return
        if (!isCloudReady()) return
        foregroundJob?.cancel()
        foregroundJob = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (session != null && !deleting && isCloudReady()) performSync(manual = false)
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
            if (session != null && isCloudReady()) performSync(manual = false)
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
        if (session?.uid != uid || deleting || !isCloudReady()) return
        if (profileId in pendingMigrationIds) return
        val seqAtStart = localChangeSeq
        mutex.withLock {
            if (session?.uid != uid || deleting || !isCloudReady()) return
            if (profileId in pendingMigrationIds) return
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
                val applyWarning = res.warning?.takeIf { !res.applied }
                if (applyWarning != null) {
                    // A nuvem respondeu, mas nada pôde ser aplicado neste aparelho: não
                    // anunciar "Tudo sincronizado" nem limpar o aviso.
                    errorMessage = applyWarning
                    syncFailure = CloudSyncFailure.ERROR
                    statusMessage = null
                    retryJob?.cancel()
                    retryJob = null
                } else {
                    errorMessage = null
                    syncFailure = null
                    retryAttempt = 0
                    val currentJob = currentCoroutineContext()[Job]
                    if (retryJob !== currentJob) retryJob?.cancel()
                    retryJob = null
                    if (localChangeSeq == seqAtStart) pendingLocalChanges = false
                    if (tally.pushed > 0 || tally.pulled > 0) {
                        statusMessage = "Sincronizado: ${tally.pushed} enviado(s), ${tally.pulled} recebido(s)."
                    } else if (pendingMigrationIds.isEmpty() && !pendingLocalChanges) {
                        statusMessage = "Tudo sincronizado."
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (session?.uid == uid || (e as? CloudException)?.code == "session_expired") {
                    handleSyncFailure(c, uid, e)
                }
            } finally {
                syncing = false
            }
        }
    }

    /** Classifica a falha do ciclo: sessão expirada, sem conexão (com retry) ou erro permanente. */
    private suspend fun handleSyncFailure(c: CloudBackend, uid: String, e: Throwable) {
        val code = (e as? CloudException)?.code
        if (handleSessionExpired(c, e)) return
        if (session?.uid != uid) return
        val transient = isTransientSyncError(e)
        val msg = (e as? CloudException)?.userMessage
        if (msg != null) errorMessage = msg
        refreshCounts(uid)
        if (transient) {
            syncFailure = CloudSyncFailure.OFFLINE
            statusMessage = OFFLINE_MESSAGE
            scheduleRetry()
        } else {
            syncFailure = CloudSyncFailure.ERROR
            // Nunca dizer "será sincronizado depois" para erro permanente.
            statusMessage = null
            retryJob?.cancel()
            retryJob = null
        }
    }

    private suspend fun performSync(manual: Boolean) {
        val c = cloud ?: return
        val s = session ?: return
        if (deleting || !isCloudReady()) return
        val uid = s.uid
        val seqAtStart = localChangeSeq
        mutex.withLock {
            if (session?.uid != uid || deleting || !isCloudReady()) return
            syncing = true
            if (manual) errorMessage = null
            var applyWarning: String? = null
            try {
                if (!syncDevicesAndCheckRevoked(c, uid)) return
                val tally = SyncTally()
                // 1) Exclusões pendentes primeiro (tombstone remoto do perfil inteiro).
                val pending = withContext(Dispatchers.IO) { storage.pendingDeletions(uid) }
                for (pid in pending) {
                    if (session?.uid != uid || deleting) return
                    processPendingDeletion(c, uid, pid)
                }
                // 2) Perfis vinculados à conta. Perfis com migração PENDING ficam com o
                // worker de migração (evita sync duplicado/antecipado antes da confirmação).
                val linked = withContext(Dispatchers.IO) { storage.linkedProfiles(uid) }
                for (pid in linked) {
                    if (session?.uid != uid || deleting) return
                    if (pid in pendingMigrationIds) continue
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
                        // Falha de leitura local NÃO é exclusão: jamais apagar o remoto por isso.
                        errorMessage = "Não foi possível ler um perfil neste aparelho. Nada foi apagado na nuvem."
                        continue
                    }
                    handleResult(uid, res, tally)
                    if (!res.applied && res.warning != null) applyWarning = res.warning
                }
                // Exclusões enfileiradas durante o ciclo (perfis locais ausentes).
                val pendingAfter = withContext(Dispatchers.IO) { storage.pendingDeletions(uid) }
                for (pid in pendingAfter - pending) {
                    if (session?.uid != uid || deleting) return
                    processPendingDeletion(c, uid, pid)
                }
                if (tally.applied) onProfilesChanged()
                lastSyncAt = maxOf(lastSyncAt, System.currentTimeMillis())
                refreshCounts(uid)
                // Sempre atualiza a lista remota: perfis criados em outro aparelho aparecem
                // também após um ciclo automático (foreground/retry), não só no botão manual.
                tryRefreshRemote(c, uid)
                if (applyWarning != null) {
                    errorMessage = applyWarning
                    syncFailure = CloudSyncFailure.ERROR
                    statusMessage = null
                    retryJob?.cancel()
                    retryJob = null
                } else {
                    // Um erro de leitura local não é apagado por um ciclo que não visitou o perfil.
                    if (errorMessage == null) {
                        syncFailure = null
                    }
                    retryAttempt = 0
                    val currentJob = currentCoroutineContext()[Job]
                    if (retryJob !== currentJob) retryJob?.cancel()
                    retryJob = null
                    if (localChangeSeq == seqAtStart) pendingLocalChanges = false
                    if (tally.pushed > 0 || tally.pulled > 0) {
                        statusMessage = "Sincronizado: ${tally.pushed} enviado(s), ${tally.pulled} recebido(s)."
                    } else if (pendingMigrationIds.isEmpty() && !pendingLocalChanges) {
                        statusMessage = "Tudo sincronizado."
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (session?.uid == uid || (e as? CloudException)?.code == "session_expired") {
                    handleSyncFailure(c, uid, e)
                }
            } finally {
                syncing = false
            }
        }
    }

    private suspend fun processPendingDeletion(c: CloudBackend, uid: String, profileId: String) {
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
    private suspend fun syncDevicesAndCheckRevoked(c: CloudBackend, uid: String): Boolean {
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
        // Pode ser chamado de dentro do próprio job de debounce (sync incremental) ou do
        // job de migração: não podemos cancelar o job corrente antes de publicar
        // estado/aviso, sob pena de interromper refreshCounts/signOut e pular errorMessage.
        val currentJob = currentCoroutineContext()[Job]
        cancelAllSyncJobs(except = currentJob)
        cancelMigrationJobs(except = currentJob)
        clearMigrationMemory()
        clearRestoreState()
        session = null
        linkedCache = emptySet()
        remoteProfiles = emptyList()
        devices = emptyList()
        remoteProfilesLoading = false
        devicesLoading = false
        errorMessage = REVOKED_MESSAGE
        statusMessage = null
        refreshCounts(null)
        onNotice(REVOKED_MESSAGE)
    }

    /**
     * Sessão expirada/inválida na conta (token revogado/expirado ou conta removida):
     * encerra a sessão local com aviso explícito, em vez de insistir em retry infinito.
     */
    private suspend fun signedOutByExpiration() {
        val currentJob = currentCoroutineContext()[Job]
        cancelAllSyncJobs(except = currentJob)
        cancelMigrationJobs(except = currentJob)
        clearMigrationMemory()
        clearRestoreState()
        session = null
        linkedCache = emptySet()
        remoteProfiles = emptyList()
        devices = emptyList()
        remoteProfilesLoading = false
        devicesLoading = false
        pendingLocalChanges = false
        syncFailure = CloudSyncFailure.SESSION_EXPIRED
        statusMessage = null
        errorMessage = SESSION_EXPIRED_MESSAGE
        refreshCounts(null)
        onNotice(SESSION_EXPIRED_MESSAGE)
    }

    /**
     * Trata erro de sessão expirada vindo de qualquer chamada à nuvem. Retorna true se
     * tratou (e o chamador não deve exibir outra mensagem).
     */
    private suspend fun handleSessionExpired(c: CloudBackend, e: Throwable): Boolean {
        if ((e as? CloudException)?.code != "session_expired") return false
        signedOutByExpiration()
        withContext(Dispatchers.IO) { runCatching { c.auth.signOut() } }
        return true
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
        deleting = false
        migrationConfirming = false
        cancelAllSyncJobs()
        cancelMigrationJobs()
        clearMigrationMemory()
        clearRestoreState()
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                retryAttempt = 0
                scope.launch {
                    if (session != null && !deleting) {
                        requestSyncAll(300L)
                        if (migrationState?.hasPending == true && !migrating && !migrationLoading && !migrationConfirming) {
                            resumeMigration()
                        }
                    }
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

    /** Limpa mensagens do onboarding para não vazarem para a tela de conta depois de sair do fluxo. */
    fun clearOnboardingMessages() {
        errorMessage = null
        statusMessage = null
        restoreError = null
        restoreNotice = null
        migrationError = null
        migrationNotice = null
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
        const val VERIFY_EMAIL_MESSAGE =
            "Confirme seu e-mail para ativar a sincronização na nuvem. Abra o link de confirmação enviado por e-mail."
        const val SESSION_EXPIRED_MESSAGE =
            "Sua sessão expirou. Entre novamente para continuar sincronizando."
        const val GENERIC_RESET_MESSAGE =
            "Se houver uma conta com esse e-mail, enviaremos um link para redefinir a senha."
        private const val OFFLINE_MESSAGE =
            "Sem conexão ou serviço indisponível. As alterações continuam salvas neste aparelho e serão sincronizadas depois."
        private val TRANSIENT_SYNC_ERRORS = setOf(
            "network",
            "unavailable",
            "too_many_requests",
            "server_error",
        )
        private val RETRY_DELAYS = longArrayOf(15_000L, 30_000L, 60_000L, 120_000L, 300_000L)
    }
}
