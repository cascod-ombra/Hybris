package com.hybris.app

import com.hybris.app.data.extractor.SongMatch
import com.hybris.app.data.extractor.SongSwap
import com.hybris.app.data.extractor.VideoInfo
import com.hybris.app.model.Track
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongSwapTest {
    private fun t(id: String, title: String, artist: String, sec: Long) = Track(id, title, artist, sec, "", "")
    private fun omv(title: String, author: String, len: Long) = VideoInfo("MUSIC_VIDEO_TYPE_OMV", title, author, len)

    @Test
    fun topVideoBecomesTheSong() {
        val songs = listOf(t("V-uIp-WuD60", "Patient Zero", "Taylor Swift", 226), t("B2", "Patient Zero", "Robert Ruth", 240))
        assertEquals("V-uIp-WuD60", SongMatch.topSong(t("mw3kSNIxjqo", "Patient Zero", "Taylor Swift", 313), songs)?.id)
        assertNull(SongMatch.topSong(songs[0], songs))
        assertNull(SongMatch.topSong(t("V8", "Cruel Summer", "Taylor Swift", 180), songs))
    }

    @Test
    fun picksTheAlbumSongNotTheRemix() {
        // Risultati veri del filtro Brani per "patient zero" (27/11/2026), in ordine.
        val c = listOf(
            t("V-uIp-WuD60", "Patient Zero", "Taylor Swift", 226),
            t("1RGaaqFEfwU", "Patient Zero (Slowed Reverb)", "Nawrras Music, Cover Time e Project WHO", 175),
            t("KaqYxbhgjwY", "Patient Zero", "The Devil Wears Nada", 212)
        )
        val v = omv("Patient Zero", "Taylor Swift", 312)
        assertEquals("V-uIp-WuD60", SongMatch.pick(v, c, "omv")?.id)
        assertNull(SongMatch.pick(omv("Patient Zero", "Olivia Rodrigo", 312), c.take(1), "omv"))
        assertNull(SongMatch.pick(v, c.subList(1, 2), "omv"))
    }

    @Test
    fun cleansTitlesAndRejectsLongerVersions() {
        val v = omv("Olivia Rodrigo - drop dead (Official Music Video)", "Olivia Rodrigo", 250)
        assertEquals("drop dead", SongMatch.cleanTitle(v.title, v.author))
        val c = listOf(t("a", "drop dead", "Olivia Rodrigo", 203), t("b", "drop dead (extended)", "Olivia Rodrigo", 390))
        assertEquals("a", SongMatch.pick(v, c, "x")?.id)
        assertNull(SongMatch.pick(v, listOf(t("c", "drop dead", "Olivia Rodrigo", 390)), "x"))
        assertNull(SongMatch.pick(v, c.take(1), "a"))
    }

    @Test
    fun italianFeaturingAndOtherAlphabets() {
        val v = omv("See You Again (con Charlie Puth)", "Wiz Khalifa", 237)
        assertEquals("s", SongMatch.pick(v, listOf(t("s", "See You Again (feat. Charlie Puth)", "Wiz Khalifa", 230)), "x")?.id)
        val cyr = omv("Пешта", "Xamdam Sobirov", 181)
        assertEquals("p", SongMatch.pick(cyr, listOf(t("p", "Пешта", "Xamdam Sobirov", 178), t("q", "Пешта (Remix)", "Xamdam Sobirov", 160)), "x")?.id)
    }

    @Test
    fun needsAWholeArtistNameInCommon() {
        val v = omv("Sheesha", "Mitta Ror e Swara Verma", 200)
        assertNull(SongMatch.pick(v, listOf(t("w", "Sheesha", "Raj Mawar e AK Jatti", 179)), "x"))
        assertEquals("r", SongMatch.pick(v, listOf(t("r", "Sheesha", "Swara Verma e Mitta Ror", 190)), "x")?.id)
        assertEquals(3, SongMatch.artistNames("Shakira & Burna Boy, SPINALL").size)
    }

    @Test
    fun remembersDecisionsButNotNetworkErrors() = runBlocking {
        var calls = 0
        var fail = true
        val swap = SongSwap(
            info = { calls++; if (fail) throw java.io.IOException("offline") else omv("Patient Zero", "Taylor Swift", 312) },
            searchSongs = { listOf(t("song", "Patient Zero", "Taylor Swift", 226)) },
            log = {}
        )
        assertNull(swap.lookup("omv"))
        assertNull(swap.known("omv"))
        fail = false
        assertEquals("song", swap.lookup("omv"))
        assertEquals("song", swap.lookup("omv"))
        assertEquals(2, calls)
    }

    /** Casi veri dal diagnostics.log di Windows del 28/11/2026 (stesse regole di songswap.rs). */
    @Test
    fun swapsRealVideosThatWereKept() {
        fun id(v: VideoInfo, vararg c: Track) = SongMatch.pick(v, c.toList(), "x")?.id
        assertEquals("a", id(omv("Africa", "Toto", 271), t("a", "Africa", "Toto", 296), t("r", "Rosanna", "Toto", 332)))
        assertEquals("n", id(omv("NON METTERCI BECCO", "Sfera Ebbasta e Shiva", 160), t("n", "NON METTERCI BECCO", "Sfera Ebbasta e Shiva", 183)))
        assertEquals("m", id(omv("TU MI HAI CAPITO (Visual)", "Madame e Sfera Ebbasta", 212), t("m", "TU MI HAI CAPITO", "Madame e Sfera Ebbasta", 212)))
        assertEquals("p", id(omv("La Mia Parola (Sanremo 2025)", "Shablo, Guè e Joshua", 170), t("p", "La Mia Parola", "Shablo, Guè, Joshua e Tormento", 171)))
        assertEquals("c", id(omv("All I Want for Christmas Is You (Make My Wish Come True Edition)", "Mariah Carey", 243), t("c", "All I Want for Christmas Is You", "Mariah Carey", 242)))
        assertEquals("y", id(omv("Yeshanagula", "Singer Prabha, Jangi Reddy, Anirudh Ravichander e Kasarla Shyam", 204), t("y", "Yeshanagula (From \"The Paradise\") (Telugu)", "Anirudh Ravichander, Singer Prabha", 189)))
        assertEquals("k", id(omv("K/DA - FIRESTARTER ft. MIYEON and SOYEON of i-dle, Sophie Powers, Mimi Webb (Official Music Video)", "League of Legends", 207), t("k", "FIRESTARTER (con Sophie Powers, MIYEON e SOYEON)", "K/DA, League of Legends, i-dle e Mimi Webb", 188)))
        assertEquals("f", id(omv("Perdóname - La Factoría ft. Eddy Lover (Video Ofical HD)", "panamamusic", 226), t("f", "Perdóname", "LA FACTORIA e Eddy Lover", 243)))
        assertEquals("e", id(omv("Aeroplane Lyric Video | SCENE | Suriya | Sushin Shyam", "Rajpriyan, Sushin Shyam e Gana Bala", 151), t("e", "Aeroplane (From \"Scene\")", "Sushin Shyam, Gana Bala e Rajpriyan", 148)))
        assertEquals("t", id(omv("C\u0327OK GU\u0308ZEL GU\u0308LU\u0308YORSUN", "Blok3 e Poizi", 241), t("t", "Çok Güzel Gülüyorsun", "BLOK3 e Poizi", 241)))
    }

    @Test
    fun keepsVideosOfOtherVersions() {
        fun id(v: VideoInfo, vararg c: Track) = SongMatch.pick(v, c.toList(), "x")?.id
        assertNull(id(omv("Training Season (Live)", "Dua Lipa", 214), t("l", "Training Season (Live from the Royal Albert Hall)", "Dua Lipa", 221), t("s", "Training Season", "Dua Lipa", 210)))
        assertNull(id(omv("GAVIN:D x Violette Wautier - อย่ามากกว่าฉันก็พอ [IN MY ROOM SESSION]", "GAVIN:D", 227), t("j", "อย่ามากกว่าฉันก็พอ (Jealous)", "GAVIN:D", 243)))
        assertNull(id(omv("KALYANI (Remix)", "Vedan", 200), t("k", "KALYANI", "Vedan", 200)))
        assertNull(id(omv("Postinho De Gasolina | Ao Vivo Em Goiânia", "João Gustavo e Murilo", 149), t("p", "Postinho de Gasolina", "João Gustavo e Murilo", 144)))
        assertNull(id(omv("La Diabla/Mi Santa (Official Video)", "Romeo Santos", 351), t("d", "La Diabla", "Romeo Santos", 240)))
        assertNull(id(omv("Hong Kong", "The Weeknd", 223), t("h", "the weekend", "Hong kong", 180)))
        assertNull(id(omv("Dhodhi Pe Nimbu", "New Releases - Bhojpuri Songs Hitlist", 171), t("b", "Dhodhi Pe Nimbu", "Chintu Raja", 173)))
        assertNull(id(omv("Tu Mil Jaaye", "Arijit Singh, Madhubanti Bagchi, Sachin-Jigar e Kumaar", 223), t("u", "Tu Mil Jaaye (From \"KING\")", "Sachin-Jigar, Ed Sheeran, Arijit Singh", 316)))
    }

    @Test
    fun cleanAuthorDropsChannelSuffixes() {
        assertEquals("Mahmood", SongMatch.cleanAuthor("MahmoodVEVO"))
        assertEquals("Anna", SongMatch.cleanAuthor("Anna - Topic"))
        assertEquals("Sfera Ebbasta", SongMatch.cleanAuthor("Sfera Ebbasta Official"))
        assertEquals("VEVO", SongMatch.cleanAuthor("VEVO"))
    }

    @Test
    fun secondQueryFindsSongWhenFirstSearchMisses() = kotlinx.coroutines.runBlocking {
        val asked = ArrayList<String>()
        val song = com.hybris.app.model.Track("song1", "Tuta Gold", "Mahmood", 160, "", "")
        val swap = com.hybris.app.data.extractor.SongSwap(
            info = { VideoInfo("MUSIC_VIDEO_TYPE_OMV", "Mahmood - TUTA GOLD (Official Video)", "MahmoodVEVO", 170) },
            searchSongs = { q -> asked += q; if (asked.size == 1) emptyList() else listOf(song) },
            log = {}
        )
        assertEquals("song1", swap.lookup("vid1"))
        assertEquals(2, asked.size)
    }

    @Test
    fun songWithSquareCoverEmitsItsOwnLook() = kotlinx.coroutines.runBlocking {
        val thumb = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj"
        val look = com.hybris.app.data.extractor.SongLookRule.look(
            "vid2", VideoInfo("MUSIC_VIDEO_TYPE_ATV", "T", "A", 200, thumb)
        )
        assertEquals("https://lh3.googleusercontent.com/abc=w544-h544-l90-rj", look.highResThumbUrl)
        assertEquals("https://lh3.googleusercontent.com/abc=w226-h226-l90-rj", look.lowResThumbUrl)
    }
}
