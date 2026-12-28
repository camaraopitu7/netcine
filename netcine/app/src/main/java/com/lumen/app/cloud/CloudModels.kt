package com.lumen.app.cloud

import com.lumen.app.SavedTitle
import com.lumen.app.UserData
import com.lumen.app.WatchEntry

/** Sessão da conta na nuvem, separada do perfil local (UUID). */
data class CloudSession(
    val uid: String,
    val email: String?,
    val emailVerified: Boolean,
)

/** Configuração pública do Auth lida de /auth/v1/settings (sem segredos). */
data class CloudAuthSettings(
    val googleEnabled: Boolean = false,
    val emailConfirmationRequired: Boolean = false,
)

/** Implementação ativa da conta/nuvem (Supabase Auth + REST). */
data class CloudBackend(
    val auth: CloudAuthRepository,
    val gateway: CloudGateway,
)

/** Resultado da consulta de existência de conta por e-mail (Edge Function account-exists). */
data class CloudAccountLookup(
    val exists: Boolean,
    val hasPassword: Boolean = true,
    val hasGoogle: Boolean = false,
)

/** Resultado da checagem de e-mail associado ao endereço consultado na tela de entrada. */
data class CloudAccountCheck(
    val email: String,
    val lookup: CloudAccountLookup,
)

/** Tipo de link de e-mail concluído pelo app (confirmação de cadastro ou recuperação). */
enum class EmailAuthLinkKind { SIGNUP, RECOVERY }

/** Erro de conta/nuvem já traduzido para a interface. Nunca carrega senha/token. */
class CloudException(
    val code: String,
    val userMessage: String,
    cause: Throwable? = null,
) : Exception(userMessage, cause)

/** Contrato de autenticação (SupabaseAuthRepository em produção; fake nos testes JVM). */
interface CloudAuthRepository {
    val available: Boolean
    fun currentSession(): CloudSession?

    /**
     * E-mail aguardando confirmação após um cadastro que não devolveu sessão
     * (confirmação de e-mail ativa no servidor). Nulo quando não há pendência.
     */
    val pendingVerificationEmail: String? get() = null

    fun addSessionListener(listener: (CloudSession?) -> Unit): () -> Unit
    suspend fun register(email: String, password: String)
    suspend fun signIn(email: String, password: String)
    suspend fun signOut()

    /** Consulta se já existe conta com o e-mail e quais métodos de entrada ela tem. */
    suspend fun lookupAccount(email: String): CloudAccountLookup = CloudAccountLookup(exists = true)

    /** Define uma nova senha para a sessão atual (fluxo de recuperação por e-mail). */
    suspend fun updatePassword(password: String) {}

    /**
     * Conclui o link de confirmação de cadastro ou de recuperação de senha.
     * Modo temporário enquanto o projeto hospedado envia links (templates OTP exigem SMTP próprio).
     */
    suspend fun completeEmailAuthLink(callbackUrl: String): EmailAuthLinkKind =
        throw CloudException("link_expired", "Não foi possível concluir a operação. Tente novamente.")

    /** Confirma o cadastro com o código de 6 dígitos enviado por e-mail (usado quando os templates usam OTP). */
    suspend fun verifySignupCode(email: String, code: String) {
        throw CloudException("invalid_code", "Código inválido ou expirado. Confira o código ou peça um novo.")
    }

    /** Inicia a recuperação com o código de 6 dígitos enviado por e-mail (nunca por link). */
    suspend fun verifyRecoveryCode(email: String, code: String) {
        throw CloudException("invalid_code", "Código inválido ou expirado. Confira o código ou peça um novo.")
    }

    /** Esquece o e-mail pendente de confirmação (o usuário optou por trocar de e-mail). */
    fun clearPendingVerificationEmail() {}

    suspend fun sendPasswordReset(email: String)
    suspend fun sendVerificationEmail()
    suspend fun reloadSession(): CloudSession?
    suspend fun reauthenticate(email: String, password: String)
    suspend fun deleteAuthUser()

    /** Envia um código OTP de 6 dígitos ao e-mail (usado para confirmar a exclusão da conta). */
    suspend fun sendEmailCode(email: String, createUser: Boolean = true)

    /** Verifica um código OTP recebido por e-mail. */
    suspend fun verifyEmailCode(email: String, code: String)

