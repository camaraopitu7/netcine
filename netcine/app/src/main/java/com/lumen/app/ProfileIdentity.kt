package com.lumen.app

import java.util.UUID

/**
 * Identidade permanente de um perfil e convenções de nome/chaves.
 *
 * O nome exibido pode mudar; o ID (UUID v4) nunca muda e é a chave dos dados do perfil.
 */
object ProfileIdentity {
    private val UUID_RE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val SPACES_RE = Regex("\\s+")

    fun newId(): String = UUID.randomUUID().toString()

    fun isValidId(value: String?): Boolean = value != null && UUID_RE.matches(value)

    /** Nome de perfil normalizado: sem espaços nas pontas e sem espaços repetidos. */
    fun normalizeName(name: String): String = name.trim().replace(SPACES_RE, " ")

    /** Identificador comparável do nome (sem diferenciar maiúsculas/minúsculas). */
    fun nameKey(name: String): String = normalizeName(name).lowercase()

    /** Chave estável para dados de um perfil (preferências locais). */
    fun fieldKey(profileId: String, field: String): String = "$profileId|$field"

    /** Chave namespaced por perfil para dados antes globais (ex.: última fonte do player). */
    fun namespacedKey(scope: String, profileId: String, key: String): String =
        "$scope::$profileId::$key"

    /** Devolve a mensagem de erro do nome, ou null quando o nome é aceito. */
    fun nameError(name: String): String? {
        val n = normalizeName(name)
        return when {
            n.isEmpty() -> "Digite um nome para o perfil."
            n.length > 20 -> "Use um nome com até 20 letras."
            else -> null
        }
    }
}
