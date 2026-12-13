package com.hybris.app

import com.hybris.app.data.lyrics.LyricsMatch
import com.hybris.app.data.lyrics.LyricsMatch.Candidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsArtistTest {
    private fun c(
        artist: String, dur: Double, title: String = "7 Miliardi",
        synced: String? = null, plain: String? = null, instr: Boolean = false
    ) = Candidate(title, artist, dur, synced, plain, instr)

    @Test fun sameNameIsNotASubstring() {
        assertFalse(LyricsMatch.sameArtist("Khodiana", "Khodi"))
        assertFalse(LyricsMatch.sameArtist("Mr Khodi Band", "Khodi"))
    }

    @Test fun guestCreditCountsAsSameArtist() {
        assertTrue(LyricsMatch.sameArtist("Rkomi, Khodi", "Khodi"))
        assertTrue(LyricsMatch.sameArtist("Sadturs, KIID, Khodi", "Khodi"))
    }

    @Test fun slashAndJoinedNamesMatch() {
        assertTrue(LyricsMatch.sameArtist("Massimo Pericolo/Crookers", "Massimo Pericolo"))
        assertTrue(LyricsMatch.sameArtist("Elmatadormc7", "Elmatadormc7 e Nuova Scena"))
        assertTrue(LyricsMatch.sameArtist("Ultra Naté", "Ultra Nate"))
    }

    @Test fun leadArtistBeatsGuestWithSyncedText() {
        // Stesso titolo e durata: il brano di Khodi (testo semplice) batte quello in cui Khodi è ospite.
        val picked = LyricsMatch.pick(
            listOf(c("Rkomi, Khodi", 153.0, synced = "[00:01.00]altro"), c("Khodi", 153.0, plain = "giusto")),
            "Khodi", 153
        )
        assertEquals("giusto", picked?.plain)
    }

    @Test fun sameNameOtherArtistIsIgnored() {
        assertNull(LyricsMatch.pick(listOf(c("Khodiana", 153.0, synced = "[00:01.00]x")), "Khodi", 153))
        assertNull(LyricsMatch.pickOtherVersion(listOf(c("Khodiana", 160.0, plain = "x")), "Khodi", 153))
    }

    @Test fun closestDurationWinsAmongSameArtist() {
        val picked = LyricsMatch.pick(
            listOf(c("Massimo Pericolo", 165.0, synced = "[00:01.00]a"), c("Massimo Pericolo", 170.0, synced = "[00:01.00]b")),
            "Massimo Pericolo", 166
        )
        assertEquals("[00:01.00]a", picked?.synced)
    }

    @Test fun sameSongByTitleAndSecondMatchesAnyStoredArtist() {
        val zanza = { a: String, d: Double, synced: Boolean -> Candidate("Zanza", a, d, if (synced) "[00:01.00]x" else null, null, false) }
        val list = listOf(zanza("Carlinhos Brown", 269.0, true), zanza("Pepito Rella", 171.0, true), zanza("Pepito Rella", 171.0, false))
        assertEquals("Pepito Rella", LyricsMatch.pickSameSong(list, listOf("Zanza"), 171)?.artist)
        assertNull(LyricsMatch.pickSameSong(list, listOf("Zanza"), 180))
        assertNull(LyricsMatch.pickSameSong(list, listOf("Zanza"), 0))
    }

    @Test fun plainTitleDropsPipesAndSlashes() {
        assertEquals("BIN LADEN KETAMA RIF", LyricsMatch.plainTitle("BIN LADEN | KETAMA RIF"))
        assertEquals("A B", LyricsMatch.plainTitle("A/B"))
        assertEquals("Zanza", LyricsMatch.plainTitle("Zanza"))
        assertEquals("|", LyricsMatch.plainTitle("|"))
    }

    @Test fun binLadenFromFreeSearchIsPickedForNightSkinny() {
        // Quello che LRCLIB restituisce per "BIN LADEN KETAMA RIF": artista giusto, 1 s di differenza.
        val c = Candidate("BIN LADEN (feat. Khodi, Promessa, Lubi) / KETAMA RIF (feat. Noyz Narcos)", "Night Skinny", 238.0, "[00:01.00]x", null, false)
        assertEquals(c, LyricsMatch.pick(listOf(c), "Night Skinny", 239))
        assertNull(LyricsMatch.pick(listOf(c), "Khodi", 239))
    }

    @Test fun instrumentalOnlyStillPickedForSameArtist() {
        val picked = LyricsMatch.pick(listOf(c("Massimo Pericolo", 167.0, instr = true)), "Massimo Pericolo", 167)
        assertTrue(picked?.instrumental == true)
    }
}
