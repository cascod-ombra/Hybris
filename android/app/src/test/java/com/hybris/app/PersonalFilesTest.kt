package com.hybris.app

import com.hybris.app.data.personal.PersonalFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalFilesTest {
    @Test
    fun idComesFromNameAndSizeLikeOnThePc() {
        // Stesso valore che calcola Hybris per Windows: SHA-1 di "<nome minuscolo>|<byte>", 16 cifre.
        assertEquals("local-4f92bbe82ecdce41", PersonalFiles.idFor("01 - Prova è.FLAC", 123456789))
        assertEquals(PersonalFiles.idFor("01 - Prova è.flac", 123456789), PersonalFiles.idFor("01 - prova è.flac", 123456789))
    }

    @Test
    fun differentSizeIsAnotherFile() {
        assertFalse(PersonalFiles.idFor("a.mp3", 1) == PersonalFiles.idFor("a.mp3", 2))
    }

    @Test
    fun recognisesAudioByMimeOrExtension() {
        assertTrue(PersonalFiles.isAudio("x.FLAC", "application/octet-stream"))
        assertTrue(PersonalFiles.isAudio("x.bin", "audio/mpeg"))
        assertFalse(PersonalFiles.isAudio("cover.jpg", "image/jpeg"))
        assertTrue(PersonalFiles.isPersonal("local-4f92bbe82ecdce41"))
        assertFalse(PersonalFiles.isPersonal("dQw4w9WgXcQ"))
    }

    @Test
    fun titleFallsBackToTheFileName() {
        assertEquals("01 - Artista - Brano", PersonalFiles.titleFromName("01 - Artista - Brano.flac"))
    }
}
