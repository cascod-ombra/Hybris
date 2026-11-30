package com.hybris.app.data.playlist

import com.hybris.app.model.Track
import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import com.hybris.app.i18n.tr

/** Criteri di ordinamento di una playlist. [descendingFirst]: verso al primo tocco. */
enum class PlaylistSortKey(private val labelIt: String, val descendingFirst: Boolean = false, val needsMeta: Boolean = false) {
    ADDED("Data di aggiunta"),
    TITLE("Titolo"),
    ARTIST("Artista"),
    ALBUM("Album", needsMeta = true),
    RELEASE("Data di uscita", descendingFirst = true, needsMeta = true),
    TAG("Tag");

    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val label: String get() = tr(labelIt)
}

data class PlaylistSortState(val key: PlaylistSortKey = PlaylistSortKey.ADDED, val descending: Boolean = false) {
    /** Tocco su un criterio: se è già scelto si inverte il verso, altrimenti si parte dal suo verso. */
    fun tap(k: PlaylistSortKey) = if (k == key) copy(descending = !descending) else PlaylistSortState(k, k.descendingFirst)
}

/** Album e anno di un brano, quando sono già stati letti. */
data class TrackExtra(val album: String?, val year: Int?)

/**
 * Ordina e filtra i brani di una playlist. Regole pure, provate nei test.
 * - [tracks] arriva nell'ordine di aggiunta.
 * - I brani senza il dato richiesto (album, anno, tag) vanno sempre in fondo, in qualunque verso.
 * - A parità si tiene l'ordine di aggiunta, così i gruppi (artista, album) restano compatti e stabili.
 */
object PlaylistSort {
    private val collator: Collator = Collator.getInstance(Locale.ITALIAN).apply { strength = Collator.PRIMARY }

    fun artistOf(t: Track): String = (t.mainArtist ?: t.artist).trim()

    fun sort(
        tracks: List<Track>,
        state: PlaylistSortState,
        extras: Map<String, TrackExtra>,
        tags: Map<String, Set<String>>
    ): List<Track> {
        val indexed = tracks.withIndex().toList()
        val dir = if (state.descending) -1 else 1
        fun text(a: String?, b: String?): Int = collator.compare(a.orEmpty(), b.orEmpty())
        // Prima chi ha il dato, poi chi non ce l'ha; il verso vale solo tra chi ce l'ha.
        fun <T> missingLast(a: T?, b: T?, cmp: (T, T) -> Int): Int = when {
            a == null && b == null -> 0
            a == null -> 1
            b == null -> -1
            else -> dir * cmp(a, b)
        }
        fun album(t: Track) = extras[t.id]?.album?.takeIf { it.isNotBlank() }
        fun year(t: Track) = extras[t.id]?.year
        fun firstTag(t: Track) = tags[t.id]?.minWithOrNull { a, b -> collator.compare(a, b) }

        fun by(f: (Track, Track) -> Int) = Comparator<IndexedValue<Track>> { a, b -> f(a.value, b.value) }
        val byAlbum = by { a, b -> missingLast(album(a), album(b)) { x, y -> text(x, y) } }
        val cmp: Comparator<IndexedValue<Track>> = when (state.key) {
            PlaylistSortKey.ADDED -> Comparator { a, b -> dir * a.index.compareTo(b.index) }
            PlaylistSortKey.TITLE -> by { a, b -> dir * text(a.title, b.title) }
            PlaylistSortKey.ARTIST -> by { a, b -> dir * text(artistOf(a), artistOf(b)) }.then(byAlbum)
            PlaylistSortKey.ALBUM -> byAlbum.then(by { a, b -> dir * text(artistOf(a), artistOf(b)) })
            PlaylistSortKey.RELEASE -> by { a, b -> missingLast(year(a), year(b)) { x, y -> x.compareTo(y) } }
                .then(by { a, b -> text(album(a), album(b)) })
            PlaylistSortKey.TAG -> by { a, b -> missingLast(firstTag(a), firstTag(b)) { x, y -> collator.compare(x, y) } }
        }
        return indexed.sortedWith(cmp.then(Comparator { a, b -> a.index.compareTo(b.index) })).map { it.value }
    }

    /** Etichetta del gruppo di un brano: compare accanto alla barra di scorrimento rapido. */
    fun groupLabel(t: Track, key: PlaylistSortKey, extras: Map<String, TrackExtra>, tags: Map<String, Set<String>>): String? = when (key) {
        PlaylistSortKey.ADDED -> null
        PlaylistSortKey.TITLE -> initial(t.title)
        PlaylistSortKey.ARTIST -> initial(artistOf(t))
        PlaylistSortKey.ALBUM -> extras[t.id]?.album?.takeIf { it.isNotBlank() } ?: tr("Senza album")
        PlaylistSortKey.RELEASE -> extras[t.id]?.year?.toString() ?: tr("Senza data")
        PlaylistSortKey.TAG -> tags[t.id]?.minWithOrNull { a, b -> collator.compare(a, b) }?.let { "#$it" } ?: tr("Senza tag")
    }

    private fun initial(s: String): String {
        val c = fold(s).firstOrNull { it.isLetterOrDigit() } ?: return "#"
        return if (c.isDigit()) "#" else c.uppercaseChar().toString()
    }

    /** Minuscole senza accenti: "Guè" trova "gue". */
    fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase(Locale.ROOT)

    /** Filtro della ricerca nella playlist: ogni parola deve comparire in titolo, artista o album. */
    fun filter(tracks: List<Track>, query: String, extras: Map<String, TrackExtra>): List<Track> {
        val words = fold(query).split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return tracks
        return tracks.filter { t ->
            val hay = fold("${t.title} ${t.artist} ${extras[t.id]?.album.orEmpty()}")
            words.all { it in hay }
        }
    }
}
