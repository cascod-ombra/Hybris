package com.hybris.app

import com.hybris.app.data.playlist.PlaylistCoverStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistCoverStoreTest {
    @Test
    fun readsUidBackFromTheFileName() {
        val name = PlaylistCoverStore.fileName("ab12cd", 1700000000000)
        assertEquals("ab12cd", PlaylistCoverStore.uidOf(name))
        // Uid con trattini bassi: conta solo l'ultimo.
        assertEquals("a_b", PlaylistCoverStore.uidOf("a_b_5.jpg"))
    }

    @Test
    fun ignoresFilesThatAreNotCovers() {
        assertNull(PlaylistCoverStore.uidOf("ab12cd_1.jpg.part"))
        assertNull(PlaylistCoverStore.uidOf("ab12cd.jpg"))
        assertNull(PlaylistCoverStore.uidOf("ab12cd_x.jpg"))
        assertNull(PlaylistCoverStore.uidOf("_5.jpg"))
    }

    @Test
    fun keepsTheNewestCoverOfEachPlaylist() {
        val got = PlaylistCoverStore.latest(listOf("p1_100.jpg", "p1_300.jpg", "p2_50.jpg", "p1_200.jpg", "p3_9.jpg.part"))
        assertEquals(mapOf("p1" to "p1_300.jpg", "p2" to "p2_50.jpg"), got)
    }
}
