package com.lumen.app

import android.content.Context
import android.os.SystemClock
import org.libtorrent4j.FileStorage
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Motor de torrent embutido no app (libtorrent4j).
 *
 * Mantém uma única sessão e um único torrent ativo por vez — o que está tocando.
 * O player lê o arquivo de vídeo direto do disco, enquanto o libtorrent prioriza
 * as peças na ordem em que o player precisa delas.
 */
internal object TorrentEngine {
    private const val METADATA_TIMEOUT_MS = 15_000L
    private const val HANDLE_TIMEOUT_MS = 8_000L
    private const val READ_TIMEOUT_MS = 20_000L
    private const val DEADLINE_AHEAD = 5

    private const val DHT_NODES =
        "router.bittorrent.com:6881,router.utorrent.com:6881," +
            "dht.transmissionbt.com:6881,dht.libtorrent.org:25401"

    private val lock = Any()
    private var manager: SessionManager? = null
    private var active: Active? = null
    @Volatile
    private var sessionError: String? = null

    // Limpeza de arquivos fora da thread principal (a tela nunca fica presa apagando GBs).
    private val cleaner = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "netcine-torrent-clean").apply { isDaemon = true }
    }

    class Active(
        val hash: String,
        val magnet: String,
        val dir: File,
        @Volatile var handle: TorrentHandle? = null,
        @Volatile var info: TorrentInfo? = null,
        @Volatile var stream: Stream? = null,
        @Volatile var released: Boolean = false,
    )

    /** Arquivo de vídeo do torrent que o player está lendo. */
    class Stream internal constructor(
        internal val active: Active,
        val file: File,
        val length: Long,
        internal val fileIndex: Int,
        internal val fileOffset: Long,
        internal val firstPiece: Int,
        internal val lastPiece: Int,
        internal val pieceLength: Int,
    ) {
        @Volatile private var raf: RandomAccessFile? = null
        @Volatile private var channel: FileChannel? = null
        @Volatile private var lastScheduledPiece: Int = -1
        @Volatile private var lastScheduledAt: Long = -1L

        /** Posição no arquivo -> índice da peça do torrent. */
        internal fun pieceFor(filePos: Long): Int {
            if (pieceLength <= 0) return firstPiece
            val abs = fileOffset + filePos.coerceIn(0L, (length - 1L).coerceAtLeast(0L))
            return (abs / pieceLength).toInt().coerceIn(firstPiece, lastPiece)
        }

        /** Onde (em bytes do arquivo) termina a peça que contém [filePos]. */
        private fun pieceEnd(filePos: Long): Long {
            val p = pieceFor(filePos)
            val absEnd = (p.toLong() + 1L) * pieceLength.toLong()
            return (absEnd - fileOffset).coerceIn(1L, length)
        }

        /**
         * Pediu uma posição (abertura ou salto na barra): move o download sequencial
         * para a peça correspondente e marca prazo curto nas peças seguintes.
         */
        fun focus(filePos: Long) {
            val h = active.handle ?: return
            val piece = pieceFor(filePos)
            lastScheduledPiece = piece
            lastScheduledAt = SystemClock.elapsedRealtime()
            synchronized(TorrentEngine.lock) {
                if (active.released || !h.isValid()) return
                runCatching {
                    h.setSequentialRange(piece, lastPiece)
                    for (i in 0 until TorrentEngine.DEADLINE_AHEAD) {
                        val p = piece + i
                        if (p > lastPiece) break
                        h.setPieceDeadline(p, i * 1500)
                    }
                    // Abertura (ou volta ao começo): o MKV guarda o índice no
                    // fim do arquivo. Agenda também as últimas peças, sem
                    // atrasar as primeiras, para o player reconhecer duração
                    // e permitir saltos logo no início.
                    if (piece == firstPiece) {
                        val headEnd = minOf(lastPiece, piece + TorrentEngine.DEADLINE_AHEAD - 1)
                        for (i in 0 until TorrentEngine.DEADLINE_AHEAD) {
                            val tail = lastPiece - i
                            if (tail <= headEnd) break
                            h.setPieceDeadline(tail, 1800 + i * 900)
                        }
                    }
                }
            }
        }

        private fun scheduleFor(piece: Int) {
            val now = SystemClock.elapsedRealtime()
            if (piece == lastScheduledPiece && now - lastScheduledAt < 700L) return
            val h = active.handle ?: return
            lastScheduledPiece = piece
            lastScheduledAt = now
            synchronized(TorrentEngine.lock) {
                if (active.released || !h.isValid()) return
                runCatching {
                    h.setSequentialRange(piece, lastPiece)
                    for (i in 0 until TorrentEngine.DEADLINE_AHEAD) {
                        val p = piece + i
                        if (p > lastPiece) break
                        h.setPieceDeadline(p, if (i == 0) 0 else i * 1200)
                    }
                }
            }
        }

        private fun hasPiece(h: TorrentHandle, piece: Int): Boolean =
            try { h.isValid() && h.havePiece(piece) } catch (_: Throwable) { false }

        private fun openChannel(): FileChannel {
            channel?.let { return it }
            synchronized(this) {
                channel?.let { return it }
                val r = RandomAccessFile(file, "r")
                raf = r
                val c = r.channel
                channel = c
                return c
            }
        }

        /**
         * Lê até [max] bytes a partir de [position] no arquivo do torrent, esperando
         * a peça necessária chegar (com tempo limite). Devolve -1 no fim do arquivo.
         */
        fun read(position: Long, dest: ByteArray, offset: Int, max: Int): Int {
            if (active.released) throw IOException("A reprodução deste torrent foi encerrada.")
            if (max <= 0) return 0
            if (position >= length) return -1
            val h = active.handle ?: throw IOException("O torrent não está ativo.")
            if (!h.isValid()) throw IOException("O torrent não está mais ativo.")
            val piece = pieceFor(position)
            scheduleFor(piece)
            val end = pieceEnd(position)
            val want = minOf(max.toLong(), length - position, end - position).toInt().coerceAtLeast(1)
            val deadline = System.currentTimeMillis() + TorrentEngine.READ_TIMEOUT_MS
            var opened = false
            while (true) {
                if (active.released) throw IOException("A reprodução deste torrent foi encerrada.")
                if (hasPiece(h, piece)) {
                    val ch = try {
                        openChannel()
                    } catch (_: Throwable) {
                        null
                    }
                    if (ch != null) {
                        val n = try {
                            ch.read(ByteBuffer.wrap(dest, offset, want), position)
                        } catch (_: Throwable) {
                            -1
                        }
                        if (n > 0) {
                            // Mantém as próximas peças com prazo curto enquanto o player lê.
                            val next = pieceFor(position + n)
                            if (next != piece) scheduleFor(next)
                            return n
                        }
                    }
                    opened = true
                }
                val st = try { h.status() } catch (_: Throwable) { null }
                if (st != null && st.errorCode().isError()) {
                    throw IOException("O torrent parou com erro: ${st.errorCode().message}")
                }
                if (System.currentTimeMillis() > deadline) {
                    val state = st?.state()?.name ?: "?"
                    val peers = st?.numPeers() ?: 0
                    throw IOException(
                        if (!opened) "O torrent não está baixando esta parte a tempo (estado $state, $peers conexões)."
                        else "O arquivo do torrent ainda não está disponível no aparelho."
                    )
                }
                try {
                    Thread.sleep(80L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Leitura do torrent interrompida.")
                }
            }
        }

        internal fun close() {
            synchronized(this) {
                runCatching { channel?.close() }
                runCatching { raf?.close() }
                channel = null
                raf = null
            }
        }
    }

    /** Aceita magnet com hash em hexadecimal (40) ou base32 (32). */
    fun parseHash(magnet: String): String? {
        val m = Regex("(?i)xt=urn:btih:([a-z0-9]+)").find(magnet) ?: return null
        val raw = m.groupValues[1]
        return when (raw.length) {
            40 -> if (raw.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) raw.lowercase() else null
            32 -> base32ToHex(raw)
            else -> null
        }
    }

    private fun base32ToHex(input: String): String? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val up = input.uppercase()
        var buffer = 0
        var bits = 0
        val out = ArrayList<Byte>(20)
        for (c in up) {
            val v = alphabet.indexOf(c)
            if (v < 0) return null
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.add(((buffer shr bits) and 0xFF).toByte())
            }
        }
        if (out.size < 20) return null
        return out.take(20).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun ensureSessionLocked(context: Context): SessionManager {
        manager?.let { if (it.isRunning()) return it }
        sessionError?.let { throw IOException(it) }
        return try {
            val sp = SettingsPack()
            sp.setEnableDht(true)
            sp.setEnableLsd(true)
            sp.setMaxMetadataSize(4 * 1024 * 1024)
            sp.setDhtBootstrapNodes(DHT_NODES)
            sp.setString(settings_pack.string_types.user_agent.swigValue(), "Netcine/${BuildConfig.VERSION_NAME}")
            sp.uploadRateLimit(64 * 1024)
            sp.downloadRateLimit(0)
            val m = SessionManager()
            m.start(SessionParams(sp))
            manager = m
            m
        } catch (e: Throwable) {
            val msg = "O motor de torrent não está disponível neste aparelho (${e.javaClass.simpleName})."
            sessionError = msg
            throw IOException(msg, e)
        }
    }

    private fun releaseCurrentLocked() {
        val a = active ?: return
        active = null
        a.released = true
        a.stream?.close()
        a.stream = null
        val h = a.handle
        a.handle = null
        if (h != null) {
            runCatching { h.pause() }
            runCatching { if (h.isValid()) manager?.remove(h) }
        }
        cleaner.execute { runCatching { a.dir.deleteRecursively() } }
    }

    /** Fecha a sessão do libtorrent (threads/sockets/portas) quando não há torrent para tocar. */
    private fun stopSessionLocked() {
        val m = manager
        manager = null
        // stop() bloqueia até destruir a sessão nativa; fica fora da thread do
        // player e do dispatcher de torrent, que só espera a criação da próxima.
        if (m != null) cleaner.execute { runCatching { m.stop() } }
    }

    /** Encerra o torrent atual, apaga o que foi baixado e fecha a sessão. */
    fun release() {
        synchronized(lock) {
            releaseCurrentLocked()
            stopSessionLocked()
        }
    }

    /** Encerra o torrent atual se ele não for o [hash] informado; sem próximo torrent, fecha a sessão. */
    fun releaseUnless(hash: String?) {
        synchronized(lock) {
            val cur = active
            if (hash.isNullOrBlank() || cur == null || !cur.hash.equals(hash, true)) {
                releaseCurrentLocked()
                if (hash.isNullOrBlank()) stopSessionLocked()
            }
        }
    }

    private fun ensureActive(context: Context, magnet: String, hash: String): Active {
        synchronized(lock) {
            active?.let { cur ->
                if (!cur.released && cur.hash.equals(hash, true)) return cur
                releaseCurrentLocked()
            }
            val m = ensureSessionLocked(context.applicationContext)
            val root = File(context.applicationContext.cacheDir, "torrent-stream")
            runCatching {
                if (root.exists()) root.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
            }
            val dir = File(root, "${hash.take(10)}-${System.currentTimeMillis()}")
            runCatching { dir.mkdirs() }
            val a = Active(hash, magnet, dir)
            active = a
            try {
                // Flags não pode ser nulo; um conjunto vazio mantém os padrões do libtorrent.
                m.download(magnet, dir, torrent_flags_t())
            } catch (e: Throwable) {
                active = null
                a.released = true
                runCatching { dir.deleteRecursively() }
                throw IOException("Não consegui iniciar o torrent: ${e.message ?: "link inválido"}", e)
            }
            return a
        }
    }

    private fun waitHandle(a: Active): TorrentHandle {
        val m = synchronized(lock) { manager } ?: throw IOException("O motor de torrent não está ativo.")
        val sha = try { Sha1Hash.parseHex(a.hash) } catch (e: Throwable) {
            throw IOException("Hash do torrent inválido.", e)
        }
        val deadline = System.currentTimeMillis() + HANDLE_TIMEOUT_MS
        while (true) {
            if (a.released) throw IOException("Torrent liberado.")
            val h = try { m.find(sha) } catch (_: Throwable) { null }
            if (h != null && h.isValid()) return h
            if (System.currentTimeMillis() > deadline) throw IOException("O torrent não foi aceito pelo motor a tempo.")
            try { Thread.sleep(90L) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Preparação do torrent interrompida.")
            }
        }
    }

    private fun waitMetadata(a: Active): TorrentInfo {
        a.info?.let { if (it.isValid()) return it }
        val h = a.handle ?: waitHandle(a).also { a.handle = it }
        val deadline = System.currentTimeMillis() + METADATA_TIMEOUT_MS
        while (true) {
            if (a.released) throw IOException("Torrent liberado.")
            val st = try { h.status() } catch (e: Throwable) {
                throw IOException("O torrent foi encerrado antes do início.", e)
            }
            if (st.errorCode().isError()) {
                throw IOException("O torrent retornou um erro: ${st.errorCode().message}")
            }
            if (st.hasMetadata()) {
                val ti = try { h.torrentFile() } catch (_: Throwable) { null }
                if (ti != null && ti.isValid()) {
                    a.info = ti
                    return ti
                }
            }
            if (System.currentTimeMillis() > deadline) {
                val peers = st.numPeers()
                val state = st.state()?.name ?: "?"
                throw IOException("Não recebi os dados deste torrent a tempo ($state, $peers conexões). Pode não haver fontes suficientes agora.")
            }
            try { Thread.sleep(160L) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Preparação do torrent interrompida.")
            }
        }
    }

    private fun pickFile(fs: FileStorage, dir: File, fileIdx: Int, fileName: String): Stream {
        val n = fs.numFiles()
        if (n <= 0) throw IOException("O torrent não tem arquivos.")
        fun usable(i: Int): Boolean =
            i in 0 until n && !fs.padFileAt(i) && fs.fileSize(i) > 0L
        fun supported(i: Int): Boolean =
            usable(i) && MediaFormatPolicy.isSupportedTorrentVideo(fs.filePath(i))
        fun unsupported(i: Int): Boolean =
            usable(i) && MediaFormatPolicy.isKnownUnsupportedTorrentVideo(fs.filePath(i))

        val wanted = fileName.substringAfterLast('/').substringAfterLast('\\').trim()
        var pick = -1
        if (wanted.isNotEmpty()) {
            pick = (0 until n).firstOrNull {
                supported(it) && fs.fileName(it).equals(wanted, ignoreCase = true)
            } ?: -1
            if (pick < 0) {
                pick = (0 until n).firstOrNull {
                    supported(it) && fs.filePath(it).substringAfterLast('/').equals(wanted, ignoreCase = true)
                } ?: -1
            }
        }
        if (pick < 0 && fileIdx in 0 until n && usable(fileIdx) && !unsupported(fileIdx)) pick = fileIdx
        if (pick < 0) {
            pick = (0 until n)
                .filter(::supported)
                .maxByOrNull { fs.fileSize(it) } ?: -1
        }
        if (pick < 0) {
            val bad = (0 until n).firstOrNull(::unsupported)
            if (bad != null) {
                val ext = MediaFormatPolicy.extensionOf(fs.filePath(bad)).uppercase().ifBlank { "desconhecido" }
                throw IOException(
                    "O vídeo deste torrent está em $ext, formato que o player não abre. Escolha outra fonte.",
                )
            }
            // Sem extensão reconhecida: mantém o arquivo maior como última tentativa.
            pick = (0 until n).filter(::usable).maxByOrNull { fs.fileSize(it) } ?: -1
        }
        if (pick < 0) throw IOException("O torrent não tem nenhum arquivo de vídeo.")

        val size = fs.fileSize(pick)
        val offset = fs.fileOffset(pick)
        val firstPiece = fs.pieceIndexAtFile(pick)
        val lastPiece = fs.lastPieceIndexAtFile(pick)
        val pieceLen = fs.pieceLength()
        // O nome/caminho vem de metadados não confiáveis do torrent: o arquivo
        // final precisa ficar dentro da pasta de download do app (sem `..` ou
        // symlink apontando para fora).
        val baseDir = runCatching { dir.canonicalFile }.getOrElse { dir.absoluteFile }
        val path = runCatching { File(fs.filePath(pick, dir.absolutePath)).canonicalFile }.getOrNull()
        if (path == null || !path.path.startsWith(baseDir.path + File.separator)) {
            throw IOException("O torrent tentou usar um arquivo fora da pasta permitida.")
        }
        if (pieceLen <= 0 || lastPiece < firstPiece) {
            throw IOException("O torrent não tem peças válidas para este arquivo.")
        }
        return Stream(
            active = active ?: throw IOException("Torrent liberado."),
            file = path,
            length = size,
            fileIndex = pick,
            fileOffset = offset,
            firstPiece = firstPiece,
            lastPiece = lastPiece,
            pieceLength = pieceLen,
        )
    }

    private fun matchesSelection(cur: Stream, fs: FileStorage, fileIdx: Int, fileName: String): Boolean {
        val wanted = fileName.substringAfterLast('/').substringAfterLast('\\').trim()
        if (wanted.isNotEmpty()) {
            return fs.fileName(cur.fileIndex).equals(wanted, ignoreCase = true) ||
                fs.filePath(cur.fileIndex).substringAfterLast('/').equals(wanted, ignoreCase = true)
        }
        if (fileIdx >= 0) return cur.fileIndex == fileIdx
        return true
    }

    /**
     * Prepara (ou reaproveita) o torrent do [magnet] e devolve o arquivo de vídeo
     * escolhido por [fileName] / [fileIdx], ou o maior vídeo do torrent.
     */
    fun openStream(context: Context, magnet: String, fileIdx: Int, fileName: String): Stream {
        val hash = parseHash(magnet) ?: throw IOException("O link do torrent é inválido.")
        val a = ensureActive(context, magnet, hash)
        try {
            a.handle ?: waitHandle(a).also { a.handle = it }
            val ti = waitMetadata(a)
            synchronized(lock) {
                if (a.released || active !== a) throw IOException("Torrent liberado.")
                val fs = ti.files()
                a.stream?.let { cur ->
                    if (matchesSelection(cur, fs, fileIdx, fileName)) return cur
                    cur.close()
                }
                // pickFile lê o torrent ativo; a trava garante que ainda é o mesmo.
                val st = pickFile(fs, a.dir, fileIdx, fileName)
                val h = a.handle ?: throw IOException("Torrent sem conexão.")
                val n = fs.numFiles()
                val prios = Array(n) { Priority.IGNORE }
                prios[st.fileIndex] = Priority.DEFAULT
                runCatching { h.prioritizeFiles(prios) }
                runCatching { h.setSequentialRange(st.firstPiece, st.lastPiece) }
                a.stream = st
                return st
            }
        } catch (e: Throwable) {
            synchronized(lock) { if (active === a) releaseCurrentLocked() }
            if (e is IOException) throw e
            throw IOException(e.message ?: "Não foi possível abrir o torrent.", e)
        }
    }
}
