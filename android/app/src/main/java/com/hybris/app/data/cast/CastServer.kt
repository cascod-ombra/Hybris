package com.hybris.app.data.cast

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Server HTTP minimo da cui il dispositivo Cast legge i brani: li prende dalla stessa sorgente del
 * player (cache, file scaricati, i tuoi file, YouTube), così funzionano anche offline e il link di
 * YouTube resta legato al telefono. Un indirizzo per brano, con un segreto casuale davanti: chi è
 * sulla stessa rete non può leggere altro. Supporta "Range" per andare avanti e indietro.
 */
@UnstableApi
class CastServer(private val sources: DataSource.Factory) {
    private class Item(val uri: Uri, val mime: String)

    private val items = ConcurrentHashMap<String, Item>()
    private val secret = ByteArray(12).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "HybrisCastHttp").apply { isDaemon = true } }
    private var counter = 0

    val port: Int get() = server?.localPort ?: -1

    @Synchronized
    fun start() {
        if (server != null) return
        val s = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(PREFERRED_PORT)) } }
            .getOrElse { ServerSocket(0) }
        server = s
        Thread({ acceptLoop(s) }, "HybrisCastAccept").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        items.clear()
    }

    /** Percorso con cui il dispositivo leggerà [uri]; i vecchi restano validi finché il server vive. */
    @Synchronized
    fun publish(uri: Uri, mime: String): String {
        val key = (++counter).toString()
        items[key] = Item(uri, mime)
        if (items.size > MAX_ITEMS) items.keys.mapNotNull { it.toIntOrNull() }.sorted().take(items.size - MAX_ITEMS).forEach { items.remove(it.toString()) }
        return "/$secret/$key"
    }

    /** Tipo del file letto dai primi byte; null se non si apre o non è un audio conosciuto. */
    fun probe(uri: Uri): String? {
        val ds = sources.createDataSource()
        return try {
            ds.open(DataSpec.Builder().setUri(uri).setPosition(0).setLength(64).build())
            val head = ByteArray(64)
            var n = 0
            while (n < head.size) {
                val r = ds.read(head, n, head.size - n)
                if (r == C.RESULT_END_OF_INPUT) break
                n += r
            }
            CastProtocol.sniffMime(head.copyOf(n))
        } catch (e: Exception) {
            null
        } finally {
            runCatching { ds.close() }
        }
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = runCatching { s.accept() }.getOrNull() ?: break
            pool.execute { runCatching { c.use(::serve) } }
        }
    }

    private fun serve(c: Socket) {
        c.soTimeout = 20_000
        val input = BufferedInputStream(c.getInputStream())
        val requestLine = readLine(input) ?: return
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val parts = requestLine.split(' ')
        val out = c.getOutputStream()
        if (parts.size < 2 || parts[0] !in setOf("GET", "HEAD")) return status(out, 405, "Method Not Allowed")
        val path = parts[1].substringBefore('?').trim('/').split('/')
        val item = if (path.size == 2 && path[0] == secret) items[path[1]] else null
        if (item == null) return status(out, 404, "Not Found")
        val range = CastProtocol.parseRange(headers["range"])
        val start = range?.first ?: 0L
        val wanted = range?.second?.let { it - start + 1 } ?: C.LENGTH_UNSET.toLong()
        val ds = sources.createDataSource()
        try {
            val opened = try {
                ds.open(DataSpec.Builder().setUri(item.uri).setPosition(start).setLength(wanted).build())
            } catch (e: Exception) {
                return status(out, if (start > 0) 416 else 502, if (start > 0) "Range Not Satisfiable" else "Bad Gateway")
            }
            val length = if (opened != C.LENGTH_UNSET.toLong()) opened else wanted.takeIf { it > 0 }
            val head = StringBuilder()
            if (range != null && length != null) {
                // Totale noto solo se si è letto fino in fondo: altrimenti si chiede la parte che resta.
                val total = if (range.second == null) start + length else "*"
                head.append("HTTP/1.1 206 Partial Content\r\n")
                head.append("Content-Range: bytes $start-${start + length - 1}/$total\r\n")
            } else {
                head.append("HTTP/1.1 200 OK\r\n")
            }
            head.append("Content-Type: ${item.mime}\r\n")
            if (length != null) head.append("Content-Length: $length\r\n")
            head.append("Accept-Ranges: bytes\r\n")
            head.append("Access-Control-Allow-Origin: *\r\n")
            head.append("Cache-Control: no-store\r\n")
            head.append("Connection: close\r\n\r\n")
            out.write(head.toString().toByteArray(Charsets.US_ASCII))
            if (parts[0] == "HEAD") return out.flush()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val r = ds.read(buf, 0, buf.size)
                if (r == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, r)
            }
            out.flush()
        } finally {
            runCatching { ds.close() }
        }
    }

    private fun status(out: OutputStream, code: Int, text: String) {
        out.write("HTTP/1.1 $code $text\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    /** Riga HTTP fino a CRLF, al massimo 8 KiB. */
    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
        return null
    }

    companion object {
        /** Porta fissa se è libera (comoda per le prove), altrimenti una qualsiasi. */
        const val PREFERRED_PORT = 47819
        private const val MAX_ITEMS = 64
    }
}
