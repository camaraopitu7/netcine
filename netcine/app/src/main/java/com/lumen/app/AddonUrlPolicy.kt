package com.lumen.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException

/**
 * Política de URLs para add-ons: só HTTPS em hosts públicos.
 *
 * Impede que um link `stremio://`, um add-on colado ou um HTML importado faça o
 * app buscar recursos em IPs locais/privados (SSRF na rede doméstica), em
 * `localhost` ou por HTTP em texto claro.
 */
object AddonUrlPolicy {
    class UnsafeUrlException(message: String) : IllegalArgumentException(message)

    private val BLOCKED_SUFFIXES = listOf(
        ".local", ".localhost", ".internal", ".lan", ".home", ".home.arpa", ".localdomain",
    )

    private fun fail(message: String): Nothing = throw UnsafeUrlException(message)

    /** `host` já sem colchetes, em minúsculas e sem ponto final. */
    fun hostOf(url: String): String? = try {
        URI(url).host?.lowercase()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    private fun isIpv4Literal(host: String): Boolean =
        Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(host)

    private fun isIpv6Literal(host: String): Boolean = host.contains(':')

    private fun isBlockedHostname(host: String): Boolean =
        host == "localhost" || BLOCKED_SUFFIXES.any { host.endsWith(it) }

    /** Confere um literal de IP (sem resolver DNS) contra faixas locais/privadas/reservadas. */
    fun isPrivateAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return true
        val raw = address.address
        if (address is Inet4Address && raw.size == 4) {
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            if (b0 == 0 || b0 >= 240) return true
            if (b0 == 100 && b1 in 64..127) return true // 100.64.0.0/10 (CGNAT)
            if (b0 == 192 && b1 == 0 && (raw[2].toInt() and 0xFF) == 0) return true
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return true // 198.18.0.0/15
            if (b0 == 192 && b1 == 0 && (raw[2].toInt() and 0xFF) == 2) return true // TEST-NET-1
            if (b0 == 198 && b1 == 51 && (raw[2].toInt() and 0xFF) == 100) return true
            if (b0 == 203 && b1 == 0 && (raw[2].toInt() and 0xFF) == 113) return true
            return false
        }
        if (address is Inet6Address && raw.size == 16) {
            // fc00::/7 (unique local) e fe80::/10 (link-local) já são cobertos por
            // isSiteLocalAddress/isLinkLocalAddress na JVM, mas conferimos explícito.
            val first = raw[0].toInt() and 0xFF
            if ((first and 0xFE) == 0xFC) return true
            // ::ffff:a.b.c.d (IPv4 mapeado): confere o IPv4 embutido.
            val mapped = (0..9).all { raw[it].toInt() == 0 } &&
                (raw[10].toInt() and 0xFF) == 0xFF && (raw[11].toInt() and 0xFF) == 0xFF
            if (mapped) {
                val v4 = byteArrayOf(raw[12], raw[13], raw[14], raw[15])
                return isPrivateAddress(InetAddress.getByAddress(v4))
            }
            return false
        }
        return true
    }

    /** Valida esquema/host sem tocar na rede. Lança [UnsafeUrlException] com texto para o usuário. */
    fun validateHttpUrl(url: String, requireHttps: Boolean = true): String {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            fail("Endereço de add-on inválido.")
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && !(scheme == "http" && !requireHttps)) {
            fail(if (requireHttps) "Por segurança, o Netcine só instala add-ons por HTTPS." else "Endereço de add-on inválido.")
        }
        val host = uri.host?.lowercase()?.trimEnd('.')
        if (host.isNullOrBlank()) fail("Endereço de add-on inválido.")
        if (isBlockedHostname(host)) fail("Endereços locais ou da rede interna não são permitidos.")
        if (isIpv4Literal(host) || isIpv6Literal(host)) {
            val literal = host.removePrefix("[").removeSuffix("]")
            val address = try {
                InetAddress.getByName(literal)
            } catch (_: Exception) {
                fail("Endereço de add-on inválido.")
            }
            if (isPrivateAddress(address)) fail("Endereços locais ou da rede interna não são permitidos.")
        }
        return url
    }

    /**
     * Validação completa e bloqueante (também usada como interceptor de rede):
     * confere esquema/host e o que o DNS resolve. Se o domínio apontar para a
     * rede local (ex.: um domínio público com registro A 192.168.x.x), recusa.
     */
    fun requirePublicHttpUrl(url: String, requireHttps: Boolean = true): String {
        val valid = validateHttpUrl(url, requireHttps)
        val host = hostOf(valid) ?: fail("Endereço de add-on inválido.")
        if (isIpv4Literal(host) || isIpv6Literal(host)) return valid
        val addresses = try {
            InetAddress.getAllByName(host).toList()
        } catch (_: UnknownHostException) {
            emptyList() // deixa a falha de rede normal acontecer no fetch
        } catch (_: Exception) {
            emptyList()
        }
        if (addresses.any { isPrivateAddress(it) }) {
            fail("Endereços locais ou da rede interna não são permitidos.")
        }
        return valid
    }

    suspend fun validateForFetch(url: String, requireHttps: Boolean = true): String =
        withContext(Dispatchers.IO) { requirePublicHttpUrl(url, requireHttps) }
}
