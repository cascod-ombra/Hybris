package com.hybris.app.widget

import androidx.compose.ui.unit.dp
import com.hybris.app.widget.NowPlayingWidgetState.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun widgetCoverIsBigAndQueueFits() {
        // 4×2 tipico: copertina alta quanto lo spazio sopra titolo e tasti, quattro in coda a destra.
        val m = HybrisWidget.measure(360.dp, 180.dp)
        assertEquals(112f, m.cover.value, 0.01f)
        assertTrue(m.cover + 12.dp + (m.cell * 4) + 24.dp <= 336.dp)
        assertTrue(m.cell >= 40.dp)
        // Misura minima di 4×2: niente sfora, la copertina resta più grande dei riquadri.
        val small = HybrisWidget.measure(250.dp, 110.dp)
        assertTrue(small.cover >= 36.dp)
        assertTrue(small.cover + 12.dp + (small.cell * 4) + 24.dp <= 226.dp + 1.dp)
        assertTrue(small.cover > small.cell)
    }

    @Test
    fun proWidgetStylesFallBackToAdaptiveWithoutLicence() {
        assertEquals(WidgetStyle.ADATTIVO, WidgetStyle.effective(WidgetStyle.COPERTINA, unlocked = false))
        assertEquals(WidgetStyle.COPERTINA, WidgetStyle.effective(WidgetStyle.COPERTINA, unlocked = true))
        assertEquals(WidgetStyle.ADATTIVO, WidgetStyle.effective(WidgetStyle.ADATTIVO, unlocked = false))
        assertEquals(listOf(false, true, true, true), WidgetStyle.entries.map { it.premium })
    }
}
