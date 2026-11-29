package com.hybris.app

import com.hybris.app.data.backup.BPlay
import com.hybris.app.data.backup.BPlaylist
import com.hybris.app.data.backup.BTag
import com.hybris.app.data.backup.BTrack
import com.hybris.app.data.backup.BackupImport
import com.hybris.app.data.backup.BackupSnapshot
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupImportTest {
    private fun t(id: String, fav: Boolean = false, favAt: Long = 0, played: Long = 0) =
        BTrack(id, "T$id", "A", favorite = fav, favoriteAt = favAt, lastPlayedAt = played)

    private fun play(id: String, at: Long) = BPlay(id, "T", "A", "A", startedAt = at, listenedMs = 1, durationMs = 1, completed = true, skipped = false)

    private fun snap(
        tracks: List<BTrack> = emptyList(),
        playlists: List<BPlaylist> = emptyList(),
        tags: List<BTag> = emptyList(),
        plays: List<BPlay> = emptyList()
    ) = BackupSnapshot(tracks = tracks, playlists = playlists, tags = tags, plays = plays)

    /** Applica il piano alla "libreria" in memoria, come fa il repository sul database. */
    private fun applyTo(local: BackupSnapshot, backup: BackupSnapshot): BackupSnapshot {
        val p = BackupImport.plan(local, backup)
        val hearts = p.hearts.associateBy { it.id }
        val tracks = local.tracks.map { l -> hearts[l.id]?.let { l.copy(favorite = true, favoriteAt = it.favoriteAt) } ?: l } + p.newTracks
        val playlists = local.playlists.map { l -> p.appends[l.uid]?.let { l.copy(trackIds = l.trackIds + it) } ?: l } + p.newPlaylists
        return local.copy(tracks = tracks, playlists = playlists, tags = local.tags + p.tags, plays = local.plays + p.plays, lyrics = local.lyrics + p.lyrics)
    }

    @Test
    fun deletedPlaylistComesBackAndNothingIsRemoved() {
        val backup = snap(listOf(t("1"), t("2")), listOf(BPlaylist("p", "Rock", trackIds = listOf("1", "2"))))
        val local = snap(listOf(t("1"), t("3")), listOf(BPlaylist("q", "Nuova", trackIds = listOf("3"))))
        val r = applyTo(local, backup)
        assertEquals(setOf("1", "2", "3"), r.tracks.map { it.id }.toSet())
        assertEquals(listOf("q", "p"), r.playlists.map { it.uid })
        assertEquals(listOf("1", "2"), r.playlists.first { it.uid == "p" }.trackIds)
    }

    @Test
    fun reimportingSameBackupChangesNothing() {
        val backup = snap(
            listOf(t("1", fav = true, favAt = 5), t("2")),
            listOf(BPlaylist("p", "Rock", trackIds = listOf("1", "2"))),
            tags = listOf(BTag("1", "chill")),
            plays = listOf(play("1", 100))
        )
        val once = applyTo(snap(), backup)
        val plan = BackupImport.plan(once, backup)
        assertTrue(plan.isEmpty)
        assertEquals("nessuna novità", plan.describe())
    }

    @Test
    fun appendKeepsLocalOrderNameAndOnlyAddsMissing() {
        val backup = snap(listOf(t("1"), t("2"), t("3")), listOf(BPlaylist("p", "Vecchio nome", trackIds = listOf("3", "1", "2"))))
        val local = snap(listOf(t("1"), t("2")), listOf(BPlaylist("p", "Nome nuovo", trackIds = listOf("2", "1"))))
        val r = applyTo(local, backup).playlists.single()
        assertEquals("Nome nuovo", r.name)
        assertEquals(listOf("2", "1", "3"), r.trackIds)
    }

    @Test
    fun trackRemovedLocallyFromPlaylistIsAddedBackButNeverRemoved() {
        // Additivo per scelta: un brano tolto dopo il backup ritorna, uno aggiunto dopo resta.
        val backup = snap(listOf(t("1"), t("2")), listOf(BPlaylist("p", "X", trackIds = listOf("1", "2"))))
        val local = snap(listOf(t("1"), t("2"), t("9")), listOf(BPlaylist("p", "X", trackIds = listOf("1", "9"))))
        assertEquals(listOf("1", "9", "2"), applyTo(local, backup).playlists.single().trackIds)
    }

    @Test
    fun heartsAreOnlyAdded() {
        val backup = snap(listOf(t("1", fav = true, favAt = 10), t("2", fav = false), t("3", fav = true, favAt = 10)))
        // 1: nessun cuore qui → arriva. 2: cuore qui, nel backup no → resta. 3: tolto qui DOPO il backup → non torna.
        val local = snap(listOf(t("1"), t("2", fav = true, favAt = 5), t("3", fav = false, favAt = 20)))
        val r = applyTo(local, backup).tracks.associateBy { it.id }
        assertTrue(r.getValue("1").favorite)
        assertTrue(r.getValue("2").favorite)
        assertFalse(r.getValue("3").favorite)
    }

    @Test
    fun unknownTracksAreFilteredFromPlaylistsAndTags() {
        val backup = snap(listOf(t("1")), listOf(BPlaylist("p", "X", trackIds = listOf("1", "ghost", "1"))), tags = listOf(BTag("ghost", "x")))
        val p = BackupImport.plan(snap(), backup)
        assertEquals(listOf("1"), p.newPlaylists.single().trackIds)
        assertTrue(p.tags.isEmpty())
    }

    @Test
    fun samePlaylistFromAnotherPhoneIsMatchedByLinkOrName() {
        val backup = snap(
            listOf(t("1"), t("2")),
            listOf(
                BPlaylist("b1", "Mix", source = "youtube", sourceUrl = "https://music.youtube.com/playlist?list=X", trackIds = listOf("1")),
                BPlaylist("b2", "Estate", trackIds = listOf("2"))
            )
        )
        val local = snap(
            listOf(t("1"), t("2")),
            listOf(
                BPlaylist("l1", "Mix rinominato", source = "youtube", sourceUrl = "https://music.youtube.com/playlist?list=X"),
                BPlaylist("l2", " estate ")
            )
        )
        val p = BackupImport.plan(local, backup)
        assertTrue(p.newPlaylists.isEmpty())
        assertEquals(mapOf("l1" to listOf("1"), "l2" to listOf("2")), p.appends)
    }

    @Test
    fun ambiguousNameMatchCreatesNewPlaylistInsteadOfGuessing() {
        val backup = snap(listOf(t("1")), listOf(BPlaylist("b", "Estate", trackIds = listOf("1"))))
        val local = snap(listOf(t("1")), listOf(BPlaylist("l1", "Estate"), BPlaylist("l2", "estate")))
        val p = BackupImport.plan(local, backup)
        assertEquals(1, p.newPlaylists.size)
        assertTrue(p.appends.isEmpty())
    }

    @Test
    fun playsAndTagsAreDeduplicated() {
        val backup = snap(listOf(t("1")), tags = listOf(BTag("1", "chill"), BTag("1", "rap")), plays = listOf(play("1", 100), play("1", 200), play("1", 200)))
        val local = snap(listOf(t("1")), tags = listOf(BTag("1", "chill")), plays = listOf(play("1", 100)))
        val p = BackupImport.plan(local, backup)
        assertEquals(listOf("rap"), p.tags.map { it.tag })
        assertEquals(listOf(200L), p.plays.map { it.startedAt })
        assertEquals("1 tag, 1 ascolto", p.describe())
    }

    @Test
    fun oldSyncFormatFromVersion100IsReadable() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        val old = """{"format":"hybris-sync","version":1,"deviceId":"abc","appVersion":"1.00(beta)","exportedAt":1,
            "tracks":[{"id":"1","title":"T","artist":"A","favorite":true,"favoriteAt":3}],
            "playlists":[{"uid":"p","name":"Rock","source":"local","createdAt":1,"updatedAt":2,"trackIds":["1"],"matchKey":"name:local:rock"}],
            "tags":[],"plays":[],"lyrics":[],"tombstones":[{"kind":"playlist","key":"z","deletedAt":9}]}"""
        val s = json.decodeFromString(BackupSnapshot.serializer(), old)
        assertEquals(BackupSnapshot.OLD_FORMAT, s.format)
        val p = BackupImport.plan(snap(), s)
        assertEquals(1, p.newPlaylists.size)
        assertEquals(1, p.newTracks.size)
    }

    @Test
    fun describeUsesSingularAndPlural() {
        val backup = snap(
            listOf(t("1"), t("2"), t("3")),
            listOf(BPlaylist("p", "A", trackIds = listOf("1", "2", "3")), BPlaylist("n1", "B"), BPlaylist("n2", "C"))
        )
        val local = snap(listOf(t("1")), listOf(BPlaylist("p", "A", trackIds = listOf("1"))))
        assertEquals("2 playlist nuove, 2 brani aggiunti a 1 playlist", BackupImport.plan(local, backup).describe())
    }
}
