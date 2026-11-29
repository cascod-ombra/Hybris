package com.hybris.app.data.connect

import com.hybris.app.data.local.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Libreria del telefono ↔ forma di Connect: stesse regole del PC, senza doppioni. */
class ConnectLibraryLogicTest {
    private val a = "aaaaaaaaaaa"
    private val b = "bbbbbbbbbbb"
    private val c = "ccccccccccc"
    private val u1 = "11111111111111111111111111111111"
    private val u2 = "22222222222222222222222222222222"
    private val u3 = "33333333333333333333333333333333"

    private fun t(id: String, fav: Boolean = false) = TrackEntity(id, "T $id", "A", 100, "https://i.ytimg.com/$id.jpg", "", isFavorite = fav)

    private fun lib(): LocalLibrary = LocalLibrary(
        playlists = listOf(
            LocalPlaylist(1, u1, "Uno", "local", null, 10, listOf(a, "/storage/file.mp3", b)),
            LocalPlaylist(2, u2, "Due", "youtube", "https://music.youtube.com/playlist?list=X", 20, listOf(b)),
            LocalPlaylist(3, "vecchia", "Senza uid", "local", null, 5, listOf(a))
        ),
        favorites = listOf(a),
        tracks = listOf(t(a, true), t(b)).associateBy { it.id }
    )

    @Test
    fun snapshotKeepsOnlyWhatSyncs() {
        val s = ConnectLibraryLogic.snapshot(lib())
        assertEquals(listOf(u1, u2), s.playlists.map { it.uid })
        assertEquals(listOf(a, b), s.playlists[0].ids)
        assertEquals(listOf(a), s.favs)
        assertEquals(setOf(a, b), s.tracks.map { it.id }.toSet())
        assertNull(ConnectProtocol.checkSnapshot(s))
    }

    @Test
    fun applyingOwnSnapshotChangesNothing() {
        val l = lib()
        assertTrue(ConnectLibraryLogic.plan(l, ConnectLibraryLogic.snapshot(l)).isEmpty)
    }

    @Test
    fun mergedResultBecomesAPlan() {
        val l = lib()
        val merged = Snapshot(
            tracks = listOf(WTrack(c, "Nuovo", "B", 200, "")),
            playlists = listOf(
                SPlaylist(u1, "Uno rinominata", "local", "", listOf(b, c), 30),
                SPlaylist(u3, "Dal PC", "local", "", listOf(c), 40)
            ),
            favs = listOf(b, c)
        )
        val p = ConnectLibraryLogic.plan(l, merged)
        assertEquals(listOf(c), p.newTracks.map { it.id })
        assertEquals(listOf(b, c), p.favOn)
        assertEquals(listOf(a), p.favOff)
        assertEquals(listOf(2L), p.delete)               // u2 non c'è più; la playlist senza uid resta
        assertEquals(1, p.update.size)
        val up = p.update.single()
        assertEquals("Uno rinominata", up.name)
        assertEquals(listOf(b, c, "/storage/file.mp3"), up.ids) // a non c'è più: il file va in fondo
        assertEquals(30L, up.updatedAt)
        assertEquals(listOf(u3), p.create.map { it.uid })
    }

    @Test
    fun localFilesStayWhereTheyWere() {
        val old = listOf("/f0", a, "/f1", b)
        assertEquals(old, ConnectLibraryLogic.keepLocalItems(old, listOf(a, b)))
        assertEquals(listOf("/f0", b, a, "/f1", c), ConnectLibraryLogic.keepLocalItems(old, listOf(b, a, c)))
        assertEquals(listOf("/f0", b, "/f1"), ConnectLibraryLogic.keepLocalItems(old, listOf(b)))
        assertEquals(listOf(a), ConnectLibraryLogic.keepLocalItems(emptyList(), listOf(a)))
    }

    @Test
    fun favouriteWithoutTrackDataStillKeepsTheHeart() {
        val p = ConnectLibraryLogic.plan(lib(), Snapshot(playlists = ConnectLibraryLogic.snapshot(lib()).playlists, favs = listOf(a, c)))
        assertTrue(p.newTracks.any { it.id == c })
        assertEquals(listOf(c), p.favOn)
    }
}
