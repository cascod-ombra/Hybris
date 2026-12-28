package com.hybris.app.data.autoeq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEqTest {
    private val index = """
        # Index
        This is a list of all equalization profiles.

        - [1MORE Aero (ANC Off)](./HypetheSonics/GRAS%20RA0045%20in-ear/1MORE%20Aero%20(ANC%20Off)) by HypetheSonics on GRAS RA0045
        - [Sennheiser HD 600](./Super%20Review/over-ear/Sennheiser%20HD%20600) by Super Review
        - [Sennheiser HD 600](./oratory1990/over-ear/Sennheiser%20HD%20600) by oratory1990
        - [Sennheiser HD 600](./crinacle/GRAS%2043AG-7%20over-ear/Sennheiser%20HD%20600) by crinacle on GRAS 43AG-7
        - [Sony WH-1000XM4](./Rtings/over-ear/Sony%20WH-1000XM4) by Rtings
        - not a profile line
        - [Broken](no-path) by nobody
    """.trimIndent()

    @Test
    fun indexKeepsTheBestMeasurementPerModel() {
        val e = AutoEq.parseIndex(index)
        assertEquals(listOf("1MORE Aero (ANC Off)", "Sennheiser HD 600", "Sony WH-1000XM4"), e.map { it.name })
        val hd600 = e.first { it.name == "Sennheiser HD 600" }
        assertEquals("oratory1990", hd600.source)
        assertEquals("oratory1990/over-ear/Sennheiser%20HD%20600", hd600.path)
        // Le parentesi del nome restano nel percorso.
        assertEquals("HypetheSonics/GRAS%20RA0045%20in-ear/1MORE%20Aero%20(ANC%20Off)", e[0].path)
        assertEquals("HypetheSonics", e[0].source)
        assertEquals(
            "${AutoEq.BASE}/oratory1990/over-ear/Sennheiser%20HD%20600/Sennheiser%20HD%20600%20GraphicEQ.txt",
            AutoEq.profileUrl(hd600)
        )
    }

    @Test
    fun ourOwnProfilesJoinTheListAndNeverDuplicateAName() {
        val all = AutoEq.withBuiltIn(AutoEq.parseIndex(index))
        val buds = AutoEq.search(all, "xiaomi buds 5 pro")
        assertEquals(4, buds.size)
        for (e in buds) {
            val b = AutoEq.builtInBands(e)!!
            assertEquals(10, b.size)
            assertEquals(0f, b.max(), 0.01f)
            assertTrue(b.all { it >= -12f && (it * 2) % 1f == 0f })
        }
        assertNull(AutoEq.builtInBands(all.first { it.name == "Sennheiser HD 600" }))
        // Se AutoEq pubblica lo stesso nome vale il suo, una volta sola (la lista usa il nome come chiave).
        val official = AutoEq.Entry("xiaomi buds 5 pro (flat)", "x/y", "Rtings")
        val merged = AutoEq.withBuiltIn(listOf(official))
        assertEquals(merged.size, merged.map { it.name.lowercase() }.toSet().size)
        assertTrue(official in merged)
    }

    @Test
    fun searchNeedsEveryWord() {
        val e = AutoEq.parseIndex(index)
        assertEquals(listOf("Sennheiser HD 600"), AutoEq.search(e, "hd 600 senn").map { it.name })
        assertEquals(listOf("Sony WH-1000XM4"), AutoEq.search(e, "SONY").map { it.name })
        assertTrue(AutoEq.search(e, "   ").isEmpty())
        assertTrue(AutoEq.search(e, "beyerdynamic").isEmpty())
    }

    @Test
    fun graphicEqBecomesTenBandsWithTheTopAtZero() {
        // Bassi alzati di 6 dB sotto i 100 Hz, il resto piatto a -3.
        val freqs = generateSequence(20f) { it * 1.06f }.takeWhile { it <= 20000f }.toList()
        val text = "GraphicEQ: " + freqs.joinToString("; ") { f -> "${f.toInt()} ${if (f < 100f) 3.0 else -3.0}" }
        val pts = AutoEq.parseGraphicEq(text)
        assertTrue(pts.size > 100)
        val b = AutoEq.toBands(pts)!!
        assertEquals(10, b.size)
        assertEquals(0f, b[0], 0.01f)
        assertEquals(0f, b[1], 0.01f)
        assertEquals(-6f, b[5], 0.01f)
        assertEquals(-6f, b[9], 0.01f)
        assertTrue(b.all { it <= 0f && it >= -12f && (it * 2) % 1f == 0f })
    }

    @Test
    fun brokenProfilesAreRejected() {
        assertNull(AutoEq.toBands(AutoEq.parseGraphicEq("")))
        assertNull(AutoEq.toBands(AutoEq.parseGraphicEq("<html>404</html>")))
        assertNull(AutoEq.toBands(AutoEq.parseGraphicEq("GraphicEQ: 20 x; 30 NaN; abc")))
        // Valori enormi: tagliati a -12.
        val text = "GraphicEQ: " + (1..40).joinToString("; ") { i -> "${20 * i * i} ${if (i < 10) 0 else -50}" }
        assertTrue(AutoEq.toBands(AutoEq.parseGraphicEq(text))!!.all { it >= -12f })
    }
}
