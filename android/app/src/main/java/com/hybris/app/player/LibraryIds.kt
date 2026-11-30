package com.hybris.app.player

/**
 * Gli id dell'albero della libreria mostrato ad Android Auto.
 *
 * Radice → Playlist / Preferiti / Ascoltati di recente → brani. Un brano porta con sé la lista
 * da cui è stato scelto ("item/<lista>/<id brano>"), così toccarlo in auto mette in coda
 * tutta la lista a partire da lui, come nell'app.
 */
object LibraryIds {
    const val ROOT = "root"
    const val PLAYLISTS = "playlists"
    const val FAVORITES = "favorites"
    const val RECENT = "recent"
    private const val PLAYLIST_PREFIX = "playlist/"
    private const val ITEM_PREFIX = "item/"

    /** Una lista di brani: preferiti, recenti o una playlist. */
    sealed interface TrackList {
        val id: String
        data object Favorites : TrackList { override val id = FAVORITES }
        data object Recent : TrackList { override val id = RECENT }
        data class Playlist(val playlistId: Long) : TrackList { override val id = "$PLAYLIST_PREFIX$playlistId" }
    }

    /** Un brano scelto da una lista. */
    data class Item(val list: TrackList, val trackId: String)

    fun playlist(playlistId: Long): String = TrackList.Playlist(playlistId).id

    fun item(list: TrackList, trackId: String): String = "$ITEM_PREFIX${list.id}/$trackId"

    fun parseList(id: String): TrackList? = when {
        id == FAVORITES -> TrackList.Favorites
        id == RECENT -> TrackList.Recent
        id.startsWith(PLAYLIST_PREFIX) ->
            id.removePrefix(PLAYLIST_PREFIX).toLongOrNull()?.let { TrackList.Playlist(it) }
        else -> null
    }

    fun parseItem(id: String): Item? {
        if (!id.startsWith(ITEM_PREFIX)) return null
        val rest = id.removePrefix(ITEM_PREFIX)
        val slash = rest.lastIndexOf('/')
        if (slash <= 0 || slash == rest.lastIndex) return null
        val list = parseList(rest.substring(0, slash)) ?: return null
        return Item(list, rest.substring(slash + 1))
    }

    /** Pagina [page] di [pageSize] elementi (Media3 numera le pagine da 0). */
    fun <T> page(all: List<T>, page: Int, pageSize: Int): List<T> {
        if (page < 0 || pageSize <= 0) return all
        val from = page.toLong() * pageSize
        if (from >= all.size) return emptyList()
        return all.subList(from.toInt(), minOf(all.size, (from + pageSize).toInt()))
    }
}
