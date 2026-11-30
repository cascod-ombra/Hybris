package com.hybris.app.data.stats

import com.hybris.app.data.local.PlayEventEntity
import com.hybris.app.data.local.StatsDao
import com.hybris.app.data.local.TopArtistRow
import com.hybris.app.data.local.TopTrackRow
import com.hybris.app.data.local.TrackHistoryRow
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import com.hybris.app.i18n.tr
import com.hybris.app.i18n.I18n

enum class StatsPeriod(private val labelIt: String) {
    WEEK("Settimana"), MONTH("Mese"), YEAR("Anno"), ALL("Sempre");

    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val label: String get() = tr(labelIt)
}

/** Intervallo [from, to) in millisecondi, con un'etichetta leggibile. */
data class StatsRange(
    val period: StatsPeriod,
    val offset: Int,
    val from: Long,
    val to: Long,
    val startDate: LocalDate,
    val endDateExclusive: LocalDate,
    val label: String
)

/** Etichetta che resta vera nel tempo (playlist salvate, testo condiviso): date, non "questa settimana". */
fun StatsRange.fixedLabel(): String = when (period) {
    StatsPeriod.WEEK -> {
        val last = endDateExclusive.minusDays(1)
        val f = java.time.format.DateTimeFormatter.ofPattern("d MMM", I18n.locale)
        "${startDate.format(f)} – ${last.format(f)} ${last.year}"
    }
    else -> label
}

data class HourBucket(val hour: Int, val minutes: Int)
data class DayBucket(val date: LocalDate, val minutes: Int)

data class StatsSummary(
    val range: StatsRange,
    val minutes: Int,
    val plays: Int,
    val distinctTracks: Int,
    val distinctArtists: Int,
    val newArtists: Int,
    val topTracks: List<TopTrackRow>,
    val topArtists: List<TopArtistRow>,
    val byHour: List<HourBucket>,
    val byDay: List<DayBucket>,
    val bestStreakDays: Int,
    /** Minuti del periodo precedente equivalente (null per "Sempre"). */
    val previousMinutes: Int?
) {
    val isEmpty: Boolean get() = plays == 0
    val peakHour: Int? get() = byHour.filter { it.minutes > 0 }.maxByOrNull { it.minutes }?.hour
    val busiestDay: DayBucket? get() = byDay.filter { it.minutes > 0 }.maxByOrNull { it.minutes }
}

/** Storico di un brano per lo shuffle intelligente. */
data class TrackAffinity(val plays: Int, val completes: Int, val skips: Int, val lastAt: Long)

class StatsRepository(private val dao: StatsDao) {

    private val zone: ZoneId get() = ZoneId.systemDefault()

    suspend fun record(event: PlayEventEntity) = dao.insert(event)

    suspend fun clear() = dao.clear()

    suspend fun markPodcast(trackId: String) = dao.markPodcast(trackId)

    /**
     * Periodo di calendario: settimana da lunedì, mese, anno solare. [offset] = 0 è quello
     * in corso, -1 il precedente e così via.
     */
    fun range(period: StatsPeriod, offset: Int = 0, today: LocalDate = LocalDate.now(zone)): StatsRange {
        val (start, end) = when (period) {
            StatsPeriod.WEEK -> {
                val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(offset.toLong())
                monday to monday.plusWeeks(1)
            }
            StatsPeriod.MONTH -> {
                val first = today.withDayOfMonth(1).plusMonths(offset.toLong())
                first to first.plusMonths(1)
            }
            StatsPeriod.YEAR -> {
                val first = today.withDayOfYear(1).plusYears(offset.toLong())
                first to first.plusYears(1)
            }
            StatsPeriod.ALL -> LocalDate.of(2000, 1, 1) to today.plusDays(1)
        }
        val label = when (period) {
            StatsPeriod.WEEK -> when (offset) {
                0 -> tr("Questa settimana")
                -1 -> tr("Settimana scorsa")
                else -> "${start.format(DAY_MONTH)} – ${end.minusDays(1).format(DAY_MONTH)}"
            }
            StatsPeriod.MONTH -> start.format(MONTH_YEAR).replaceFirstChar { it.titlecase(ITALIAN) }
            StatsPeriod.YEAR -> start.year.toString()
            StatsPeriod.ALL -> tr("Da sempre")
        }
        return StatsRange(
            period, offset,
            from = start.atStartOfDay(zone).toInstant().toEpochMilli(),
            to = end.atStartOfDay(zone).toInstant().toEpochMilli(),
            startDate = start, endDateExclusive = end, label = label
        )
    }

