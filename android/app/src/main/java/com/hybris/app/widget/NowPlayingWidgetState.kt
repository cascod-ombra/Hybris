package com.hybris.app.widget

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Quello che il widget mostra: un brano (dal servizio o dall'ultima coda salvata) oppure niente. */
data class NowPlaying(
    val title: String,
    val artist: String,
    val artworkUrl: String?,
    val isPlaying: Boolean,
    val hasPrevious: Boolean,
    val hasNext: Boolean,
    /**
     * true = il servizio di riproduzione è vivo in questo processo e accetta i comandi;
     * false = brano letto dalla coda salvata, app chiusa: si può solo far ripartire l'ascolto.
     */
    val live: Boolean,
    /** Id del brano in riproduzione. */
    val trackId: String? = null,
    /** I prossimi brani in coda, nell'ordine in cui suoneranno (shuffle compreso). */
    val upNext: List<UpNext> = emptyList()
)

/** Un brano in coda dopo quello attuale: posizione nella coda, id, titolo e copertina. */
data class UpNext(val index: Int, val mediaId: String, val title: String, val artworkUrl: String?)

/**
 * Stato condiviso tra il servizio (che scrive) e il widget (che legge).
 *
 * Vive solo in memoria: dopo un riavvio o con il processo ucciso vale [Offline] e il widget
 * ricade sull'ultima coda salvata da [com.hybris.app.player.PlaybackStateStore].
 */
object NowPlayingWidgetState {

    sealed interface Source {
        /** Servizio non attivo in questo processo. */
        data object Offline : Source
        /** Servizio attivo; [track] null = coda vuota. */
        data class Live(val track: NowPlaying?) : Source
    }

    private val _source = MutableStateFlow<Source>(Source.Offline)
    val source: StateFlow<Source> = _source.asStateFlow()

    fun publish(track: NowPlaying?) {
        _source.value = Source.Live(track?.copy(live = true))
    }

    fun clear() {
        _source.value = Source.Offline
    }

    /**
     * Cosa mostrare: col servizio attivo vale il suo stato, anche vuoto; senza servizio
     * l'ultima coda salvata, in pausa e senza precedente/successivo (servono al servizio).
     */
    fun resolve(source: Source, saved: () -> NowPlaying?): NowPlaying? = when (source) {
        is Source.Live -> source.track
        Source.Offline -> saved()?.copy(isPlaying = false, hasPrevious = false, hasNext = false, live = false)
    }
}
