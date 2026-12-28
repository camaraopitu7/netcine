package com.lumen.app.cloud

/**
 * Cifra os valores sensíveis gravados nas preferências da sessão (tokens, e-mail
 * pendente e verificador PKCE). Em produção usa o Android Keystore; nos testes JVM
 * usa a identidade para manter os asserts legíveis.
 */
internal interface SecretCipher {
    fun encrypt(plain: String): String
    fun decrypt(value: String): String?
}

internal object PlainSecretCipher : SecretCipher {
    override fun encrypt(plain: String): String = plain
    override fun decrypt(value: String): String? = value
}
