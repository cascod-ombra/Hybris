package com.hybris.app

import com.hybris.app.data.ytmusic.YouTubeMusicClient
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtistFieldTest {
    private val field = YouTubeMusicClient.Companion::artistField

    @Test fun keepsArtistsWithoutLinkAfterTheLastLinkedOne() {
        // "Bosco Orizzontale": Rayan e Macello non hanno una pagina artista.
        val fields = listOf("Intifaya, Rayan, 18K e Macello", "RIVOLUZIONANDO MIXTAPE", "3:33")
        assertEquals("Intifaya, Rayan, 18K e Macello", field(fields, listOf("Intifaya", "18K")))
    }

    @Test fun keepsUnlinkedFeatAfterLinkedPair() {
        val fields = listOf("TY1, Kid Yugi e Nerissima Serpe", "DJUNGLE UNCHAINED", "2:42")
        assertEquals("TY1, Kid Yugi e Nerissima Serpe", field(fields, listOf("TY1", "Kid Yugi")))
    }

    @Test fun featuredNamesComeFromTheTitle() {
        val f = com.hybris.app.data.ytmusic.SongLinks.Companion::featuredNames
        assertEquals(listOf("Kid Yugi", "Marracash"), f("KOPI LUWAK (con Kid Yugi e Marracash)"))
        assertEquals(listOf("VillaBanks", "Touché"), f("SQUALI (feat. VillaBanks & Touché) (con VillaBanks e Touché)"))
        assertEquals(listOf("Geolier", "Marracash"), f("FANTASMI ( feat. Geolier & Marracash)"))
        assertEquals(emptyList<String>(), f("Bosco Orizzontale"))
        assertEquals(emptyList<String>(), f("Remix (Official Video)"))
    }

    @Test fun singleArtistAndFallback() {
        assertEquals("TY1", field(listOf("TY1", "JUNKIE MUSIK", "2:51"), listOf("TY1")))
        // Nessun campo li contiene tutti: i soli nomi con link.
        assertEquals("A, B", field(listOf("A", "B"), listOf("A", "B")))
    }
}

class CarSettingsTest {
    @org.junit.Test fun onlyAndroidAutoIsTreatedAsTheCar() {
        val f = com.hybris.app.player.CarLibrary.Companion::isAndroidAuto
        org.junit.Assert.assertTrue(f("com.google.android.projection.gearhead"))
        org.junit.Assert.assertFalse(f("com.android.systemui"))
        org.junit.Assert.assertFalse(f("com.hybris.app"))
    }

    @org.junit.Test fun closingTheAppKeepsPlayingByDefault() {
        org.junit.Assert.assertFalse(com.hybris.app.data.prefs.UserSettings().stopOnTaskRemoved)
    }
}

class TrackReorderTest {
    private val ids = listOf("a", "b", "c", "d")

    @org.junit.Test fun movesOneStepAndStopsAtTheEnds() {
        org.junit.Assert.assertEquals(listOf("a", "c", "b", "d"), com.hybris.app.ui.movedIds(ids, "b", 1))
        org.junit.Assert.assertEquals(listOf("b", "a", "c", "d"), com.hybris.app.ui.movedIds(ids, "b", -1))
        org.junit.Assert.assertEquals(ids, com.hybris.app.ui.movedIds(ids, "a", -1))
        org.junit.Assert.assertEquals(ids, com.hybris.app.ui.movedIds(ids, "d", 1))
        org.junit.Assert.assertEquals(ids, com.hybris.app.ui.movedIds(ids, "zzz", 1))
    }
}
