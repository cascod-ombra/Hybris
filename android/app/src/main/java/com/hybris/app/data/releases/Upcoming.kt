package com.hybris.app.data.releases

import com.hybris.app.data.innertube.arr
import com.hybris.app.data.innertube.objects
import com.hybris.app.data.innertube.str
import com.hybris.app.data.local.ReleaseDateEntity
import com.hybris.app.data.ytmusic.AlbumPage
import com.hybris.app.data.ytmusic.YouTubeMusicClient
import com.hybris.app.i18n.tr
import com.hybris.app.model.Track
import kotlinx.serialization.json.JsonObject
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

internal fun Long.localDay(zone: ZoneId): LocalDate = Instant.ofEpochMilli(this).atZone(zone).toLocalDate()

internal fun LocalDate.midnight(zone: ZoneId): Long = atStartOfDay(zone).toInstant().toEpochMilli()

data class Upcoming(val at: Long, val exact: Boolean) {
    fun days(now: Long, zone: ZoneId): Long = ChronoUnit.DAYS.between(now.localDay(zone), at.localDay(zone))

    fun active(now: Long, zone: ZoneId): Boolean = if (exact) at > now else days(now, zone) >= 0

    fun badge(now: Long, zone: ZoneId): String = when (val n = days(now, zone)) {
        0L -> tr("Oggi")
        1L -> tr("Domani")
        else -> tr("Tra {0} giorni", n)
    }

    fun dayLabel(now: Long, zone: ZoneId): String = when (val n = days(now, zone)) {
        0L -> tr("Esce oggi")
        1L -> tr("Esce domani")
        else -> tr("Esce tra {0}", tr("{0} giorni", n))
    }

    /** Durata effettiva per il timer, giorni di calendario per le schede. */
    fun value(now: Long, zone: ZoneId): String? {
        if (!exact) return days(now, zone).takeIf { it > 1 }?.let { tr("{0} giorni", it) }
        val seconds = ((at - now).coerceAtLeast(0) + 999) / 1000
        val time = String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600 % 24, seconds / 60 % 60, seconds % 60)
        return if (seconds < 86400) time else tr("{0} g {1}", seconds / 86400, time)
    }
}

internal fun AlbumPage.exactRelease(now: Long) = countdownEnd?.takeIf { it > now }?.let { Upcoming(it, true) }

internal fun AlbumPage.needsApple(now: Long, zone: ZoneId): Boolean =
    exactRelease(now) == null && greyed.isNotEmpty() &&
        (Releases.yearOf(typeAndYear) ?: Int.MAX_VALUE) >= now.localDay(zone).year

internal fun List<Track>.playable(blocked: Set<String>) =
    if (blocked.isEmpty()) this else filterNot { it.id in blocked }

private val suffix = Regex("""\s+-\s+(Single|EP)\s*$""", RegexOption.IGNORE_CASE)

private fun fold(value: String) = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
    .filter { it.isLetterOrDigit() }

/**
 * Il giorno di uscita nel catalogo Apple: quello da oggi in poi, se c'è; altrimenti un giorno passato,
 * che vuol dire già uscito. Mantiene anche le parole tra parentesi: l'edizione deve coincidere. Per un
 * album non vale il giorno del singolo con lo stesso titolo; un giorno passato non vale se è
 * precedente all'anno scritto sulla pagina (un vecchio disco con lo stesso nome).
 */
internal fun appleDay(json: JsonObject, album: AlbumPage, today: LocalDate): LocalDate? {
    val artists = (album.artists.map { it.name } + album.artist).map(::fold).filter { it.isNotEmpty() }.toSet()
    val title = fold(album.title)
    if (title.isEmpty()) return null
    val short = YouTubeMusicClient.isSingleLabel(album.typeAndYear)
    val found = json.arr("results").objects().mapNotNull { row ->
        val name = row.str("collectionName")
        if (row.str("artistName").let(::fold) !in artists || fold(name.replace(suffix, "")) != title ||
            (!short && suffix.containsMatchIn(name))
        ) return@mapNotNull null
        runCatching { LocalDate.parse(row.str("releaseDate").substringBefore('T')) }.getOrNull()
    }
    found.firstOrNull { it >= today }?.let { return it }
    val year = Releases.yearOf(album.typeAndYear) ?: today.year
    return found.filter { it.year >= year }.maxOrNull()
}

/** Per quanto riusare la pagina di un album che può essere in arrivo. */
internal const val PAGE_CACHE_MS = 10 * 60_000L

