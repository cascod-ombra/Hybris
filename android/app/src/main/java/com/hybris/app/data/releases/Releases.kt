package com.hybris.app.data.releases

import com.hybris.app.data.local.ReleaseDateEntity
import com.hybris.app.model.Track
import java.time.ZoneId

enum class ReleaseKind { ALBUM, SINGLE, FEATURE }

/**
 * Un'uscita di un artista seguito (o della pagina artista aperta).
 * - ALBUM e SINGLE: [id] è il browseId dell'album/singolo/EP su YouTube Music.
 * - FEATURE: [id] è il videoId del brano, [track] il brano, [albumId] il suo album.
 *
 * YouTube Music dà solo l'anno di uscita: per sapere che un'uscita è nuova si guarda anche
 * quando Hybris l'ha vista la prima volta ([firstSeenAt]). Le uscite trovate al primo controllo
 * dopo "Segui" sono [baseline]: c'erano già, quindi contano solo se sono di quest'anno.
 */
data class Release(
    val artistId: String,
    val artistName: String,
    val id: String,
    val kind: ReleaseKind,
    val title: String,
    val subtitle: String,
    val thumbUrl: String?,
    val year: Int?,
    val firstSeenAt: Long,
    val baseline: Boolean,
    /** Posizione nella pagina dell'artista (le uscite più recenti vengono prima). */
    val position: Int,
    val track: Track? = null,
    val albumId: String? = null,
    /** Titoli dei brani di un album, normalizzati: servono a nascondere i singoli già nell'album. */
    val trackTitles: Set<String> = emptySet(),
    /**
     * Giorno di uscita (epoch ms): data di pubblicazione su YouTube del brano (per un album,
     * del suo primo brano). Null finché non è stata letta.
     */
    val releasedAt: Long? = null,
    val upcoming: Upcoming? = null,
    val verified: Boolean = true
) {
    fun dated(date: ReleaseDateEntity?): Release = copy(
        releasedAt = date?.takeIf { it.upcomingExact == null }?.releasedAt,
        upcoming = date?.upcomingExact?.let { Upcoming(date.releasedAt, it) },
        verified = date?.verified == true
    )

    fun at(now: Long, zone: ZoneId): Release =
        if (upcoming != null && !upcoming.active(now, zone)) copy(releasedAt = upcoming.at, upcoming = null)
        else this
}

object Releases {
    /** Pagine album controllate al massimo per artista alla volta. */
    const val MAX_CANDIDATES = 6
    const val NEW_WINDOW_MS = 60L * 24 * 60 * 60 * 1000
    const val HOME_LIMIT = 20
    const val ARTIST_LIMIT = 10

    private val yearRegex = Regex("\\b(19[5-9]\\d|20\\d\\d)\\b")

    /** "Singolo • 2026", "Album • Artista • 2025" → l'ultimo anno plausibile nel testo. */
    fun yearOf(text: String?): Int? = text?.let { t -> yearRegex.findAll(t).lastOrNull()?.value?.toInt() }

