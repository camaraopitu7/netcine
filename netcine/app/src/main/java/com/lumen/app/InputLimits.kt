package com.lumen.app

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Tetos para dados vindos da rede e da fronteira Kotlin↔Rust. */
object InputLimits {
    /** Corpo máximo aceito de respostas HTTP de add-ons/metadados (8 MiB). */
    const val MAX_HTTP_BODY_BYTES = 8 * 1024 * 1024

    /** Texto JSON máximo aceito nas chamadas ao núcleo Rust (4 MiB de caracteres). */
    const val MAX_JNI_JSON_CHARS = 4 * 1024 * 1024

    fun isPayloadTooLarge(text: String, maxChars: Int = MAX_JNI_JSON_CHARS): Boolean =
        text.length > maxChars
}

/** Leitura limitada de streams (evita carregar corpo ilimitado na memória). */
object BoundedIo {
    fun readUtf8(
        stream: InputStream,
        maxBytes: Long = InputLimits.MAX_HTTP_BODY_BYTES.toLong(),
    ): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("Resposta maior que o limite permitido")
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
