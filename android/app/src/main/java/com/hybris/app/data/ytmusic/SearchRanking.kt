package com.hybris.app.data.ytmusic

import com.hybris.app.model.Track
import java.text.Normalizer

/**
 * YouTube Music a volte "corregge" la ricerca (s.a.l.m.o → salmo) e mette in basso il brano
 * che si cercava proprio. Qui si riportano in cima i brani il cui titolo coincide con quello scritto;
 * tutto il resto resta nell'ordine di YouTube.
 */
object SearchRanking {
    fun rank(query: String, tracks: List<Track>): List<Track> {
        val q = Query.of(query) ?: return tracks
        if (tracks.size < 2) return tracks
        return tracks.withIndex().sortedWith(compareBy({ q.tier(it.value) }, { it.index })).map { it.value }
    }

    /** Il brano ha il titolo cercato (anche scritto come "titolo artista" o "artista titolo"). */
    fun isExact(query: String, t: Track): Boolean = Query.of(query)?.let { it.tier(t) < OTHER } ?: false

    /**
     * Vista "Tutto": YouTube Music mostra solo 3 brani e spesso non quello cercato. Se nella lista
     * completa dei brani [extra] c'è il titolo esatto e qui manca, lo si aggiunge in cima
     * (al massimo 2, e mai uno già mostrato come risultato principale: [exclude]).
     */
    fun withExactFrom(
        query: String,
        songs: List<Track>,
        extra: List<Track>,
        exclude: Set<String> = emptySet(),
        topArtist: String? = null
    ): List<Track> {
        val q = Query.of(query) ?: return songs
        if (songs.any { q.tier(it) < OTHER }) return rank(query, songs)
        val have = songs.map { it.id }.toSet() + exclude
        // Se si è cercato un artista (è il risultato principale), non si pescano brani di altri che si chiamano come lui.
        val artistKey = topArtist?.let { alnum(it) }?.takeIf { it == q.alnum }
        val add = extra
            .filter { it.id !in have && q.tier(it) < OTHER }
            .filter { artistKey == null || artistKey in alnum(it.artist) }
            .distinctBy { it.id }.take(2)
        return rank(query, add + songs)
    }

    private const val OTHER = 2

    private class Query(val loose: String, val alnum: String) {
        fun tier(t: Track): Int = when {
            // scritto proprio così (a parte maiuscole, accenti e punteggiatura finale)
            loose(t.title) == loose -> 0
            // stesse lettere e cifre: "salmo" ↔ "S.A.L.M.O.", o "titolo artista" / "artista titolo"
            alnum(t.title) == alnum -> 1
            alnum("${t.title} ${t.artist}") == alnum || alnum("${t.artist} ${t.title}") == alnum -> 1
            else -> OTHER
        }

        companion object {
            fun of(query: String): Query? {
                val a = alnum(query)
                return if (a.isEmpty()) null else Query(loose(query), a)
            }
        }
    }

    private val MARKS = Regex("\\p{M}+")
    private val SPACES = Regex("\\s+")

    private fun stripAccents(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "")

    /** Minuscolo, senza accenti, spazi compattati, senza punteggiatura in fondo. */
    private fun loose(s: String) =
        stripAccents(s).lowercase().replace(SPACES, " ").trim().trimEnd('.', '!', '?', ',', ';', ':').trim()

    /** Solo lettere e cifre. */
    private fun alnum(s: String) = stripAccents(s).lowercase().filter { it.isLetterOrDigit() }
}
