package com.lumen.app.cloud

import com.lumen.app.ProfileIdentity
import com.lumen.app.ProfilePrefs
import com.lumen.app.SavedTitle
import com.lumen.app.UserData
import com.lumen.app.UserStore
import com.lumen.app.canonicalStateKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Serializa leitura/aplicação do sync com a fila de gravações assíncrona do app.
 * A implementação do app ([com.lumen.app.AppViewModel]) drena as gravações pendentes do
 * perfil e executa o bloco sob a mesma trava de disco usada pelas gravações locais.
 */
interface CloudProfileWriteGate {
    fun <T> withProfile(profileId: String, block: () -> T): T

    companion object {
        val DIRECT: CloudProfileWriteGate = object : CloudProfileWriteGate {
            override fun <T> withProfile(profileId: String, block: () -> T): T = block()
        }
    }
}

/** Resultado da aplicação local de um ciclo de sync (usado pelo gerenciador e pela UI). */
data class AppliedSyncResult(
    val profileId: String,
    val outcome: CloudSyncOutcome,
    /** true quando algo mudou de fato no aparelho (UserData, nome ou prefs allowlist). */
    val applied: Boolean,
    val nameChanged: Boolean = false,
    /** Aviso amigável (ex.: nome remoto colidiu com outro perfil). */
    val warning: String? = null,
)

/**
 * Ponte entre o motor puro ([CloudSyncEngine]) e o armazenamento Android
 * ([UserStore], [ProfilePrefs], [AndroidCloudStorage]). Todo acesso a disco roda em
 * `Dispatchers.IO`; PIN, avatar/foto, buscas, downloads e caches nunca entram no snapshot.
 *
 * A aplicação é um merge de três vias (estado inicial do ciclo, estado remoto e estado
 * local atual): se o usuário alterou algo localmente enquanto o sync rodava, a alteração
 * concorrente é preservada e volta a subir no próximo ciclo. Os metadados só são gravados
 * depois que dados e preferências foram aplicados com sucesso; falha local mantém o estado
 * anterior para o próximo ciclo refazer o merge.
 */
