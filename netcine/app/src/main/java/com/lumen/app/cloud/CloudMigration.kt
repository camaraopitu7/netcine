package com.lumen.app.cloud

import com.lumen.app.ProfileIdentity
import kotlinx.coroutines.CancellationException

/** Classificação de um perfil local em relação ao mesmo UUID na conta. */
enum class CloudMigrationClass {
    NEW,
    SAME,
    CONFLICT,
    REMOTE_DELETED,
    LINKED_OTHER_ACCOUNT,
}

/** Estado de cada perfil selecionado para migração. */
enum class CloudMigrationItemStatus {
    PENDING,
    DONE,
    CONFLICT,
    FAILED,
    CANCELLED,
}

/** Resumo amigável dos dados que serão levados (nunca inclui PIN/avatar/buscas). */
data class CloudMigrationSummary(
    val historyCount: Int,
    val savedCount: Int,
    val ratingCount: Int,
    val trailerCount: Int,
) {
    companion object {
        fun from(snapshot: LocalProfileSnapshot): CloudMigrationSummary = CloudMigrationSummary(
            historyCount = snapshot.userData.history.size,
            savedCount = snapshot.userData.list.size,
            ratingCount = snapshot.userData.ratings.size,
            trailerCount = snapshot.userData.trailers.size,
        )
    }
}

/** Perfil local visto pelo planejador (sem PIN/hash: apenas o booleano [hasPin]). */
data class CloudMigrationLocalProfile(
    val profileId: String,
    val snapshot: LocalProfileSnapshot,
    val hasPin: Boolean,
    /** UIDs aos quais este perfil já está vinculado neste aparelho. */
    val linkedAccounts: Set<String>,
)

/** Candidato exibido na oferta de migração. */
data class CloudMigrationCandidate(
    val profileId: String,
    val name: String,
    val hasPin: Boolean,
    /** Sem PIN ou PIN autorizado individualmente nesta sessão. */
    val unlocked: Boolean,
    val classification: CloudMigrationClass,
    val selectable: Boolean,
    val summary: CloudMigrationSummary,
    val remoteName: String? = null,
)

data class CloudMigrationOffer(
    val candidates: List<CloudMigrationCandidate>,
    val state: CloudMigrationState?,
)

data class CloudMigrationItem(
    val profileId: String,
    val name: String,
    val classification: CloudMigrationClass,
    val status: CloudMigrationItemStatus = CloudMigrationItemStatus.PENDING,
    val lastError: String? = null,
    val updatedAt: Long = 0L,
)

data class CloudMigrationState(
    val uid: String,
    val items: List<CloudMigrationItem>,
    val createdAt: Long,
    val updatedAt: Long,
    val schemaVersion: Int = 1,
) {
    val pending: List<CloudMigrationItem>
        get() = items.filter { it.status == CloudMigrationItemStatus.PENDING }

    val hasPending: Boolean get() = pending.isNotEmpty()
    val isFinished: Boolean get() = !hasPending
}

/** Persistência por UID (implementada por AndroidCloudStorage e fake JVM). */
interface CloudMigrationStateStore {
    fun loadMigrationState(uid: String): CloudMigrationState?
    fun saveMigrationState(uid: String, state: CloudMigrationState): Boolean
    fun clearMigrationState(uid: String): Boolean
}

enum class CloudMigrationLinkResult { LINKED, OTHER_ACCOUNT, STORAGE_FAILED }

/** Porta local usada pelo motor puro; o adapter Android resolve UserStore/ProfilePrefs/storage. */
interface CloudMigrationLocalPort {
    suspend fun listProfiles(): List<CloudMigrationLocalProfile>
    suspend fun linkProfile(uid: String, profileId: String): CloudMigrationLinkResult
    suspend fun unlinkProfile(uid: String, profileId: String): Boolean
    suspend fun backup(profileId: String, snapshot: LocalProfileSnapshot)
    suspend fun hasBackup(profileId: String): Boolean
    suspend fun loadState(uid: String): CloudMigrationState?
    suspend fun saveState(uid: String, state: CloudMigrationState): Boolean
    suspend fun clearState(uid: String): Boolean
}