    suspend fun summary(range: StatsRange, topLimit: Int = 10): StatsSummary {
        val totals = dao.totals(range.from, range.to)
        val hours = dao.byHour(range.from, range.to).associate { (it.bucket.toIntOrNull() ?: 0) to it.listenedMs }
        val days = dao.byDay(range.from, range.to).mapNotNull { row ->
            runCatching { LocalDate.parse(row.bucket) }.getOrNull()?.let { it to row.listenedMs }
        }.toMap()
        val previous = if (range.period == StatsPeriod.ALL) null else {
            val prev = range(range.period, range.offset - 1)
            (dao.totals(prev.from, prev.to).listenedMs / 60_000L).toInt()
        }
        return StatsSummary(
            range = range,
            minutes = (totals.listenedMs / 60_000L).toInt(),
            plays = totals.plays,
            distinctTracks = totals.tracks,
            distinctArtists = totals.artists,
            // "Nuovi" ha senso solo se prima di questo periodo c'era già uno storico:
            // su "Sempre" o nel primo periodo con ascolti sarebbero nuovi tutti.
            newArtists = if (range.period == StatsPeriod.ALL || dao.totals(0L, range.from).plays == 0) 0
                else dao.newArtists(range.from, range.to),
            topTracks = dao.topTracks(range.from, range.to, topLimit),
            topArtists = dao.topArtists(range.from, range.to, topLimit),
            byHour = (0..23).map { HourBucket(it, ((hours[it] ?: 0L) / 60_000L).toInt()) },
            byDay = dayBuckets(range, days),
            bestStreakDays = bestStreak(days.filterValues { it >= 60_000L }.keys),
            previousMinutes = previous
        )
    }

    /** Giorni del periodo (per "Sempre" solo quelli con ascolti, per non generare 9000 barre). */
    private fun dayBuckets(range: StatsRange, days: Map<LocalDate, Long>): List<DayBucket> {
        if (range.period == StatsPeriod.ALL || range.period == StatsPeriod.YEAR) {
            return days.entries.sortedBy { it.key }.map { DayBucket(it.key, (it.value / 60_000L).toInt()) }
        }
        val out = ArrayList<DayBucket>()
        var d = range.startDate
        while (d.isBefore(range.endDateExclusive)) {
            out += DayBucket(d, ((days[d] ?: 0L) / 60_000L).toInt())
            d = d.plusDays(1)
        }
        return out
    }

    suspend fun affinity(trackIds: List<String>): Map<String, TrackAffinity> =
        trackIds.distinct().chunked(500).flatMap { dao.history(it) }
            .associate { it.trackId to it.toAffinity() }

    suspend fun playedSince(since: Long): Set<String> = dao.playedSince(since).toSet()

    /** Artisti e brani più ascoltati di sempre: i suggerimenti personali della ricerca. */
    suspend fun searchCandidates(): Pair<List<TopArtistRow>, List<TopTrackRow>> =
        dao.topArtists(0L, Long.MAX_VALUE, 100) to dao.topTracks(0L, Long.MAX_VALUE, 200)

    suspend fun firstEventAt(): Long? = dao.firstEventAt()

    private fun TrackHistoryRow.toAffinity() = TrackAffinity(plays, completes, skips, lastAt)

    companion object {
        // Lingua dell'app (I18n): si leggono ogni volta, la lingua può cambiare con l'app aperta.
        private val ITALIAN: Locale get() = I18n.locale
        private val DAY_MONTH: DateTimeFormatter get() = DateTimeFormatter.ofPattern("d MMM", ITALIAN)
        private val MONTH_YEAR: DateTimeFormatter get() = DateTimeFormatter.ofPattern("MMMM yyyy", ITALIAN)

        /** Serie più lunga di giorni consecutivi con almeno un minuto di ascolto. */
        fun bestStreak(days: Set<LocalDate>): Int {
            var best = 0
            for (d in days) {
                if (d.minusDays(1) in days) continue // non è l'inizio di una serie
                var len = 1
                while (d.plusDays(len.toLong()) in days) len++
                if (len > best) best = len
            }
            return best
        }

        /**
         * Artista principale quando YouTube Music non l'ha indicato: "A, B" / "A feat. B" → "A".
         * Non si divide su " e " o " & ": romperebbe nomi come "Ricchi e Poveri".
         */
        fun primaryArtist(artist: String): String {
            val cleaned = artist.trim()
            val cut = listOf(", ", " feat. ", " ft. ", " featuring ", " (feat")
                .mapNotNull { sep -> cleaned.indexOf(sep, ignoreCase = true).takeIf { it > 0 } }
                .minOrNull()
            return (if (cut != null) cleaned.substring(0, cut) else cleaned).trim().ifEmpty { "Artista sconosciuto" }
        }

        /** Etichetta "personalità" in base all'ora preferita, come le card del Wrapped. */
        fun listenerType(peakHour: Int?): Pair<String, String> = when (peakHour) {
            null -> tr("Ascoltatore misterioso") to tr("Ancora pochi dati per capirlo.")
            in 5..10 -> tr("Mattiniero") to tr("La tua musica parte con il caffè.")
            in 11..14 -> tr("Pausa pranzo") to tr("Il tuo picco è a metà giornata.")
            in 15..18 -> tr("Pomeridiano") to tr("Il pomeriggio è il tuo momento.")
            in 19..22 -> tr("Serale") to tr("La sera alzi il volume.")
            else -> tr("Nottambulo") to tr("Ascolti quando gli altri dormono.")
        }
    }
}
