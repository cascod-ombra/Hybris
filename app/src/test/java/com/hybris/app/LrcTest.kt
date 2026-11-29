package com.hybris.app

import com.hybris.app.data.lyrics.Lrc
import com.hybris.app.data.lyrics.LrcLine
import com.hybris.app.data.lyrics.LyricsMatch
import com.hybris.app.data.lyrics.LyricsMatch.Candidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LrcTest {

    @Test
    fun parsesTimesFractionsAndMetadata() {
        val lines = Lrc.parse(
            """
            [ar:Vasco]
            [ti:Albachiara]
            [00:12.34] Respiri piano
            [01:02.5]per non far rumore
            [1:05]  ti addormenti  di sera
            [00:20.123]
            senza tempo
            """.trimIndent()
        )
        assertEquals(
            listOf(
                LrcLine(12_340, "Respiri piano"),
                LrcLine(20_123, ""),
                LrcLine(62_500, "per non far rumore"),
                LrcLine(65_000, "ti addormenti di sera")
            ),
            lines
        )
    }

    @Test
    fun repeatedTimestampsAndSorting() {
        val lines = Lrc.parse("[00:30.00][00:10.00]Ritornello\n[00:20.00]Strofa")
        assertEquals(listOf(10_000L, 20_000L, 30_000L), lines.map { it.timeMs })
        assertEquals("Ritornello", lines[0].text)
        assertEquals("Ritornello", lines[2].text)
    }

    @Test
    fun offsetShiftsLinesEarlierAndNeverBelowZero() {
        val lines = Lrc.parse("[offset:+500]\n[00:00.20]a\n[00:10.00]b")
        assertEquals(listOf(0L, 9_500L), lines.map { it.timeMs })
        assertEquals(listOf(10_300L), Lrc.parse("[offset:-300]\n[00:10.00]b").map { it.timeMs })
    }

    @Test
    fun enhancedWordTagsAreStripped() {
        assertEquals("ciao a tutti", Lrc.parse("[00:01.00]<00:01.00>ciao <00:01.40>a <00:01.60>tutti").single().text)
    }

    @Test
    fun emptyOrGarbageGivesNoLines() {
        assertEquals(emptyList<LrcLine>(), Lrc.parse(""))
        assertEquals(emptyList<LrcLine>(), Lrc.parse("testo senza tempi\n[xx:yy]boh"))
    }

    @Test
    fun currentIndexEdges() {
        val lines = listOf(LrcLine(1_000, "a"), LrcLine(2_000, "b"), LrcLine(3_000, "c"))
        assertEquals(-1, Lrc.currentIndex(lines, 0))
        assertEquals(-1, Lrc.currentIndex(lines, 999))
        assertEquals(0, Lrc.currentIndex(lines, 1_000))
        assertEquals(1, Lrc.currentIndex(lines, 2_999))
        assertEquals(2, Lrc.currentIndex(lines, 3_000))
        assertEquals(2, Lrc.currentIndex(lines, 999_999))
        assertEquals(-1, Lrc.currentIndex(emptyList(), 5_000))
    }

    @Test
    fun titleCleaning() {
        assertEquals("Albachiara", LyricsMatch.cleanTitle("Albachiara (Official Video)"))
        assertEquals("Caruso", LyricsMatch.cleanTitle("Caruso [Remastered 2019] (Lyric Video)"))
        assertEquals("Song (Live at Wembley)", LyricsMatch.cleanTitle("Song (Live at Wembley) (feat. X)"))
        assertEquals("Song", LyricsMatch.cleanTitle("Song ft. Someone"))
        assertEquals("Starting From Zero", LyricsMatch.bareTitle("Starting From Zero [From GTAVI: Trailer]"))
        assertEquals("(Official Video)", LyricsMatch.cleanTitle("(Official Video)"))
        assertEquals("Vasco Rossi", LyricsMatch.cleanArtist("Vasco Rossi - Topic"))
        assertEquals("Adele", LyricsMatch.cleanArtist("AdeleVEVO"))
    }

    private fun c(artist: String, dur: Double, synced: String? = null, plain: String? = null, instr: Boolean = false) =
        Candidate("t", artist, dur, synced, plain, instr)

    @Test
    fun pickPrefersSameArtistCloseDurationAndSynced() {
        val plain = c("Vasco Rossi", 220.0, plain = "testo")
        val synced = c("Vasco Rossi", 222.0, synced = "[00:01.00]x")
        val otherArtist = c("Cover Band", 220.0, synced = "[00:01.00]y")
        val live = c("Vasco Rossi", 300.0, synced = "[00:01.00]z")
        assertEquals(synced, LyricsMatch.pick(listOf(plain, otherArtist, live, synced), "Vasco Rossi", 220))
        assertEquals(plain, LyricsMatch.pick(listOf(plain, otherArtist, live), "Vasco Rossi", 220))
    }

    @Test
    fun pickRejectsUnreliableResults() {
        assertNull(LyricsMatch.pick(listOf(c("Altro", 220.0, synced = "x")), "Vasco Rossi", 220))
        assertNull(LyricsMatch.pick(listOf(c("Vasco Rossi", 230.0, synced = "x")), "Vasco Rossi", 220))
        assertNull(LyricsMatch.pick(listOf(c("Vasco Rossi", 220.0)), "Vasco Rossi", 220))
        assertNull(LyricsMatch.pick(emptyList(), "Vasco Rossi", 220))
        // risultato senza artista: non va accettato per caso
        assertNull(LyricsMatch.pick(listOf(c("", 220.0, synced = "x")), "Vasco Rossi", 220))
    }

    @Test
    fun pickWithUnknownDurationStillNeedsArtist() {
        val s = c("Vasco Rossi", 500.0, synced = "x")
        assertEquals(s, LyricsMatch.pick(listOf(s), "Vasco Rossi", 0))
        assertEquals(c("Vasco Rossi", 1.0, instr = true), LyricsMatch.pick(listOf(c("Vasco Rossi", 1.0, instr = true)), "vasco rossi", 0))
    }

    // Casi reali del 28/11/2026 (YouTube Music in italiano).
    @Test
    fun italianMetadataIsCleanedForLrclib() {
        assertEquals("Movin' To The Sun", LyricsMatch.cleanTitle("Movin' To The Sun (con HUGEL e Imael Angel)"))
        assertEquals("Canzone (Live con orchestra)", LyricsMatch.cleanTitle("Canzone (Live con orchestra)"))
        assertEquals("Elmatadormc7", LyricsMatch.leadArtist("Elmatadormc7 e Nuova Scena"))
        assertEquals("Sfera Ebbasta", LyricsMatch.leadArtist("Sfera Ebbasta"))
        assertEquals("HUGEL", LyricsMatch.leadArtist("HUGEL, Imael Angel & Ultra Naté"))
        assertEquals("Earth", LyricsMatch.leadArtist("Earth & Fire")) // solo per la ricerca di riserva
    }

    @Test
    fun artistMatchIgnoresAccents() {
        val s = c("HUGEL, Imael Angel & Ultra Naté", 142.0, plain = "testo")
        assertEquals(s, LyricsMatch.pick(listOf(s), "Ultra Nate", 143))
    }

    @Test
    fun otherVersionIsTheClosestOfTheSameArtist() {
        val near = c("Sfera Ebbasta e Shiva", 182.0, synced = "[00:01.00]x")
        val far = c("Sfera Ebbasta", 240.0, synced = "[00:01.00]y")
        val stranger = c("Cover Band", 160.0, synced = "[00:01.00]z")
        val empty = c("Sfera Ebbasta", 159.0)
        assertNull(LyricsMatch.pick(listOf(near, far, stranger, empty), "Sfera Ebbasta e Shiva", 160))
        assertEquals(near, LyricsMatch.pickOtherVersion(listOf(far, stranger, empty, near), "Sfera Ebbasta e Shiva", 160))
        assertNull(LyricsMatch.pickOtherVersion(listOf(stranger, empty), "Sfera Ebbasta", 160))
    }
}