sealed interface CloudMigrationSyncResult {
    data class Done(val pushed: Int, val pulled: Int) : CloudMigrationSyncResult
    data object Detached : CloudMigrationSyncResult
    data object LocalMissing : CloudMigrationSyncResult
}

data class CloudMigrationRejection(
    val profileId: String,
    val name: String?,
    /** Código curto sanitizado (nunca mensagem crua de exceção). */
    val code: String,
)

sealed interface CloudMigrationConfirmResult {
    data class Accepted(val state: CloudMigrationState) : CloudMigrationConfirmResult
    data class Rejected(val rejections: List<CloudMigrationRejection>) : CloudMigrationConfirmResult
    data object PersistenceFailed : CloudMigrationConfirmResult
}

data class CloudMigrationRunResult(
    val state: CloudMigrationState?,
    /** true quando o lote parou por falha transitória de rede/serviço. */
    val pausedOffline: Boolean = false,
    val lastError: String? = null,
)

/** Classificação, igualdade lógica, resumo e códigos de erro permitidos. */
object CloudMigrationPlanner {

    private val ALLOWED_ERRORS = setOf(
        "offline",
        "conflict",
        "remote_deleted",
        "local_missing",
        "other_account",
        "backup_failed",
        "sync_failed",
        "pin_required",
    )

    fun sanitizeError(code: String?): String? =
        code?.takeIf { it in ALLOWED_ERRORS }

    fun summary(snapshot: LocalProfileSnapshot): CloudMigrationSummary =
        CloudMigrationSummary.from(snapshot)

    /**
     * Classifica o perfil local contra o snapshot remoto do mesmo UUID.
     * Não altera nenhum estado e nunca inclui PIN/avatar/buscas.
     */
    fun classify(
        uid: String,
        local: CloudMigrationLocalProfile,
        remote: RemoteProfileSnapshot,
    ): CloudMigrationClass {
        if (local.linkedAccounts.any { it != uid }) return CloudMigrationClass.LINKED_OTHER_ACCOUNT

        val profileRec = remote.profile
        if (profileRec == null) {
            val hasOrphans = remote.items.values.any { it.ref.kind != CloudItemKind.PROFILE && isLive(it) }
            return if (hasOrphans) CloudMigrationClass.CONFLICT else CloudMigrationClass.NEW
        }
        if (profileRec.ref.kind != CloudItemKind.PROFILE || profileRec.ref.key != local.profileId) {
            return CloudMigrationClass.CONFLICT
        }
        if (profileRec.deleted) return CloudMigrationClass.REMOTE_DELETED

        val payload = profileRec.payload
        if (payload !is CloudPayload.ProfileName) return CloudMigrationClass.CONFLICT
        val remoteName = ProfileIdentity.normalizeName(payload.name)
        if (ProfileIdentity.nameError(remoteName) != null) return CloudMigrationClass.CONFLICT

        return if (logicalEquals(local.snapshot, remote)) {
            CloudMigrationClass.SAME
        } else {
            CloudMigrationClass.CONFLICT
        }
    }

    private fun isLive(record: CloudRecord): Boolean =
        !record.deleted && record.payload != null

