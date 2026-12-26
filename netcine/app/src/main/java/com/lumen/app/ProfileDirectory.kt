package com.lumen.app

/**
 * Diretório em memória nome↔ID dos perfis. Usado como fachada de compatibilidade para
 * resolver chamadas antigas por nome até que os consumidores passem a usar `profileId`.
 * Todas as operações normalizam o nome (sem espaços extras e sem diferenciar maiúsculas).
 */
class ProfileDirectory(initial: List<ProfileMigration.ProfileRef> = emptyList()) {
    private val idByName = LinkedHashMap<String, String>()
    private val nameById = LinkedHashMap<String, String>()

    init {
        for (ref in initial) add(ref.id, ref.name)
    }

    /** Registra um perfil novo; recusa ID inválido, nome vazio ou nome já usado por outro ID. */
    @Synchronized
    fun add(id: String, name: String): Boolean {
        if (!ProfileIdentity.isValidId(id)) return false
        val clean = ProfileIdentity.normalizeName(name)
        if (clean.isEmpty()) return false
        val key = ProfileIdentity.nameKey(clean)
        val owner = idByName[key]
        if (owner != null && owner != id) return false
        nameById[id]?.let { old -> idByName.remove(ProfileIdentity.nameKey(old)) }
        idByName[key] = id
        nameById[id] = clean
        return true
    }

    /** Renomeia mantendo o mesmo ID; recusa nome já usado por outro perfil. */
    @Synchronized
    fun rename(id: String, newName: String): Boolean {
        val old = nameById[id] ?: return false
        val clean = ProfileIdentity.normalizeName(newName)
        if (clean.isEmpty()) return false
        val key = ProfileIdentity.nameKey(clean)
        val owner = idByName[key]
        if (owner != null && owner != id) return false
        idByName.remove(ProfileIdentity.nameKey(old))
        idByName[key] = id
        nameById[id] = clean
        return true
    }

    /** Remove pelo ID e devolve o nome que estava registrado (ou null se não existia). */
    @Synchronized
    fun remove(id: String): String? {
        val name = nameById.remove(id) ?: return null
        idByName.remove(ProfileIdentity.nameKey(name))
        return name
    }

    @Synchronized
    fun clear() {
        idByName.clear()
        nameById.clear()
    }

    @Synchronized
    fun idFor(name: String): String? = idByName[ProfileIdentity.nameKey(name)]

    @Synchronized
    fun nameFor(id: String): String? = nameById[id]

    @Synchronized
    fun containsId(id: String): Boolean = nameById.containsKey(id)

    @Synchronized
    fun containsName(name: String): Boolean = idByName.containsKey(ProfileIdentity.nameKey(name))

    @Synchronized
    fun size(): Int = nameById.size

    /** Nomes na ordem de criação (ordem estável do índice em memória). */
    @Synchronized
    fun names(): List<String> = nameById.values.toList()

    /** Retrato ordenado por nome (determinístico) para gravar o índice `profiles`. */
    @Synchronized
    fun snapshot(): List<ProfileMigration.ProfileRef> =
        nameById.entries
            .sortedBy { ProfileIdentity.nameKey(it.value) }
            .map { ProfileMigration.ProfileRef(it.key, it.value) }
}
