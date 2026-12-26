package com.hybris.app.data.podcast

import android.content.Context
import android.content.SharedPreferences
import com.hybris.app.data.ytmusic.PodcastItem
import com.hybris.app.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Puntata salvata in Libreria › Podcast. */
@Serializable
data class SavedEpisode(
    val id: String,
    val title: String,
    val show: String,
    val thumbUrl: String,
    val durationSec: Long = 0L,
    val savedAt: Long = 0L
) {
    fun toTrack(): Track = Track(id, title, show, durationSec, thumbUrl, thumbUrl)
}

/** Programmi seguiti, puntate salvate e dove eri arrivato in ogni puntata. */
@Serializable
data class PodcastShelf(
    val shows: List<PodcastItem> = emptyList(),
    val episodes: List<SavedEpisode> = emptyList(),
    /** Posizione in ms per puntata (solo quelle lasciate a metà). */
    val positions: Map<String, Long> = emptyMap()
)

/**
 * I podcast stanno qui e non tra brani, playlist e preferiti: così restano fuori da musica,
 * statistiche e Wrapped. Un file di preferenze in JSON: sono poche voci.
 */
class PodcastLibrary private constructor(private val prefs: SharedPreferences) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _shelf = MutableStateFlow(read())
    val shelf: StateFlow<PodcastShelf> = _shelf.asStateFlow()

    private fun read(): PodcastShelf =
        prefs.getString(KEY, null)?.let { runCatching { json.decodeFromString(PodcastShelf.serializer(), it) }.getOrNull() }
            ?: PodcastShelf()

    private fun change(block: (PodcastShelf) -> PodcastShelf) {
        _shelf.update(block)
        prefs.edit().putString(KEY, json.encodeToString(PodcastShelf.serializer(), _shelf.value)).apply()
    }

    fun isFollowed(id: String): Boolean = _shelf.value.shows.any { it.id == id }

    fun toggleFollow(show: PodcastItem) = change { s ->
        if (s.shows.any { it.id == show.id }) s.copy(shows = s.shows.filterNot { it.id == show.id })
        else s.copy(shows = listOf(show) + s.shows)
    }

    /** Corregge il nome di un programma seguito (fino alla 1.37 si salvava "Playlist"). */
    fun fixTitle(id: String, title: String) {
        val fixed = withTitle(_shelf.value.shows, id, title)
        if (fixed != _shelf.value.shows) change { it.copy(shows = withTitle(it.shows, id, title)) }
    }

    fun isSaved(id: String): Boolean = _shelf.value.episodes.any { it.id == id }

    fun toggleSaved(track: Track) = change { s ->
        if (s.episodes.any { it.id == track.id }) s.copy(episodes = s.episodes.filterNot { it.id == track.id })
        else s.copy(
            episodes = listOf(
                SavedEpisode(track.id, track.title, track.artist, track.lowResThumbUrl, track.durationSec, System.currentTimeMillis())
            ) + s.episodes
        )
    }

    fun position(id: String): Long = _shelf.value.positions[id] ?: 0L

    /** Salva dove sei arrivato; a puntata finita (o appena iniziata) la posizione si toglie. */
    fun setPosition(id: String, positionMs: Long, durationMs: Long) {
        val keep = keepPosition(positionMs, durationMs)
        if (keep == (_shelf.value.positions[id] ?: 0L)) return
        change { s ->
            val map = if (keep > 0) s.positions + (id to keep) else s.positions - id
            // Non cresce senza fine: si tengono le ultime puntate toccate.
            s.copy(positions = if (map.size > MAX_POSITIONS) map.entries.drop(map.size - MAX_POSITIONS).associate { it.toPair() } else map)
        }
    }

    companion object {
        private const val PREFS = "hybris_podcasts"
        private const val KEY = "shelf"
        private const val MAX_POSITIONS = 200
        /** Sotto questa soglia la puntata riparte dall'inizio. */
        private const val MIN_RESUME_MS = 10_000L
        /** Negli ultimi 30 secondi la puntata conta come finita. */
        private const val END_MARGIN_MS = 30_000L

        internal fun withTitle(shows: List<PodcastItem>, id: String, title: String): List<PodcastItem> =
            if (title.isBlank() || title == com.hybris.app.data.ytmusic.YouTubeMusicClient.NO_TITLE) shows else shows.map { if (it.id == id) it.copy(title = title) else it }

        /** Quanto conservare: 0 se appena iniziata o praticamente finita. */
        internal fun keepPosition(positionMs: Long, durationMs: Long): Long = when {
            positionMs < MIN_RESUME_MS -> 0L
            durationMs > 0 && positionMs >= durationMs - END_MARGIN_MS -> 0L
            else -> positionMs
        }

        @Volatile private var instance: PodcastLibrary? = null

        fun get(context: Context): PodcastLibrary = instance ?: synchronized(this) {
            instance ?: PodcastLibrary(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)).also { instance = it }
        }
    }
}
