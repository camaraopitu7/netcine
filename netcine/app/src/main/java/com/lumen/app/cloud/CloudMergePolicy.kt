package com.lumen.app.cloud

import java.math.BigInteger

/**
 * Política determinística e simétrica de conflitos (mesmo resultado nos dois dispositivos,
 * sem depender de relógio local). O timestamp do servidor só decide se houve alteração
 * concorrente desde a versão-base; o vencedor sai sempre do conteúdo.
 *
 * - Conflito live×live: histórico concluído > em andamento; maior fração assistida; avaliação
 *   maior; parental mais restritivo; preferência personalizada > valor padrão; restantes
 *   pelo fingerprint canônico (lexicográfico).
 * - Exclusão sempre vence edição live concorrente (tombstone não ressuscita por sync atrasada).
 * - Tombstone já conhecido (baseVersion == updatedAt remoto) permite recriar o item.
 * - Perdedor é arquivado localmente com as duas versões.
 */
object CloudMergePolicy {

    fun resolve(
        profileId: String,
        source: String,
        change: CloudLocalChange,
        remote: CloudRecord?,
    ): CloudConflictResolution {
        // Sem documento remoto: cria (ou grava tombstone para impedir ressurreição).
        if (remote == null) {
            val decision = if (change.deleted) CloudConflictDecision.WriteLocal(true, null)
            else change.payload?.let { CloudConflictDecision.WriteLocal(false, it) }
                ?: CloudConflictDecision.KeepRemote
            return CloudConflictResolution(decision)
        }

        // Remoto inalterado desde a versão-base: alteração local prevalece.
        if (remote.updatedAt == change.baseVersion) {
            if (remote.deleted && change.deleted) {
                return CloudConflictResolution(CloudConflictDecision.KeepRemote)
            }
            val decision = if (change.deleted) CloudConflictDecision.WriteLocal(true, null)
            else change.payload?.let { CloudConflictDecision.WriteLocal(false, it) }
                ?: CloudConflictDecision.KeepRemote
            return CloudConflictResolution(decision)
        }

        // Houve alteração remota concorrente.
        if (remote.deleted) {
            if (change.deleted) return CloudConflictResolution(CloudConflictDecision.KeepRemote)
            val conflict = CloudConflictInfo(
                profileId = profileId,
                ref = change.ref,
                source = source,
                winner = ConflictVersion(true, null),
                loser = ConflictVersion(false, change.payload),
            )
            return CloudConflictResolution(CloudConflictDecision.KeepRemote, conflict)
        }
        if (change.deleted) {
            val conflict = CloudConflictInfo(
                profileId = profileId,
                ref = change.ref,
                source = source,
                winner = ConflictVersion(true, null),
                loser = ConflictVersion(false, remote.payload),
            )
            return CloudConflictResolution(CloudConflictDecision.WriteLocal(true, null), conflict)
        }

        val localPayload = change.payload ?: return CloudConflictResolution(
            CloudConflictDecision.KeepRemote,
            CloudConflictInfo(
                profileId = profileId,
                ref = change.ref,
                source = source,
                winner = ConflictVersion(false, remote.payload),
                loser = ConflictVersion(false, null),
            ),
        )
        val remotePayload = remote.payload ?: return CloudConflictResolution(
            CloudConflictDecision.WriteLocal(false, localPayload),
            CloudConflictInfo(
                profileId = profileId,
                ref = change.ref,
                source = source,
                winner = ConflictVersion(false, localPayload),
                loser = ConflictVersion(false, null),
            ),
        )

        val localFp = CloudCodec.fingerprint(change.ref.kind, false, localPayload)
        val remoteFp = CloudCodec.fingerprint(change.ref.kind, false, remotePayload)
        if (localFp == remoteFp) return CloudConflictResolution(CloudConflictDecision.KeepRemote)

        val localWins = compareLive(change.ref.kind, localPayload, remotePayload, localFp, remoteFp, change.ref.key) > 0
        val winner = ConflictVersion(false, if (localWins) localPayload else remotePayload)
        val loser = ConflictVersion(false, if (localWins) remotePayload else localPayload)
        val info = CloudConflictInfo(profileId, change.ref, source, winner, loser)
        val decision = if (localWins) CloudConflictDecision.WriteLocal(false, localPayload)
        else CloudConflictDecision.KeepRemote
        return CloudConflictResolution(decision, info)
    }

    /** > 0 quando a versão local vence; < 0 quando a remota vence; 0 se equivalentes. */
    fun compareLive(
        kind: CloudItemKind,
        local: CloudPayload,
        remote: CloudPayload,
        localFp: String = CloudCodec.fingerprint(kind, false, local),
        remoteFp: String = CloudCodec.fingerprint(kind, false, remote),
        key: String = "",
    ): Int {
        when (kind) {
            CloudItemKind.HISTORY -> {
                val a = (local as? CloudPayload.History)?.entry
                val b = (remote as? CloudPayload.History)?.entry
                if (a != null && b != null) {
                    if (a.done != b.done) return if (a.done) 1 else -1
                    val frac = compareFraction(a.pos, a.dur, b.pos, b.dur)
                    if (frac != 0) return frac
                }
            }
            CloudItemKind.RATING -> {
                val a = (local as? CloudPayload.Rating)?.value
                val b = (remote as? CloudPayload.Rating)?.value
                if (a != null && b != null && a != b) return a.compareTo(b)
            }
            CloudItemKind.PREFERENCE -> {
                val a = (local as? CloudPayload.Preference)?.value
                val b = (remote as? CloudPayload.Preference)?.value
                if (a != null && b != null) {
                    if (key == "parental") {
                        val ka = parentalRank(a)
                        val kb = parentalRank(b)
                        if (ka != kb) return ka.compareTo(kb)
                    } else if (key in CloudSchema.PREFERENCE_KEYS) {
                        // Valor personalizado vence o padrão do app (ex.: importar um perfil
                        // remoto não deve sobrescrever preferências customizadas com defaults).
                        val def = CloudSchema.defaultPreference(key)
                        val aDefault = a == def
                        val bDefault = b == def
                        if (aDefault != bDefault) return if (aDefault) -1 else 1
                    }
                }
            }
            else -> Unit
        }
        return localFp.compareTo(remoteFp)
    }

    private fun compareFraction(aPos: Long, aDur: Long, bPos: Long, bDur: Long): Int {
        val ad = aDur.coerceAtLeast(1L).toBigIntegerSafe()
        val bd = bDur.coerceAtLeast(1L).toBigIntegerSafe()
        val left = aPos.coerceAtLeast(0L).toBigIntegerSafe().multiply(bd)
        val right = bPos.coerceAtLeast(0L).toBigIntegerSafe().multiply(ad)
        return left.compareTo(right)
    }

    private fun Long.toBigIntegerSafe(): BigInteger = BigInteger.valueOf(this)

    private val PARENTAL_ORDER = mapOf(
        "free" to 0,
        "10" to 10,
        "12" to 12,
        "14" to 14,
        "16" to 16,
        "18" to 18,
    )

    /** Quanto maior, mais restritivo. Valor desconhecido conta como o mais restritivo (fail-closed). */
    fun parentalRank(value: String): Int = PARENTAL_ORDER[value] ?: 19

    fun conflictKey(info: CloudConflictInfo): String =
        info.ref.storageKey + "#" +
            CloudCodec.fingerprint(info.ref.kind, info.winner.deleted, info.winner.payload) + "#" +
            info.loser?.let { CloudCodec.fingerprint(info.ref.kind, it.deleted, it.payload) }.orEmpty()
}
