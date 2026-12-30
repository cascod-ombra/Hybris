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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

/**
 * Artisti seguiti e loro uscite. Il controllo legge la pagina dell'artista (album, singoli ed EP)
 * e la sua lista "tutti i brani" (dove compaiono anche i featuring), al massimo ogni 6 ore,
 * due artisti alla volta. Nessun account: sono le stesse richieste pubbliche della ricerca.
 */
class ReleasesRepository(
    private val dao: FollowDao,
    private val music: YouTubeMusicClient,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    appleEngine: io.ktor.client.engine.HttpClientEngine? = null,
    // Rilettura di una pagina album, senza memoria.
    private val reread: suspend (String) -> AlbumPage = { music.album(it) }
) {
    private val refreshLock = Mutex()

    val followed: Flow<List<FollowedArtistEntity>> = dao.followedFlow()

    private val apple = AppleDates(dao, clock, appleEngine)

    /** Album con brani grigi e senza data: per sei ore non si riaprono solo per cercarne una. */
    private val undatable = java.util.concurrent.ConcurrentHashMap<String, Long>()

    val releases: Flow<List<Release>> = combine(dao.releasesFlow(), dao.releaseDatesFlow()) { list, dates ->
        val byId = dates.associateBy { it.id }
        list.map { e -> e.toRelease().let { r -> byId[r.id]?.let { r.dated(it) } ?: r } }
    }

    suspend fun storedReleases(artistId: String): List<Release> = withDates(dao.releasesOf(artistId).map { it.toRelease() })

    /** Aggiunge il giorno di uscita (o quello annunciato) già salvato. */
    suspend fun withDates(list: List<Release>): List<Release> {
        if (list.isEmpty()) return list
        val dates = list.map { it.id }.distinct().chunked(500).flatMap { dao.releaseDates(it) }.associateBy { it.id }
        return list.map { r -> dates[r.id]?.let { r.dated(it) } ?: r }
    }

    /**
     * Stabilisce se l'album letto è in arrivo e salva la data (anche quella vera, quando esce).
     * Apple si interroga solo per le pagine con brani grigi e senza conto alla rovescia.
     */
    suspend fun resolveAlbum(page: AlbumPage, mayReread: () -> Boolean = { true }): Upcoming? {
        val zone = ZoneId.systemDefault()
        val previous = dao.releaseDates(listOf(page.id)).firstOrNull()
        // Con un orario già salvato, passato o no, Apple non serve.
        val timed = previous?.upcomingExact == true
        var read = page
        // YouTube a volte omette il conto alla rovescia: prima di ripiegare su Apple si rilegge una volta.
        if (!timed && page.countdownEnd == null && page.needsApple(clock(), zone) && mayReread()) {
            runCatching { reread(page.id) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()?.takeIf { it.countdownEnd != null }?.let { read = it }
        }
        val ask = !timed && read.countdownEnd == null && read.needsApple(clock(), zone)
        val lookup = if (ask) apple.lookup(read, zone) else null
        val day = lookup?.day?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val date = albumDate(page.id, previous, read, day, lookup?.failed == true, clock(), zone)
        if (date != previous) {
            if (date == null) dao.forgetDate(page.id) else dao.upsertReleaseDates(listOf(date))
        }
        // Un orario appena passato, coi brani ancora grigi, vale ancora come "non uscito".
        val upcoming = date?.upcomingExact?.let { Upcoming(date.releasedAt, it) }
            ?.takeIf { it.exact || it.active(clock(), zone) }
        if (upcoming != null || read.needsApple(clock(), zone)) undatable[page.id] = clock()
        return upcoming
    }

    /**
     * Legge da YouTube il giorno di uscita delle uscite in [items] che non lo hanno ancora
     * (al massimo [max], tre alla volta) e lo salva. Per un album o singolo serve il suo primo
     * brano: si usa [albums] se la pagina è già stata letta, altrimenti la si legge.
     * Di un album in arrivo, o con brani grigi, il primo brano è il singolo: non si salva.
     * Restituisce [items] con le date.
     */
    suspend fun ensureDates(
        items: List<Release>,
        max: Int = MAX_DATE_LOOKUPS,
        albums: Map<String, AlbumPage?> = emptyMap(),
        mayReread: () -> Boolean = { true }
    ): List<Release> = withContext(Dispatchers.IO) {
        val known = withDates(items)
        val now = clock()
        val missing = known.filter {
            it.releasedAt == null && it.upcoming == null && now - (undatable[it.id] ?: 0L) >= STALE_MS
        }.distinctBy { it.id }.take(max)
        if (missing.isEmpty()) return@withContext known
        val permits = Semaphore(3)
        val found = coroutineScope {
            missing.map { r ->
                async {
                    permits.withPermit {
                        runCatching {
                            val videoId = if (r.kind == ReleaseKind.FEATURE) r.id else {
                                val page = albums[r.id] ?: music.album(r.id)
                                val coming = resolveAlbum(page, mayReread) != null
                                if (coming || page.needsApple(clock(), ZoneId.systemDefault())) null
                                else page.tracks.firstOrNull()?.id
                            }
                            videoId?.let { music.publishDate(it) }?.let { ReleaseDateEntity(r.id, it) }
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()
        }
        if (found.isNotEmpty()) dao.upsertReleaseDates(found)
        // Riletto: resolveAlbum può aver scritto una data in arrivo.
        withDates(known)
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
        val year = now.localDay(ZoneId.systemDefault()).year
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
        val currentYear = now.localDay(ZoneId.systemDefault()).year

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

        // Feat scritti solo nel titolo ("(con Kid Yugi e Marracash)"): YouTube Music non li accredita
        // all'artista, quindi non sono nella sua lista. Si cercano per nome e si tengono solo quelli
        // con un album, da cui si legge l'anno: senza anno un vecchio brano riemerso dalla ricerca
        // sembrerebbe una novità.
        val titleFeatures = titleFeatures(page, credits.map { it.track.id }.toSet(), features.size, stored, now)

        // Dettagli solo per quello che serve e non è già salvato:
        // - anno dei featuring (sulla lista non c'è), letto dalla pagina del loro album;
        // - brani degli album recenti, per nascondere i singoli che ne fanno parte.
        val allFeatures = features + titleFeatures.filter { t -> features.none { it.id == t.id } }
        // Anche quelli salvati senza anno (oltre il limite del controllo precedente): si completano a poco a poco.
        val storedWithYear = stored.filter { it.kind == ReleaseKind.FEATURE && it.year != null }.map { it.id }.toSet()
        val needYear = allFeatures.filter { it.id !in storedWithYear && it.albumId != null }
            .take(MAX_DETAIL_LOOKUPS)
        val needTracks = own.filter {
            it.kind == ReleaseKind.ALBUM && (it.year ?: 0) >= currentYear - 1 &&
                stored.none { s -> s.kind == ReleaseKind.ALBUM && s.id == it.id && s.trackTitles.isNotEmpty() }
        }.take(4)
        val albumIds = (needYear.mapNotNull { it.albumId } + needTracks.map { it.id }).distinct()
        val albums = readAlbums(albumIds)
        val fetched = own.map { r ->
            val a = albums[r.id]
            if (a != null) r.copy(trackTitles = a.tracks.map { Releases.normalizeTitle(it.title) }.toSet()) else r
        } + allFeatures.map { f ->
            val a = f.albumId?.let { albums[it] }
            if (a != null) f.copy(year = Releases.yearOf(a.typeAndYear)) else f
        }
        // I feat già salvati e recenti restano anche se la ricerca non li restituisce più: senza,
        // riapparirebbero come novità la volta dopo.
        val fetchedKeys = fetched.map { it.kind.name + ":" + it.id }.toSet()
        val carried = stored.filter {
            it.kind == ReleaseKind.FEATURE && (it.kind.name + ":" + it.id) !in fetchedKeys &&
                (it.year ?: 0) >= currentYear - 1
        }
        val merged = Releases.merge(stored, fetched + carried, now, firstCheck)
        dao.replaceReleases(id, merged.map(ReleaseEntity::of), now, page.name, page.imageUrl)
        // Quello che potrebbe non essere ancora uscito: al massimo sei pagine album, le più nuove.
        // Si fa dopo aver salvato le uscite, così le date in arrivo restano legate a una riga.
        val dated = withDates(merged)
        val candidates = Releases.albumCandidates(dated, now, currentYear)
        val candidateIds = candidates.map { it.id }
        val pages = albums + readAlbums(candidateIds.filter { albums[it] == null })
        // Le riletture per il conto alla rovescia contano nello stesso limite delle pagine dei candidati.
        val spare = AtomicInteger(Releases.MAX_CANDIDATES - candidateIds.count { albums[it] == null })
        val mayReread = { spare.getAndDecrement() > 0 }
        candidateIds.forEach { albumId -> pages[albumId]?.let { resolveAlbum(it, mayReread) } }
        // Giorno di uscita di quello che può comparire in Home o nella pagina artista. Prima i
        // candidati, anche i singoli nascosti nel loro album: con una data non si riaprono più.
        val current = withDates(merged)
        val shown = (Releases.homeCandidates(current, now, currentYear) + Releases.artistCandidates(current, now, currentYear))
            .distinctBy { it.kind.name + ":" + it.id }
            .sortedByDescending { Releases.releaseKey(it, now, currentYear) }
        ensureDates(candidates.filter { pages[it.id] != null } + shown, albums = pages, mayReread = mayReread)
        val fresh = merged.count { !it.baseline && it.firstSeenAt == now }
        if (fresh > 0) PlaybackDiagnostics.log("Uscite nuove di ${page.name}: $fresh")
    }

    /** Pagine album lette tre alla volta; quelle non riuscite restano null. */
    private suspend fun readAlbums(ids: List<String>): Map<String, AlbumPage?> = coroutineScope {
        val permits = Semaphore(3)
        ids.map { id ->
            async {
                permits.withPermit {
                    id to runCatching { music.album(id) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                }
            }
        }.awaitAll().toMap()
    }

    /** Brani in cui [page] è citato solo nel titolo; [startAt] è la posizione da cui numerarli. */
    private suspend fun titleFeatures(
        page: ArtistPage, creditedIds: Set<String>, startAt: Int, stored: List<Release>, now: Long
    ): List<Release> {
        // Il risultato della ricerca cambia da una richiesta all'altra (la stessa query a volte
        // include un brano e a volte no): due formulazioni e si uniscono, per perderne meno.
        val found = coroutineScope {
            listOf("feat. ${page.name}", "${page.name} feat").map { q ->
                async {
                    runCatching {
                        music.searchFiltered(q, com.hybris.app.data.ytmusic.SearchFilter.SONGS)
                            .filterIsInstance<com.hybris.app.model.Track>()
                    }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
                }
            }.awaitAll().flatten()
        }.distinctBy { it.id }
        val picked = pickTitleFeatures(page.name, found, creditedIds)
        val storedById = stored.filter { it.kind == ReleaseKind.FEATURE }.associateBy { it.id }
        return coroutineScope {
            val permits = Semaphore(3)
            picked.take(MAX_DETAIL_LOOKUPS).mapIndexed { i, t ->
                async {
                    permits.withPermit {
                        // Già salvato: si conserva l'album noto. Nuovo: l'album si legge dal brano.
                        val albumId = storedById[t.id]?.albumId
                            ?: runCatching { music.songLinks(t.id).album?.id }
                                .onFailure { if (it is CancellationException) throw it }.getOrNull()
                        albumId?.let {
                            Release(
                                artistId = page.id, artistName = page.name, id = t.id, kind = ReleaseKind.FEATURE,
                                title = t.title, subtitle = t.artist, thumbUrl = t.lowResThumbUrl,
                                year = null, firstSeenAt = now, baseline = false, position = startAt + i, track = t,
                                albumId = it
                            )
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    companion object {
        /**
         * Tra i risultati di ricerca, i brani il cui titolo cita [name] come feat ("(con X)",
         * "(feat. X)") e che l'artista non ha già in lista né come autore.
         */
        fun pickTitleFeatures(name: String, found: List<com.hybris.app.model.Track>, creditedIds: Set<String>): List<com.hybris.app.model.Track> {
            val wanted = com.hybris.app.ui.components.ArtistNames.normalize(name)
            if (wanted.isEmpty()) return emptyList()
            return found.filter { t ->
                t.id !in creditedIds &&
                    com.hybris.app.data.ytmusic.SongLinks.featuredNames(t.title)
                        .any { com.hybris.app.ui.components.ArtistNames.normalize(it) == wanted } &&
                    com.hybris.app.ui.components.ArtistNames.parts(t.artist)
                        .none { com.hybris.app.ui.components.ArtistNames.normalize(it.name) == wanted }
            }.distinctBy { it.id }
        }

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
