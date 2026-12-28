package com.lumen.app.cloud

import com.lumen.app.ProfileIdentity

/**
 * Candidato à restauração em um aparelho sem perfis locais (instalação limpa ou depois de
 * limpar os dados do app). O PIN nunca sai do aparelho, então o perfil restaurado nasce sem PIN.
 */
data class CloudRestoreCandidate(
    val profileId: String,
    val name: String,
)

/** Decide quais perfis da conta podem ser restaurados neste aparelho. */
object CloudRestorePlanner {

    /**
     * Perfis vivos da conta, com UUID e nome válidos, que ainda não existem localmente.
     * Mantém a ordem recebida e ignora duplicados, tombstones e itens de outro tipo.
     */
    fun candidates(
        remoteProfiles: List<CloudRecord>,
        localIds: Set<String> = emptySet(),
    ): List<CloudRestoreCandidate> {
        val out = ArrayList<CloudRestoreCandidate>()
        val seen = HashSet<String>()
        for (rec in remoteProfiles) {
            if (rec.ref.kind != CloudItemKind.PROFILE || rec.deleted) continue
            val profileId = rec.ref.key
            if (!ProfileIdentity.isValidId(profileId)) continue
            if (profileId in localIds) continue
            val rawName = (rec.payload as? CloudPayload.ProfileName)?.name ?: continue
            val name = ProfileIdentity.normalizeName(rawName)
            if (ProfileIdentity.nameError(name) != null) continue
            if (!seen.add(profileId)) continue
            out += CloudRestoreCandidate(profileId, name)
        }
        return out
    }
}
