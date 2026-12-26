package com.lumen.app.cloud

/**
 * Motor puro de sincronização bidirecional incremental de um perfil (UUID local) com a
 * conta (Firebase UID). Não depende de Android/Firebase: recebe [CloudGateway],
 * metadados, arquivo de conflitos e backup de migração por contrato, então é testável na JVM.
 *
 * Ciclo:
 * 1. Backup completo do estado local antes do primeiro sync do perfil (migração idempotente).
 * 2. Pull do snapshot remoto; perfil remoto apagado apenas desvincula (nunca apaga dados locais).
 * 3. Diff local contra o último estado sincronizado (fingerprints + versões de servidor):
 *    itens novos/alterados e tombstones para itens que sumiram localmente.
 * 4. Push em lotes (compare-and-set pela versão-base); conflitos seguem [CloudMergePolicy]
 *    e preservam as duas versões em [CloudConflictArchive].
 * 5. Pull final e aplicação do estado remoto canônico; só então os metadados são gravados
 *    (falha no meio mantém a fila lógica = diferença local vs fingerprint para retomar).
 */
class CloudSyncEngine(
    private val gateway: CloudGateway,
    private val metaStore: CloudSyncMetaStore,
    private val conflictArchive: CloudConflictArchive,
    private val migrationBackup: CloudMigrationBackup,
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    suspend fun syncProfile(
        uid: String,
        local: LocalProfileSnapshot,
        source: String = "device",
    ): CloudSyncOutcome {
        val profileId = local.profileId

        // Backup prévio antes de qualquer alteração (idempotente por perfil).
        if (!migrationBackup.hasBackup(profileId)) {
            migrationBackup.backupOnce(profileId, local)
        }

        val meta = metaStore.load(uid, profileId) ?: ProfileSyncMeta(profileId = profileId)
        val pulled = gateway.pullProfile(uid, profileId)
        if (CloudCodec.remoteProfileDeleted(pulled)) {
            return CloudSyncOutcome(profileId, local, meta, detached = true)
        }
        if (meta.profileBaseVersion > 0L && pulled.profile == null) {
            return CloudSyncOutcome(profileId, local, meta, detached = true)
        }

        val localItems = CloudCodec.localItems(local)
        val changes = ArrayList<CloudLocalChange>()

        val profileRef = CloudItemRef(CloudItemKind.PROFILE, profileId)
        val profilePayload = localItems[profileRef] ?: CloudPayload.ProfileName(local.name)
        val profileFp = CloudCodec.fingerprint(CloudItemKind.PROFILE, false, profilePayload)
        if (meta.syncedName != profileFp) {
            changes += CloudLocalChange(
                ref = profileRef,
                baseVersion = meta.profileBaseVersion,
                deleted = false,
                payload = profilePayload,
            )
        }

        for ((ref, payload) in localItems) {
            if (ref.kind == CloudItemKind.PROFILE) continue
            val fp = CloudCodec.fingerprint(ref.kind, false, payload)
            val prev = meta.items[ref.storageKey]
            if (prev == null || prev.syncedFingerprint != fp) {
                changes += CloudLocalChange(
                    ref = ref,
                    baseVersion = prev?.baseVersion ?: 0L,
                    deleted = false,
                    payload = payload,
                )
            }
        }

        for ((storageKey, prev) in meta.items) {
            val ref = CloudItemRef.fromStorageKey(storageKey) ?: continue
            if (ref.kind == CloudItemKind.PROFILE) continue
            if (localItems.containsKey(ref)) continue
            if (prev.syncedFingerprint == CloudSchema.FINGERPRINT_TOMBSTONE) continue
            changes += CloudLocalChange(
                ref = ref,
                baseVersion = prev.baseVersion,
                deleted = true,
                payload = null,
            )
        }

        val conflicts = LinkedHashMap<String, CloudConflictInfo>()
        var pushed = 0
        val resolver = CloudConflictResolver { change, remote ->
            CloudMergePolicy.resolve(profileId, source, change, remote)
        }
        for (chunk in changes.chunked(MAX_BATCH)) {
            val result = gateway.pushChanges(uid, profileId, chunk, resolver)
            result.conflicts.forEach { conflicts.putIfAbsent(CloudMergePolicy.conflictKey(it), it) }
            pushed += result.written
        }
        conflicts.values.forEach { conflictArchive.archive(it) }

        val finalRemote = if (changes.isEmpty()) pulled else gateway.pullProfile(uid, profileId)
        if (CloudCodec.remoteProfileDeleted(finalRemote)) {
            return CloudSyncOutcome(profileId, local, meta, conflicts = conflicts.values.toList(), detached = true)
        }
        if (meta.profileBaseVersion > 0L && finalRemote.profile == null) {
            return CloudSyncOutcome(profileId, local, meta, conflicts = conflicts.values.toList(), detached = true)
        }

        var pulledCount = 0
        val newItems = LinkedHashMap<String, ItemSyncMeta>()
        for ((ref, record) in finalRemote.items) {
            val prev = meta.items[ref.storageKey]
            if (prev == null || prev.baseVersion != record.updatedAt) pulledCount++
            val deleted = record.deleted || record.payload == null
            val fp = when {
                !deleted -> CloudCodec.fingerprint(ref.kind, false, record.payload)
                ref.kind == CloudItemKind.PREFERENCE && CloudSchema.isPreferenceKey(ref.key) ->
                    CloudCodec.fingerprint(ref.kind, false, CloudCodec.defaultPreferencePayload(ref.key))
                else -> CloudSchema.FINGERPRINT_TOMBSTONE
            }
            newItems[ref.storageKey] = ItemSyncMeta(record.updatedAt, fp)
        }

        val finalLocal = CloudCodec.applyRemoteSnapshot(local, finalRemote)
        val remoteName = CloudCodec.remoteProfileName(finalRemote) ?: finalLocal.name
        val remoteProfile = finalRemote.profile
        if (remoteProfile == null || (meta.profileBaseVersion > 0L && remoteProfile.updatedAt != meta.profileBaseVersion)) {
            pulledCount++
        }
        val newMeta = ProfileSyncMeta(
            profileId = profileId,
            profileBaseVersion = remoteProfile?.updatedAt ?: meta.profileBaseVersion,
            syncedName = CloudCodec.fingerprint(CloudItemKind.PROFILE, false, CloudPayload.ProfileName(remoteName)),
            items = newItems,
            lastSyncAt = now(),
            schemaVersion = CloudSchema.VERSION.toInt(),
        )
        metaStore.save(uid, profileId, newMeta)
        return CloudSyncOutcome(
            profileId = profileId,
            local = finalLocal,
            meta = newMeta,
            conflicts = conflicts.values.toList(),
            pushed = pushed,
            pulled = pulledCount,
            detached = false,
        )
    }

    /**
     * Propaga a exclusão de um perfil local já sincronizado: grava o tombstone do perfil e
     * dos itens remotos ainda vivos. Se falhar no meio, os metadados permanecem para retomar.
     */
    suspend fun deleteRemoteProfile(uid: String, profileId: String, source: String = "device"): Boolean {
        val meta = metaStore.load(uid, profileId) ?: return false
        val changes = ArrayList<CloudLocalChange>()
        changes += CloudLocalChange(
            ref = CloudItemRef(CloudItemKind.PROFILE, profileId),
            baseVersion = meta.profileBaseVersion,
            deleted = true,
            payload = null,
        )
        for ((storageKey, item) in meta.items) {
            if (item.syncedFingerprint == CloudSchema.FINGERPRINT_TOMBSTONE) continue
            val ref = CloudItemRef.fromStorageKey(storageKey) ?: continue
            changes += CloudLocalChange(ref, item.baseVersion, true, null)
        }
        val conflicts = LinkedHashMap<String, CloudConflictInfo>()
        val resolver = CloudConflictResolver { change, remote ->
            CloudMergePolicy.resolve(profileId, source, change, remote)
        }
        for (chunk in changes.chunked(MAX_BATCH)) {
            val result = gateway.pushChanges(uid, profileId, chunk, resolver)
            result.conflicts.forEach { conflicts.putIfAbsent(CloudMergePolicy.conflictKey(it), it) }
        }
        conflicts.values.forEach { conflictArchive.archive(it) }
        metaStore.remove(uid, profileId)
        return true
    }

    companion object {
        /** Tamanho de lote seguro dentro do limite de transações/gravações do Firestore. */
        const val MAX_BATCH = 80
    }
}
