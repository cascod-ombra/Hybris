package com.hybris.app.data.playlist

import android.content.Context

/**
 * Ordinamento scelto per ogni playlist, ricordato anche dopo aver chiuso la schermata o l'app.
 * Un valore per playlist ("ARTIST:false"); quello predefinito non si salva.
 */
object PlaylistSortStore {
    private const val FILE = "playlist_sort"

    fun encode(s: PlaylistSortState): String = "${s.key.name}:${s.descending}"

    /** Valori assenti o non riconosciuti (es. criterio tolto in una versione futura): ordinamento predefinito. */
    fun decode(raw: String?): PlaylistSortState {
        val parts = raw?.split(':') ?: return PlaylistSortState()
        val key = PlaylistSortKey.entries.firstOrNull { it.name == parts.getOrNull(0) } ?: return PlaylistSortState()
        return PlaylistSortState(key, parts.getOrNull(1) == "true")
    }

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(context: Context, playlistId: Long): PlaylistSortState =
        decode(prefs(context).getString(playlistId.toString(), null))

    fun save(context: Context, playlistId: Long, s: PlaylistSortState) {
        val e = prefs(context).edit()
        if (s == PlaylistSortState()) e.remove(playlistId.toString()) else e.putString(playlistId.toString(), encode(s))
        e.apply()
    }
}
