package com.hybris.app.data.search

import android.content.Context
import com.hybris.app.data.extractor.SongMatch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

enum class RecentKind { QUERY, SONG, ARTIST, ALBUM, PLAYLIST }

/**
 * Una ricerca recente: il testo cercato (con l'immagine del risultato principale) o la voce
 * aperta dai risultati (artista, brano, album, playlist) con la sua immagine.
 */
@Serializable
data class RecentSearch(
    val kind: RecentKind,
    /** ID YouTube Music della voce; per QUERY il testo cercato. */
    val id: String,
    val title: String,
    val subtitle: String,
    val thumb: String? = null,
    /** Solo per i brani: artista e durata, per rimetterli in coda. */
    val artist: String = "",
    val durationSec: Long = 0L,
    val at: Long = 0L
)

/** Voce suggerita dalle statistiche personali mentre si scrive. */
data class LocalSuggestion(
    val kind: RecentKind,
    val id: String,
    val title: String,
    val subtitle: String,
    val thumb: String?,
    val artist: String,
    val plays: Int
)

object SearchSuggest {
    const val MAX_RECENT = 20

    /** Nuova ricerca in cima; la stessa voce o lo stesso testo non compaiono due volte. */
    fun addRecent(list: List<RecentSearch>, entry: RecentSearch, max: Int = MAX_RECENT): List<RecentSearch> {
        val title = SongMatch.normalize(entry.title)
        val rest = list.filterNot { old ->
            (old.kind == entry.kind && old.id == entry.id) ||
                // il testo "taylor swift" lascia il posto all'artista Taylor Swift aperto dopo
                (old.kind == RecentKind.QUERY && SongMatch.normalize(old.title) == title)
        }
        return (listOf(entry) + rest).take(max)
    }

    /** Ogni parola scritta è l'inizio di una parola del testo ("tay sw" trova "Taylor Swift"). */
    fun matches(query: String, text: String): Boolean {
        val q = SongMatch.normalize(query).split(' ').filter { it.isNotEmpty() }
        if (q.isEmpty()) return false
        val words = SongMatch.normalize(text).split(' ')
        return q.all { part -> words.any { it.startsWith(part) } }
    }

    /**
     * Le voci delle statistiche che corrispondono a quanto scritto, prima le più ascoltate;
     * a parità chi inizia proprio con il testo scritto, poi gli artisti.
     */
    fun local(query: String, candidates: List<LocalSuggestion>, max: Int = 3): List<LocalSuggestion> {
        val q = SongMatch.normalize(query)
        if (q.isEmpty()) return emptyList()
        return candidates
            .filter { matches(query, if (it.kind == RecentKind.SONG) "${it.title} ${it.artist}" else it.title) }
            .sortedWith(
                compareByDescending<LocalSuggestion> { SongMatch.normalize(it.title).startsWith(q) }
                    .thenByDescending { it.plays }
                    .thenBy { if (it.kind == RecentKind.ARTIST) 0 else 1 }
            )
            .distinctBy { it.kind to SongMatch.normalize(it.title + " " + it.artist) }
            .take(max)
    }

    /**
     * Le frasi di YouTube Music, con prima quelle che nominano gli artisti che ascolti di più
     * (nell'ordine della classifica personale); le altre restano nell'ordine di YouTube Music.
     */
    fun personalize(texts: List<String>, topArtists: List<String>): List<String> {
        val names = topArtists.map { SongMatch.normalize(it) }.filter { it.length >= 2 }
        fun rank(t: String): Int {
            val n = " ${SongMatch.normalize(t)} "
            val i = names.indexOfFirst { n.contains(" $it ") }
            return if (i < 0) Int.MAX_VALUE else i
        }
        return texts.withIndex().sortedWith(compareBy({ rank(it.value) }, { it.index })).map { it.value }
    }
}

/** Ricerche recenti salvate sul telefono (SharedPreferences, JSON). */
class RecentSearchStore(context: Context) {
    private val prefs = context.getSharedPreferences("search_history", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(RecentSearch.serializer())

    fun load(): List<RecentSearch> = prefs.getString(KEY, null)
        ?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }
        .orEmpty()

    fun save(list: List<RecentSearch>) {
        prefs.edit().putString(KEY, json.encodeToString(serializer, list)).apply()
    }

    private companion object {
        const val KEY = "recent"
    }
}
