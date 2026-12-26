package com.lumen.app.cast

import android.util.Base64
import com.lumen.app.Http
import com.lumen.app.boundedText
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Ponte de vídeo na rede local.
 *
 * A TV (Chromecast / Google TV) busca o vídeo direto na internet e não consegue
 * mandar cabeçalhos como Referer ou User-Agent. Muitos servidores recusam o vídeo
 * sem eles. Então o celular abre um servidor HTTP simples na rede Wi-Fi: a TV
 * pede o vídeo aqui, e o Netcine busca lá fora já com os cabeçalhos certos e
 * entrega. As listas HLS (.m3u8) são reescritas para os trechos também passarem
 * por aqui.
 *
 * Segurança: o endereço do celular fica acessível a qualquer aparelho da mesma
 * rede Wi-Fi, então cada transmissão recebe um token secreto aleatório (que só a
 * TV recebe no endereço enviado pelo Chromecast) e a ponte só busca URLs que o
 * próprio app autorizou (o vídeo pedido e os trechos/variantes das playlists).
 * Assim ninguém na rede usa o celular como proxy aberto.
 */
object LanProxy {
    private const val FLAGS = Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING
    private const val MAX_ALLOWED_URLS = 8192
    private const val SESSION_TTL_MS = 6 * 60 * 60 * 1000L

