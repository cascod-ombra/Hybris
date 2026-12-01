package com.hybris.app.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.hybris.app.data.extractor.Podcasts
import com.hybris.app.data.podcast.PodcastLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Le puntate dei podcast riprendono da dove le avevi lasciate, come su Spotify. La posizione
 * si salva in pausa, al cambio di puntata e ogni 15 secondi mentre suona; a fine puntata si
 * toglie. Vale solo per le puntate (riconosciute da [Podcasts]), mai per i brani.
 */
class PodcastResume(
    private val player: Player,
    private val library: PodcastLibrary,
    private val scope: CoroutineScope
) : Player.Listener {
    private var currentId: String? = null
    private var lastPosition = 0L
    private var lastDuration = 0L
    private var ticker: Job? = null
    /** La puntata corrente ha suonato: prima no, così una coda ripristinata in pausa non cancella il punto salvato. */
    private var played = false

    fun start() {
        currentId = player.currentMediaItem?.mediaId
        // Una puntata riconosciuta dopo essere partita (dal player): si riprende appena lo si sa.
        scope.launch {
            Podcasts.flow.collect { id -> if (id == player.currentMediaItem?.mediaId) resumeIfFresh(id) }
        }
    }

    private fun isEpisode(id: String?) = id != null && Podcasts.contains(id)

    private fun remember() {
        val id = currentId ?: return
        if (!isEpisode(id) || !played) return
        val pos = player.currentPosition
        val dur = player.duration.takeIf { it != C.TIME_UNSET } ?: lastDuration
        lastPosition = pos
        lastDuration = dur
        library.setPosition(id, pos, dur)
    }

    /** Appena partita (meno di 5 s): salta dove eri arrivato. */
    private fun resumeIfFresh(id: String) {
        val saved = library.position(id)
        if (saved > 0 && player.currentPosition < 5_000) player.seekTo(saved)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val old = currentId
        if (old != null && isEpisode(old) && played) {
            // Finita da sola: niente da riprendere. Altrimenti vale l'ultima posizione vista.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) library.setPosition(old, 0L, lastDuration)
            else library.setPosition(old, lastPosition, lastDuration)
        }
        currentId = mediaItem?.mediaId
        lastPosition = 0L
        lastDuration = 0L
        // Passaggio mentre suona: onIsPlayingChanged non arriva, la nuova puntata suona già.
        played = player.isPlaying
        val id = currentId ?: return
        if (isEpisode(id) && reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) resumeIfFresh(id)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        ticker?.cancel()
        if (isPlaying) {
            played = true
            ticker = scope.launch {
                while (true) {
                    delay(15_000)
                    remember()
                }
            }
        } else {
            remember()
        }
    }
}
