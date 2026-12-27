package com.lumen.app.cloud

import com.lumen.app.ProfilePrefs
import com.lumen.app.UserStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Porta local da migração consentida (Fase 5) sobre o armazenamento Android.
 *
 * Resolve sempre o perfil pelo UUID atual (nunca por nome guardado): se o nome não
 * existir, o perfil é omitido/negado em vez de ser tratado como "sem PIN". Nunca
 * lê nem devolve PIN/hash/salt, avatar, foto, buscas ou mídia.
 */
class AndroidCloudMigrationPort(
    private val users: UserStore,
    private val storage: AndroidCloudStorage,
    private val service: CloudProfileSyncService,
) : CloudMigrationLocalPort {

    override suspend fun listProfiles(): List<CloudMigrationLocalProfile> = withContext(Dispatchers.IO) {
        val out = ArrayList<CloudMigrationLocalProfile>()
        for (pid in users.knownIds()) {
            if (!com.lumen.app.ProfileIdentity.isValidId(pid)) continue
            // Falha fechada: sem nome resolvível não há como saber se há PIN; omite.
            val name = users.nameFor(pid) ?: continue
            val snapshot = service.snapshot(pid) ?: continue
            val hasPin = runCatching { ProfilePrefs.hasPin(name) }.getOrDefault(true)
            val linked = runCatching { storage.linkedAccountsForProfile(pid) }.getOrDefault(emptySet())
            out += CloudMigrationLocalProfile(
                profileId = pid,
                snapshot = snapshot,
                hasPin = hasPin,
                linkedAccounts = linked,
            )
        }
        out
    }

    override suspend fun linkProfile(uid: String, profileId: String): CloudMigrationLinkResult =
        withContext(Dispatchers.IO) {
            runCatching {
                when (storage.linkProfileOutcome(uid, profileId)) {
                    LinkProfileOutcome.LINKED -> CloudMigrationLinkResult.LINKED
                    LinkProfileOutcome.OTHER_ACCOUNT -> CloudMigrationLinkResult.OTHER_ACCOUNT
                    LinkProfileOutcome.STORAGE_FAILED -> CloudMigrationLinkResult.STORAGE_FAILED
                }
            }.getOrDefault(CloudMigrationLinkResult.STORAGE_FAILED)
        }

    override suspend fun unlinkProfile(uid: String, profileId: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { storage.unlinkProfile(uid, profileId) }.getOrDefault(false)
    }

    override suspend fun backup(profileId: String, snapshot: LocalProfileSnapshot) {
        withContext(Dispatchers.IO) {
            storage.backupOnce(profileId, snapshot)
        }
    }

    override suspend fun hasBackup(profileId: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { storage.hasBackup(profileId) }.getOrDefault(false)
    }

    override suspend fun loadState(uid: String): CloudMigrationState? = withContext(Dispatchers.IO) {
        runCatching { storage.loadMigrationState(uid) }.getOrNull()
    }

    override suspend fun saveState(uid: String, state: CloudMigrationState): Boolean = withContext(Dispatchers.IO) {
        runCatching { storage.saveMigrationState(uid, state) }.getOrDefault(false)
    }

    override suspend fun clearState(uid: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { storage.clearMigrationState(uid) }.getOrDefault(false)
    }
}
