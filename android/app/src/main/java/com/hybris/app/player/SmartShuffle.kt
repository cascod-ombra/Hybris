package com.hybris.app.player

import com.hybris.app.data.stats.TrackAffinity
import kotlin.math.ln
import kotlin.random.Random

/**
 * Shuffle intelligente, come quello di Spotify:
 *  1. ordine casuale "pesato": i brani che ascolti fino in fondo escono prima, quelli che
 *     salti spesso o che hai appena sentito scivolano in fondo;
 *  2. mai lo stesso artista due volte di fila, se si può evitare;
 *  3. un brano consigliato (dalla radio di YouTube Music) ogni [RECOMMEND_EVERY] dei tuoi.
 * Logica pura, senza Android: si verifica con test JVM.
 */
object SmartShuffle {

    const val RECOMMEND_EVERY = 3
    private const val RECENT_WINDOW_MS = 3L * 60L * 60L * 1000L

    data class Candidate(val id: String, val artist: String)

    /** Peso di un brano: 1 = neutro, >1 tende a uscire prima, <1 dopo. */
    fun weight(a: TrackAffinity?, now: Long): Double {
        if (a == null) return 1.0
        var w = 1.0 + 0.15 * a.completes.coerceAtMost(6)
        if (a.skips >= 2 && a.skips > a.completes) w *= 0.35
        else if (a.skips > a.completes) w *= 0.7
        if (now - a.lastAt in 0 until RECENT_WINDOW_MS) w *= 0.35
        return w.coerceIn(0.05, 3.0)
    }

    /**
     * Permutazione casuale pesata (Efraimidis–Spirakis): chiave = U^(1/peso), ordine decrescente.
     * Equivale a estrarre i brani uno alla volta con probabilità proporzionale al peso.
     */
    fun <T : Any> order(
        items: List<T>,
        candidate: (T) -> Candidate,
        affinity: Map<String, TrackAffinity>,
        now: Long,
        random: Random = Random.Default
    ): List<T> {
        val keyed = items.map { item ->
            val w = weight(affinity[candidate(item).id], now)
            val u = random.nextDouble().coerceIn(1e-12, 1.0)
            item to ln(u) / w // log(U^(1/w)), stessa monotonia e niente underflow
        }
        val sorted = keyed.sortedByDescending { it.second }.map { it.first }
        return spreadArtists(sorted) { candidate(it).artist }
    }

    /** Sposta in avanti un brano se ha lo stesso artista del precedente (cerca nei 6 successivi). */
    fun <T> spreadArtists(items: List<T>, artistOf: (T) -> String): List<T> {
        val list = items.toMutableList()
        for (i in 1 until list.size) {
            val prev = norm(artistOf(list[i - 1]))
            if (norm(artistOf(list[i])) != prev) continue
            val swapWith = (i + 1 until minOf(list.size, i + 7)).firstOrNull { norm(artistOf(list[it])) != prev }
                ?: continue
            val tmp = list[i]; list[i] = list[swapWith]; list[swapWith] = tmp
        }
        return list
    }

    /**
     * Un consigliato dopo ogni [every] brani propri. Con code corte i consigli avanzati
     * vanno in fondo, così anche una playlist di due brani riceve suggerimenti.
     */
    fun <T> interleave(own: List<T>, recommended: List<T>, every: Int = RECOMMEND_EVERY): List<T> {
        val out = ArrayList<T>(own.size + recommended.size)
        var r = 0
        own.forEachIndexed { index, item ->
            out += item
            if ((index + 1) % every == 0 && r < recommended.size) out += recommended[r++]
        }
        while (r < recommended.size) out += recommended[r++]
        return out
    }

    /** Quanti consigli aggiungere: circa uno ogni tre brani, tra 3 e 25. */
    fun recommendationCount(ownCount: Int, every: Int = RECOMMEND_EVERY): Int =
        (ownCount / every).coerceIn(3, 25)

    /** Brani da usare come semi per la radio: i più "amati" tra quelli in coda. */
    fun seeds(ids: List<String>, affinity: Map<String, TrackAffinity>, currentId: String?, max: Int = 3): List<String> {
        val ranked = ids.distinct()
            .sortedByDescending { id -> affinity[id]?.let { it.completes * 2 + it.plays - it.skips * 3 } ?: 0 }
        return (listOfNotNull(currentId) + ranked).distinct().take(max)
    }

    private fun norm(s: String) = s.trim().lowercase()
}