    /** Reautentica a sessão atual com um código enviado ao e-mail da própria conta. */
    suspend fun reauthenticateWithEmailCode(email: String, code: String)

    /** Informa se o provedor Google está habilitado no projeto Supabase. */
    suspend fun isGoogleEnabled(): Boolean = false

    /** Configuração pública do Auth: Google habilitado e se o cadastro exige confirmação de e-mail. */
    suspend fun authSettings(): CloudAuthSettings = CloudAuthSettings(googleEnabled = isGoogleEnabled())

    /** Entra com Google usando um ID token obtido no seletor nativo do Android. */
    suspend fun signInWithGoogleIdToken(idToken: String) {
        throw CloudException("google_error", "Não foi possível continuar com o Google. Tente novamente.")
    }

    /** Gera a URL de autorização Google (PKCE) e guarda o verificador com validade curta. */
    suspend fun startGoogleSignIn(): String

    /** Troca o `code` recebido no deep link `netcine://auth-callback` pela sessão. */
    suspend fun completeGoogleSignIn(callbackUrl: String)
}

enum class CloudItemKind { PROFILE, HISTORY, SAVED, RATING, TRAILER, PREFERENCE }

data class CloudItemRef(val kind: CloudItemKind, val key: String) {
    val storageKey: String get() = kind.name + "|" + key

    companion object {
        fun fromStorageKey(raw: String): CloudItemRef? {
            val i = raw.indexOf('|')
            if (i <= 0) return null
            val kind = runCatching { CloudItemKind.valueOf(raw.substring(0, i)) }.getOrNull() ?: return null
            return CloudItemRef(kind, raw.substring(i + 1))
        }
    }
}

sealed class CloudPayload {
    data class ProfileName(val name: String) : CloudPayload()
    data class History(val entry: WatchEntry) : CloudPayload()
    data class Saved(val item: SavedTitle) : CloudPayload()
    data class Rating(val value: Int, val title: SavedTitle) : CloudPayload()
    data class Trailer(val item: SavedTitle) : CloudPayload()
    data class Preference(val value: String) : CloudPayload()
}

fun CloudPayload.kind(): CloudItemKind = when (this) {
    is CloudPayload.ProfileName -> CloudItemKind.PROFILE
    is CloudPayload.History -> CloudItemKind.HISTORY
    is CloudPayload.Saved -> CloudItemKind.SAVED
    is CloudPayload.Rating -> CloudItemKind.RATING
    is CloudPayload.Trailer -> CloudItemKind.TRAILER
    is CloudPayload.Preference -> CloudItemKind.PREFERENCE
}

/** Documento remoto já interpretado. `updatedAt` é sempre o timestamp do servidor (ms). */
data class CloudRecord(
    val ref: CloudItemRef,
    val updatedAt: Long,
    val deleted: Boolean,
    val payload: CloudPayload?,
)

/** Snapshot remoto de um perfil: o doc do perfil + todos os itens (inclui tombstones). */
data class RemoteProfileSnapshot(
    val profile: CloudRecord?,
    val items: Map<CloudItemRef, CloudRecord>,
) {
    companion object {
        val EMPTY = RemoteProfileSnapshot(null, emptyMap())
    }
}

/** Estado local de um perfil usado pelo motor de sync. */
data class LocalProfileSnapshot(
    val profileId: String,
    val name: String,
    val userData: UserData,
    val prefs: Map<String, String>,
)

data class ItemSyncMeta(
    val baseVersion: Long = 0L,
    val syncedFingerprint: String = "",
)

data class ProfileSyncMeta(
    val profileId: String,
    val profileBaseVersion: Long = 0L,
    val syncedName: String = "",
    val items: Map<String, ItemSyncMeta> = emptyMap(),
    val lastSyncAt: Long = 0L,
    val schemaVersion: Int = 1,
)

/** Alteração local que será enviada ao servidor com compare-and-set por `baseVersion`. */
data class CloudLocalChange(
    val ref: CloudItemRef,
    val baseVersion: Long,
    val deleted: Boolean,
    val payload: CloudPayload?,
)

sealed class CloudConflictDecision {
    /** Grava a alteração local com timestamp do servidor. */
    data class WriteLocal(val deleted: Boolean, val payload: CloudPayload?) : CloudConflictDecision()

    /** Mantém o documento remoto; o chamador aplica o snapshot final. */
    object KeepRemote : CloudConflictDecision()
}

