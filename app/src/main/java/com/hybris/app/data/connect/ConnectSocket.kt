package com.hybris.app.data.connect

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * WebSocket dentro TLS verso il PC, scritto qui per avere il controllo su tutto:
 * - il certificato vale solo se la sua impronta SHA-256 è quella fissata all'abbinamento
 *   (durante l'abbinamento si accetta e si registra, e l'impronta entra nella chiave SPAKE2);
 * - un messaggio più grande di [maxMessage] chiude la connessione senza essere letto tutto;
 * - frame mascherati dal server, binari, frammenti fuori ordine o UTF-8 sbagliato: chiusura.
 */
class ConnectSocket private constructor(private val socket: SSLSocket, val fingerprint: ByteArray) : Closeable {
    private val input = BufferedInputStream(socket.inputStream)
    private val output = BufferedOutputStream(socket.outputStream)
    private val writeLock = Any()
    private val rnd = SecureRandom()

    @Volatile var maxMessage: Int = ConnectProtocol.MAX_PREAUTH

    class Rejected(msg: String) : IOException(msg)

    companion object {
        const val PATH = "/hybris"
        private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        fun open(host: String, port: Int, pin: ByteArray?, connectTimeoutMs: Int = 4000): ConnectSocket {
            var seen: ByteArray? = null
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("non usato")
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    if (chain.isEmpty()) throw CertificateException("nessun certificato")
                    val fp = Spake2.sha256(chain[0].encoded)
                    if (pin != null && !MessageDigest.isEqual(fp, pin)) throw CertificateException("certificato diverso da quello abbinato")
                    seen = fp
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, arrayOf(tm), SecureRandom())
            val raw = Socket()
            try {
                raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
                raw.soTimeout = 8000
                raw.tcpNoDelay = true
                val s = ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket
                s.enabledProtocols = s.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
                s.startHandshake()
                val fp = seen ?: throw CertificateException("nessun certificato")
                val ws = ConnectSocket(s, fp)
                ws.handshake(host, port)
                return ws
            } catch (e: Exception) {
                runCatching { raw.close() }
                throw e
            }
        }
    }

    var readTimeoutMs: Int
        get() = socket.soTimeout
        set(v) {
            socket.soTimeout = v
        }

    private fun handshake(host: String, port: Int) {
        val key = Base64.getEncoder().encodeToString(ByteArray(16).also { rnd.nextBytes(it) })
        val req = "GET $PATH HTTP/1.1\r\nHost: $host:$port\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n"
        synchronized(writeLock) {
            output.write(req.toByteArray(Charsets.US_ASCII))
            output.flush()
        }
        val head = StringBuilder()
        var total = 0
        while (!head.endsWith("\r\n\r\n")) {
            val c = input.read()
            if (c < 0) throw EOFException("chiuso durante l'apertura")
            head.append(c.toChar())
            if (++total > 8192) throw Rejected("risposta troppo lunga")
        }
        val lines = head.split("\r\n")
        if (!lines[0].startsWith("HTTP/1.1 101")) throw Rejected("il PC ha rifiutato (${lines[0].take(40)})")
        val accept = lines.drop(1).firstOrNull { it.startsWith("sec-websocket-accept:", ignoreCase = true) }?.substringAfter(':')?.trim()
        val want = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray()))
        if (accept != want) throw Rejected("apertura WebSocket non valida")
    }

    fun sendText(s: String) = frame(0x1, s.toByteArray(Charsets.UTF_8))

    private fun frame(op: Int, payload: ByteArray) {
        val mask = ByteArray(4).also { rnd.nextBytes(it) }
        val head = ByteBuffer.allocate(14)
        head.put((0x80 or op).toByte())
        when {
            payload.size < 126 -> head.put((0x80 or payload.size).toByte())
            payload.size < 65536 -> {
                head.put((0x80 or 126).toByte())
                head.putShort(payload.size.toShort())
            }
            else -> {
                head.put((0x80 or 127).toByte())
                head.putLong(payload.size.toLong())
            }
        }
        head.put(mask)
        val body = ByteArray(payload.size) { (payload[it].toInt() xor mask[it and 3].toInt()).toByte() }
        synchronized(writeLock) {
            output.write(head.array(), 0, head.position())
            output.write(body)
            output.flush()
        }
    }

    private fun readByte(): Int {
        val b = input.read()
        if (b < 0) throw EOFException()
        return b
    }

    private fun readFully(n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(out, off, n - off)
            if (r < 0) throw EOFException()
            off += r
        }
        return out
    }

    /** Prossimo messaggio di testo; null se il PC chiude. Eccezione se viola le regole. */
    fun readText(): String? {
        val msg = ByteArrayOutputStream()
        var started = false
        while (true) {
            val b0 = readByte()
            val b1 = readByte()
            val fin = b0 and 0x80 != 0
            val op = b0 and 0x0f
            if (b0 and 0x70 != 0) throw Rejected("bit riservati")
            if (b1 and 0x80 != 0) throw Rejected("frame mascherato dal server")
            var len = (b1 and 0x7f).toLong()
            if (len == 126L) len = ((readByte() shl 8) or readByte()).toLong()
            else if (len == 127L) len = ByteBuffer.wrap(readFully(8)).long
            if (len < 0 || len > maxMessage || msg.size() + len > maxMessage) throw Rejected("messaggio troppo grande")
            if (op >= 0x8 && (len > 125 || !fin)) throw Rejected("frame di controllo non valido")
            val payload = readFully(len.toInt())
            when (op) {
                0x8 -> {
                    runCatching { frame(0x8, payload.take(2).toByteArray()) }
                    return null
                }
                0x9 -> frame(0xA, payload)
                0xA -> {}
                0x1 -> {
                    if (started) throw Rejected("frammenti fuori ordine")
                    started = true
                    msg.write(payload)
                }
                0x0 -> {
                    if (!started) throw Rejected("continuazione senza inizio")
                    msg.write(payload)
                }
                else -> throw Rejected("tipo di frame non ammesso")
            }
            if (started && fin) {
                val dec = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                return try {
                    dec.decode(ByteBuffer.wrap(msg.toByteArray())).toString()
                } catch (e: Exception) {
                    throw Rejected("testo non UTF-8")
                }
            }
        }
    }

    override fun close() {
        runCatching { frame(0x8, byteArrayOf(0x03, 0xE8.toByte())) }
        runCatching { socket.close() }
    }
}
