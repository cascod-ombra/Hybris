package com.hybris.app.widget

import androidx.compose.ui.unit.dp
import com.hybris.app.widget.NowPlayingWidgetState.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class NowPlayingWidgetStateTest {

    private val song = NowPlaying(
        title = "Brano", artist = "Artista", artworkUrl = "https://example.com/a.jpg",
        isPlaying = true, hasPrevious = true, hasNext = true, live = true
    )

    @Test
    fun `servizio attivo vale il suo stato anche se c'e' una coda salvata`() {
        val shown = NowPlayingWidgetState.resolve(Source.Live(song)) { song.copy(title = "Vecchio") }
        assertEquals(song, shown)
    }

    @Test
    fun `servizio attivo con coda vuota mostra lo stato vuoto`() {
        assertNull(NowPlayingWidgetState.resolve(Source.Live(null)) { song })
    }

    @Test
    fun `app chiusa mostra l'ultima coda salvata in pausa e senza comandi del servizio`() {
        val shown = NowPlayingWidgetState.resolve(Source.Offline) { song }!!
        assertEquals("Brano", shown.title)
        assertFalse(shown.isPlaying)
        assertFalse(shown.hasPrevious)
        assertFalse(shown.hasNext)
        assertFalse(shown.live)
    }

    @Test
    fun `app chiusa senza coda salvata mostra lo stato vuoto`() {
        assertNull(NowPlayingWidgetState.resolve(Source.Offline) { null })
    }

    @Test
    fun `publish segna sempre il brano come attivo e clear torna offline`() {
        NowPlayingWidgetState.publish(song.copy(live = false))
        assertEquals(true, (NowPlayingWidgetState.source.value as Source.Live).track?.live)
        NowPlayingWidgetState.clear()
        assertEquals(Source.Offline, NowPlayingWidgetState.source.value)
    }

    @Test
    fun coverFillsTheHeightButLeavesRoomForTitleAndButtons() {
        val side = { w: Int, h: Int -> HybrisWidget.coverSide(w.dp, h.dp).value.toInt() }
        assertEquals(60, side(360, 72))   // 4×1: alta quanto il widget meno 6 dp sopra e sotto
        assertEquals(108, side(360, 160)) // 4×2: si ferma dove servono titolo e tasti
        assertEquals(40, side(180, 56))   // stretto al minimo: mai sotto i 40 dp
    }
}