class CloudProfileSyncService(
    private val users: UserStore,
    private val storage: AndroidCloudStorage,
    private val writeGate: CloudProfileWriteGate = CloudProfileWriteGate.DIRECT,
) {

    private fun now(): Long = System.currentTimeMillis()

    /** Snapshot local de um perfil existente (nome do índice, UserData e prefs allowlist). */
    fun snapshot(profileId: String): LocalProfileSnapshot? =
        writeGate.withProfile(profileId) { snapshotLocked(profileId) }

    private fun snapshotLocked(profileId: String): LocalProfileSnapshot? {
        if (!ProfileIdentity.isValidId(profileId)) return null
        val name = users.nameFor(profileId) ?: return null
        val data = users.loadById(profileId) ?: return null
        return LocalProfileSnapshot(
            profileId = profileId,
            name = name,
            userData = data,
            prefs = ProfilePrefs.syncablePrefs(profileId),
        )
    }

    /** Metadados ficam em memória até [commit], para não marcar como sincronizado em falha local. */
    private class PendingMetaStore(private val delegate: CloudSyncMetaStore) : CloudSyncMetaStore {
        private data class Pending(
            val uid: String,
            val profileId: String,
            val meta: ProfileSyncMeta,
        )

        private val pending = LinkedHashMap<String, Pending>()

        override fun load(uid: String, profileId: String): ProfileSyncMeta? =
            delegate.load(uid, profileId)

        override fun hasMeta(uid: String, profileId: String): Boolean =
            delegate.hasMeta(uid, profileId)

        override fun save(uid: String, profileId: String, meta: ProfileSyncMeta): Boolean {
            pending["$uid|$profileId"] = Pending(uid, profileId, meta)
            return true
        }

        override fun remove(uid: String, profileId: String) {
            pending.remove("$uid|$profileId")
            delegate.remove(uid, profileId)
        }

        /** Grava todos os metadados pendentes; retorna false se algum commit local falhar. */
        fun commit(): Boolean {
            var ok = true
            for (p in pending.values) {
                val saved = runCatching { delegate.save(p.uid, p.profileId, p.meta) }.getOrDefault(false)
                if (!saved) ok = false
            }
            pending.clear()
            return ok
        }
    }

    /** Executa o ciclo completo de sync de um perfil vinculado e aplica o resultado local. */
    suspend fun syncProfile(
        gateway: CloudGateway,
        uid: String,
        profileId: String,
        source: String = "device",
    ): AppliedSyncResult? = withContext(Dispatchers.IO) {
        val initial = snapshot(profileId) ?: return@withContext null
        val metaStore = PendingMetaStore(storage)
        val engine = CloudSyncEngine(gateway, metaStore, storage, storage)
        val outcome = engine.syncProfile(uid, initial, source)
        if (outcome.detached) {
            // Perfil removido na nuvem: nunca apaga dados locais; apenas desvincula.
            writeGate.withProfile(profileId) {
                storage.unlinkProfile(uid, profileId)
                storage.remove(uid, profileId)
            }
            return@withContext AppliedSyncResult(profileId, outcome, applied = false)
        }
        writeGate.withProfile(profileId) {
            applyOutcome(uid, profileId, initial, outcome, metaStore)
        }
    }

    /**
     * Aplica o resultado do ciclo já com a fila de gravações local drenada e sob a mesma
     * trava das gravações do app ([CloudProfileWriteGate]); relê o estado local atual para
     * que o merge de três vias preserve edições feitas enquanto a rede respondia.
     */
    private fun applyOutcome(
        uid: String,
        profileId: String,
        initial: LocalProfileSnapshot,
        outcome: CloudSyncOutcome,
        metaStore: PendingMetaStore,
    ): AppliedSyncResult {
        val final = outcome.local ?: return AppliedSyncResult(
            profileId = profileId,
            outcome = outcome,
            applied = false,
            warning = "Não foi possível aplicar as mudanças da nuvem neste aparelho agora. Tente novamente.",
        )
        val current = snapshotLocked(profileId) ?: return AppliedSyncResult(
            profileId = profileId,
            outcome = outcome,
            applied = false,
            warning = "Não foi possível ler o perfil neste aparelho para aplicar as mudanças da nuvem.",
        )

        // Nome: merge de três vias (nome inicial do ciclo, remoto final e local atual).
        // - o remoto mudou e o local continua com o nome inicial => aplica o remoto;
        // - o local foi renomeado durante o ciclo => preserva o nome local (sobe depois);
        // - ambos mudaram => preserva o local e arquiva o conflito.
        val initialName = initial.name
        val remoteName = ProfileIdentity.normalizeName(final.name)
        val remoteNameChanged = final.name != initialName
        val localNameChanged = current.name != initialName
        var resolvedName = current.name
        var nameChanged = false
        var warning: String? = null
        if (final.name != current.name) {
            when {
                remoteNameChanged && !localNameChanged -> {
                    val valid = ProfileIdentity.nameError(remoteName) == null
                    val renamed = valid && runCatching { users.rename(current.name, remoteName) }.getOrDefault(false)
                    if (renamed) {
                        resolvedName = remoteName
                        nameChanged = true
                    } else {
                        warning = if (valid) {
                            "O nome “$remoteName” já está em uso neste aparelho; o perfil continuou com o nome atual."
                        } else {
                            "O nome vindo da nuvem não é válido neste aparelho; o perfil continuou com o nome atual."
                        }
                        runCatching {
                            storage.archive(
                                CloudConflictInfo(
                                    profileId = profileId,
                                    ref = CloudItemRef(CloudItemKind.PROFILE, profileId),
                                    source = "rename",
                                    winner = ConflictVersion(false, CloudPayload.ProfileName(current.name)),
                                    loser = ConflictVersion(false, CloudPayload.ProfileName(remoteName)),
                                ),
                                now(),
                                uid,
                            )
                        }
                    }
                }
                remoteNameChanged && localNameChanged -> {
                    warning = "O perfil foi renomeado neste aparelho e na nuvem; mantive o nome atual neste aparelho."
                    runCatching {
                        storage.archive(
                            CloudConflictInfo(
                                profileId = profileId,
                                ref = CloudItemRef(CloudItemKind.PROFILE, profileId),
                                source = "rename",
                                winner = ConflictVersion(false, CloudPayload.ProfileName(current.name)),
                                loser = ConflictVersion(false, CloudPayload.ProfileName(remoteName)),
                            ),
                            now(),
                            uid,
                        )
                    }
                }
                // O remoto não mudou (ou o local já está com o nome remoto): nada a aplicar.
            }
        }

        // Dados: aplica só o que mudou no remoto, preservando alterações locais concorrentes.
        val merged = mergeUserData(current.userData, initial.userData, final.userData)
        val nextData = merged.copy(
            name = resolvedName,
            profileId = profileId,
            // Buscas são locais por definição e nunca vieram da nuvem.
            searches = current.userData.searches,
            ts = maxOf(final.userData.ts, current.userData.ts, now()),
        )
        val dataChanged = nextData.copy(ts = current.userData.ts) != current.userData
        if (dataChanged) {
            val saved = runCatching { users.save(nextData) }.getOrDefault(false)
            if (!saved || users.loadById(profileId) == null) {
                return AppliedSyncResult(
                    profileId = profileId,
                    outcome = outcome,
                    applied = false,
                    nameChanged = nameChanged,
                    warning = warning ?: "Não foi possível salvar as mudanças da nuvem neste aparelho agora.",
                )
            }
        }

        // Preferências simples (as listas AD já foram aplicadas no UserData acima).
        val initialEff = CloudCodec.effectivePrefs(initial)
        val finalEff = CloudCodec.effectivePrefs(final)
        val currentPrefs = ProfilePrefs.syncablePrefs(profileId)
        val prefApply = LinkedHashMap<String, String>()
        for (key in SIMPLE_PREFS) {
            val oldValue = initialEff[key] ?: CloudSchema.defaultPreference(key)
            val newValue = finalEff[key] ?: CloudSchema.defaultPreference(key)
            if (oldValue != newValue && currentPrefs[key] == oldValue) {
                val safe = newValue.take(CloudSchema.preferenceMax(key))
                if (CloudSchema.isValidPreferenceValue(key, safe)) prefApply[key] = safe
            }
        }
        val prefsApplied = prefApply.isEmpty() ||
            runCatching { ProfilePrefs.applySyncedPrefs(profileId, prefApply) }.getOrDefault(false)
        if (!prefsApplied) {
            return AppliedSyncResult(
                profileId = profileId,
                outcome = outcome,
                applied = dataChanged,
                nameChanged = nameChanged,
                warning = warning ?: "Não foi possível salvar as preferências da nuvem neste aparelho agora.",
            )
        }

        // Tudo aplicado no aparelho: agora sim marca os metadados como sincronizados.
        val metaCommitted = runCatching { metaStore.commit() }.getOrDefault(false)
        val finalWarning = warning ?: if (!metaCommitted) {
            "Os dados foram atualizados, mas não foi possível registrar o estado de sincronização neste aparelho. O próximo sync tentará novamente."
        } else {
            null
        }

        return AppliedSyncResult(
            profileId = profileId,
            outcome = outcome,
            applied = dataChanged || nameChanged || prefApply.isNotEmpty(),
            nameChanged = nameChanged,
            warning = finalWarning,
        )
    }

    /** Propaga a exclusão de um perfil local já sincronizado (tombstone remoto). */
    suspend fun deleteRemoteProfile(
        gateway: CloudGateway,
        uid: String,
        profileId: String,
        source: String = "device",
    ): Boolean = withContext(Dispatchers.IO) {
        val engine = CloudSyncEngine(gateway, storage, storage, storage)
        engine.deleteRemoteProfile(uid, profileId, source)
    }

    // ---------------------------------------------------------------- merge de três vias

    companion object {
        /** Preferências simples (sem `adtitles`/`adofftitles`, que vivem no UserData). */
        val SIMPLE_PREFS: List<String> =
            CloudSchema.PREFERENCE_KEYS.filterNot { it in CloudSchema.LARGE_PREFERENCE_KEYS }

        private fun <T> diffMap(
            before: Map<String, T>,
            after: Map<String, T>,
            current: Map<String, T>,
        ): Map<String, T> {
            val out = LinkedHashMap(current)
            // Removidos no remoto: só remove se o local ainda era igual ao estado inicial.
            for (k in before.keys) {
                if (k !in after && current[k] == before[k]) out.remove(k)
            }
            // Alterados/novos no remoto: só aplica se o local não mudou desde o início do ciclo.
            for ((k, v) in after) {
                if (before[k] != v && current[k] == before[k]) out[k] = v
            }
            return out
        }

        private fun diffSet(before: Set<String>, after: Set<String>, current: Set<String>): Set<String> {
            val out = LinkedHashSet(current)
            for (k in before) {
                if (k !in after && k in current) out.remove(k)
            }
            for (k in after) {
                if (k !in before && k !in current) out.add(k)
            }
            return out
        }

        private fun diffSaved(
            before: List<SavedTitle>,
            after: List<SavedTitle>,
            current: List<SavedTitle>,
        ): List<SavedTitle> {
            val b = before.associateBy { it.canonicalStateKey() }
            val a = after.associateBy { it.canonicalStateKey() }
            val c = current.associateBy { it.canonicalStateKey() }
            val out = LinkedHashMap(c)
            var changed = false
            for ((key, oldItem) in b) {
                if (key !in a && c[key] == oldItem) {
                    out.remove(key)
                    changed = true
                }
            }
            for ((key, newItem) in a) {
                if (b[key] != newItem && c[key] == b[key]) {
                    out[key] = newItem
                    changed = true
                }
            }
            if (!changed) return current
            return out.values.sortedBy { it.canonicalStateKey() }
        }

        /** Merge de três vias de UserData (usado no apply do sync e na reconciliação do app). */
        internal fun mergeUserData(current: UserData, initial: UserData, remote: UserData): UserData =
            current.copy(
                history = diffMap(initial.history, remote.history, current.history),
                list = diffSaved(initial.list, remote.list, current.list),
                trailers = diffSaved(initial.trailers, remote.trailers, current.trailers),
                ratedTitles = diffSaved(initial.ratedTitles, remote.ratedTitles, current.ratedTitles),
                ratings = diffMap(initial.ratings, remote.ratings, current.ratings),
                adTitles = diffSet(initial.adTitles, remote.adTitles, current.adTitles),
                adOffTitles = diffSet(initial.adOffTitles, remote.adOffTitles, current.adOffTitles),
            )
    }

}