    /**
     * Igualdade lógica entre o snapshot local e os registros vivos do snapshot remoto.
     * O nome do perfil faz parte do estado; tombstones remotos são consistentes quando
     * o ref não está vivo localmente. Ignora `updatedAt` do servidor.
     */
    fun logicalEquals(localSnapshot: LocalProfileSnapshot, remote: RemoteProfileSnapshot): Boolean {
        val localItems = CloudCodec.localItems(localSnapshot)
        val remoteLive = LinkedHashMap<CloudItemRef, CloudRecord>()
        for ((ref, rec) in remote.items) {
            if (isLive(rec)) remoteLive[ref] = rec
        }
        val remoteProfile = remote.profile
        if (remoteProfile != null) {
            if (!isLive(remoteProfile)) return false
            if (remoteProfile.ref.kind == CloudItemKind.PROFILE) remoteLive[remoteProfile.ref] = remoteProfile
        }
        if (localItems.keys != remoteLive.keys) return false
        for ((ref, localPayload) in localItems) {
            val remoteRec = remoteLive[ref] ?: return false
            val remotePayload = remoteRec.payload ?: return false
            if (remotePayload.kind() != ref.kind) return false
            val lf = CloudCodec.fingerprint(ref.kind, false, localPayload)
            val rf = CloudCodec.fingerprint(ref.kind, false, remotePayload)
            if (lf != rf) return false
        }
        return true
    }
}

/**
 * Motor puro da migração consentida. Não conhece Android/Firebase: recebe a porta local,
 * o gateway e a função de sync de um perfil. Cada transição é persistida; o ciclo é
 * idempotente e retomável, nunca apaga dados locais e nunca vincula sem confirmação.
 */
