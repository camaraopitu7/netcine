package com.lumen.app

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import okhttp3.ResponseBody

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
    fun readBytes(
        stream: InputStream,
        maxBytes: Long = InputLimits.MAX_HTTP_BODY_BYTES.toLong(),
    ): ByteArray {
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
        return out.toByteArray()
    }

    fun readUtf8(
        stream: InputStream,
        maxBytes: Long = InputLimits.MAX_HTTP_BODY_BYTES.toLong(),
    ): String = readBytes(stream, maxBytes).toString(Charsets.UTF_8)
}

/**
 * Leitura limitada de respostas OkHttp. O tamanho declarado em Content-Length é
 * conferido antes de ler e o stream é cortado em [maxBytes] (inclusive quando o
 * servidor mente ou envia chunked). Vale para JSON/HTML/imagens pequenas; mídia
 * em streaming (vídeo, segmentos de download) não passa por aqui.
 */
internal fun ResponseBody?.boundedText(
    maxBytes: Long = InputLimits.MAX_HTTP_BODY_BYTES.toLong(),
): String {
    val body = this ?: throw IOException("Resposta vazia")
    return body.byteStream().use { BoundedIo.readUtf8(it, maxBytes) }
}

internal fun ResponseBody?.boundedBytes(
    maxBytes: Long = InputLimits.MAX_HTTP_BODY_BYTES.toLong(),
): ByteArray {
    val body = this ?: throw IOException("Resposta vazia")
    if (body.contentLength() > maxBytes) throw IOException("Resposta maior que o limite permitido")
    return body.byteStream().use { BoundedIo.readBytes(it, maxBytes) }
}