/**
 * Fino a quando riusare la pagina già letta. Null = sempre; una che può essere in arrivo vale pochi
 * minuti e mai oltre l'uscita.
 */
internal fun pageExpiry(page: AlbumPage, now: Long, zone: ZoneId): Long? {
    val countdown = page.countdownEnd
    if (countdown == null && !page.needsApple(now, zone)) return null
    if (countdown != null && countdown <= now) return now
    return minOf(now + PAGE_CACHE_MS, countdown ?: Long.MAX_VALUE, now.localDay(zone).plusDays(1).midnight(zone))
}

/** Subito dopo l'orario di uscita YouTube può tenere ancora i brani grigi: per un'ora restano fermi. */
internal const val RELEASE_GRACE_MS = 60 * 60_000L

/** Orario di uscita già passato, con la pagina non ancora aggiornata. */
internal fun Upcoming.justOut(now: Long) = exact && at <= now

/** Quando ricontrollare una pagina aperta: all'uscita; il giorno stesso (senza orario), a mezzanotte. */
internal fun Upcoming.nextCheck(now: Long, zone: ZoneId): Long =
    if (at > now) at else now.localDay(zone).plusDays(1).midnight(zone)

/** Dopo il conto alla rovescia: una ricarica e, se i brani restano grigi, altre tre sempre più distanti. */
internal val RELOAD_WAITS = listOf(4_000L, 15_000L, 45_000L, 120_000L)

/**
 * La data da tenere per l'album [id], dati quella salvata, la pagina appena letta e la risposta di
 * Apple ([failed] = richiesta non riuscita, che è diverso da "nessun risultato"). Null = nessuna data.
 * Una pagina mancante non smentisce niente. All'uscita conta il giorno annunciato, non il primo singolo.
 */
internal fun albumDate(
    id: String, previous: ReleaseDateEntity?, page: AlbumPage?, apple: LocalDate?, failed: Boolean,
    now: Long, zone: ZoneId
): ReleaseDateEntity? {
    if (page == null) return previous
    page.exactRelease(now)?.let { return ReleaseDateEntity(id, it.at, true) }
    val today = now.localDay(zone)
    val coming = previous?.takeIf { it.upcomingExact != null }
    val timed = coming?.takeIf { it.upcomingExact == true }
    // YouTube a volte omette il conto alla rovescia sulla stessa pagina: l'orario già visto resta.
    if (timed != null && timed.releasedAt > now && page.greyed.isNotEmpty()) return timed
    // Orario passato: uscito in quell'istante. Finché i brani sono grigi, per un'ora restano fermi.
    val instant = timed?.releasedAt?.takeIf { it <= now } ?: page.countdownEnd?.takeIf { it <= now }
    if (instant != null) {
        val locked = page.greyed.isNotEmpty() && now - instant < RELEASE_GRACE_MS
        return ReleaseDateEntity(id, instant, if (locked) true else null)
    }
    if (page.greyed.isEmpty()) {
        // Pagina senza brani: risposta monca o formato cambiato, non si tocca niente.
        if (page.tracks.isEmpty()) return previous
        if (coming != null) return ReleaseDateEntity(id, minOf(coming.releasedAt, today.midnight(zone)))
        return previous?.copy(verified = true)
    }
    val ask = page.needsApple(now, zone)
    if (ask) {
        if (apple != null && apple >= today) return ReleaseDateEntity(id, apple.midnight(zone), false)
        // Per Apple il giorno è passato: è uscito, i brani grigi sono un blocco regionale.
        if (apple != null) {
            return previous?.takeIf { it.upcomingExact == null && it.verified && it.releasedAt <= now }
                ?: ReleaseDateEntity(id, apple.midnight(zone))
        }
        if (failed) return previous
    }
    if (coming != null) {
        val day = coming.releasedAt.localDay(zone)
        return when {
            day > today -> null // non più confermata: ritirata
            day == today -> coming // "Esce oggi" finché i brani restano grigi
            else -> ReleaseDateEntity(id, coming.releasedAt)
        }
    }
    if (!ask) return previous
    // Niente dice che sia in arrivo: una data non futura resta. Se la pagina non annuncia un anno
    // futuro non si ricontrolla più; altrimenti può ancora arrivare un conto alla rovescia.
    val past = previous?.takeIf { it.releasedAt <= now } ?: return previous?.takeIf { it.verified }
    val later = (Releases.yearOf(page.typeAndYear) ?: 0) > today.year
    return if (later) past else past.copy(verified = true)
}
