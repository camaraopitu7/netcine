package com.lumen.app

/**
 * Controle parental por classificação indicativa.
 *
 * A classificação vem do add-on (`ageRating`). Quando há limite configurado no
 * perfil, o controle é **fail-closed**: título sem classificação reconhecível é
 * bloqueado (não dá para adivinhar) e um valor de limite inválido também nega.
 * Sem limite ("free"/vazio) nada é filtrado.
 */
object ParentalPolicy {
    /** Valor usado quando não há perfil autenticado: tudo bloqueado (fail-closed). */
    const val NO_PROFILE = "18"

    /** "free" (sem limite) ou um número 0..18; valor inválido vira o teto (18). */
    fun limitAge(setting: String?): Int? {
        val s = setting?.trim()?.lowercase()
        if (s.isNullOrEmpty() || s == "free") return null
        return s.toIntOrNull()?.takeIf { it in 0..18 } ?: 18
    }

    /** Converte as classificações mais comuns (Brasil, EUA, TV) em idade mínima. */
    fun ageFromRating(rating: String?): Int? {
        val raw = rating?.trim()?.uppercase()?.replace("_", "-") ?: return null
        if (raw.isEmpty()) return null
        // Classificações brasileiras e numéricas ("12", "12 anos", "BR:14").
        val digits = Regex("""\d{1,2}""").find(raw)?.value?.toIntOrNull()
        if (digits != null) return digits.coerceIn(0, 18)
        return when (raw) {
            "L", "LIVRE", "G", "TV-G", "TV-Y", "TV-Y7", "ALL", "GERAL" -> 0
            "PG", "TV-PG", "APTA" -> 10
            "PG-13" -> 13
            "R", "TV-14", "MA", "M", "TV-MA", "NC-17", "AO", "18" -> 18
            "14", "16" -> raw.toInt()
            else -> null
        }
    }

    /**
     * O título pode aparecer/tocar neste perfil?
     * - sem limite configurado: sim;
     * - limite inválido: não (fail-closed);
     * - com limite e classificação ausente/não reconhecida: não (fail-closed);
     * - caso contrário, idade mínima <= limite.
     */
    fun allows(setting: String?, rating: String?): Boolean {
        val s = setting?.trim()?.lowercase()
        if (s.isNullOrEmpty() || s == "free") return true
        val limit = s.toIntOrNull()?.takeIf { it in 0..18 } ?: return false
        val age = ageFromRating(rating) ?: return false
        return age <= limit
    }

    /** O que é exigido para criar um perfil novo, conforme os perfis existentes. */
    enum class CreateGuard { Open, RequireGuardianPin, BlockedNoGuardian }

    /**
     * Criação de perfil protegida: se algum perfil tem PIN, exige o PIN de um
     * responsável; se existe controle parental configurado sem nenhum PIN, a criação
     * fica bloqueada até configurar um responsável (não dá para contornar criando outro perfil).
     */
    fun creationGuard(hasPin: List<Boolean>, parental: List<String>): CreateGuard {
        if (hasPin.any { it }) return CreateGuard.RequireGuardianPin
        if (parental.any { limitAge(it) != null }) return CreateGuard.BlockedNoGuardian
        return CreateGuard.Open
    }
}
