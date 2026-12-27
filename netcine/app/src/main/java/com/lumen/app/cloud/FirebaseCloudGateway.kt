package com.lumen.app.cloud

import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.Timestamp
import com.lumen.app.ProfileIdentity
import com.lumen.app.SavedTitle
import com.lumen.app.WatchEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Gateway Firestore do contrato [CloudGateway].
 *
 * - Leituras decodificam com [CloudCodec]; documento existente com esquema
 *   desconhecido/inválido é ignorado (KeepRemote) e nunca sobrescrito.
 * - Leituras de itens validam docId = SHA-256(key) (preferências: docId = key).
 * - [pushChanges] roda em transação(ões) de até 80 alterações: todas as leituras
 *   (perfil primeiro, depois cada documento) acontecem antes de qualquer escrita.
 * - O histórico adapta o "updatedAt" do payload (WatchEntry) para "entryUpdatedAt"
 *   no documento, porque "updatedAt" é reservado ao timestamp do servidor.
 */
class FirebaseCloudGateway(
    app: FirebaseApp,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(app),
) : CloudGateway {

    override suspend fun listProfiles(uid: String): List<CloudRecord> {
        requireUid(uid)
        return mappedFirestore {
            // Sem orderBy: ordena no cliente para não depender de índice.
            val snapshot = profilesCol(uid).get().await()
            snapshot.documents.mapNotNull { doc ->
                if (!ProfileIdentity.isValidId(doc.id)) return@mapNotNull null
                decodeSnapshot(CloudItemKind.PROFILE, doc.id, doc)
            }.sortedWith(compareBy<CloudRecord> { it.ref.key }.thenBy { it.updatedAt })
        }
    }

    override suspend fun pullProfile(uid: String, profileId: String): RemoteProfileSnapshot {
        requireUid(uid)
        requireProfileId(profileId)
        return mappedFirestore {
            val profileSnap = profileDoc(uid, profileId).get().await()
            val profile = decodeSnapshot(CloudItemKind.PROFILE, profileId, profileSnap)
            // Documento existente porém ilegível (esquema futuro/adulterado) NÃO é ausência:
            // lançar erro específico impede que o sync trate como perfil removido (tombstone)
            // ou que a migração classifique como perfil novo e tente sobrescrever.
            if (profileSnap.exists() && profile == null) throw unknownSchema()
            val items = LinkedHashMap<CloudItemRef, CloudRecord>()
            for (kind in ITEM_KINDS) {
                val snapshot = itemsCol(uid, profileId, kind).get().await()
                for (doc in snapshot.documents) {
                    if (!doc.exists()) continue
                    val record = decodeItemSnapshot(kind, doc) ?: throw unknownSchema()
                    items[record.ref] = record
                }
            }
            RemoteProfileSnapshot(profile = profile, items = items)
        }
    }

    override suspend fun pushChanges(
        uid: String,
        profileId: String,
        changes: List<CloudLocalChange>,
        resolver: CloudConflictResolver,
    ): CloudPushResult {
        requireUid(uid)
        requireProfileId(profileId)
        if (changes.isEmpty()) return CloudPushResult()
        val conflicts = ArrayList<CloudConflictInfo>()
        var written = 0
        for (chunk in changes.chunked(MAX_TRANSACTION_CHANGES)) {
            val result = mappedFirestore { pushChunk(uid, profileId, chunk, resolver) }
            conflicts.addAll(result.conflicts)
            written += result.written
        }
        return CloudPushResult(records = emptyMap(), conflicts = conflicts, written = written)
    }

    private suspend fun pushChunk(
        uid: String,
        profileId: String,
        chunk: List<CloudLocalChange>,
        resolver: CloudConflictResolver,
    ): CloudPushResult = firestore.runTransaction<CloudPushResult> { txn ->
        // 1) Lê o perfil primeiro: é ele que define se itens podem ser gravados.
        val profileRef = profileDoc(uid, profileId)
        val profileSnap = txn.get(profileRef)
        val remoteProfile = decodeSnapshot(CloudItemKind.PROFILE, profileId, profileSnap)
        val profileInvalid = profileSnap.exists() && remoteProfile == null
        val blockItemWrites = profileInvalid || remoteProfile?.deleted == true

        val conflicts = ArrayList<CloudConflictInfo>()
        val pending = ArrayList<PendingWrite>()

        // 2) Demais leituras e decisões do resolver (nenhuma escrita ainda).
        for (change in chunk) {
            val ref = change.ref
            if (ref.kind == CloudItemKind.PROFILE) {
                if (ref.key != profileId) throw invalidData()
                if (profileInvalid) continue // esquema desconhecido: nunca sobrescreve
                val resolution = resolver.resolve(change, remoteProfile)
                resolution.conflict?.let { conflicts += it }
                val decision = resolution.decision
                if (decision is CloudConflictDecision.WriteLocal) {
                    pending += PendingWrite(profileRef, ref.kind, ref.key, decision.deleted, decision.payload)
                }
                continue
            }
            // Perfil remoto apagado (tombstone) ou desconhecido: itens ficam como estão.
            if (blockItemWrites) continue
            if (ref.kind == CloudItemKind.PREFERENCE && !CloudSchema.isPreferenceKey(ref.key)) {
                throw invalidData()
            }
            if (ref.key.isEmpty() || ref.key.length > CloudSchema.MAX_KEY_LEN) throw invalidData()
            val docRef = itemDoc(uid, profileId, ref)
            val snap = txn.get(docRef)
            val remote = decodeSnapshot(ref.kind, ref.key, snap)
            if (snap.exists() && remote == null) continue // inválido/desconhecido: KeepRemote
            val resolution = resolver.resolve(change, remote)
            resolution.conflict?.let { conflicts += it }
            val decision = resolution.decision
            if (decision is CloudConflictDecision.WriteLocal) {
                pending += PendingWrite(docRef, ref.kind, ref.key, decision.deleted, decision.payload)
            }
        }

        // 3) Todas as leituras terminaram; só então valida e escreve.
        val prepared = pending.map { write ->
            write to documentFields(write.kind, write.key, write.deleted, write.payload)
        }
        for ((write, fields) in prepared) {
            txn.set(write.doc, fields)
        }
        // Os conflitos são acumulados dentro do lambda para não duplicar em retry.
        CloudPushResult(records = emptyMap(), conflicts = conflicts, written = prepared.size)
    }.await()

    override suspend fun deleteAccountData(uid: String) {
        requireUid(uid)
        mappedFirestore {
            // Apaga primeiro os dados dos perfis e depois o doc do perfil; se falhar
            // no meio, a próxima execução encontra o perfil e continua (idempotente).
            deleteAllProfiles(uid)
            deleteAllInCollection(devicesCol(uid))
            userDoc(uid).delete().await()
        }
    }

    override suspend fun upsertDevice(uid: String, device: CloudDevice) {
        requireUid(uid)
        validateDevice(device)
        val ref = devicesCol(uid).document(device.deviceId)
        mappedFirestore {
            firestore.runTransaction<Unit> { txn ->
                val snap = txn.get(ref)
                val serverNow = FieldValue.serverTimestamp()
                val existed = snap.exists()
                val fields = HashMap<String, Any?>()
                fields["deviceId"] = device.deviceId
                fields["label"] = device.label
                fields["platform"] = device.platform
                fields["schemaVersion"] = CloudSchema.VERSION
                // createdAt e revoked existentes são preservados; updatedAt é sempre novo.
                fields["createdAt"] = if (existed) snap.getTimestamp("createdAt") ?: serverNow else serverNow
                fields["updatedAt"] = serverNow
                fields["revoked"] = if (existed) snap.getBoolean("revoked") ?: device.revoked else device.revoked
                txn.set(ref, fields)
                Unit
            }.await()
        }
    }

    override suspend fun listDevices(uid: String): List<CloudDevice> {
        requireUid(uid)
        return mappedFirestore {
            devicesCol(uid).get().await().documents
                .mapNotNull { decodeDevice(it) }
                .sortedWith(compareBy<CloudDevice> { it.deviceId })
        }
    }

    override suspend fun revokeDevice(uid: String, deviceId: String) {
        requireUid(uid)
        requireDeviceId(deviceId)
        val ref = devicesCol(uid).document(deviceId)
        mappedFirestore {
            firestore.runTransaction<Unit> { txn ->
                val snap = txn.get(ref)
                if (snap.exists()) {
                    txn.update(
                        ref,
                        mapOf("revoked" to true, "updatedAt" to FieldValue.serverTimestamp()),
                    )
                }
                Unit
            }.await()
        }
    }

    override suspend fun removeDevice(uid: String, deviceId: String) {
        requireUid(uid)
        requireDeviceId(deviceId)
        mappedFirestore {
            devicesCol(uid).document(deviceId).delete().await()
        }
    }

    // ------------------------------------------------------------ caminhos

    private fun userDoc(uid: String): DocumentReference =
        firestore.collection(CloudSchema.USERS).document(uid)

    private fun profilesCol(uid: String): CollectionReference =
        userDoc(uid).collection(CloudSchema.PROFILES)

    private fun profileDoc(uid: String, profileId: String): DocumentReference =
        profilesCol(uid).document(profileId)

    private fun devicesCol(uid: String): CollectionReference =
        userDoc(uid).collection(CloudSchema.DEVICES)

    private fun itemsCol(uid: String, profileId: String, kind: CloudItemKind): CollectionReference =
        profileDoc(uid, profileId).collection(collectionName(kind))

    private fun itemDoc(uid: String, profileId: String, ref: CloudItemRef): DocumentReference {
        val id = if (ref.kind == CloudItemKind.PREFERENCE) ref.key else CloudSchema.docIdFor(ref.key)
        return itemsCol(uid, profileId, ref.kind).document(id)
    }

    private fun collectionName(kind: CloudItemKind): String = when (kind) {
        CloudItemKind.HISTORY -> CloudSchema.HISTORY
        CloudItemKind.SAVED -> CloudSchema.SAVED
        CloudItemKind.RATING -> CloudSchema.RATINGS
        CloudItemKind.TRAILER -> CloudSchema.TRAILERS
        CloudItemKind.PREFERENCE -> CloudSchema.PREFERENCES
        CloudItemKind.PROFILE -> throw IllegalArgumentException("PROFILE não é subcoleção")
    }

    // ------------------------------------------------------------ leitura

    private fun decodeSnapshot(
        kind: CloudItemKind,
        expectedKey: String,
        snap: DocumentSnapshot,
    ): CloudRecord? {
        if (!snap.exists()) return null
        val updatedAt = snap.getTimestamp("updatedAt")?.let { toMillis(it) } ?: return null
        if (updatedAt <= 0L) return null
        val raw = snap.data ?: return null
        val data = if (kind == CloudItemKind.HISTORY) historyDataForDecode(raw) else raw
        return CloudCodec.decodeRecord(kind, expectedKey, data, updatedAt)
    }

    private fun decodeItemSnapshot(kind: CloudItemKind, doc: DocumentSnapshot): CloudRecord? {
        if (!doc.exists()) return null
        if (kind == CloudItemKind.PREFERENCE) {
            val key = doc.id
            if (!CloudSchema.isPreferenceKey(key)) return null
            return decodeSnapshot(kind, key, doc)
        }
        val data = doc.data ?: return null
        val key = data["key"] as? String ?: return null
        if (key.isEmpty() || key.length > CloudSchema.MAX_KEY_LEN) return null
        // O id do documento precisa ser o SHA-256 hex da chave lógica.
        if (doc.id != CloudSchema.docIdFor(key)) return null
        return decodeSnapshot(kind, key, doc)
    }

    private fun historyDataForDecode(raw: Map<String, Any?>): Map<String, Any?> {
        val entryUpdated = raw["entryUpdatedAt"] as? Number ?: return raw
        val copy = HashMap<String, Any?>(raw.size + 1)
        copy.putAll(raw)
        // O payload do histórico guarda o próprio updatedAt (WatchEntry) em
        // "entryUpdatedAt"; CloudCodec.decodePayload espera "updatedAt" numérico.
        copy["updatedAt"] = entryUpdated.toLong()
        copy.remove("entryUpdatedAt")
        return copy
    }

    private fun decodeDevice(snap: DocumentSnapshot): CloudDevice? {
        if (!snap.exists()) return null
        val data = snap.data ?: return null
        val deviceId = data["deviceId"] as? String ?: return null
        if (deviceId != snap.id) return null
        val label = data["label"] as? String ?: return null
        if (label.isEmpty() || label.length > CloudSchema.MAX_DEVICE_LABEL) return null
        val platform = data["platform"] as? String ?: return null
        if (platform != "phone" && platform != "tv") return null
        val version = (data["schemaVersion"] as? Number)?.toLong() ?: return null
        if (version != CloudSchema.VERSION) return null
        val revoked = data["revoked"] as? Boolean ?: return null
        val created = snap.getTimestamp("createdAt") ?: return null
        val updated = snap.getTimestamp("updatedAt") ?: return null
        return CloudDevice(
            deviceId = deviceId,
            label = label,
            platform = platform,
            createdAt = toMillis(created),
            updatedAt = toMillis(updated),
            revoked = revoked,
        )
    }

    // ------------------------------------------------------------ escrita

    private data class PendingWrite(
        val doc: DocumentReference,
        val kind: CloudItemKind,
        val key: String,
        val deleted: Boolean,
        val payload: CloudPayload?,
    )

    private fun documentFields(
        kind: CloudItemKind,
        key: String,
        deleted: Boolean,
        payload: CloudPayload?,
    ): Map<String, Any?> {
        val fields = LinkedHashMap<String, Any?>()
        fields["schemaVersion"] = CloudSchema.VERSION
        fields["key"] = key
        fields["deleted"] = deleted
        fields["updatedAt"] = FieldValue.serverTimestamp()
        if (!deleted) {
            fields.putAll(payloadFields(kind, key, payload ?: throw invalidData()))
        }
        return fields
    }

    private fun payloadFields(kind: CloudItemKind, key: String, payload: CloudPayload): Map<String, Any?> {
        if (payload.kind() != kind) throw invalidData()
        val normalized = CloudCodec.normalize(payload)
        if (!isPayloadValid(kind, key, normalized)) throw invalidData()
        val encoded = CloudCodec.encodePayload(normalized)
        val fields = LinkedHashMap<String, Any?>(encoded.size)
        for ((name, value) in encoded) {
            if (value == null) continue
            if (kind == CloudItemKind.HISTORY && name == "updatedAt") {
                // WatchEntry.updatedAt é o instante do progresso (payload), mas o
                // documento reserva "updatedAt" para o timestamp do servidor; grava
                // em "entryUpdatedAt" e a leitura restaura o nome antes do codec.
                fields["entryUpdatedAt"] = value
            } else {
                fields[name] = value
            }
        }
        return fields
    }

    private fun isPayloadValid(kind: CloudItemKind, key: String, payload: CloudPayload): Boolean = when (payload) {
        is CloudPayload.ProfileName ->
            kind == CloudItemKind.PROFILE && payload.name.length in 1..20
        is CloudPayload.History ->
            kind == CloudItemKind.HISTORY && validHistoryForWrite(payload.entry)
        is CloudPayload.Saved ->
            kind == CloudItemKind.SAVED && validSavedForWrite(payload.item)
        is CloudPayload.Trailer ->
            kind == CloudItemKind.TRAILER && validSavedForWrite(payload.item)
        is CloudPayload.Rating ->
            kind == CloudItemKind.RATING && payload.value in RATING_VALUES && validSavedForWrite(payload.title)
        is CloudPayload.Preference ->
            kind == CloudItemKind.PREFERENCE &&
                CloudSchema.isPreferenceKey(key) &&
                CloudSchema.isValidPreferenceValue(key, payload.value)
    }

    private fun validHistoryForWrite(e: WatchEntry): Boolean =
        e.key.isNotEmpty() && e.key.length <= CloudSchema.MAX_KEY_LEN &&
            e.id.length in 1..CloudSchema.MAX_TITLE_ID &&
            e.type.length in 1..40 &&
            e.name.length in 1..CloudSchema.MAX_NAME_LEN &&
            fits(e.poster, CloudSchema.MAX_URL_LEN) &&
            fits(e.background, CloudSchema.MAX_URL_LEN) &&
            fits(e.releaseInfo, CloudSchema.MAX_URL_LEN) &&
            fits(e.ageRating, 40) &&
            e.genres.size <= CloudSchema.MAX_GENRES &&
            e.genres.all { it.isNotEmpty() && it.length <= CloudSchema.MAX_GENRE_LEN } &&
            e.season in 0..10000 &&
            e.episode in 0..10000 &&
            e.epTitle.length <= CloudSchema.MAX_EP_TITLE &&
            e.pos >= 0L && e.dur >= 0L && e.t >= 0L &&
            e.effectiveUpdatedAt() >= 0L &&
            e.videoId.length <= CloudSchema.MAX_VIDEO_ID &&
            (e.completedAt ?: 0L) >= 0L

    private fun validSavedForWrite(s: SavedTitle): Boolean =
        s.id.length in 1..CloudSchema.MAX_TITLE_ID &&
            s.type.length in 1..40 &&
            s.name.length in 1..CloudSchema.MAX_NAME_LEN &&
            fits(s.poster, CloudSchema.MAX_URL_LEN) &&
            fits(s.background, CloudSchema.MAX_URL_LEN) &&
            fits(s.releaseInfo, CloudSchema.MAX_URL_LEN) &&
            fits(s.ageRating, 40) &&
            s.genres.size <= CloudSchema.MAX_GENRES &&
            s.genres.all { it.isNotEmpty() && it.length <= CloudSchema.MAX_GENRE_LEN }

    private fun fits(value: String?, max: Int): Boolean = value == null || value.length <= max

    // ------------------------------------------------------------ apagar em lotes

    private suspend fun deleteAllProfiles(uid: String) {
        while (true) {
            val snapshot = profilesCol(uid).limit(PROFILE_PAGE_SIZE.toLong()).get().await()
            if (snapshot.documents.isEmpty()) break
            for (doc in snapshot.documents) {
                val profileId = doc.id
                for (kind in ITEM_KINDS) {
                    deleteAllInCollection(itemsCol(uid, profileId, kind))
                }
                // O doc do perfil sai por último: se algo falhar antes, a próxima
                // execução ainda encontra o perfil e termina de apagar as subcoleções.
                profileDoc(uid, profileId).delete().await()
            }
        }
    }

    private suspend fun deleteAllInCollection(col: CollectionReference) {
        while (true) {
            val snapshot = col.limit(DELETE_BATCH_LIMIT.toLong()).get().await()
            if (snapshot.documents.isEmpty()) break
            val batch = firestore.batch()
            for (doc in snapshot.documents) batch.delete(doc.reference)
            batch.commit().await()
        }
    }

    // ------------------------------------------------------------ validações

    private fun requireUid(uid: String) {
        if (uid.isBlank() || uid.contains('/')) {
            throw CloudException("invalid_user", "Conta inválida.")
        }
    }

    private fun requireProfileId(profileId: String) {
        if (!ProfileIdentity.isValidId(profileId)) {
            throw CloudException("invalid_profile", "Perfil inválido.")
        }
    }

    private fun requireDeviceId(deviceId: String) {
        if (deviceId.isBlank() || deviceId.contains('/')) {
            throw CloudException("invalid_device", MSG_INVALID_DEVICE)
        }
    }

    private fun validateDevice(device: CloudDevice) {
        if (device.deviceId.isBlank() || device.deviceId.contains('/')) {
            throw CloudException("invalid_device", MSG_INVALID_DEVICE)
        }
        if (device.label.isEmpty() || device.label.length > CloudSchema.MAX_DEVICE_LABEL) {
            throw CloudException("invalid_device", MSG_INVALID_DEVICE)
        }
        if (device.platform != "phone" && device.platform != "tv") {
            throw CloudException("invalid_device", MSG_INVALID_DEVICE)
        }
    }

    private fun invalidData(): CloudException = CloudException("invalid_data", MSG_INVALID_DATA)

    private fun unknownSchema(): CloudException = CloudException("remote_schema", MSG_UNKNOWN_SCHEMA)

    // ------------------------------------------------------------ tasks/erros

    private fun toMillis(ts: Timestamp): Long = ts.seconds * 1000L + ts.nanoseconds / 1_000_000L

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
        addOnCompleteListener { done ->
            if (!cont.isActive) return@addOnCompleteListener
            val error = done.exception
            if (error != null) {
                cont.resumeWithException(error)
            } else if (done.isCanceled) {
                cont.resumeWithException(CloudException("firestore_error", MSG_GENERIC))
            } else {
                cont.resume(done.result)
            }
        }
    }

    private suspend fun <T> mappedFirestore(block: suspend () -> T): T {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: CloudException) {
            throw e
        } catch (e: Throwable) {
            throw mapFirestoreError(e)
        }
    }

    private fun mapFirestoreError(error: Throwable): CloudException {
        if (error is CloudException) return error
        if (error is FirebaseNetworkException) {
            return CloudException("network", MSG_NETWORK, error)
        }
        if (error is FirebaseFirestoreException) {
            return when (error.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                    CloudException("permission_denied", MSG_PERMISSION_DENIED, error)
                FirebaseFirestoreException.Code.UNAUTHENTICATED ->
                    CloudException("session_expired", MSG_SESSION_EXPIRED, error)
                FirebaseFirestoreException.Code.UNAVAILABLE,
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                    CloudException("network", MSG_NETWORK, error)
                else -> CloudException("firestore_error", MSG_GENERIC, error)
            }
        }
        return CloudException("firestore_error", MSG_GENERIC, error)
    }

    private companion object {
        const val MAX_TRANSACTION_CHANGES = 80
        const val DELETE_BATCH_LIMIT = 400
        const val PROFILE_PAGE_SIZE = 100

        val ITEM_KINDS = listOf(
            CloudItemKind.HISTORY,
            CloudItemKind.SAVED,
            CloudItemKind.RATING,
            CloudItemKind.TRAILER,
            CloudItemKind.PREFERENCE,
        )
        val RATING_VALUES = setOf(-1, 1, 2)

        const val MSG_PERMISSION_DENIED = "Sem permissão para acessar os dados desta conta."
        const val MSG_SESSION_EXPIRED = "Sua sessão expirou. Entre novamente para continuar."
        const val MSG_UNKNOWN_SCHEMA =
            "Há dados da conta em um formato mais novo ou inválido. Atualize o app; nada foi sobrescrito."
        const val MSG_NETWORK = "Sem conexão com a internet. Tente novamente."
        const val MSG_GENERIC = "Não foi possível acessar os dados da conta. Tente novamente."
        const val MSG_INVALID_DATA = "Dados locais inválidos para sincronizar."
        const val MSG_INVALID_DEVICE = "Dados do dispositivo inválidos."
    }
}