    private var server: ServerSocket? = null
    private var port = 0
    private val pool = Executors.newFixedThreadPool(8)
    private val uriAttr = Regex("""URI="([^"]+)"""")
    private val random = SecureRandom()

    // Cliente próprio para os fluxos da TV: sem callTimeout (vídeo longo) e com
    // espaço para áudio, vídeo e trechos HLS ao mesmo tempo.
    private val upstream: OkHttpClient = Http.mediaClient.newBuilder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 8
        })
        .build()

    @Volatile private var token: String = ""
    @Volatile private var originHost: String = ""
    @Volatile private var sessionStartedAt: Long = 0L

    @Volatile private var extra: Map<String, String> = emptyMap()

    private val allowed = HashSet<String>()
    private val allowedOrder = ArrayDeque<String>()

    @Synchronized
    private fun ensure(): Int {
        val current = server
        if (current != null && !current.isClosed) return port
        val fresh = ServerSocket(0)
        server = fresh
        port = fresh.localPort
        Thread({ accept(fresh) }, "netcine-lan").apply {
            isDaemon = true
            start()
        }
        return port
    }

    private fun newToken(): String {
        val bytes = ByteArray(18)
        random.nextBytes(bytes)
        return Base64.encodeToString(bytes, FLAGS)
    }

    @Synchronized
    private fun authorize(url: String) {
        if (url.isEmpty() || !isWebUrl(url)) return
        if (allowed.add(url)) {
            allowedOrder.addLast(url)
            while (allowedOrder.size > MAX_ALLOWED_URLS) {
                allowed.remove(allowedOrder.removeFirst())
            }
        }
    }

    @Synchronized
    private fun isAllowed(url: String): Boolean {
        if (sessionStartedAt == 0L || System.currentTimeMillis() - sessionStartedAt > SESSION_TTL_MS) return false
        return allowed.contains(url)
    }

    private fun isWebUrl(url: String): Boolean = try {
        val u = URI(url)
        val scheme = u.scheme?.lowercase()
        (scheme == "http" || scheme == "https") && !u.host.isNullOrBlank()
    } catch (_: Exception) {
        false
    }

    private fun tokenMatches(candidate: String?): Boolean {
        val current = token
        if (current.isEmpty() || candidate.isNullOrEmpty()) return false
        return MessageDigest.isEqual(current.toByteArray(), candidate.toByteArray())
    }

    /** Endereço que a TV usa para pedir o vídeo ao celular, já com os cabeçalhos guardados. */
    fun urlFor(target: String, headers: Map<String, String>): String? {
        if (!isWebUrl(target)) return null
        val ip = localIp() ?: return null
        return try {
            synchronized(this) {
                val fresh = newToken()
                token = fresh
                extra = headers.toMap()
                originHost = (runCatching { URI(target).host }.getOrNull() ?: "").lowercase(java.util.Locale.ROOT)
                sessionStartedAt = System.currentTimeMillis()
                allowed.clear()
                allowedOrder.clear()
                authorize(target)
                "http://$ip:${ensure()}/t/$fresh/s?u=" + encode(target)
            }
        } catch (e: Exception) {
            null
        }
    }

    fun stop() {
        synchronized(this) {
            runCatching { server?.close() }
            server = null
            port = 0
            token = ""
            extra = emptyMap()
            originHost = ""
            sessionStartedAt = 0L
            allowed.clear()
            allowedOrder.clear()
        }
    }

    /** IPv4 da rede Wi-Fi, que a TV consegue alcançar. */
    fun localIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress
    } catch (e: Exception) {
        null
    }

    private fun accept(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: Exception) {
                break
            }
            pool.execute { handle(client) }
        }
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 20_000
            val reader = BufferedInputStream(client.getInputStream()).bufferedReader(Charsets.ISO_8859_1)
            val first = reader.readLine() ?: return
            val out = client.getOutputStream()
            if (first.length > 2048) {
                reply(out, 414, "Endereço muito longo")
                client.close()
                return
            }
            val parts = first.split(' ')
            val method = parts.getOrNull(0).orEmpty().uppercase().ifEmpty { "GET" }
            val path = parts.getOrNull(1) ?: "/"
            if (method != "GET" && method != "HEAD") {
                reply(out, 405, "Método não permitido")
                client.close()
                return
            }
            var headers = 0
            var range: String? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (++headers > 64 || line.length > 8192) {
                    reply(out, 431, "Cabeçalho inválido")
                    client.close()
                    return
                }
                // Só o Range é aproveitado do cliente da LAN; os demais cabeçalhos
                // são ignorados para não influenciar na busca externa.
                val cut = line.indexOf(':')
                if (cut > 0 && line.substring(0, cut).trim().equals("Range", ignoreCase = true)) {
                    range = line.substring(cut + 1).trim().takeIf { it.isNotEmpty() }
                }
            }
            val askedToken = tokenFrom(path)
            if (!tokenMatches(askedToken)) {
                reply(out, 403, "Acesso negado")
                client.close()
                return
            }
            val target = decode(path)
            if (target == null || !isAllowed(target)) {
                reply(out, 403, "Acesso negado")
                client.close()
                return
            }
            val sessionToken = token
            // Cabeçalhos sensíveis (Cookie, Authorization, Referer, Origin) só
            // seguem para o host original do vídeo. Segmentos/chaves HLS em
            // outros hosts recebem apenas cabeçalhos inofensivos (UA, Accept).
            val targetHost = (runCatching { URI(target).host }.getOrNull() ?: "").lowercase(java.util.Locale.ROOT)
            val guard = CastHeaderPolicy.filter(extra, targetHost, originHost)
            val call = Request.Builder().url(target).get()
            guard.forEach { (k, v) -> runCatching { call.header(k, v) } }
            if (guard.keys.none { it.equals("User-Agent", true) }) call.header("User-Agent", Http.PLAYER_UA)
            range?.let { call.header("Range", it) }

            upstream.newCall(call.build()).execute().use { response ->
                val type = response.header("Content-Type").orEmpty()
                val isPlaylist = response.isSuccessful && (
                    type.contains("mpegurl", true) ||
                        target.substringBefore('?').endsWith(".m3u8", true)
                    )
                if (isPlaylist) {
                    val text = response.body?.boundedText().orEmpty()
                    val data = rewrite(text, response.request.url.toString(), sessionToken).toByteArray()
                    val head = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/vnd.apple.mpegurl\r\n" +
                        "Content-Length: ${data.size}\r\n" +
                        "Access-Control-Allow-Origin: *\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(head.toByteArray())
                    if (method != "HEAD") out.write(data)
                } else {
                    val body = response.body
                    val length = body?.contentLength() ?: -1L
                    val status = if (response.code in 200..299) "200 OK" else response.code.toString()
                    val head = StringBuilder("HTTP/1.1 $status\r\n")
                    if (type.isNotEmpty()) head.append("Content-Type: $type\r\n")
                    if (length >= 0) head.append("Content-Length: $length\r\n")
                    response.header("Content-Range")?.let { head.append("Content-Range: $it\r\n") }
                    response.header("Accept-Ranges")?.let { head.append("Accept-Ranges: $it\r\n") }
                    head.append("Access-Control-Allow-Origin: *\r\n")
                    head.append("Connection: close\r\n\r\n")
                    out.write(head.toString().toByteArray())
                    if (method != "HEAD") body?.byteStream()?.copyTo(out)
                }
            }
            out.flush()
            runCatching { client.close() }
        } catch (e: Exception) {
            runCatching { client.close() }
        }
    }

    /** Deixa a lista HLS apontando para esta ponte, inclusive as chaves e os trechos. */
    private fun rewrite(text: String, base: String, sessionToken: String): String {
        val result = StringBuilder(text.length + 512)
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> result.append('\n')
                trimmed.startsWith("#") -> {
                    val withUris = when {
                        trimmed.startsWith("#EXT-X-KEY") ||
                            trimmed.startsWith("#EXT-X-MAP") ||
                            trimmed.startsWith("#EXT-X-MEDIA") ||
                            trimmed.startsWith("#EXT-X-I-FRAME-STREAM-INF") ->
                            trimmed.replace(uriAttr) { m -> "URI=\"" + proxied(m.groupValues[1], base, sessionToken) + "\"" }
                        else -> trimmed
                    }
                    result.append(withUris).append('\n')
                }
                else -> result.append(proxied(trimmed, base, sessionToken)).append('\n')
            }
        }
        return result.toString()
    }

    private fun proxied(link: String, base: String, sessionToken: String): String {
        val absolute = try {
            URI(base).resolve(link).toString()
        } catch (e: Exception) {
            link
        }
        if (!isWebUrl(absolute)) return absolute
        authorize(absolute)
        val ip = localIp() ?: return absolute
        val p = try {
            ensure()
        } catch (e: Exception) {
            return absolute
        }
        return "http://$ip:$p/t/$sessionToken/s?u=" + encode(absolute)
    }

    private fun reply(out: OutputStream, code: Int, message: String) {
        val body = message.toByteArray()
        val head = "HTTP/1.1 $code\r\nContent-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        runCatching {
            out.write(head.toByteArray())
            out.write(body)
            out.flush()
        }
    }

    private fun encode(value: String): String =
        Base64.encodeToString(value.toByteArray(), FLAGS)

    private fun tokenFrom(path: String): String? {
        if (!path.startsWith("/t/")) return null
        val rest = path.removePrefix("/t/")
        val tokenPart = rest.substringBefore('/')
        val tail = rest.substringAfter('/', "")
        return tokenPart.takeIf { it.isNotEmpty() && (tail == "s" || tail.startsWith("s?")) }
    }

    private fun decode(path: String): String? {
        val mark = path.indexOf("u=")
        if (mark < 0) return null
        val raw = path.substring(mark + 2).substringBefore('&')
        return try {
            String(Base64.decode(raw, FLAGS))
        } catch (e: Exception) {
            null
        }
    }

    /** A ponte só funciona se o celular tiver um endereço que a TV alcança. */
    fun available(): Boolean = localIp() != null
}