data class CloudConflictResolution(
    val decision: CloudConflictDecision,
    /** Presente quando havia versão remota concorrente e diferente; preserva as duas versões. */
    val conflict: CloudConflictInfo? = null,
)

/** Decisão pura de conflito usada dentro da transação do gateway. */
fun interface CloudConflictResolver {
    fun resolve(change: CloudLocalChange, remote: CloudRecord?): CloudConflictResolution
}

/** Resultado de um envio em lote: documentos gravados e conflitos para arquivar. */
data class CloudPushResult(
    val records: Map<CloudItemRef, CloudRecord> = emptyMap(),
    val conflicts: List<CloudConflictInfo> = emptyList(),
    val written: Int = 0,
)

/** Versão (local ou remota) usada na política determinística de conflitos. */
data class ConflictVersion(
    val deleted: Boolean,
    val payload: CloudPayload?,
)

data class ConflictChoice(
    val winner: ConflictVersion,
    val loser: ConflictVersion?,
)

/** Registro local de conflito (nunca vai para a nuvem; preserva as duas versões). */
data class CloudConflictInfo(
    val profileId: String,
    val ref: CloudItemRef,
    val source: String,
    val winner: ConflictVersion,
    val loser: ConflictVersion?,
)

/** Visão sanitizada de um conflito arquivado, exibida apenas para o perfil ativo. */
data class CloudConflictView(
    val profileId: String,
    val kind: CloudItemKind,
    val key: String,
    val source: String,
    val at: Long,
    val kept: String,
    val other: String?,
)

/** Metadados de dispositivo sem token/IP/e-mail. */
data class CloudDevice(
    val deviceId: String,
    val label: String,
    val platform: String,
    val createdAt: Long,
    val updatedAt: Long,
    val revoked: Boolean,
)

/**
 * Acesso remoto aos dados da conta. A implementação Supabase executa [pushChanges]
 * com compare-and-set por versão no servidor: relê cada documento, chama [resolver]
 * quando o remoto mudou desde a versão-base, envia os vencedores via RPC atômica e
 * repete a resolução se outro aparelho tiver gravado no meio do caminho.
 */
interface CloudGateway {
    suspend fun listProfiles(uid: String): List<CloudRecord>
    suspend fun pullProfile(uid: String, profileId: String): RemoteProfileSnapshot
    suspend fun pushChanges(
        uid: String,
        profileId: String,
        changes: List<CloudLocalChange>,
        resolver: CloudConflictResolver,
    ): CloudPushResult
    suspend fun deleteAccountData(uid: String)
    suspend fun upsertDevice(uid: String, device: CloudDevice)
    suspend fun listDevices(uid: String): List<CloudDevice>
    suspend fun revokeDevice(uid: String, deviceId: String)
    suspend fun removeDevice(uid: String, deviceId: String)
}

/** Resultado de um ciclo de sync de um perfil. */
data class CloudSyncOutcome(
    val profileId: String,
    val local: LocalProfileSnapshot?,
    val meta: ProfileSyncMeta,
    val conflicts: List<CloudConflictInfo> = emptyList(),
    val pushed: Int = 0,
    val pulled: Int = 0,
    /** Perfil removido na nuvem: não apagar dados locais; apenas desvincular. */
    val detached: Boolean = false,
)

/** Persistência local dos metadados de sync (implementação Android + fake em testes). */
interface CloudSyncMetaStore {
    fun load(uid: String, profileId: String): ProfileSyncMeta?
    fun save(uid: String, profileId: String, meta: ProfileSyncMeta): Boolean
    fun remove(uid: String, profileId: String)

    /**
     * true se existe metadado bruto para o par (mesmo corrompido ou de esquema
     * desconhecido). Permite distinguir "primeiro sync" de "meta ilegível": neste
     * segundo caso o sync automático é bloqueado em vez de sobrescrever a nuvem.
     */
    fun hasMeta(uid: String, profileId: String): Boolean = load(uid, profileId) != null
}

interface CloudConflictArchive {
    fun archive(info: CloudConflictInfo, at: Long = System.currentTimeMillis(), uid: String = "")
}

interface CloudMigrationBackup {
    /** Grava o backup completo antes do primeiro upload; idempotente por perfil. */
    fun backupOnce(profileId: String, snapshot: LocalProfileSnapshot)
    fun hasBackup(profileId: String): Boolean
}