    /** Titolo confrontabile: minuscolo, senza "(feat. …)", "[…]" e punteggiatura. */
    fun normalizeTitle(title: String): String = title.lowercase()
        .replace(Regex("\\([^)]*\\)|\\[[^]]*]"), " ")
        .replace(Regex("\\s[-–]\\s.*$"), " ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

    /** "2026-02-12T16:01:19-08:00" o "2026-02-12" → epoch ms; null se non si legge. */
    fun parseDate(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        return runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.LocalDate.parse(text.take(10)).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
    }

    private fun yearStart(year: Int): Long =
        java.time.LocalDate.of(year, 1, 1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()

    /**
     * Quando è uscita, per l'ordine: la data letta da YouTube; se manca, quando Hybris l'ha vista
     * per la prima volta (se è una novità) o l'inizio del suo anno.
     */
    fun releaseKey(r: Release, now: Long, currentYear: Int): Long =
        r.releasedAt ?: if (isNewlySeen(r, now, currentYear)) r.firstSeenAt else r.year?.let(::yearStart) ?: 0L

    private fun byRelease(now: Long, currentYear: Int) =
        compareByDescending<Release> { releaseKey(it, now, currentYear) }
            .thenBy { it.kind.ordinal }
            .thenBy { it.position }

    /** Le vecchie date potevano riferirsi al singolo di lancio: si controllano una volta. */
    fun albumCandidates(all: List<Release>, now: Long, year: Int): List<Release> =
        all.filter { r ->
            r.kind != ReleaseKind.FEATURE && (r.upcoming != null || r.subtitle.contains("in uscita", true) ||
                ((r.year == null || r.year >= year) && (!r.verified || r.releasedAt == null || r.releasedAt > now)))
        }.distinctBy { it.id }.sortedWith(
            compareByDescending<Release> { it.subtitle.contains("in uscita", true) || it.upcoming != null }
                .thenByDescending { it.year ?: year }.thenBy { it.position }
        ).take(MAX_CANDIDATES)

    fun coming(all: List<Release>): List<Release> = all.filter { it.upcoming != null }
        .sortedBy { it.upcoming!!.at }.distinctBy { it.id }.take(HOME_LIMIT)

    /**
     * Toglie quello che non è ancora uscito, anche se un suo brano ha già una data. Senza una data
     * ricontrollata basta la scheda: "in uscita" o un anno futuro non sono un'uscita.
     */
    private fun published(all: List<Release>, currentYear: Int): List<Release> {
        val pending = all.filter { it.upcoming != null }.map { it.id }.toSet()
        return all.filterNot { r ->
            r.id in pending || r.albumId in pending ||
                (r.kind != ReleaseKind.FEATURE && (r.releasedAt == null || !r.verified) &&
                    (r.subtitle.contains("in uscita", true) || (r.year ?: 0) > currentYear))
        }
    }

    /** Uscite che possono finire in Home (prima dell'ordine e del limite). */
    fun homeCandidates(all: List<Release>, now: Long, currentYear: Int): List<Release> =
        dedupe(published(all, currentYear).filter { isNewlySeen(it, now, currentYear) || (it.baseline && it.year == currentYear) })

    /** Uscite che possono finire nella pagina artista (prima dell'ordine e del limite). */
    fun artistCandidates(all: List<Release>, now: Long, currentYear: Int): List<Release> =
        dedupe(published(all, currentYear).filter { isNewlySeen(it, now, currentYear) || (it.year != null && it.year >= currentYear - 1) })

    /**
     * Uscita da non più di 60 giorni (vale anche per un album visto molto prima, quando era in
     * arrivo) o vista dopo il primo controllo da non più di 60 giorni, e non vecchia di anni.
     */
    private fun isNewlySeen(r: Release, now: Long, currentYear: Int) =
        (r.year == null || r.year >= currentYear - 1) &&
            ((r.releasedAt != null && now - r.releasedAt in 0..NEW_WINDOW_MS) ||
                (!r.baseline && now - r.firstSeenAt <= NEW_WINDOW_MS))

    /**
     * "Nuove uscite" in Home: le novità viste di recente e quelle di quest'anno già presenti
     * quando hai iniziato a seguire l'artista, in ordine di uscita (prima la più recente).
     */
    fun forHome(all: List<Release>, now: Long, currentYear: Int): List<Release> =
        homeCandidates(all, now, currentYear).sortedWith(byRelease(now, currentYear)).take(HOME_LIMIT)

    /**
     * "Ultime uscite" nella pagina artista: uscite di quest'anno e dell'anno scorso (o viste
     * di recente), in ordine di uscita. Se non ce ne sono, l'ultima uscita in assoluto, come fa Spotify.
     */
    fun forArtist(all: List<Release>, now: Long, currentYear: Int): List<Release> {
        val list = artistCandidates(all, now, currentYear).sortedWith(byRelease(now, currentYear)).take(ARTIST_LIMIT)
        if (list.isNotEmpty()) return list
        return published(all, currentYear).filter { it.kind != ReleaseKind.FEATURE && it.year != null }
            .sortedWith(compareByDescending<Release> { it.releasedAt ?: yearStart(it.year!!) }.thenBy { it.position })
            .take(1)
    }

    /**
     * Se esce un album si mostra l'album, non i suoi brani: spariscono i singoli e i featuring
     * che fanno parte di un album (o singolo) già in elenco. Ogni uscita compare una volta sola,
     * anche se è di due artisti seguiti.
     */
    fun dedupe(list: List<Release>): List<Release> {
        val releaseIds = list.filter { it.kind != ReleaseKind.FEATURE }.map { it.id }.toSet()
        val albumTracks = list.filter { it.kind == ReleaseKind.ALBUM }.flatMap { it.trackTitles }.toSet()
        return list
            .filterNot { r ->
                when (r.kind) {
                    ReleaseKind.ALBUM -> false
                    ReleaseKind.SINGLE -> normalizeTitle(r.title) in albumTracks
                    ReleaseKind.FEATURE -> r.albumId in releaseIds || normalizeTitle(r.title) in albumTracks
                }
            }
            .distinctBy { if (it.kind == ReleaseKind.FEATURE) "F:" + it.id else "R:" + it.id }
    }

    /**
     * Unisce quello che c'è sulla pagina adesso con quello già salvato: le uscite nuove ricevono
     * la data di oggi (o la marcatura [baseline] al primo controllo), le altre la conservano.
     */
    fun merge(stored: List<Release>, fetched: List<Release>, now: Long, firstCheck: Boolean): List<Release> {
        val old = stored.associateBy { it.kind.name + ":" + it.id }
        return fetched.map { f ->
            val prev = old[f.kind.name + ":" + f.id]
            if (prev != null) {
                f.copy(
                    firstSeenAt = prev.firstSeenAt,
                    baseline = prev.baseline,
                    year = f.year ?: prev.year,
                    trackTitles = f.trackTitles.ifEmpty { prev.trackTitles }
                )
            } else {
                f.copy(firstSeenAt = now, baseline = firstCheck)
            }
        }
    }
}
