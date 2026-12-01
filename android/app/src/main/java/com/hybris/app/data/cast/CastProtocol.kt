package com.hybris.app.data.cast

import java.io.ByteArrayOutputStream

/**
 * Protocollo dei dispositivi Chromecast (CASTV2), senza librerie di Google: TLS sulla porta 8009,
 * ogni messaggio è lungo 4 byte (big endian) seguito da un CastMessage protobuf con il JSON
 * dentro. Qui solo le parti pure (codifica, decodifica, tipo di file), provate nei test.
 */
object CastProtocol {
    const val NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
    const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
    const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
    const val NS_MEDIA = "urn:x-cast:com.google.cast.media"

    /** Il ricevitore multimediale predefinito di Google: c'è su ogni Chromecast e Google TV. */
    const val DEFAULT_RECEIVER = "CC1AD845"
    const val RECEIVER = "receiver-0"
    const val PORT = 8009

    /** Un messaggio è al massimo 64 KiB: oltre è un errore o un dispositivo che non parla Cast. */
    const val MAX_MESSAGE = 65536

    data class Message(val source: String, val destination: String, val namespace: String, val payload: String)

    /** CastMessage: 1 versione (0), 2 mittente, 3 destinatario, 4 namespace, 5 tipo (0 = testo), 6 testo. */
    fun encode(m: Message): ByteArray {
        val out = ByteArrayOutputStream()
        varint(out, 1 shl 3); varint(out, 0)
        string(out, 2, m.source)
        string(out, 3, m.destination)
        string(out, 4, m.namespace)
        varint(out, 5 shl 3); varint(out, 0)
        string(out, 6, m.payload)
        return out.toByteArray()
    }

    /** Messaggio pronto da scrivere sul socket, con la lunghezza davanti. */
    fun frame(m: Message): ByteArray {
        val body = encode(m)
        val n = body.size
        return byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + body
    }

    /** null se il messaggio è rovinato o binario (i dispositivi li usano solo per l'autenticazione). */
    fun decode(b: ByteArray): Message? {
        var i = 0
        val strings = HashMap<Int, String>()
        fun readVarint(): Long? {
            var v = 0L
            var shift = 0
            while (i < b.size && shift < 64) {
                val x = b[i++].toInt() and 0xFF
                v = v or ((x and 0x7F).toLong() shl shift)
                if (x and 0x80 == 0) return v
                shift += 7
            }
            return null
        }
        var payloadType = 0L
        while (i < b.size) {
            val key = readVarint() ?: return null
            val num = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> {
                    val v = readVarint() ?: return null
                    if (num == 5) payloadType = v
                }
                2 -> {
                    val len = readVarint() ?: return null
                    if (len < 0 || len > b.size - i) return null
                    if (num in 2..4 || num == 6) strings[num] = String(b, i, len.toInt(), Charsets.UTF_8)
                    i += len.toInt()
                }
                5 -> i += 4
                1 -> i += 8
                else -> return null
            }
        }
        if (payloadType != 0L) return null
        return Message(strings[2] ?: return null, strings[3] ?: return null, strings[4] ?: return null, strings[6] ?: "")
    }

    /** Tipo del file dai primi byte: il ricevitore lo vuole nel LOAD e lo manda al server. */
    fun sniffMime(head: ByteArray): String? {
        fun at(off: Int, vararg v: Int) = head.size >= off + v.size && v.indices.all { head[off + it].toInt() and 0xFF == v[it] }
        return when {
            at(0, 0x1A, 0x45, 0xDF, 0xA3) -> "audio/webm"
            at(4, 'f'.code, 't'.code, 'y'.code, 'p'.code) -> "audio/mp4"
            at(0, 'f'.code, 'L'.code, 'a'.code, 'C'.code) -> "audio/flac"
            at(0, 'O'.code, 'g'.code, 'g'.code, 'S'.code) -> "audio/ogg"
            at(0, 'R'.code, 'I'.code, 'F'.code, 'F'.code) -> "audio/wav"
            at(0, 'I'.code, 'D'.code, '3'.code) -> "audio/mpeg"
            head.size >= 2 && head[0].toInt() and 0xFF == 0xFF && head[1].toInt() and 0xE0 == 0xE0 -> "audio/mpeg"
            else -> null
        }
    }

    /**
     * "Range: bytes=a-b" di una richiesta HTTP: (inizio, fine compresa o null). null se manca o non
     * si capisce (allora si manda il file intero). Più intervalli insieme non servono a nessun lettore.
     */
    fun parseRange(header: String?): Pair<Long, Long?>? {
        val h = header?.trim() ?: return null
        if (!h.startsWith("bytes=", ignoreCase = true) || ',' in h) return null
        val spec = h.substring(6).trim()
        val dash = spec.indexOf('-')
        if (dash <= 0) return null
        val start = spec.substring(0, dash).trim().toLongOrNull() ?: return null
        val endText = spec.substring(dash + 1).trim()
        val end = if (endText.isEmpty()) null else endText.toLongOrNull() ?: return null
        if (start < 0 || (end != null && end < start)) return null
        return start to end
    }

    private fun varint(out: ByteArrayOutputStream, value: Int) {
        var v = value.toLong() and 0xFFFFFFFFL
        while (true) {
            val b = (v and 0x7F).toInt()
            v = v ushr 7
            if (v == 0L) { out.write(b); return }
            out.write(b or 0x80)
        }
    }

    private fun string(out: ByteArrayOutputStream, num: Int, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        varint(out, num shl 3 or 2)
        varint(out, b.size)
        out.write(b)
    }
}
