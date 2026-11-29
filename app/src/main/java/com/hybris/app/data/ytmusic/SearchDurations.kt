package com.hybris.app.data.ytmusic

import com.hybris.app.model.Track

/**
 * Nella ricerca "Tutto" YouTube Music mette le riproduzioni ("609K riproduzioni") al posto
 * della durata, che quindi arriva a 0. La ricerca filtrata "Brani" la riporta sempre:
 * si copia da lì, per videoId.
 */
object SearchDurations {
    fun fill(all: SearchAll, songs: List<Track>): SearchAll {
        val known = songs.filter { it.durationSec > 0 }.associate { it.id to it.durationSec }
        if (known.isEmpty()) return all
        fun Track.filled() = if (durationSec > 0) this else known[id]?.let { copy(durationSec = it) } ?: this
        val top = (all.top as? TopResult.Song)?.let { TopResult.Song(it.track.filled()) } ?: all.top
        return all.copy(top = top, songs = all.songs.map { it.filled() })
    }
}
