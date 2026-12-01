package com.hybris.app.data.cast

import android.annotation.SuppressLint
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Collegamento a un dispositivo Cast: un socket TLS e un thread che legge. Il certificato del
 * dispositivo è firmato da lui stesso, quindi non si può verificare come un sito: si accetta, come
 * fanno tutti i mittenti Cast liberi. Il collegamento resta dentro la rete di casa.
 *
 * [onMessage] e [onClosed] arrivano dal thread di lettura.
 */
class CastChannel(
    private val onMessage: (CastProtocol.Message, JsonObject) -> Unit,
    private val onClosed: (Throwable?) -> Unit
) {
    private var socket: SSLSocket? = null
    private var out: OutputStream? = null
    private val writeLock = Any()
    @Volatile private var closed = false

    /** Indirizzo di questo telefono visto dal dispositivo: serve per l'URL dei brani. */
    val localAddress: java.net.InetAddress? get() = socket?.localAddress

    /** Bloccante: da chiamare fuori dal thread principale. */
    fun open(host: String, port: Int) {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(AcceptDeviceCertificate), null)
        val s = ctx.socketFactory.createSocket() as SSLSocket
        s.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        s.soTimeout = 0
        s.startHandshake()
        socket = s
        out = s.outputStream
        Thread({ readLoop(s) }, "HybrisCastRead").apply { isDaemon = true }.start()
    }

    fun send(destination: String, namespace: String, payload: JsonObject, source: String = SENDER) {
        val o = out ?: return
        val bytes = CastProtocol.frame(CastProtocol.Message(source, destination, namespace, payload.toString()))
        runCatching { synchronized(writeLock) { o.write(bytes); o.flush() } }
            .onFailure { close(it) }
    }

    fun close(cause: Throwable? = null) {
        if (closed) return
        closed = true
        runCatching { socket?.close() }
        onClosed(cause)
    }

    private fun readLoop(s: SSLSocket) {
        try {
            val input = DataInputStream(s.inputStream)
            while (!closed) {
                val n = input.readInt()
                if (n <= 0 || n > CastProtocol.MAX_MESSAGE) throw IllegalStateException("messaggio di $n byte")
                val body = ByteArray(n)
                input.readFully(body)
                val m = CastProtocol.decode(body) ?: continue
                val json = runCatching { Json.parseToJsonElement(m.payload).jsonObject }.getOrNull() ?: continue
                if (m.namespace == CastProtocol.NS_HEARTBEAT && json["type"]?.jsonPrimitive?.content == "PING") {
                    send(m.source, CastProtocol.NS_HEARTBEAT, PONG, m.destination)
                    continue
                }
                onMessage(m, json)
            }
        } catch (e: EOFException) {
            close(e)
        } catch (e: Exception) {
            close(e)
        }
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object AcceptDeviceCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        const val SENDER = "sender-hybris"
        private const val CONNECT_TIMEOUT_MS = 6000
        private val PONG = JsonObject(mapOf("type" to kotlinx.serialization.json.JsonPrimitive("PONG")))
    }
}
