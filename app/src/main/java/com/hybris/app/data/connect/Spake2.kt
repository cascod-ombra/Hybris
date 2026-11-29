package com.hybris.app.data.connect

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * SPAKE2 sul gruppo MODP a 2048 bit dell'RFC 3526 (gruppo 14): abbinamento al PC con un PIN di
 * 6 cifre senza che il PIN si possa ricavare dal traffico. Stessa matematica di spake2.rs sul PC
 * (i test confrontano gli stessi vettori). Nella chiave entra l'impronta del certificato TLS che
 * il telefono ha visto: con un uomo in mezzo le chiavi non coincidono.
 */
object Spake2 {
    private const val P_HEX =
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1" +
            "29024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
            "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245" +
            "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
            "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D" +
            "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F" +
            "83655D23DCA3AD961C62F356208552BB9ED529077096966D" +
            "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
            "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9" +
            "DE2BCBF6955817183995497CEA956AE515D2261898FA0510" +
            "15728E5A8AACAA68FFFFFFFFFFFFFFFF"

    const val ELEMENT_LEN = 256

    /** BigInteger.TWO esiste solo da Android 13. */
    val TWO: BigInteger = BigInteger.valueOf(2)

    val p: BigInteger = BigInteger(P_HEX, 16)
    val q: BigInteger = p.subtract(BigInteger.ONE).shiftRight(1)
    val g: BigInteger = TWO
    val m: BigInteger by lazy { hashToGroup("hybris-spake2-v1 M".toByteArray()) }
    val n: BigInteger by lazy { hashToGroup("hybris-spake2-v1 N".toByteArray()) }

    private val random = SecureRandom()

    fun sha256(vararg parts: ByteArray): ByteArray {
        val d = MessageDigest.getInstance("SHA-256")
        parts.forEach { d.update(it) }
        return d.digest()
    }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun hashToGroup(label: ByteArray): BigInteger {
        val buf = ByteBuffer.allocate(9 * 32)
        for (i in 0 until 9) buf.put(sha256(label, byteArrayOf(i.toByte())))
        val e = BigInteger(1, buf.array()).mod(p)
        return e.modPow(TWO, p)
    }

    fun passwordScalar(pin: String): BigInteger =
        BigInteger(1, sha256("hybris-spake2-v1 pw".toByteArray(), pin.toByteArray())).mod(q)

    fun randomScalar(): BigInteger {
        while (true) {
            val b = ByteArray(40).also { random.nextBytes(it) }
            val s = BigInteger(1, b).mod(q)
            if (s > BigInteger.ONE) return s
        }
    }

    /** g^x · base^w (base = M per il telefono, N per il PC). */
    fun blind(x: BigInteger, w: BigInteger, base: BigInteger): BigInteger =
        g.modPow(x, p).multiply(base.modPow(w, p)).mod(p)

    /** 1 < e < p−1 ed e^q = 1: rifiuta i valori degeneri o fuori dal sottogruppo. */
    fun isValidElement(e: BigInteger): Boolean =
        e > BigInteger.ONE && e < p.subtract(BigInteger.ONE) && e.modPow(q, p) == BigInteger.ONE

    /** (peer · peerBase^(−w))^own. */
    fun shared(peer: BigInteger, peerBase: BigInteger, w: BigInteger, own: BigInteger): BigInteger {
        val inv = peerBase.modPow(q.subtract(w.mod(q)), p)
        return peer.multiply(inv).mod(p).modPow(own, p)
    }

    fun toFixed(e: BigInteger): ByteArray {
        val raw = e.toByteArray().let { if (it.size > ELEMENT_LEN && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
        require(raw.size <= ELEMENT_LEN)
        return ByteArray(ELEMENT_LEN - raw.size) + raw
    }

    fun parseElement(b: ByteArray?): BigInteger? {
        if (b == null || b.size != ELEMENT_LEN) return null
        val e = BigInteger(1, b)
        return if (isValidElement(e)) e else null
    }

    private fun lp(out: java.io.ByteArrayOutputStream, b: ByteArray) {
        out.write(ByteBuffer.allocate(4).putInt(b.size).array())
        out.write(b)
    }

    fun transcriptKey(dev: String, pc: String, t: BigInteger, s: BigInteger, k: BigInteger, w: BigInteger, fp: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(1400)
        lp(out, dev.toByteArray())
        lp(out, pc.toByteArray())
        lp(out, toFixed(t))
        lp(out, toFixed(s))
        lp(out, toFixed(k))
        lp(out, toFixed(w))
        lp(out, fp)
        return sha256("hybris-spake2-v1 key".toByteArray(), out.toByteArray())
    }

    fun confirmServer(key: ByteArray) = hmac(key, "server".toByteArray())
    fun confirmClient(key: ByteArray) = hmac(key, "client".toByteArray())
    fun tokenPad(key: ByteArray) = hmac(key, "token".toByteArray())

    /** Confronto che non si ferma al primo byte diverso. */
    fun ctEq(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)
}

object Hex {
    private val digits = "0123456789abcdef".toCharArray()

    fun encode(b: ByteArray): String {
        val out = CharArray(b.size * 2)
        b.forEachIndexed { i, x ->
            out[2 * i] = digits[(x.toInt() shr 4) and 15]
            out[2 * i + 1] = digits[x.toInt() and 15]
        }
        return String(out)
    }

    /** Solo esadecimale minuscolo di lunghezza pari, altrimenti null. */
    fun decode(s: String): ByteArray? {
        if (s.length % 2 != 0) return null
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            val hi = v(s[2 * i]) ?: return null
            val lo = v(s[2 * i + 1]) ?: return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun v(c: Char): Int? = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        else -> null
    }

    fun isHex(s: String, len: Int) = s.length == len && s.all { it in '0'..'9' || it in 'a'..'f' }
}
