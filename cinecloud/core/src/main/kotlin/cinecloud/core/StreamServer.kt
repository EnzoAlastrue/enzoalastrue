package cinecloud.core

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Serveur HTTP local (127.0.0.1) : le lecteur demande une plage d'octets, on la prend chez MEGA et on la déchiffre
 * au passage. Rien n'est écrit sur le disque.
 */
class StreamServer(
    private val http: OkHttpClient,
    private val source: (handle: String) -> DownloadInfo,
    private val retryDelayMs: Long = 1000,
    private val onError: (Throwable) -> Unit = {},
) : Closeable {
    class QuotaException(val waitSeconds: Long?) : IOException("Quota de transfert MEGA dépassé.")

    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.let(MegaCrypto::b64)
    private val files = ConcurrentHashMap<String, MegaFile>()
    private val links = ConcurrentHashMap<String, DownloadInfo>()

    init {
        thread(isDaemon = true, name = "stream-server") {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: IOException) { break }
                thread(isDaemon = true) { client.use { runCatching { handle(it) } } }
            }
        }
    }

    fun urlFor(file: MegaFile): String {
        files[file.handle] = file
        // L'extension aide le lecteur à reconnaître le format, surtout pour les sous-titres.
        val ext = file.name.substringAfterLast('.', "bin").filter { it.isLetterOrDigit() }
        return "http://127.0.0.1:${socket.localPort}/$token/${file.handle}.$ext"
    }

    override fun close() = socket.close()

    /** Lit et déchiffre juste [length] octets (moins en fin de fichier). */
    fun read(file: MegaFile, start: Long, length: Int): ByteArray {
        if (start >= file.size) return ByteArray(0)
        val end = minOf(start + length, file.size) - 1
        val out = ByteArrayOutputStream((end - start + 1).toInt())
        copy(file, start, end, out::write)
        return out.toByteArray()
    }

    private fun handle(client: Socket) {
        client.soTimeout = 30_000
        val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val out = BufferedOutputStream(client.getOutputStream(), 64 * 1024)
        val request = input.readLine()?.split(" ") ?: return
        var range: String? = null
        while (true) {
            val line = input.readLine() ?: return
            if (line.isEmpty()) break
            if (line.startsWith("range:", ignoreCase = true)) range = line.substringAfter(':').trim()
        }
        val parts = request.getOrNull(1).orEmpty().trim('/').split('/')
        val file = files[parts.getOrNull(1)?.substringBeforeLast('.')]
        if (parts.size != 2 || parts[0] != token || file == null) return out.head("404 Not Found")
        if (request[0] != "GET" && request[0] != "HEAD") return out.head("405 Method Not Allowed")

        val size = file.size
        val (start, end) = parseRange(range, size)
            ?: return out.head("416 Range Not Satisfiable", "Content-Range: bytes */$size")
        val status = if (range != null) "206 Partial Content" else "200 OK"
        val headers = buildList {
            add("Accept-Ranges: bytes")
            add("Content-Type: application/octet-stream")
            add("Content-Length: ${end - start + 1}")
            if (range != null) add("Content-Range: bytes $start-$end/$size")
        }.toTypedArray()
        if (request[0] == "HEAD" || size == 0L) return out.head(status, *headers)

        var headSent = false
        try {
            copy(file, start, end) { buf, off, len ->
                try {
                    if (!headSent) { out.head(status, *headers); headSent = true }
                    out.write(buf, off, len)
                } catch (e: IOException) { throw ClientGone(e) }
            }
            out.flush()
        } catch (_: ClientGone) {
            // Avance rapide ou arrêt : le lecteur a fermé la connexion.
        } catch (e: Exception) {
            onError(e)
            if (!headSent) out.head(if (e is QuotaException) "509 Bandwidth Limit Exceeded" else "502 Bad Gateway")
        }
    }

    private class ClientGone(e: IOException) : RuntimeException(e)

    private fun copy(file: MegaFile, start: Long, end: Long, write: (ByteArray, Int, Int) -> Unit) {
        val key = MegaCrypto.b64(file.key)
        val buf = ByteArray(64 * 1024)
        var pos = start
        var failures = 0
        while (pos <= end) {
            val before = pos
            try {
                val link = links[file.handle] ?: source(file.handle).also { links[file.handle] = it }
                val aligned = pos - pos % 16
                http.newCall(Request.Builder().url("${link.url}/$aligned-$end").build()).execute().use { resp ->
                    if (resp.code == 509) throw QuotaException(resp.header("X-MEGA-Time-Left")?.toLongOrNull())
                    if (!resp.isSuccessful) { links.remove(file.handle); throw IOException("MEGA répond ${resp.code}") }
                    val cipher = MegaCrypto.contentCipher(key, aligned)
                    val body = resp.body!!.byteStream()
                    var skip = (pos - aligned).toInt()
                    while (pos <= end) {
                        val n = body.read(buf)
                        if (n < 0) throw IOException("Connexion MEGA interrompue")
                        val plain = cipher.update(buf, 0, n) ?: continue
                        val from = minOf(skip, plain.size)
                        skip -= from
                        val len = minOf((plain.size - from).toLong(), end - pos + 1).toInt()
                        if (len > 0) { write(plain, from, len); pos += len }
                    }
                }
            } catch (e: QuotaException) {
                throw e
            } catch (e: MegaException) {
                throw e
            } catch (e: IOException) {
                if (pos > before) failures = 0
                if (++failures > 5) throw e
                Thread.sleep(retryDelayMs * failures)
            }
        }
    }

    private fun parseRange(header: String?, size: Long): Pair<Long, Long>? {
        if (header == null) return 0L to size - 1
        val m = Regex("bytes=(\\d*)-(\\d*)").matchEntire(header) ?: return null
        val a = m.groupValues[1].toLongOrNull()
        val b = m.groupValues[2].toLongOrNull()
        val start = a ?: (size - (b ?: return null)).coerceAtLeast(0)
        val end = if (a == null || b == null) size - 1 else minOf(b, size - 1)
        return if (start in 0 until size && end >= start) start to end else null
    }

    private fun OutputStream.head(status: String, vararg headers: String) {
        val base = if (headers.any { it.startsWith("Content-Length") }) headers.toList() else headers.toList() + "Content-Length: 0"
        write(("HTTP/1.1 $status\r\n" + base.joinToString("") { "$it\r\n" } + "Connection: close\r\n\r\n").toByteArray())
        flush()
    }
}
