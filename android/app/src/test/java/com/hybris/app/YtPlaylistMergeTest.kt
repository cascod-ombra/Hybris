package com.hybris.app

import com.hybris.app.data.importer.YtPlaylistMerge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YtPlaylistMergeTest {
    @Test fun remoteAdditionsAndRemovalsArrive() {
        val p = YtPlaylistMerge.plan(base = listOf("a", "b", "c"), remote = listOf("a", "c", "d", "e"), local = listOf("a", "b", "c"))
        assertEquals(listOf("d", "e"), p.add)
        assertEquals(listOf("b"), p.remove)
    }

    @Test fun localEditsAreKept() {
        // L'utente ha tolto "b" e aggiunto "x": restano così, anche se "b" è ancora online.
        val p = YtPlaylistMerge.plan(base = listOf("a", "b"), remote = listOf("a", "b"), local = listOf("a", "x"))
        assertTrue(p.isEmpty)
    }

    @Test fun noDuplicates() {
        // "d" aggiunto sia online sia a mano nel telefono: non entra due volte. ID ripetuti online: uno solo.
        val p = YtPlaylistMerge.plan(base = listOf("a"), remote = listOf("a", "d", "d", "e"), local = listOf("a", "d"))
        assertEquals(listOf("e"), p.add)
        assertTrue(p.remove.isEmpty())
    }

    @Test fun removedOnlineAndAlreadyRemovedLocallyIsNoop() {
        val p = YtPlaylistMerge.plan(base = listOf("a", "b"), remote = listOf("a"), local = listOf("a"))
        assertTrue(p.isEmpty)
    }

    @Test fun legacyPlaylistWithoutBaseOnlyGetsAdditions() {
        val p = YtPlaylistMerge.plan(base = null, remote = listOf("a", "n"), local = listOf("a", "mine"))
        assertEquals(listOf("n"), p.add)
        assertTrue("senza base non si toglie niente", p.remove.isEmpty())
    }

    @Test fun emptyRemoteNeverWipesThePlaylist() {
        val p = YtPlaylistMerge.plan(base = listOf("a", "b"), remote = emptyList(), local = listOf("a", "b"))
        assertTrue(p.isEmpty)
    }

    @Test fun mixesAreNotFollowed() {
        assertFalse(YtPlaylistMerge.isFollowable("RDdQw4w9WgXcQ"))
        assertFalse(YtPlaylistMerge.isFollowable("RDAMVMxyz"))
        assertTrue(YtPlaylistMerge.isFollowable("RDCLAK5uy_abc"))
        assertTrue(YtPlaylistMerge.isFollowable("PLabc"))
        assertTrue(YtPlaylistMerge.isFollowable("OLAK5uy_abc"))
    }
}
