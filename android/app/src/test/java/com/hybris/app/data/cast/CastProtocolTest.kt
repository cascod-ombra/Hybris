package com.hybris.app.data.cast

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastProtocolTest {
    @Test
    fun encodeDecodeRoundTrip() {
        val m = CastProtocol.Message("sender-hybris", "receiver-0", CastProtocol.NS_RECEIVER, """{"type":"LAUNCH","appId":"CC1AD845","t":"è"}""")
        assertEquals(m, CastProtocol.decode(CastProtocol.encode(m)))
        // Testo lungo: la lunghezza va su più byte (varint).
        val long = m.copy(payload = "x".repeat(300))
        assertEquals(long, CastProtocol.decode(CastProtocol.encode(long)))
    }

    @Test
    fun knownBytesMatchProtobuf() {
        // Byte attesi scritti a mano dal formato protobuf (stessi del prototipo provato sulla TV).
        val b = CastProtocol.encode(CastProtocol.Message("a", "b", "c", "{}"))
        val expected = byteArrayOf(0x08, 0x00, 0x12, 0x01, 'a'.code.toByte(), 0x1a, 0x01, 'b'.code.toByte(), 0x22, 0x01, 'c'.code.toByte(), 0x28, 0x00, 0x32, 0x02, '{'.code.toByte(), '}'.code.toByte())
        assertArrayEquals(expected, b)
        val f = CastProtocol.frame(CastProtocol.Message("a", "b", "c", "{}"))
        assertArrayEquals(byteArrayOf(0, 0, 0, expected.size.toByte()) + expected, f)
    }

    @Test
    fun badOrBinaryMessagesAreIgnored() {
        assertNull(CastProtocol.decode(byteArrayOf(0x12, 0x7F, 0x61)))
        // payload_type = 1 (binario): non è JSON.
        assertNull(CastProtocol.decode(byteArrayOf(0x12, 0x01, 0x61, 0x1a, 0x01, 0x62, 0x22, 0x01, 0x63, 0x28, 0x01)))
        assertNull(CastProtocol.decode(byteArrayOf(0x12, 0x01, 0x61)))
    }

    @Test
    fun sniffsAudioTypes() {
        assertEquals("audio/webm", CastProtocol.sniffMime(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 1)))
        assertEquals("audio/mp4", CastProtocol.sniffMime("\u0000\u0000\u0000\u0018ftypdash".toByteArray(Charsets.ISO_8859_1)))
        assertEquals("audio/mpeg", CastProtocol.sniffMime("ID3\u0004".toByteArray()))
        assertEquals("audio/mpeg", CastProtocol.sniffMime(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte())))
        assertEquals("audio/flac", CastProtocol.sniffMime("fLaC".toByteArray()))
        assertEquals("audio/ogg", CastProtocol.sniffMime("OggS".toByteArray()))
        assertNull(CastProtocol.sniffMime("<html>".toByteArray()))
        assertNull(CastProtocol.sniffMime(ByteArray(0)))
    }

    @Test
    fun parsesRanges() {
        assertEquals(0L to null, CastProtocol.parseRange("bytes=0-"))
        assertEquals(100L to 199L, CastProtocol.parseRange("bytes=100-199"))
        assertNull(CastProtocol.parseRange(null))
        assertNull(CastProtocol.parseRange("bytes=-500"))
        assertNull(CastProtocol.parseRange("bytes=5-1"))
        assertNull(CastProtocol.parseRange("bytes=0-1,5-9"))
        assertNull(CastProtocol.parseRange("items=0-1"))
    }

    @Test
    fun parsesTypedAddresses() {
        assertEquals(CastDevice("ip:192.168.1.20", "192.168.1.20", "192.168.1.20", 8009, true), CastHub.parseAddress(" 192.168.1.20 "))
        assertEquals(8010, CastHub.parseAddress("10.0.0.5:8010")?.port)
        assertNull(CastHub.parseAddress("10.0.0.5:99999"))
        assertNull(CastHub.parseAddress("not an ip"))
        assertNull(CastHub.parseAddress(""))
        assertEquals("fe80::1", CastHub.parseAddress("fe80::1")?.host)
    }
}
