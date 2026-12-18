package com.lumen.app.cast

import android.util.Base64
import com.lumen.app.Http
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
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
 */
object LanProxy {
    private const val FLAGS = Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING

    private var server: ServerSocket? = null
    private var port = 0
    private val pool = Executors.newFixedThreadPool(4)
    private val uriAttr = Regex("""URI="([^"]+)"""")

    @Volatile private var extra: Map<String, String> = emptyMap()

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

    /** Endereço que a TV usa para pedir o vídeo ao celular, já com os cabeçalhos guardados. */
    fun urlFor(target: String, headers: Map<String, String>): String? {
        val ip = localIp() ?: return null
        return try {
            extra = headers
            "http://$ip:${ensure()}/s?u=" + encode(target)
        } catch (e: Exception) {
            null
        }
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        port = 0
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
            val method = first.substringBefore(' ').ifEmpty { "GET" }
            val path = first.split(' ').getOrNull(1) ?: "/"
            val asked = HashMap<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val cut = line.indexOf(':')
                if (cut > 0) asked[line.substring(0, cut).trim().lowercase()] = line.substring(cut + 1).trim()
            }
            val out = client.getOutputStream()
            val target = decode(path) ?: run {
                reply(out, 400, "Pedido inválido")
                client.close()
                return
            }
            val guard = HashMap(extra)
            val call = Request.Builder().url(target).get()
            guard.forEach { (k, v) -> runCatching { call.header(k, v) } }
            if (guard.keys.none { it.equals("User-Agent", true) }) call.header("User-Agent", Http.PLAYER_UA)
            asked["range"]?.let { call.header("Range", it) }

            Http.client.newCall(call.build()).execute().use { response ->
                val type = response.header("Content-Type").orEmpty()
                val isPlaylist = type.contains("mpegurl", true) ||
                    target.substringBefore('?').endsWith(".m3u8", true)
                if (isPlaylist) {
                    val text = response.body?.string().orEmpty()
                    val data = rewrite(text, response.request.url.toString()).toByteArray()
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
    private fun rewrite(text: String, base: String): String {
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
                            trimmed.replace(uriAttr) { m -> "URI=\"" + proxied(m.groupValues[1], base) + "\"" }
                        else -> trimmed
                    }
                    result.append(withUris).append('\n')
                }
                else -> result.append(proxied(trimmed, base)).append('\n')
            }
        }
        return result.toString()
    }

    private fun proxied(link: String, base: String): String {
        val absolute = try {
            java.net.URI(base).resolve(link).toString()
        } catch (e: Exception) {
            link
        }
        val ip = localIp() ?: return absolute
        val p = try {
            ensure()
        } catch (e: Exception) {
            return absolute
        }
        return "http://$ip:$p/s?u=" + encode(absolute)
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
