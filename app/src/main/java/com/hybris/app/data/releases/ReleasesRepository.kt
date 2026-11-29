package com.hybris.app.data.releases

import com.hybris.app.data.local.FollowDao
import com.hybris.app.data.local.FollowedArtistEntity
import com.hybris.app.data.local.ReleaseDateEntity
import com.hybris.app.data.local.ReleaseEntity
import com.hybris.app.data.ytmusic.AlbumPage
import com.hybris.app.data.ytmusic.ArtistPage
import com.hybris.app.data.ytmusic.YouTubeMusicClient
import com.hybris.app.player.PlaybackDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * Artisti seguiti e loro uscite. Il controllo legge la pagina dell'artista (album, singoli ed EP)
 * e la sua lista "tutti i brani" (dove compaiono anche i featuring), al massimo ogni 6 ore,
 * due artisti alla volta. Nessun account: sono le stesse richieste pubbliche della ricerca.
 */
class ReleasesRepository(
    private val dao: FollowDao,
    private val music: YouTubeMusicClient,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val refreshLock = Mutex()

    val followed: Flow<List<FollowedArtistEntity>> = dao.followedFlow()

    val releases: Flow<List<Release>> = combine(dao.releasesFlow(), dao.releaseDatesFlow()) { list, dates ->
        val at = dates.associate { it.id to it.releasedAt }
        list.map { e -> e.toRelease().let { r -> r.copy(releasedAt = at[r.id]) } }
    }

    suspend fun storedReleases(artistId: String): List<Release> = withDates(dao.releasesOf(artistId).map { it.toRelease() })

    /** Aggiunge il giorno di uscita già salvato. */
    suspend fun withDates(list: List<Release>): List<Release> {
        if (list.isEmpty()) return list
        val at = list.map { it.id }.distinct().chunked(500).flatMap { dao.releaseDates(it) }.associate { it.id to it.releasedAt }
        return list.map { r -> at[r.id]?.let { r.copy(releasedAt = it) } ?: r }
    }

    /**
     * Legge da YouTube il giorno di uscita delle uscite in [items] che non lo hanno ancora
     * (al massimo [max], tre alla volta) e lo salva. Per un album o singolo serve il suo primo
     * brano: si usa [albums] se la pagina è già stata letta, altrimenti la si legge.
     * Restituisce [items] con le date.
     */
    suspend fun ensureDates(
        items: List<Release>,
        max: Int = MAX_DATE_LOOKUPS,
        albums: Map<String, AlbumPage?> = emptyMap()
    ): List<Release> = withContext(Dispatchers.IO) {
        val known = withDates(items)
        val missing = known.filter { it.releasedAt == null }.distinctBy { it.id }.take(max)
        if (missing.isEmpty()) return@withContext known
        val permits = Semaphore(3)
        val found = coroutineScope {
            missing.map { r ->
                async {
                    permits.withPermit {
                        runCatching {
                            val videoId = if (r.kind == ReleaseKind.FEATURE) r.id
                            else (albums[r.id] ?: music.album(r.id)).tracks.firstOrNull()?.id
                            videoId?.let { music.publishDate(it) }?.let { ReleaseDateEntity(r.id, it) }
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()
        }
        if (found.isNotEmpty()) dao.upsertReleaseDates(found)
        val at = found.associate { it.id to it.releasedAt }
        known.map { r -> if (r.releasedAt == null) at[r.id]?.let { r.copy(releasedAt = it) } ?: r else r }
    }

    fun follow(page: ArtistPage) {
        scope.launch {
            dao.follow(FollowedArtistEntity(page.id, page.name, page.imageUrl, followedAt = clock()))
            runCatching { refreshArtist(page.id, page) }
                .onFailure { if (it !is CancellationException) PlaybackDiagnostics.error("Uscite di ${page.name} non lette", it) }
        }
    }

    fun unfollow(id: String) {
        scope.launch { dao.unfollow(id) }
    }

    /**
     * Date mancanti delle uscite che possono andare in Home (per esempio subito dopo
     * l'aggiornamento dalla 1.05, quando le date non c'erano ancora).
     */
    suspend fun fillHomeDates(): Int = refreshLock.withLock {
        val now = clock()
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val all = withDates(dao.followedReleases().map { it.toRelease() })
        val missing = Releases.homeCandidates(all, now, year).filter { it.releasedAt == null }
        if (missing.isEmpty()) return 0
        ensureDates(missing, max = Releases.HOME_LIMIT).count { it.releasedAt != null }
    }

    /** Controlla gli artisti non controllati da più di [maxAgeMs]. Restituisce quanti ne ha aggiornati. */
    suspend fun refreshStale(maxAgeMs: Long = STALE_MS): Int = refreshLock.withLock {
        val now = clock()
        val due = dao.followed().filter { now - it.checkedAt >= maxAgeMs }
        if (due.isEmpty()) return 0
        val permits = Semaphore(2)
        val done = coroutineScope {
            due.map { a ->
                async {
                    permits.withPermit {
                        runCatching { refreshArtist(a.id, null) }
                            .onFailure { if (it is CancellationException) throw it; PlaybackDiagnostics.error("Uscite di ${a.name} non lette", it) }
                            .isSuccess
                    }
                }
            }.awaitAll().count { it }
        }
        PlaybackDiagnostics.log("Uscite controllate: $done artisti su ${due.size}")
        done
    }

    /** Legge le uscite di un artista e le salva, conservando quando ognuna è stata vista la prima volta. */
    private suspend fun refreshArtist(id: String, known: ArtistPage?) = withContext(Dispatchers.IO) {
        val follow = dao.followedById(id) ?: return@withContext
        val now = clock()
        val firstCheck = follow.checkedAt == 0L
        val page = known ?: music.artist(id)
        val stored = dao.releasesOf(id).map { it.toRelease() }
        val storedKeys = stored.map { it.kind.name + ":" + it.id }.toSet()
        val currentYear = Calendar.getInstance().get(Calendar.YEAR)

        val own = fromPage(page, now)
        val ownIds = own.map { it.id }.toSet()
        val credits = page.allSongs?.let { ref ->
            runCatching { music.artistCredits(ref) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        }.orEmpty()
        val features = credits
            .filter { c -> id in c.artistIds && c.artistIds.firstOrNull() != id && c.albumId !in ownIds }
            .mapIndexed { i, c ->
                Release(
                    artistId = id, artistName = page.name, id = c.track.id, kind = ReleaseKind.FEATURE,
                    title = c.track.title, subtitle = c.track.artist, thumbUrl = c.track.lowResThumbUrl,
                    year = null, firstSeenAt = now, baseline = false, position = i, track = c.track,
                    albumId = c.albumId
                )
            }

        // Dettagli solo per quello che serve e non è già salvato:
        // - anno dei featuring (sulla lista non c'è), letto dalla pagina del loro album;
        // - brani degli album recenti, per nascondere i singoli che ne fanno parte.
        val needYear = features.filter { (ReleaseKind.FEATURE.name + ":" + it.id) !in storedKeys && it.albumId != null }
            .take(MAX_DETAIL_LOOKUPS)
        val needTracks = own.filter {
            it.kind == ReleaseKind.ALBUM && (it.year ?: 0) >= currentYear - 1 &&
                stored.none { s -> s.kind == ReleaseKind.ALBUM && s.id == it.id && s.trackTitles.isNotEmpty() }
        }.take(4)
        val albumIds = (needYear.mapNotNull { it.albumId } + needTracks.map { it.id }).distinct()
        val albums = coroutineScope {
            val permits = Semaphore(3)
            albumIds.map { albumId ->
                async {
                    permits.withPermit {
                        albumId to runCatching { music.album(albumId) }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrNull()
                    }
                }
            }.awaitAll().toMap()
        }
        val fetched = own.map { r ->
            val a = albums[r.id]
            if (a != null) r.copy(trackTitles = a.tracks.map { Releases.normalizeTitle(it.title) }.toSet()) else r
        } + features.map { f ->
            val a = f.albumId?.let { albums[it] }
            if (a != null) f.copy(year = Releases.yearOf(a.typeAndYear)) else f
        }
        val merged = Releases.merge(stored, fetched, now, firstCheck)
        dao.replaceReleases(id, merged.map(ReleaseEntity::of), now, page.name, page.imageUrl)
        // Giorno di uscita di quello che può comparire in Home o nella pagina artista.
        val shown = (Releases.homeCandidates(merged, now, currentYear) + Releases.artistCandidates(merged, now, currentYear))
            .distinctBy { it.kind.name + ":" + it.id }
            .sortedByDescending { Releases.releaseKey(it, now, currentYear) }
        ensureDates(shown, albums = albums)
        val fresh = merged.count { !it.baseline && it.firstSeenAt == now }
        if (fresh > 0) PlaybackDiagnostics.log("Uscite nuove di ${page.name}: $fresh")
    }

    companion object {
        const val STALE_MS = 6L * 60 * 60 * 1000
        /** Pagine album lette al massimo per artista e controllo (soprattutto al primo "Segui"). */
        const val MAX_DETAIL_LOOKUPS = 25
        /** Date lette al massimo per artista e controllo; le altre al controllo dopo. */
        const val MAX_DATE_LOOKUPS = 15

        /** Album e singoli/EP della pagina artista, nell'ordine in cui li mostra YouTube Music. */
        fun fromPage(page: ArtistPage, now: Long): List<Release> {
            fun of(items: List<com.hybris.app.data.ytmusic.AlbumItem>, kind: ReleaseKind) = items.mapIndexed { i, a ->
                Release(
                    artistId = page.id, artistName = page.name, id = a.id, kind = kind, title = a.title,
                    subtitle = a.subtitle, thumbUrl = a.thumbUrl, year = Releases.yearOf(a.subtitle),
                    firstSeenAt = now, baseline = false, position = i
                )
            }
            return of(page.albums, ReleaseKind.ALBUM) + of(page.singles, ReleaseKind.SINGLE)
        }
    }
}
