package com.hybris.app.player

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.hybris.app.data.local.PlayEventEntity
import com.hybris.app.data.stats.StatsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.hybris.app.i18n.tr

/**
 * Misura il tempo realmente ascoltato di ogni brano (solo mentre suona, pause escluse)
 * e lo registra in Room alla fine dell'ascolto: base di statistiche, Wrapped e shuffle
 * intelligente. Tutto resta sul telefono.
 */
class PlayTracker(
    private val scope: CoroutineScope,
    private val stats: StatsRepository
) {
    private var item: MediaItem? = null
    private var startedAtWall = 0L
    private var listenedMs = 0L
    private var playingSince = -1L
    private var durationMs = 0L

    /** Da chiamare con ogni cambio di isPlaying. */
    fun onPlayingChanged(isPlaying: Boolean, currentItem: MediaItem?, currentDurationMs: Long) {
        if (item == null && currentItem != null) start(currentItem)
        if (currentDurationMs > 0) durationMs = currentDurationMs
        val now = SystemClock.elapsedRealtime()
        if (isPlaying) {
            if (playingSince < 0) playingSince = now
        } else {
            accumulate(now)
            playingSince = -1L
        }
    }

    fun updateDuration(currentDurationMs: Long) {
        if (currentDurationMs > 0) durationMs = currentDurationMs
    }

    /** Cambio brano: chiude l'ascolto precedente con il motivo e apre il nuovo. */
    fun onTransition(newItem: MediaItem?, reason: Int, stillPlaying: Boolean) {
        val now = SystemClock.elapsedRealtime()
        accumulate(now)
        val auto = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        finish(endedNaturally = auto, userSkipped = reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        if (newItem != null) start(newItem)
        playingSince = if (stillPlaying) now else -1L
    }

    /** Fine sessione (servizio chiuso): registra quanto ascoltato finora. */
    fun flush() {
        accumulate(SystemClock.elapsedRealtime())
        playingSince = -1L
        finish(endedNaturally = false, userSkipped = false)
    }

    private fun start(newItem: MediaItem) {
        item = newItem
        startedAtWall = System.currentTimeMillis()
        listenedMs = 0L
        durationMs = (newItem.mediaMetadata.extras?.getLong(PlaybackStateStore.EXTRA_DURATION) ?: 0L) * 1000L
    }

    private fun accumulate(now: Long) {
        if (playingSince >= 0) {
            listenedMs += (now - playingSince).coerceAtLeast(0L)
            playingSince = now
        }
    }

    private fun finish(endedNaturally: Boolean, userSkipped: Boolean) {
        val done = item ?: return
        val listened = listenedMs
        item = null
        listenedMs = 0L
        // Un salto immediato è comunque un segnale utile per lo shuffle intelligente.
        if (listened < MIN_RECORD_MS && !(userSkipped && listened >= 1_000L)) return
        val meta = done.mediaMetadata
        val extras = meta.extras
        val artist = meta.artist?.toString().orEmpty().ifBlank { "Artista sconosciuto" }
        // Finito da solo conta solo se l'hai sentito almeno per un terzo (non se sei saltato alla fine).
        val completed = (endedNaturally && (durationMs <= 0 || listened >= durationMs / 3)) ||
            (durationMs > 0 && listened >= durationMs * 9 / 10)
        val skipped = !completed && userSkipped && (durationMs <= 0 || listened < durationMs / 2)
        val event = PlayEventEntity(
            trackId = done.mediaId,
            title = meta.title?.toString().orEmpty().ifBlank { tr("Brano") },
            artist = artist,
            primaryArtist = extras?.getString(PlaybackStateStore.EXTRA_MAIN_ARTIST)?.takeIf { it.isNotBlank() }
                ?: StatsRepository.primaryArtist(artist),
            thumbUrl = meta.artworkUri?.toString().orEmpty(),
            startedAt = startedAtWall,
            listenedMs = listened,
            durationMs = durationMs,
            completed = completed,
            skipped = skipped,
            source = extras?.getString(PlaybackStateStore.EXTRA_SOURCE).orEmpty(),
            recommended = extras?.getBoolean(PlaybackStateStore.EXTRA_RECOMMENDED) ?: false,
            podcast = com.hybris.app.data.extractor.Podcasts.contains(done.mediaId)
        )
        scope.launch(Dispatchers.IO) {
            runCatching { stats.record(event) }
                .onFailure { PlaybackDiagnostics.error("Ascolto non registrato", it) }
        }
    }

    companion object {
        /** Sotto i 5 secondi non è un ascolto (tocco sbagliato, salto immediato). */
        private const val MIN_RECORD_MS = 5_000L
    }
}
