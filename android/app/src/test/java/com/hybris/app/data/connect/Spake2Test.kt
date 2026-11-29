package com.hybris.app.data.connect

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import com.hybris.app.data.connect.Spake2.TWO

/** Stessi vettori di spake2.rs (PC) e di spake2_ref.py: le tre implementazioni coincidono. */
class Spake2Test {
    private fun n(h: String) = BigInteger(h, 16)
    private fun shaHex(e: BigInteger) = Hex.encode(Spake2.sha256(Spake2.toFixed(e)))

    @Test
    fun matchesThePcAndThePythonReference() {
        assertEquals(2048, Spake2.p.bitLength())
        assertEquals(BigInteger.ONE, Spake2.g.modPow(Spake2.q, Spake2.p))
        assertTrue(Hex.encode(Spake2.toFixed(Spake2.m)).startsWith("cad130a5f87d41c1bb3f6af851b26648"))
        val w = Spake2.passwordScalar("042917")
        assertEquals(n("6a2cc6f0644d490569784172be1633bafa0bd1a9fa2007ed8bd8878cebc0b3c6"), w)
        val x = n("2d711642b726b04401627ca9fbac32f5c8530fb1903cc4db02258717921a4881")
        val y = n("a1fce4363854ff888cff4b8e7875d600c2682390412a8cf79b37d0b11148b0fa")
        val t = Spake2.blind(x, w, Spake2.m)
        val s = Spake2.blind(y, w, Spake2.n)
        assertEquals("2377828ddf168bac4aab68d4e89067f7c6434c7a172c38703b812e9519ff2395", shaHex(t))
        assertEquals("4f120aac075e77b855477a9f48caefdcd80578036def0808a3f80aaf16b83996", shaHex(s))
        val kc = Spake2.shared(s, Spake2.n, w, x)
        val ks = Spake2.shared(t, Spake2.m, w, y)
        assertEquals(kc, ks)
        assertEquals("bcd5f6a6cb7ead47d4881d6327925683faf3ba39b0dff8f6231fae15e02aa628", shaHex(kc))
        val fp = ByteArray(32) { it.toByte() }
        val key = Spake2.transcriptKey("0123456789abcdef0123456789abcdef", "fedcba9876543210fedcba9876543210", t, s, kc, w, fp)
        assertEquals("58f94472578159e629ee62eb75624f520da8ce121d577e5499e9219cb312fbac", Hex.encode(key))
        assertEquals("8a241d05342680e3c15b5ce56a931012b67d768ecd3e5d7f55a8bc997d74c320", Hex.encode(Spake2.confirmServer(key)))
        assertEquals("9fecdcaed8f821e4666c782259f05e0f16dbf2d156b841efaf7ed69476ef4ec7", Hex.encode(Spake2.confirmClient(key)))
        assertEquals("32558195f7f8d88713bdc3f6de8dde546bf31ff5d22c071bdcfc83604cc15da1", Hex.encode(Spake2.tokenPad(key)))
    }

    @Test
    fun wrongPinOrOtherCertificateGiveOtherKeys() {
        val x = Spake2.randomScalar()
        val y = Spake2.randomScalar()
        val wc = Spake2.passwordScalar("111111")
        val ws = Spake2.passwordScalar("111112")
        val t = Spake2.blind(x, wc, Spake2.m)
        val s = Spake2.blind(y, ws, Spake2.n)
        assertNotEquals(Spake2.shared(s, Spake2.n, wc, x), Spake2.shared(t, Spake2.m, ws, y))
        val w = Spake2.passwordScalar("123456")
        val t2 = Spake2.blind(x, w, Spake2.m)
        val s2 = Spake2.blind(y, w, Spake2.n)
        val k = Spake2.shared(s2, Spake2.n, w, x)
        assertFalse(Spake2.transcriptKey("d", "p", t2, s2, k, w, ByteArray(32) { 1 }).contentEquals(Spake2.transcriptKey("d", "p", t2, s2, k, w, ByteArray(32) { 2 })))
    }

    @Test
    fun rejectsDegenerateElementsAndStrictHex() {
        assertFalse(Spake2.isValidElement(BigInteger.ZERO))
        assertFalse(Spake2.isValidElement(BigInteger.ONE))
        assertFalse(Spake2.isValidElement(Spake2.p.subtract(BigInteger.ONE)))
        assertFalse(Spake2.isValidElement(Spake2.p.subtract(TWO)))
        assertNull(Spake2.parseElement(ByteArray(255)))
        assertNull(Spake2.parseElement(ByteArray(256) { -1 }))
        assertTrue(Spake2.isValidElement(Spake2.m) && Spake2.isValidElement(Spake2.n))
        assertArrayEquals(byteArrayOf(0, 15, -1), Hex.decode("000fff"))
        assertNull(Hex.decode("0F"))
        assertNull(Hex.decode("abc"))
        assertEquals(256, Spake2.toFixed(Spake2.p.subtract(TWO)).size)
    }
}
