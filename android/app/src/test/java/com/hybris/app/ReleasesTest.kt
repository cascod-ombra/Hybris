package com.hybris.app

import com.hybris.app.data.backup.BFollow
import com.hybris.app.data.backup.BackupImport
import com.hybris.app.data.backup.BackupSnapshot
import com.hybris.app.data.releases.Release
import com.hybris.app.data.releases.ReleaseKind
import com.hybris.app.data.releases.Releases
import com.hybris.app.data.releases.ReleasesRepository
import com.hybris.app.data.ytmusic.AlbumItem
import com.hybris.app.data.ytmusic.ArtistPage
import com.hybris.app.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleasesTest {
    private val day = 24L * 60 * 60 * 1000
    // 26/11/2026 12:00 UTC: le date "vere" devono stare nello stesso anno di [year].
    private val now = 1_795_694_400_000L
    private val year = 2026

    private fun rel(
        id: String, kind: ReleaseKind, title: String = id, year: Int? = this.year, seen: Long = now,
        baseline: Boolean = true, pos: Int = 0, artist: String = "A", albumId: String? = null, tracks: Set<String> = emptySet(),
        released: String? = null
    ) = Release(
        artistId = artist, artistName = "Artista $artist", id = id, kind = kind, title = title, subtitle = "",
        thumbUrl = null, year = year, firstSeenAt = seen, baseline = baseline, position = pos,
        track = if (kind == ReleaseKind.FEATURE) Track(id, title, "X, Artista $artist", 180, "", "") else null,
        albumId = albumId, trackTitles = tracks, releasedAt = Releases.parseDate(released)
    )

    @Test fun titleFeaturesAreFoundByExactNameOnly() {
        fun t(id: String, title: String, artist: String) = Track(id, title, artist, 180, "", "")
        val found = listOf(
            t("k", "KOPI LUWAK (con Kid Yugi e Marracash)", "TY1"),
            t("own", "Brivido (con Marracash)", "Marracash"),
            t("cred", "Altro (con Marracash)", "TY1"),
            t("other", "Brano (con Marracasha)", "TY1"),
            t("plain", "Marracash", "Qualcuno")
        )
        val got = ReleasesRepository.pickTitleFeatures("Marracash", found, setOf("cred")).map { it.id }
        assertEquals(listOf("k"), got)
        assertEquals(emptyList<String>(), ReleasesRepository.pickTitleFeatures("", found, emptySet()).map { it.id })
    }

    @Test fun yearIsReadFromSubtitles() {
        assertEquals(2026, Releases.yearOf("Singolo • 2026"))
        assertEquals(2025, Releases.yearOf("2025"))
        assertEquals(2024, Releases.yearOf("Album • Sfera Ebbasta • 2024"))
        assertNull(Releases.yearOf("Singolo • 1,2 Mln"))
        assertNull(Releases.yearOf(null))
    }

    @Test fun titlesAreNormalized() {
        assertEquals("lontano", Releases.normalizeTitle("Lontano (feat. Geolier)"))
        assertEquals("non guardarmi così", Releases.normalizeTitle("Non guardarmi così [Remastered]"))
        assertEquals("800 cv", Releases.normalizeTitle("800 cv - Radio Edit"))
    }

    @Test fun albumHidesItsSinglesAndFeatures() {
        val album = rel("ALB", ReleaseKind.ALBUM, "Purosangue", tracks = setOf("lontano", "800 cv"))
        val single = rel("S1", ReleaseKind.SINGLE, "Lontano (Radio Edit)")
        val other = rel("S2", ReleaseKind.SINGLE, "AYAYAY")
        val featInAlbum = rel("v1", ReleaseKind.FEATURE, "Qualsiasi", albumId = "ALB")
        val feat = rel("v2", ReleaseKind.FEATURE, "Yakuza", albumId = "OTHER")
        assertEquals(listOf("ALB", "S2", "v2"), Releases.dedupe(listOf(album, single, other, featInAlbum, feat)).map { it.id })
    }

    @Test fun sameReleaseOfTwoFollowedArtistsAppearsOnce() {
        val a = rel("ALB", ReleaseKind.ALBUM, artist = "A")
        val b = rel("ALB", ReleaseKind.ALBUM, artist = "B")
        assertEquals(1, Releases.dedupe(listOf(a, b)).size)
    }

    @Test fun homeShowsNewlySeenFirstThenThisYearsBaseline() {
        val oldBaseline = rel("OLD", ReleaseKind.ALBUM, year = 2025)
        val thisYear = rel("NOW", ReleaseKind.SINGLE, pos = 3)
        val fresh = rel("NEW", ReleaseKind.SINGLE, seen = now - 2 * day, baseline = false)
        val fresher = rel("NEWER", ReleaseKind.FEATURE, seen = now - 1 * day, baseline = false, year = null)
        val expired = rel("GONE", ReleaseKind.SINGLE, year = 2025, seen = now - 61 * day, baseline = false)
        // Un brano vecchio che entra ora nella lista (diventato popolare) non è una novità.
        val oldViral = rel("VIRAL", ReleaseKind.FEATURE, year = 2019, seen = now, baseline = false)
        val home = Releases.forHome(listOf(oldBaseline, thisYear, fresh, fresher, expired, oldViral), now, year)
        assertEquals(listOf("NEWER", "NEW", "NOW"), home.map { it.id })
    }

    @Test fun artistPageShowsLastTwoYearsOrTheLatestRelease() {
        val list = listOf(
            rel("S26", ReleaseKind.SINGLE, year = 2026, pos = 0),
            rel("A25", ReleaseKind.ALBUM, year = 2025, pos = 0),
            rel("A26", ReleaseKind.ALBUM, year = 2026, pos = 0),
            rel("A20", ReleaseKind.ALBUM, year = 2020, pos = 1)
        )
        assertEquals(listOf("A26", "S26", "A25"), Releases.forArtist(list, now, year).map { it.id })
        val quiet = listOf(rel("A18", ReleaseKind.ALBUM, year = 2018, pos = 1), rel("S19", ReleaseKind.SINGLE, year = 2019, pos = 0))
        assertEquals(listOf("S19"), Releases.forArtist(quiet, now, year).map { it.id })
        assertTrue(Releases.forArtist(emptyList(), now, year).isEmpty())
    }

    @Test fun datesAreParsed() {
        assertEquals(1_770_940_879_000L, Releases.parseDate("2026-02-12T16:01:19-08:00"))
        assertEquals(1_770_854_400_000L, Releases.parseDate("2026-02-12"))
        assertNull(Releases.parseDate("ieri"))
        assertNull(Releases.parseDate(null))
    }

    @Test fun homeIsInReleaseOrder() {
        val album = rel("ALB", ReleaseKind.ALBUM, released = "2026-11-20")
        // Visto ieri ma uscito a marzo (un featuring diventato popolare): va al suo posto, non in cima.
        val march = rel("MAR", ReleaseKind.FEATURE, seen = now - day, baseline = false, released = "2026-03-01")
        val october = rel("OCT", ReleaseKind.SINGLE, released = "2026-10-05")
        val noDate = rel("ND", ReleaseKind.SINGLE, pos = 2)
        assertEquals(listOf("ALB", "OCT", "MAR", "ND"), Releases.forHome(listOf(noDate, march, october, album), now, year).map { it.id })
    }

    @Test fun artistPageIsInReleaseOrderAcrossKinds() {
        val oldAlbum = rel("A", ReleaseKind.ALBUM, released = "2026-01-10")
        val newSingle = rel("S", ReleaseKind.SINGLE, released = "2026-09-01")
        val lastYear = rel("L", ReleaseKind.ALBUM, year = 2025, released = "2025-12-01")
        assertEquals(listOf("S", "A", "L"), Releases.forArtist(listOf(oldAlbum, lastYear, newSingle), now, year).map { it.id })
    }

    @Test fun mergeKeepsFirstSeenAndMarksBaselineOnlyOnFirstCheck() {
        val stored = listOf(rel("S1", ReleaseKind.SINGLE, seen = now - 10 * day, baseline = true, tracks = setOf("x")))
        val fetched = listOf(rel("S1", ReleaseKind.SINGLE, seen = now), rel("S2", ReleaseKind.SINGLE, seen = 0))
        val first = Releases.merge(emptyList(), fetched, now, firstCheck = true)
        assertTrue(first.all { it.baseline && it.firstSeenAt == now })
        val later = Releases.merge(stored, fetched, now, firstCheck = false).associateBy { it.id }
        assertEquals(now - 10 * day, later.getValue("S1").firstSeenAt)
        assertEquals(setOf("x"), later.getValue("S1").trackTitles)
        assertEquals(false, later.getValue("S2").baseline)
        assertEquals(now, later.getValue("S2").firstSeenAt)
    }

    @Test fun pageReleasesKeepOrderAndYear() {
        val page = ArtistPage(
            "UC1", "Artista", null, null, null, emptyList(), null,
            albums = listOf(AlbumItem("MP1", "Disco", "2026", null, false)), albumsMore = null,
            singles = listOf(AlbumItem("MP2", "Pezzo", "Singolo • 2025", null, true), AlbumItem("MP3", "EP", "EP • 2024", null, true)),
            singlesMore = null, playlists = emptyList(), related = emptyList()
        )
        val r = ReleasesRepository.fromPage(page, now)
        assertEquals(listOf("MP1" to 2026, "MP2" to 2025, "MP3" to 2024), r.map { it.id to it.year })
        assertEquals(listOf(ReleaseKind.ALBUM, ReleaseKind.SINGLE, ReleaseKind.SINGLE), r.map { it.kind })
        assertEquals(listOf(0, 0, 1), r.map { it.position })
    }

    @Test fun backupAddsMissingFollowsOnly() {
        val local = BackupSnapshot(followed = listOf(BFollow("UC1", "Uno")))
        val backup = BackupSnapshot(followed = listOf(BFollow("UC1", "Uno"), BFollow("UC2", "Due"), BFollow("UC2", "Due"), BFollow("", "Vuoto")))
        val plan = BackupImport.plan(local, backup)
        assertEquals(listOf("UC2"), plan.follows.map { it.id })
        assertTrue(plan.describe().contains("1 artista seguito"))
        assertTrue(BackupImport.plan(backup, backup).follows.isEmpty())
    }
}