class CloudMigrationEngine(
    private val local: CloudMigrationLocalPort,
    private val gateway: CloudGateway,
    private val sync: suspend (uid: String, profileId: String) -> CloudMigrationSyncResult,
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    /** Monta a oferta consultando o remoto fresco; nunca persiste estado nem vincula. */
    suspend fun plan(uid: String, unlocked: Set<String>): CloudMigrationOffer {
        if (uid.isBlank()) return CloudMigrationOffer(emptyList(), null)
        val profiles = local.listProfiles()
            .filter { it.linkedAccounts.isEmpty() }
            .take(5)
        val state = local.loadState(uid)
        val candidates = ArrayList<CloudMigrationCandidate>(profiles.size)
        for (profile in profiles) {
            val pid = profile.profileId
            val isUnlocked = !profile.hasPin || pid in unlocked
            val remote = gateway.pullProfile(uid, pid)
            val classification = CloudMigrationPlanner.classify(uid, profile, remote)
            val remoteName = remote.profile
                ?.takeIf { !it.deleted }
                ?.payload
                ?.let { it as? CloudPayload.ProfileName }
                ?.name
            candidates += CloudMigrationCandidate(
                profileId = pid,
                name = profile.snapshot.name,
                hasPin = profile.hasPin,
                unlocked = isUnlocked,
                classification = classification,
                selectable = isUnlocked &&
                    (classification == CloudMigrationClass.NEW || classification == CloudMigrationClass.SAME),
                summary = CloudMigrationPlanner.summary(profile.snapshot),
                remoteName = remoteName,
            )
        }
        return CloudMigrationOffer(candidates, state)
    }

    /**
     * Confirma a seleção do usuário com uma nova consulta ao remoto. Se qualquer item
     * selecionado deixou de ser elegível, nada é persistido e nenhum vínculo é criado.
     */
    suspend fun confirm(
        uid: String,
        selectedIds: Set<String>,
        unlocked: Set<String>,
    ): CloudMigrationConfirmResult {
        if (uid.isBlank() || selectedIds.isEmpty()) {
            return CloudMigrationConfirmResult.Rejected(
                listOf(CloudMigrationRejection("", null, "invalid_selection")),
            )
        }

        val existing = local.loadState(uid)
        if (existing != null) {
            val pendingIds = existing.pending.map { it.profileId }.toSet()
            if (existing.hasPending && pendingIds == selectedIds) {
                // Repetição idempotente da confirmação que já foi persistida.
                return CloudMigrationConfirmResult.Accepted(existing)
            }
            return CloudMigrationConfirmResult.Rejected(
                listOf(CloudMigrationRejection("", null, "already_active")),
            )
        }

        val profilesById = local.listProfiles().associateBy { it.profileId }
        val rejections = ArrayList<CloudMigrationRejection>()

        // Valida UUIDs/duplicidade básicos antes de consultar a rede.
        for (pid in selectedIds) {
            if (!ProfileIdentity.isValidId(pid)) {
                rejections += CloudMigrationRejection(pid, null, "invalid_profile")
            }
        }
        if (rejections.isNotEmpty()) return CloudMigrationConfirmResult.Rejected(rejections)

        val accepted = ArrayList<CloudMigrationItem>(selectedIds.size)
        for (pid in selectedIds) {
            val profile = profilesById[pid]
            if (profile == null) {
                rejections += CloudMigrationRejection(pid, null, "local_missing")
                continue
            }
            val name = profile.snapshot.name
            if (profile.linkedAccounts.any { it != uid }) {
                rejections += CloudMigrationRejection(pid, name, "other_account")
                continue
            }
            if (profile.linkedAccounts.contains(uid)) {
                rejections += CloudMigrationRejection(pid, name, "already_linked")
                continue
            }
            if (profile.hasPin && pid !in unlocked) {
                rejections += CloudMigrationRejection(pid, name, "pin_required")
                continue
            }
            val remote = gateway.pullProfile(uid, pid)
            val classification = CloudMigrationPlanner.classify(uid, profile, remote)
            val code = when (classification) {
                CloudMigrationClass.NEW, CloudMigrationClass.SAME -> null
                CloudMigrationClass.CONFLICT -> "conflict"
                CloudMigrationClass.REMOTE_DELETED -> "remote_deleted"
                CloudMigrationClass.LINKED_OTHER_ACCOUNT -> "other_account"
            }
            if (code != null) {
                rejections += CloudMigrationRejection(pid, name, code)
                continue
            }
            accepted += CloudMigrationItem(
                profileId = pid,
                name = name,
                classification = classification,
                status = CloudMigrationItemStatus.PENDING,
                lastError = null,
                updatedAt = now(),
            )
        }

        if (rejections.isNotEmpty()) return CloudMigrationConfirmResult.Rejected(rejections)

        val t = now()
        val state = CloudMigrationState(
            uid = uid,
            items = accepted,
            createdAt = t,
            updatedAt = t,
        )
        return if (local.saveState(uid, state)) {
            CloudMigrationConfirmResult.Accepted(state)
        } else {
            CloudMigrationConfirmResult.PersistenceFailed
        }
    }

    /**
     * Processa os itens PENDING do estado persistido. Cada transição é gravada; erro
     * transitório mantém o item PENDING com `offline` e pausa o lote para retomada.
     * Erros permanentes marcam o item e seguem para os demais. Nunca apaga dados locais.
     */
    suspend fun resume(uid: String, unlocked: Set<String>): CloudMigrationRunResult {
        if (uid.isBlank()) return CloudMigrationRunResult(null)
        var state = local.loadState(uid) ?: return CloudMigrationRunResult(null)
        if (!state.hasPending) return CloudMigrationRunResult(state)

        var pausedOffline = false
        var runError: String? = null

        for (index in state.items.indices) {
            val item = state.items[index]
            if (item.status != CloudMigrationItemStatus.PENDING) continue
            if (pausedOffline) break

            val pid = item.profileId
            val profiles = local.listProfiles()
            val profile = profiles.firstOrNull { it.profileId == pid }

            suspend fun update(
                status: CloudMigrationItemStatus = item.status,
                lastError: String? = item.lastError,
                classification: CloudMigrationClass = item.classification,
                name: String = item.name,
            ): CloudMigrationState {
                val stamp = now()
                val nextItem = item.copy(
                    name = name,
                    classification = classification,
                    status = status,
                    lastError = CloudMigrationPlanner.sanitizeError(lastError),
                    updatedAt = stamp,
                )
                val nextItems = state.items.toMutableList().also { it[index] = nextItem }
                val nextState = state.copy(items = nextItems, updatedAt = stamp)
                if (!local.saveState(uid, nextState)) {
                    throw CloudException("sync_failed", "Não foi possível salvar o estado da migração.")
                }
                state = nextState
                return nextState
            }

            if (profile == null) {
                runCatching { local.unlinkProfile(uid, pid) }
                update(status = CloudMigrationItemStatus.FAILED, lastError = "local_missing")
                continue
            }
            val freshName = profile.snapshot.name

            if (profile.linkedAccounts.any { it != uid }) {
                update(
                    status = CloudMigrationItemStatus.FAILED,
                    lastError = "other_account",
                    name = freshName,
                )
                continue
            }
            if (profile.hasPin && pid !in unlocked) {
                // Fica PENDING aguardando desbloqueio individual; nunca falha silenciosamente.
                update(lastError = "pin_required", name = freshName)
                continue
            }

            // Backup completo antes de alterar vínculo/dados (idempotente por perfil).
            val backupOk = try {
                if (!local.hasBackup(pid)) local.backup(pid, profile.snapshot)
                local.hasBackup(pid)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                false
            }
            if (!backupOk) {
                update(
                    status = CloudMigrationItemStatus.FAILED,
                    lastError = "backup_failed",
                    name = freshName,
                )
                continue
            }

            var classification = item.classification
            val alreadyLinked = uid in profile.linkedAccounts
            if (!alreadyLinked) {
                val remote = try {
                    gateway.pullProfile(uid, pid)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (isTransient(e)) {
                        update(lastError = "offline", name = freshName)
                        pausedOffline = true
                        runError = "offline"
                        break
                    }
                    update(
                        status = CloudMigrationItemStatus.FAILED,
                        lastError = "sync_failed",
                        name = freshName,
                    )
                    continue
                }
                classification = CloudMigrationPlanner.classify(uid, profile, remote)
                when (classification) {
                    CloudMigrationClass.CONFLICT -> {
                        update(
                            status = CloudMigrationItemStatus.CONFLICT,
                            lastError = "conflict",
                            classification = classification,
                            name = freshName,
                        )
                        continue
                    }
                    CloudMigrationClass.REMOTE_DELETED -> {
                        update(
                            status = CloudMigrationItemStatus.FAILED,
                            lastError = "remote_deleted",
                            classification = classification,
                            name = freshName,
                        )
                        continue
                    }
                    CloudMigrationClass.LINKED_OTHER_ACCOUNT -> {
                        update(
                            status = CloudMigrationItemStatus.FAILED,
                            lastError = "other_account",
                            classification = classification,
                            name = freshName,
                        )
                        continue
                    }
                    CloudMigrationClass.NEW, CloudMigrationClass.SAME -> Unit
                }
                val linkResult = try {
                    local.linkProfile(uid, pid)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    CloudMigrationLinkResult.STORAGE_FAILED
                }
                if (linkResult != CloudMigrationLinkResult.LINKED) {
                    val otherAccount = linkResult == CloudMigrationLinkResult.OTHER_ACCOUNT
                    update(
                        status = CloudMigrationItemStatus.FAILED,
                        lastError = if (otherAccount) "other_account" else "sync_failed",
                        classification = if (otherAccount) {
                            CloudMigrationClass.LINKED_OTHER_ACCOUNT
                        } else {
                            classification
                        },
                        name = freshName,
                    )
                    continue
                }
            }

            val result = try {
                sync(uid, pid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isTransient(e)) {
                    update(
                        lastError = "offline",
                        classification = classification,
                        name = freshName,
                    )
                    pausedOffline = true
                    runError = "offline"
                    break
                }
                update(
                    status = CloudMigrationItemStatus.FAILED,
                    lastError = "sync_failed",
                    classification = classification,
                    name = freshName,
                )
                continue
            }

            when (result) {
                is CloudMigrationSyncResult.Done -> {
                    update(
                        status = CloudMigrationItemStatus.DONE,
                        lastError = null,
                        classification = classification,
                        name = freshName,
                    )
                }
                CloudMigrationSyncResult.Detached -> {
                    // O sync já desvinculou (ou o perfil remoto sumiu): limpa vínculo idempotente.
                    runCatching { local.unlinkProfile(uid, pid) }
                    update(
                        status = CloudMigrationItemStatus.FAILED,
                        lastError = "remote_deleted",
                        classification = CloudMigrationClass.REMOTE_DELETED,
                        name = freshName,
                    )
                }
                CloudMigrationSyncResult.LocalMissing -> {
                    // O perfil sumiu entre o vínculo e o sync: não deixa vínculo pendurado.
                    runCatching { local.unlinkProfile(uid, pid) }
                    update(
                        status = CloudMigrationItemStatus.FAILED,
                        lastError = "local_missing",
                        classification = classification,
                        name = freshName,
                    )
                }
            }
        }

        return CloudMigrationRunResult(
            state = state,
            pausedOffline = pausedOffline,
            lastError = runError,
        )
    }

    /**
     * Cancela apenas itens PENDING: desfaz o vínculo de pendências que já tinham sido
     * vinculadas por uma interrupção (para o sync normal não enviá-las) e não toca em
     * itens concluídos, dados locais ou backups. É idempotente.
     */
    suspend fun cancelPending(uid: String, at: Long = now()): CloudMigrationState? {
        val state = local.loadState(uid) ?: return null
        if (!state.hasPending) return state
        val nextItems = state.items.map { item ->
            if (item.status == CloudMigrationItemStatus.PENDING) {
                val unlinked = try {
                    local.unlinkProfile(uid, item.profileId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    false
                }
                if (unlinked) {
                    item.copy(
                        status = CloudMigrationItemStatus.CANCELLED,
                        lastError = null,
                        updatedAt = at,
                    )
                } else {
                    // Sem confirmação de desvínculo o item continua PENDING (bloqueando o sync
                    // normal do perfil); o usuário pode tentar cancelar novamente.
                    item.copy(lastError = "sync_failed", updatedAt = at)
                }
            } else {
                item
            }
        }
        val next = state.copy(items = nextItems, updatedAt = at)
        if (!local.saveState(uid, next)) return null
        return next
    }

    /**
     * Marca o item PENDING do perfil como FAILED/local_missing (perfil local excluído).
     * Idempotente; não altera itens já concluídos nem vínculos de outras contas.
     */
    suspend fun markLocalMissing(uid: String, profileId: String, at: Long = now()): CloudMigrationState? {
        if (uid.isBlank() || !ProfileIdentity.isValidId(profileId)) return local.loadState(uid)
        val state = local.loadState(uid) ?: return null
        val idx = state.items.indexOfFirst {
            it.profileId == profileId && it.status == CloudMigrationItemStatus.PENDING
        }
        if (idx < 0) return state
        val nextItem = state.items[idx].copy(
            status = CloudMigrationItemStatus.FAILED,
            lastError = "local_missing",
            updatedAt = at,
        )
        val nextItems = state.items.toMutableList().also { it[idx] = nextItem }
        val next = state.copy(items = nextItems, updatedAt = at)
        if (!local.saveState(uid, next)) return null
        return next
    }

    /** Remove o estado persistido apenas quando não há itens PENDING. */
    suspend fun dismiss(uid: String): Boolean {
        val state = local.loadState(uid) ?: return true
        if (state.hasPending) return false
        return local.clearState(uid)
    }

    private fun isTransient(e: Throwable): Boolean {
        val code = (e as? CloudException)?.code ?: return false
        return code in TRANSIENT_ERRORS
    }

    companion object {
        val TRANSIENT_ERRORS: Set<String> = setOf(
            "network",
            "unavailable",
            "too_many_requests",
            "firestore_error",
        )
    }
}
