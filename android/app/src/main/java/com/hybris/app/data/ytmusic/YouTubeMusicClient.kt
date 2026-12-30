package com.hybris.app.data.ytmusic

import com.hybris.app.data.innertube.InnerTubeClient
import com.hybris.app.data.innertube.arr
import com.hybris.app.data.innertube.int
import com.hybris.app.data.innertube.obj
import com.hybris.app.data.innertube.objAt
import com.hybris.app.data.innertube.objects
import com.hybris.app.data.innertube.path
import com.hybris.app.data.innertube.runsText
import com.hybris.app.data.innertube.str
import com.hybris.app.data.innertube.strOrNull
import com.hybris.app.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import java.io.IOException
import com.hybris.app.i18n.tr

// ------------------------------------------------------------------ Modelli

data class ArtistItem(val id: String, val name: String, val subtitle: String, val thumbUrl: String?)

/** Dove porta un brano: i suoi artisti e il suo album (null per i video senza album). */
data class SongLinks(val artists: List<ArtistItem>, val album: AlbumItem?) {
    companion object {
        private val featGroup = Regex("""[(\[]\s*(?:con|feat\.?|ft\.?|featuring)\s+([^)\]]+)[)\]]""", RegexOption.IGNORE_CASE)

        /** Nomi nei feat del titolo: "KOPI LUWAK (con Kid Yugi e Marracash)" → Kid Yugi, Marracash. Al più 4. */
        fun featuredNames(title: String): List<String> =
            featGroup.findAll(title)
                .flatMap { m -> com.hybris.app.ui.components.ArtistNames.parts(m.groupValues[1]).map { it.name.trim() } }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .take(4).toList()

        /**
         * Artisti di un videoclip corretti con quelli del brano corrispondente: prima quelli del
         * brano (canali giusti), poi quelli del video con un nome che il brano non ha.
         */
        fun preferSong(video: List<ArtistItem>, song: List<ArtistItem>): List<ArtistItem> {
            fun n(a: ArtistItem) = a.name.lowercase().filter { it.isLetterOrDigit() }
            val names = song.map(::n).toSet()
            return (song + video.filter { n(it) !in names }).distinctBy { it.id }
        }
    }
}

data class AlbumItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbUrl: String?,
    val isSingle: Boolean
)

data class PlaylistItem(val id: String, val title: String, val subtitle: String, val thumbUrl: String?)

/**
 * Programma podcast di YouTube Music. [id] è l'id della sua playlist di puntate (la pagina
 * "MPSP<id>" del sito si legge come playlist "VL<id>").
 */
@kotlinx.serialization.Serializable
data class PodcastItem(val id: String, val title: String, val author: String, val thumbUrl: String?)

/** Ricerca in modalità Podcast: programmi e puntate, niente musica. */
data class PodcastResults(val shows: List<PodcastItem>, val episodes: List<Track>)

/** Brano con gli artisti accreditati (ID, nell'ordine di YouTube Music) e il suo album. */
data class CreditedSong(
    val track: Track,
    val artistIds: List<String>,
    val albumId: String?,
    val albumTitle: String?
)

/** Riferimento a una pagina "browse" (es. discografia completa o tutti i brani). */
data class BrowseRef(val browseId: String, val params: String?)

/** Suggerimenti della barra di ricerca: frasi e voci con immagine (Track, ArtistItem, AlbumItem, PlaylistItem). */
data class SearchSuggestions(val texts: List<String>, val items: List<Any>)

sealed interface TopResult {
    data class Artist(val item: ArtistItem) : TopResult
    data class Album(val item: AlbumItem) : TopResult
    data class Playlist(val item: PlaylistItem) : TopResult
    data class Song(val track: Track) : TopResult
}

/** Dati in più di un brano, letti una volta sola e conservati (tabella track_meta). */
data class TrackMeta(val album: String?, val year: Int?, val durationSec: Long)

data class SearchAll(
    val top: TopResult?,
    val songs: List<Track>,
    val artists: List<ArtistItem>,
    val albums: List<AlbumItem>,
    val playlists: List<PlaylistItem>
) {
    val isEmpty: Boolean get() = top == null && songs.isEmpty() && artists.isEmpty() && albums.isEmpty() && playlists.isEmpty()
}

enum class SearchFilter(private val labelIt: String) {
    ALL("Tutto"), SONGS("Brani"), ARTISTS("Artisti"), ALBUMS("Album"), PLAYLISTS("Playlist");

    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val label: String get() = tr(labelIt)
}

data class ArtistPage(
    val id: String,
    val name: String,
    val monthlyListeners: String?,
    val imageUrl: String?,
    val description: String?,
    val topSongs: List<Track>,
    val allSongs: BrowseRef?,
    val albums: List<AlbumItem>,
    val albumsMore: BrowseRef?,
    val singles: List<AlbumItem>,
    val singlesMore: BrowseRef?,
    val playlists: List<PlaylistItem>,
    val related: List<ArtistItem>
)

data class AlbumPage(
    val id: String,
    val title: String,
    val typeAndYear: String,
    val artist: String,
    val artistId: String?,
    val info: String,
    val thumbUrl: String?,
    val tracks: List<Track>,
    /** Artisti dell'album con il loro canale, nell'ordine della riga sotto il titolo. */
    val artists: List<ArtistItem> = emptyList(),
    val countdownEnd: Long? = null,
    val greyed: Set<String> = emptySet()
)

data class PlaylistPage(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbUrl: String?,
    val tracks: List<Track>,
    /** Voci della playlist che non sono diventate brani (video non disponibili, doppioni). */
    val skipped: List<com.hybris.app.model.SkippedImport> = emptyList()
)

/**
 * Client minimo dell'API interna di YouTube Music (InnerTube, client WEB_REMIX):
 * la stessa che usa music.youtube.com per ricerca, pagine artista, album e playlist.
 * Nessun account: solo richieste pubbliche. I brani restituiti sono normali videoId
 * di YouTube, quindi passano dalla stessa catena di riproduzione e cache.
 */
class YouTubeMusicClient(private val innerTube: InnerTubeClient) {

    // ------------------------------------------------------------ API pubblica

    suspend fun searchAll(query: String): SearchAll = withContext(Dispatchers.IO) {
        val json = post("search") { put("query", query) }
        val sections = searchSections(json)
        var top: TopResult? = null
        sections.forEach { sec ->
            sec.obj("musicCardShelfRenderer")?.let { card -> if (top == null) top = parseTopCard(card) }
        }
        val items = collectListItems(sections)
        val songs = ArrayList<Track>()
        val videos = ArrayList<Track>()
        val artists = ArrayList<ArtistItem>()
        val albums = ArrayList<AlbumItem>()
        val playlists = ArrayList<PlaylistItem>()
        items.forEach { r ->
            when (val parsed = parseListItem(r)) {
                // Le puntate dei podcast hanno la loro ricerca: qui solo musica.
                is Parsed.Song -> if (parsed.isEpisode) Unit else if (parsed.isVideo) videos += parsed.track else songs += parsed.track
                is Parsed.Artist -> artists += parsed.item
                is Parsed.Album -> albums += parsed.item
                is Parsed.Playlist -> playlists += parsed.item
                is Parsed.Podcast, null -> Unit
            }
        }
        val topArtistId = (top as? TopResult.Artist)?.item?.id
        // I brani dentro la scheda dell'artista non riportano l'artista: è quello della scheda.
        val topArtistName = (top as? TopResult.Artist)?.item?.name
        if (topArtistName != null) {
            songs.replaceAll { if (it.artist == "Artista sconosciuto") it.copy(artist = topArtistName, mainArtist = topArtistName) else it }
        }
        SearchAll(
            top = top,
            songs = (songs.ifEmpty { videos }).distinctBy { it.id }.take(10),
            artists = artists.distinctBy { it.id }.filter { it.id != topArtistId },
            albums = albums.distinctBy { it.id },
            playlists = playlists.distinctBy { it.id }
        )
    }

    /** Ricerca filtrata: restituisce brani, artisti, album o playlist secondo [filter]. */
    suspend fun searchFiltered(query: String, filter: SearchFilter): List<Any> = withContext(Dispatchers.IO) {
        // Parametri dei filtri di music.youtube.com (gli stessi che invia il sito).
        val params = when (filter) {
            SearchFilter.SONGS -> "EgWKAQIIAWoMEA4QChADEAQQCRAF"
            SearchFilter.ARTISTS -> "EgWKAQIgAWoMEA4QChADEAQQCRAF"
            SearchFilter.ALBUMS -> "EgWKAQIYAWoMEA4QChADEAQQCRAF"
            SearchFilter.PLAYLISTS -> "EgeKAQQoAEABagwQDhAKEAMQBBAJEAU="
            SearchFilter.ALL -> throw IllegalArgumentException("Usa searchAll")
        }
        val json = post("search") { put("query", query); put("params", params) }
        collectListItems(searchSections(json)).mapNotNull { r ->
            when (val p = parseListItem(r)) {
                is Parsed.Song -> p.track.takeUnless { p.isEpisode }
                is Parsed.Artist -> p.item
                is Parsed.Album -> p.item
                is Parsed.Playlist -> p.item
                is Parsed.Podcast, null -> null
            }
        }.distinctBy {
            when (it) {
                is Track -> it.id
                is ArtistItem -> it.id
                is AlbumItem -> it.id
                is PlaylistItem -> it.id
                else -> it.hashCode().toString()
            }
        }
    }

    /**
     * Ricerca podcast: programmi e puntate con i filtri "Podcast" e "Puntate" del sito, in
     * parallelo. Le puntate trovate si segnano subito come podcast (fuori da statistiche e Wrapped).
     */
    suspend fun searchPodcasts(query: String): PodcastResults = withContext(Dispatchers.IO) {
        kotlinx.coroutines.coroutineScope {
            val showsAsync = async { post("search") { put("query", query); put("params", PARAMS_PODCASTS) } }
            val episodesAsync = async { post("search") { put("query", query); put("params", PARAMS_EPISODES) } }
            val shows = collectListItems(searchSections(showsAsync.await()))
                .mapNotNull { (parseListItem(it) as? Parsed.Podcast)?.item }.distinctBy { it.id }
            val episodes = collectListItems(searchSections(episodesAsync.await()))
                .mapNotNull { (parseListItem(it) as? Parsed.Song)?.takeIf { s -> s.isEpisode }?.track }.distinctBy { it.id }
            episodes.forEach { com.hybris.app.data.extractor.Podcasts.add(it.id) }
            PodcastResults(shows, episodes)
        }
    }

    /** Puntate di un programma (dalla più recente), lette come la sua playlist. */
    suspend fun podcastEpisodes(show: PodcastItem): PlaylistPage {
        val page = playlist(show.id)
        page.tracks.forEach { com.hybris.app.data.extractor.Podcasts.add(it.id) }
        // Letta come playlist, la pagina di un programma non ha titolo: vale quello già noto. Se manca,
        // o se è il segnaposto salvato per errore fino alla 1.37, si legge dalla pagina del programma.
        val title = show.title.takeUnless { it.isBlank() || it == NO_TITLE } ?: showTitle(show.id) ?: page.title
        return page.copy(title = title)
    }

    private suspend fun showTitle(id: String): String? = withContext(Dispatchers.IO) {
        try {
            post("browse") { put("browseId", "MPSP" + id.removePrefix("VL")) }
                .path("contents", "twoColumnBrowseResultsRenderer")?.let(::playlistHeader)
                ?.let { runsText(it.obj("title")) }?.ifBlank { null }
        } catch (e: IOException) {
            null
        }
    }

    suspend fun artist(browseId: String): ArtistPage = withContext(Dispatchers.IO) {
        val json = post("browse") { put("browseId", browseId) }
        val header = json.obj("header")?.let { h ->
            h.obj("musicImmersiveHeaderRenderer") ?: h.obj("musicVisualHeaderRenderer")
        } ?: throw IOException("Pagina artista non disponibile")

        val name = runsText(header.obj("title")).ifBlank { "Artista" }
        val listeners = runsText(header.obj("monthlyListenerCount")).ifBlank { null }
        val image = bestThumb(header.obj("thumbnail"), preferWidth = 1080)
            ?: bestThumb(header.obj("foregroundThumbnail"), preferWidth = 1080)
        var description = runsText(header.obj("description")).ifBlank { null }

        var topSongs = emptyList<Track>()
        var allSongs: BrowseRef? = null
        val albums = ArrayList<AlbumItem>()
        var albumsMore: BrowseRef? = null
        val singles = ArrayList<AlbumItem>()
        var singlesMore: BrowseRef? = null
        val playlists = ArrayList<PlaylistItem>()
        val related = ArrayList<ArtistItem>()

        val sections = json.path("contents", "singleColumnBrowseResultsRenderer")?.arr("tabs")
            ?.objAt(0)?.path("tabRenderer", "content", "sectionListRenderer")
            ?.arr("contents") ?: JsonArray(emptyList())

        for (i in 0 until sections.size) {
            val sec = sections.objAt(i) ?: continue
            sec.obj("musicShelfRenderer")?.let { shelf ->
                if (topSongs.isEmpty()) {
                    topSongs = shelf.arr("contents").objects()
                        .mapNotNull { it.obj("musicResponsiveListItemRenderer") }
                        .mapNotNull { (parseListItem(it, defaultArtist = name) as? Parsed.Song)?.track }
                    allSongs = browseRef(shelf.obj("bottomEndpoint"))
                        ?: browseRef(shelf.obj("title")?.arr("runs")?.objAt(0)?.obj("navigationEndpoint"))
                }
            }
            sec.obj("musicCarouselShelfRenderer")?.let { carousel ->
                val more = browseRef(
                    carousel.path("header", "musicCarouselShelfBasicHeaderRenderer", "moreContentButton", "buttonRenderer")
                        ?.obj("navigationEndpoint")
                )
                val cards = carousel.arr("contents").objects()
                    .mapNotNull { it.obj("musicTwoRowItemRenderer") }
                when (pageTypeOf(cards.firstOrNull()?.obj("navigationEndpoint"))) {
                    PAGE_ALBUM -> {
                        val parsed = cards.mapNotNull(::parseTwoRowAlbum)
                        val singleShare = parsed.count { it.isSingle }
                        if (singleShare * 2 > parsed.size) {
                            singles += parsed; if (singlesMore == null) singlesMore = more
                        } else {
                            albums += parsed; if (albumsMore == null) albumsMore = more
                        }
                    }
                    PAGE_PLAYLIST -> playlists += cards.mapNotNull(::parseTwoRowPlaylist)
                    PAGE_ARTIST -> related += cards.mapNotNull(::parseTwoRowArtist)
                    else -> Unit // video e live: Hybris è solo audio
                }
            }
            sec.obj("musicDescriptionShelfRenderer")?.let { d ->
                if (description == null) description = runsText(d.obj("description")).ifBlank { null }
            }
        }

        ArtistPage(
            id = browseId,
            name = name,
            monthlyListeners = listeners,
            imageUrl = image,
            description = description,
            topSongs = topSongs,
            allSongs = allSongs,
            albums = albums.distinctBy { it.id },
            albumsMore = albumsMore,
            singles = singles.distinctBy { it.id },
            singlesMore = singlesMore,
            playlists = playlists.distinctBy { it.id },
            related = related.distinctBy { it.id }
        )
    }

    suspend fun album(browseId: String): AlbumPage = withContext(Dispatchers.IO) {
        val json = post("browse") { put("browseId", browseId) }
        val tab = json.path("contents", "twoColumnBrowseResultsRenderer")
            ?: throw IOException("Album non disponibile")
        val header = tab.arr("tabs")?.objAt(0)
            ?.path("tabRenderer", "content", "sectionListRenderer")
            ?.arr("contents")?.objAt(0)
            ?.obj("musicResponsiveHeaderRenderer")
            ?: throw IOException("Album non disponibile")

        val title = runsText(header.obj("title"))
        val strapline = header.obj("straplineTextOne")
        val artist = runsText(strapline).ifBlank { "Artista sconosciuto" }
        val artistId = strapline?.arr("runs").objects()
            .firstNotNullOfOrNull { browseRef(it.obj("navigationEndpoint"))?.browseId }
        val thumb = bestThumb(header.obj("thumbnail"), preferWidth = 544)

        val greyed = mutableSetOf<String>()
        val tracks = tab.path("secondaryContents", "sectionListRenderer")
            ?.arr("contents").objects()
            .flatMap { sec ->
                (sec.obj("musicShelfRenderer") ?: sec.obj("musicPlaylistShelfRenderer"))
                    ?.arr("contents").objects()
            }
            .mapNotNull { it.obj("musicResponsiveListItemRenderer") }
            .mapNotNull { row ->
                val song = parseListItem(row, defaultArtist = artist, defaultThumb = thumb) as? Parsed.Song
                song?.track?.also { if (isGreyed(row)) greyed += it.id }
            }
            .distinctBy { it.id }

        AlbumPage(
            id = browseId,
            title = title,
            typeAndYear = runsText(header.obj("subtitle")),
            artist = artist,
            artistId = artistId,
            info = runsText(header.obj("secondSubtitle")),
            thumbUrl = thumb,
            tracks = tracks,
            countdownEnd = countdownEnd(header),
            greyed = greyed,
            artists = strapline?.arr("runs").objects().mapNotNull { run ->
                val ref = browseRef(run.obj("navigationEndpoint")) ?: return@mapNotNull null
                val name = run.str("text").trim()
                if (!ref.browseId.startsWith("UC") || name.isEmpty()) null else ArtistItem(ref.browseId, name, "", null)
            }.distinctBy { it.id }
        )
    }

    /**
     * Giorno di pubblicazione del brano su YouTube (epoch ms). L'endpoint player di YouTube
     * Music non dà l'audio, ma dà la data: è il modo più preciso per sapere quando è uscito.
     */
    suspend fun publishDate(videoId: String): Long? = withContext(Dispatchers.IO) {
        val mf = post("player") { put("videoId", videoId) }.path("microformat", "microformatDataRenderer")
        com.hybris.app.data.releases.Releases.parseDate(mf.strOrNull("publishDate") ?: mf.strOrNull("uploadDate"))
    }

    /** Intestazione di una pagina playlist (titolo, copertina). */
    private fun playlistHeader(two: JsonObject): JsonObject? = two.arr("tabs")?.objAt(0)
        ?.path("tabRenderer", "content", "sectionListRenderer")
        ?.arr("contents")?.objAt(0)
        ?.let { it.obj("musicResponsiveHeaderRenderer") ?: it.obj("musicEditablePlaylistDetailHeaderRenderer")?.path("header", "musicResponsiveHeaderRenderer") }

    /**
     * Solo la copertina di una playlist: una richiesta, senza leggere i brani né le pagine
     * successive. Per i riquadri di "Sfoglia tutto".
     */
    suspend fun playlistThumb(browseId: String): String? = withContext(Dispatchers.IO) {
        val id = if (browseId.startsWith("VL")) browseId else "VL$browseId"
        val two = post("browse") { put("browseId", id) }.path("contents", "twoColumnBrowseResultsRenderer")
            ?: return@withContext null
        bestThumb(playlistHeader(two)?.obj("thumbnail"), preferWidth = 544)
    }

    /** Playlist di YouTube Music (browseId "VL…"), compresa "tutti i brani" di un artista. */
    suspend fun playlist(
        browseId: String,
        params: String? = null,
        maxTracks: Int = 100,
        onProgress: (title: String, count: Int) -> Unit = { _, _ -> }
    ): PlaylistPage = withContext(Dispatchers.IO) {
        val id = if (browseId.startsWith("VL")) browseId else "VL$browseId"
        var json = post("browse") { put("browseId", id); params?.let { put("params", it) } }
        // "Brani più ascoltati" di un artista arriva con un params che fa rispondere a colonna singola:
        // senza params la stessa playlist torna nel formato normale, nello stesso ordine di ascolti.
        if (json.path("contents", "twoColumnBrowseResultsRenderer") == null && params != null) {
            json = post("browse") { put("browseId", id) }
        }
        val two = json.path("contents", "twoColumnBrowseResultsRenderer")
            ?: throw IOException("Playlist non disponibile")
        // Senza il visitorData della prima risposta le pagine successive tornano uguali alla prima.
        val visitor = json.obj("responseContext").strOrNull("visitorData")
        val header = playlistHeader(two)
        val thumb = bestThumb(header?.obj("thumbnail"), preferWidth = 544)
        val title = runsText(header?.obj("title")).ifBlank { NO_TITLE }
        val firstItems = two.path("secondaryContents", "sectionListRenderer")
            ?.arr("contents").objects()
            .flatMap { sec ->
                (sec.obj("musicPlaylistShelfRenderer") ?: sec.obj("musicShelfRenderer"))
                    ?.arr("contents").objects()
            }
        val collected = LinkedHashMap<String, Track>()
        val skipped = ArrayList<com.hybris.app.model.SkippedImport>()
        /** Restituisce quante voci della pagina erano nuove (brani o video non disponibili). */
        fun take(items: List<JsonObject>, firstPage: Boolean = false): Int {
            var fresh = 0
            items.mapNotNull { it.obj("musicResponsiveListItemRenderer") }.forEach { renderer ->
                if (collected.size >= maxTracks) return@forEach
                val track = (parseListItem(renderer, defaultThumb = thumb) as? Parsed.Song)?.track
                when {
                    track == null -> {
                        skipped += com.hybris.app.model.SkippedImport(listItemLabel(renderer), "video non disponibile su YouTube")
                        fresh++
                    }
                    // Le pagine successive ripetono brani già letti: solo nella prima è un doppione vero.
                    collected.putIfAbsent(track.id, track) != null -> if (firstPage) skipped += com.hybris.app.model.SkippedImport(
                        "${track.artist} – ${track.title}", "doppione nella playlist"
                    )
                    else -> fresh++
                }
            }
            return fresh
        }
        take(firstItems, firstPage = true)
        onProgress(title, collected.size)
        // Pagine successive: 100 brani alla volta tramite il token di continuazione.
        var token = continuationToken(firstItems)
        var pages = 0
        while (token != null && collected.size < maxTracks && pages < MAX_PAGES) {
            val next = innerTube.post(innerTube.config.music, "browse", innerTube.musicBody(visitor) { put("continuation", token) })
            val items = next.arr("onResponseReceivedActions").objects()
                .flatMap { it.obj("appendContinuationItemsAction")?.arr("continuationItems").objects() }
            if (items.isEmpty()) break
            // Alcune playlist (es. "Chill Tracks 2026") ripetono all'infinito l'ultima pagina con un
            // token sempre nuovo: una pagina di soli doppioni vuol dire che la playlist è finita.
            val before = skipped.size
            if (take(items) == 0) {
                while (skipped.size > before) skipped.removeAt(skipped.size - 1)
                token = null
                break
            }
            onProgress(title, collected.size)
            // Una pagina di soli video non disponibili non ferma la lettura: si ferma solo un token ripetuto.
            val nextToken = continuationToken(items)
            if (nextToken == token) break
            token = nextToken
            pages++
        }
        // I video eliminati o privati spesso non arrivano proprio: si contano dal totale dichiarato ("500 tracce").
        val declared = Regex("""(\d[\d.,]*)\s+(?:tracce|brani|tracks|songs)""", RegexOption.IGNORE_CASE)
            .find(runsText(header?.obj("secondSubtitle")))
            ?.groupValues?.get(1)?.filter(Char::isDigit)?.toIntOrNull()
        if (declared != null && collected.size < maxTracks && token == null) {
            val hidden = declared - collected.size - skipped.size
            if (hidden > 0) skipped += com.hybris.app.model.SkippedImport(
                if (hidden == 1) "1 video" else "$hidden video",
                "eliminati o privati: YouTube li nasconde e non dice quali",
                count = hidden
            )
        }
        PlaylistPage(
            id = browseId,
            title = title,
            subtitle = listOf(
                runsText(header?.obj("straplineTextOne")),
                runsText(header?.obj("secondSubtitle"))
            ).filter { it.isNotBlank() }.joinToString(" • "),
            thumbUrl = thumb,
            tracks = collected.values.toList(),
            skipped = skipped
        )
    }

    /** "Artista – Titolo" di una riga di playlist, anche quando non è riproducibile. */
    private fun listItemLabel(renderer: JsonObject): String {
        val cols = renderer.arr("flexColumns").objects()
            .map { runsText(it.path("musicResponsiveListItemFlexColumnRenderer", "text")).trim() }
            .filter { it.isNotEmpty() }
        return when {
            cols.size >= 2 -> "${cols[1]} – ${cols[0]}"
            cols.size == 1 -> cols[0]
            else -> "Video senza titolo"
        }
    }

    private fun continuationToken(items: List<JsonObject>): String? =
        items.lastOrNull()?.path("continuationItemRenderer", "continuationEndpoint", "continuationCommand")
            ?.str("token")?.takeIf { it.isNotBlank() }

    /**
     * Radio di un brano (playlist "RDAMVM…" di YouTube Music): brani simili a [videoId].
     * È la base dello shuffle intelligente.
     */
    suspend fun radio(videoId: String): List<Track> = withContext(Dispatchers.IO) {
        val json = post("next") {
            put("videoId", videoId)
            put("playlistId", "RDAMVM$videoId")
            put("isAudioOnly", true)
        }
        json.path(
            "contents", "singleColumnMusicWatchNextResultsRenderer", "tabbedRenderer",
            "watchNextTabbedResultsRenderer"
        )?.arr("tabs")?.objAt(0)
            ?.path("tabRenderer", "content", "musicQueueRenderer", "content", "playlistPanelRenderer")
            ?.arr("contents").objects()
            .mapNotNull { it.obj("playlistPanelVideoRenderer") }
            .mapNotNull { r ->
                val id = r.str("videoId").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = runsText(r.obj("title")).ifBlank { return@mapNotNull null }
                val byline = r.obj("longBylineText")?.arr("runs").objects()
                val linked = byline.filter { pageTypeOf(it.obj("navigationEndpoint")) == PAGE_ARTIST }
                    .map { it.str("text").trim() }
                val fields = byline.joinToString("") { it.str("text") }.split(" • ").map { it.trim() }.filter { it.isNotEmpty() }
                val artist = (if (linked.isEmpty()) "" else artistField(fields, linked))
                    .ifBlank { byline.firstOrNull()?.str("text")?.trim().orEmpty() }
                    .ifBlank { "Artista sconosciuto" }
                val duration = parseDuration(runsText(r.obj("lengthText"))) ?: 0L
                makeTrack(id, title, withTitleFeats(title, artist), duration, null).copy(mainArtist = linked.firstOrNull())
            }
            .filter { it.id != videoId }
            .distinctBy { it.id }
    }

    /**
     * Album, anno e durata di un brano (per ordinare le playlist e correggere le durate a 0).
     * null se YouTube Music non lo trova; album e anno null per i video caricati dagli utenti.
     */
    suspend fun trackMeta(videoId: String): TrackMeta? = withContext(Dispatchers.IO) {
        val json = post("next") {
            put("videoId", videoId)
            put("isAudioOnly", true)
        }
        val r = json.path(
            "contents", "singleColumnMusicWatchNextResultsRenderer", "tabbedRenderer",
            "watchNextTabbedResultsRenderer"
        )?.arr("tabs")?.objAt(0)
            ?.path("tabRenderer", "content", "musicQueueRenderer", "content", "playlistPanelRenderer")
            ?.arr("contents").objects()
            .mapNotNull { it.obj("playlistPanelVideoRenderer") }
            .firstOrNull { it.str("videoId") == videoId } ?: return@withContext null
        val runs = r.obj("longBylineText")?.arr("runs").objects()
            .map { it.str("text") to pageTypeOf(it.obj("navigationEndpoint")) }
        bylineMeta(runs, parseDuration(runsText(r.obj("lengthText"))) ?: 0L)
    }

    /** Artisti collegati a un brano, con l'id della loro pagina: tocco sul nome nel player. */
    suspend fun songArtists(videoId: String): List<ArtistItem> = songLinks(videoId).artists

    /** Artisti (con il loro canale) e album di un brano, dalla stessa riga "Artista • Album • Anno". */
    suspend fun songLinks(videoId: String): SongLinks = withContext(Dispatchers.IO) {
        val json = post("next") {
            put("videoId", videoId)
            put("isAudioOnly", true)
        }
        val panel = json.path(
            "contents", "singleColumnMusicWatchNextResultsRenderer", "tabbedRenderer",
            "watchNextTabbedResultsRenderer"
        )?.arr("tabs")?.objAt(0)
            ?.path("tabRenderer", "content", "musicQueueRenderer", "content", "playlistPanelRenderer")
            ?.arr("contents").objects()
            .mapNotNull { it.obj("playlistPanelVideoRenderer") }
        // Con isAudioOnly, per un videoclip YouTube Music mette in testa alla coda il brano
        // corrispondente (altro videoId): è lui ad avere l'album, quindi va bene il primo.
        val r = panel.firstOrNull { it.str("videoId") == videoId } ?: panel.firstOrNull()
            ?: return@withContext SongLinks(emptyList(), null)
        val runs = r.obj("longBylineText")?.arr("runs").objects()
        val artists = runs
            .filter { pageTypeOf(it.obj("navigationEndpoint")) == PAGE_ARTIST }
            .mapNotNull { run ->
                val ref = browseRef(run.obj("navigationEndpoint")) ?: return@mapNotNull null
                ArtistItem(ref.browseId, run.str("text").trim(), "", null)
            }
            .distinctBy { it.id }
        val album = runs.firstOrNull { pageTypeOf(it.obj("navigationEndpoint")) == PAGE_ALBUM }?.let { run ->
            browseRef(run.obj("navigationEndpoint"))?.let { ref -> AlbumItem(ref.browseId, run.str("text").trim(), "", null, false) }
        }
        SongLinks(artists, album)
    }

    /**
     * Suggerimenti mentre si scrive (get_search_suggestions, come la barra di music.youtube.com):
     * frasi da cercare e qualche artista, brano o album con immagine.
     */
    suspend fun suggestions(input: String): SearchSuggestions = withContext(Dispatchers.IO) {
        val json = post("music/get_search_suggestions") { put("input", input) }
        val entries = json.arr("contents").objects()
            .flatMap { it.obj("searchSuggestionsSectionRenderer")?.arr("contents").objects() }
        val texts = entries.mapNotNull { it.obj("searchSuggestionRenderer") }.mapNotNull { s ->
            s.obj("navigationEndpoint")?.obj("searchEndpoint")?.strOrNull("query") ?: runsText(s.obj("suggestion")).ifBlank { null }
        }.distinct()
        val items = entries.mapNotNull { it.obj("musicResponsiveListItemRenderer") }.mapNotNull { r ->
            when (val p = parseListItem(r)) {
                // Suggerimenti della ricerca musicale: niente puntate né programmi.
                is Parsed.Song -> p.track.takeUnless { p.isEpisode }
                is Parsed.Artist -> p.item
                is Parsed.Album -> p.item
                is Parsed.Playlist -> p.item
                is Parsed.Podcast, null -> null
            }
        }
        SearchSuggestions(texts, items)
    }

    /**
     * Tipo del video (videoclip, brano, video di utenti) dal player di YouTube Music: pochi KB,
     * risponde anche quando l'audio non lo dà. Serve a sostituire i videoclip con il brano.
     */
    suspend fun videoInfo(videoId: String): com.hybris.app.data.extractor.VideoInfo? = withContext(Dispatchers.IO) {
        val d = post("player") { put("videoId", videoId) }.obj("videoDetails") ?: return@withContext null
        com.hybris.app.data.extractor.VideoInfo(
            kind = d.str("musicVideoType"),
            title = d.str("title"),
            author = d.str("author"),
            lengthSec = d.str("lengthSeconds").toLongOrNull() ?: 0L,
            thumb = d.obj("thumbnail")?.arr("thumbnails").objects().lastOrNull()?.str("url")?.takeIf { it.isNotBlank() }
        )
    }

    /** Solo brani (filtro "Brani"): usata dall'importazione Spotify e come ricerca di riserva. */
    suspend fun searchSongs(query: String, max: Int = 20): List<Track> =
        searchFiltered(query, SearchFilter.SONGS).filterIsInstance<Track>().take(max)

    /** Discografia completa (pulsante "Mostra tutto" di Album o Singoli ed EP). */
    suspend fun discography(ref: BrowseRef): List<AlbumItem> = withContext(Dispatchers.IO) {
        val json = post("browse") { put("browseId", ref.browseId); ref.params?.let { put("params", it) } }
        json.path("contents", "singleColumnBrowseResultsRenderer")?.arr("tabs")
            ?.objAt(0)?.path("tabRenderer", "content", "sectionListRenderer")
            ?.arr("contents").objects()
            .flatMap { it.obj("gridRenderer")?.arr("items").objects() }
            .mapNotNull { it.obj("musicTwoRowItemRenderer") }
            .mapNotNull(::parseTwoRowAlbum)
            .distinctBy { it.id }
    }

    /**
     * Prima pagina della lista "tutti i brani" di un artista (in ordine di ascolti, fino a 100),
     * con gli ID degli artisti accreditati e dell'album: serve a riconoscere i featuring,
     * che sulla pagina artista non hanno una sezione propria.
     */
    suspend fun artistCredits(ref: BrowseRef): List<CreditedSong> = withContext(Dispatchers.IO) {
        val json = post("browse") { put("browseId", ref.browseId); ref.params?.let { put("params", it) } }
        val rows = ArrayList<JsonObject>()
        fun walk(e: kotlinx.serialization.json.JsonElement?) {
            when (e) {
                is JsonObject -> {
                    val r = e.obj("musicResponsiveListItemRenderer")
                    if (r != null) rows += r else e.values.forEach(::walk)
                }
                is JsonArray -> e.forEach(::walk)
                else -> Unit
            }
        }
        walk(json.obj("contents"))
        rows.mapNotNull { r ->
            val song = parseListItem(r) as? Parsed.Song ?: return@mapNotNull null
            val columns = r.arr("flexColumns").objects()
                .map { it.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")?.arr("runs").objects() }
            val artistIds = columns.getOrNull(1).orEmpty()
                .filter { pageTypeOf(it.obj("navigationEndpoint")) == PAGE_ARTIST }
                .mapNotNull { browseRef(it.obj("navigationEndpoint"))?.browseId }
            val albumRun = columns.drop(2).flatten()
                .firstOrNull { pageTypeOf(it.obj("navigationEndpoint")) == PAGE_ALBUM }
            CreditedSong(
                track = song.track,
                artistIds = artistIds,
                albumId = albumRun?.let { browseRef(it.obj("navigationEndpoint"))?.browseId },
                albumTitle = albumRun?.str("text")?.takeIf { it.isNotBlank() }
            )
        }.distinctBy { it.track.id }
    }

    // ------------------------------------------------------------ Rete

    private suspend fun post(endpoint: String, body: JsonObjectBuilder.() -> Unit): JsonObject =
        innerTube.post(innerTube.config.music, endpoint, innerTube.musicBody(block = body))

    // ------------------------------------------------------------ Parsing

    private sealed interface Parsed {
        data class Song(val track: Track, val isVideo: Boolean, val isEpisode: Boolean = false) : Parsed
        data class Artist(val item: ArtistItem) : Parsed
        data class Album(val item: AlbumItem) : Parsed
        data class Playlist(val item: PlaylistItem) : Parsed
        data class Podcast(val item: PodcastItem) : Parsed
    }

    private fun searchSections(json: JsonObject): List<JsonObject> =
        json.path("contents", "tabbedSearchResultsRenderer")?.arr("tabs")
            ?.objAt(0)?.path("tabRenderer", "content", "sectionListRenderer")
            ?.arr("contents").objects()

    /** Tutti i musicResponsiveListItemRenderer delle sezioni, compresi quelli dentro la scheda principale. */
    private fun collectListItems(sections: List<JsonObject>): List<JsonObject> = sections.flatMap { sec ->
        val container = sec.obj("musicShelfRenderer")
            ?: sec.obj("itemSectionRenderer")
            ?: sec.obj("musicCardShelfRenderer")
        container?.arr("contents").objects().mapNotNull { it.obj("musicResponsiveListItemRenderer") }
    }

    private fun parseTopCard(card: JsonObject): TopResult? {
        val titleRun = card.obj("title")?.arr("runs")?.objAt(0) ?: return null
        val title = titleRun.str("text")
        val subtitleRuns = card.obj("subtitle")?.arr("runs").objects()
        val subtitle = subtitleRuns.joinToString("") { it.str("text") }
        val thumb = bestThumb(card.obj("thumbnail"), preferWidth = 544)
        val nav = titleRun.obj("navigationEndpoint")
        nav?.obj("watchEndpoint")?.str("videoId")?.takeIf { it.isNotBlank() }?.let { videoId ->
            // Una puntata di podcast non è un risultato musicale.
            if (pageTypeOf(nav) == VIDEO_EPISODE || subtitleRuns.any { pageTypeOf(it.obj("navigationEndpoint")) == PAGE_PODCAST_SHOW }) return null
            val parts = splitSubtitle(subtitleRuns)
            val artist = parts.artists.ifBlank { "Artista sconosciuto" }
            return TopResult.Song(makeTrack(videoId, title, withTitleFeats(title, artist), parts.durationSec, thumb).copy(mainArtist = parts.mainArtist))
        }
        val ref = browseRef(nav) ?: return null
        return when (pageTypeOf(nav)) {
            PAGE_ARTIST -> TopResult.Artist(ArtistItem(ref.browseId, title, subtitle, thumb))
            PAGE_ALBUM -> TopResult.Album(AlbumItem(ref.browseId, title, subtitle, thumb, isSingleLabel(subtitle)))
            PAGE_PLAYLIST -> TopResult.Playlist(PlaylistItem(ref.browseId, title, subtitle, thumb))
            else -> null
        }
    }

    private fun parseListItem(
        r: JsonObject,
        defaultArtist: String? = null,
        defaultThumb: String? = null
    ): Parsed? {
        val columns = r.arr("flexColumns").objects()
            .map { it.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text") }
        val title = columns.getOrNull(0)?.arr("runs")?.objAt(0)?.str("text").orEmpty()
        if (title.isBlank()) return null
        val secondRuns = columns.getOrNull(1)?.arr("runs").objects()
        val subtitle = secondRuns.joinToString("") { it.str("text") }
        val thumb = bestThumb(r.obj("thumbnail"), preferWidth = 226) ?: defaultThumb

        val videoId = r.obj("playlistItemData")?.str("videoId")?.takeIf { it.isNotBlank() }
            ?: columns.getOrNull(0)?.arr("runs")?.objAt(0)
                ?.obj("navigationEndpoint")?.obj("watchEndpoint")
                ?.str("videoId")?.takeIf { it.isNotBlank() }
            ?: r.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId")?.takeIf { it.isNotBlank() }
        if (videoId != null) {
            val parts = splitSubtitle(secondRuns)
            val fixed = r.arr("fixedColumns")?.objAt(0)
                ?.obj("musicResponsiveListItemFixedColumnRenderer")?.obj("text")
            val duration = parseDuration(runsText(fixed)) ?: parts.durationSec
            val artist = parts.artists.ifBlank { defaultArtist ?: "Artista sconosciuto" }
            val isVideo = parts.typeLabel.equals("Video", ignoreCase = true) ||
                pageTypeOf(columns.getOrNull(0)?.arr("runs")?.objAt(0)?.obj("navigationEndpoint")
                    ?.obj("watchEndpoint")?.let { JsonObject(mapOf("watchEndpoint" to it)) }) == "MUSIC_VIDEO_TYPE_UGC"
            val plays = columns.drop(1).map { runsText(it) }
                .flatMap { it.split(" • ") }
                .firstOrNull { it.contains("riproduzioni") || it.contains("visualizzazioni") }
                ?.trim()
            val main = parts.mainArtist ?: defaultArtist?.takeIf { parts.artists.isBlank() }
            // Puntata: lo dice il tipo del video, la pagina del titolo o il link al programma.
            val titleNav = columns.getOrNull(0)?.arr("runs")?.objAt(0)?.obj("navigationEndpoint")
            val show = secondRuns.firstOrNull { pageTypeOf(it.obj("navigationEndpoint")) == PAGE_PODCAST_SHOW }
            val isEpisode = show != null || pageTypeOf(titleNav) == PAGE_EPISODE ||
                r.toString().contains(VIDEO_EPISODE)
            if (isEpisode) {
                // Sotto il titolo: "Puntata • 23 nov • Programma". L'autore è il programma.
                val showName = show?.str("text")?.trim().orEmpty().ifBlank { defaultArtist.orEmpty() }
                val date = subtitle.split(" • ").map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && it != showName && it !in TYPE_LABELS && it != "Puntata" && parseDuration(it) == null }
                return Parsed.Song(
                    makeTrack(videoId, title, showName.ifBlank { tr("Podcast") }, duration, thumb).copy(plays = date),
                    isVideo = false, isEpisode = true
                )
            }
            return Parsed.Song(makeTrack(videoId, title, withTitleFeats(title, artist), duration, thumb).copy(plays = plays, mainArtist = main), isVideo)
        }

        val nav = r.obj("navigationEndpoint") ?: return null
        val ref = browseRef(nav) ?: return null
        val cleanSubtitle = subtitle
        return when (pageTypeOf(nav)) {
            PAGE_ARTIST -> Parsed.Artist(ArtistItem(ref.browseId, title, cleanSubtitle, thumb))
            PAGE_ALBUM -> Parsed.Album(AlbumItem(ref.browseId, title, cleanSubtitle, thumb, isSingleLabel(cleanSubtitle)))
            PAGE_PLAYLIST -> Parsed.Playlist(PlaylistItem(ref.browseId, title, cleanSubtitle, thumb))
            PAGE_PODCAST_SHOW -> Parsed.Podcast(
                PodcastItem(
                    ref.browseId.removePrefix("MPSP"), title,
                    // "Podcast • Autore" nella ricerca Tutto, solo "Autore" in quella dei podcast.
                    cleanSubtitle.split(" • ").map { it.trim() }.lastOrNull { it.isNotEmpty() }.orEmpty(),
                    thumb
                )
            )
            else -> null
        }
    }

    private data class SubtitleParts(val typeLabel: String, val artists: String, val durationSec: Long, val mainArtist: String?)

    /**
     * "Brano • The Chainsmokers e Coldplay • Memories • 4:03" → tipo, artisti, durata.
     * Gli artisti si riconoscono dal link alla pagina artista; in mancanza si prende
     * il primo campo che non è il tipo, la durata o un contatore di ascolti.
     */
    private fun splitSubtitle(runs: List<JsonObject>): SubtitleParts {
        val texts = runs.map { it.str("text") }
        val fields = texts.joinToString("").split(" • ").map { it.trim() }.filter { it.isNotEmpty() }
        val typeLabel = fields.firstOrNull().orEmpty()
        val linkedArtists = runs.filter { pageTypeOf(it.obj("navigationEndpoint")) == PAGE_ARTIST }
            .map { it.str("text").trim() }
        val duration = fields.firstNotNullOfOrNull { parseDuration(it) } ?: 0L
        val artists = when {
            linkedArtists.isNotEmpty() ->
                // Il campo artisti per intero ("A, B e C"): gli artisti senza pagina (feat) non hanno link.
                artistField(fields.drop(if (typeLabel in TYPE_LABELS) 1 else 0), linkedArtists)
            else -> fields.drop(if (typeLabel in TYPE_LABELS) 1 else 0)
                .firstOrNull { parseDuration(it) == null && !it.contains("riproduzioni") && !it.contains("visualizzazioni") }
                .orEmpty()
        }
        return SubtitleParts(typeLabel, artists, duration, linkedArtists.firstOrNull())
    }

    private fun parseTwoRowAlbum(r: JsonObject): AlbumItem? {
        val ref = browseRef(r.obj("navigationEndpoint")) ?: return null
        val subtitle = runsText(r.obj("subtitle"))
        return AlbumItem(
            id = ref.browseId,
            title = runsText(r.obj("title")),
            subtitle = subtitle,
            thumbUrl = bestThumb(r.obj("thumbnailRenderer"), preferWidth = 300),
            isSingle = isSingleLabel(subtitle)
        )
    }

    private fun parseTwoRowPlaylist(r: JsonObject): PlaylistItem? {
        val ref = browseRef(r.obj("navigationEndpoint")) ?: return null
        return PlaylistItem(
            ref.browseId,
            runsText(r.obj("title")),
            runsText(r.obj("subtitle")),
            bestThumb(r.obj("thumbnailRenderer"), preferWidth = 300)
        )
    }

    private fun parseTwoRowArtist(r: JsonObject): ArtistItem? {
        val ref = browseRef(r.obj("navigationEndpoint")) ?: return null
        return ArtistItem(
            ref.browseId,
            runsText(r.obj("title")),
            runsText(r.obj("subtitle")),
            bestThumb(r.obj("thumbnailRenderer"), preferWidth = 300)
        )
    }

    private fun makeTrack(videoId: String, title: String, artist: String, durationSec: Long, thumb: String?): Track {
        val low = resizeThumb(thumb, 226) ?: "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"
        val high = resizeThumb(thumb, 544) ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        return Track(
            id = videoId,
            title = title,
            artist = artist,
            durationSec = durationSec,
            lowResThumbUrl = low,
            highResThumbUrl = high
        )
    }

    companion object {
        private const val PAGE_ARTIST = "MUSIC_PAGE_TYPE_ARTIST"
        private const val PAGE_ALBUM = "MUSIC_PAGE_TYPE_ALBUM"
        private const val PAGE_PLAYLIST = "MUSIC_PAGE_TYPE_PLAYLIST"
        /** Titolo quando YouTube non lo manda. */
        const val NO_TITLE = "Playlist"
        private const val PAGE_PODCAST_SHOW = "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE"
        private const val PAGE_EPISODE = "MUSIC_PAGE_TYPE_NON_MUSIC_AUDIO_TRACK_PAGE"
        private const val VIDEO_EPISODE = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
        /** Filtri "Podcast" e "Puntate" della ricerca di music.youtube.com. */
        private const val PARAMS_PODCASTS = "EgWKAQJQAWoMEA4QChADEAQQCRAF"
        private const val PARAMS_EPISODES = "EgWKAQJIAWoMEA4QChADEAQQCRAF"
        /** Solo una rete di sicurezza contro token che non finiscono: 100 brani a pagina = 50.000 brani. */
        private const val MAX_PAGES = 500
        private val TYPE_LABELS = setOf("Brano", "Video", "Episodio", "Song")

        /**
         * Il campo della riga che contiene gli artisti con link, intero: "A, B e C" anche se C non ha
         * una pagina. Se nessun campo li contiene tutti si ricade sui nomi con link.
         */
        /**
         * Aggiunge al campo artisti i feat scritti solo nel titolo ("KOPI LUWAK (con Kid Yugi e
         * Marracash)" di TY1 → "TY1, Kid Yugi e Marracash"), così si leggono anche sotto il titolo.
         * Quelli già presenti non si ripetono.
         */
        internal fun withTitleFeats(title: String, artist: String): String {
            val have = com.hybris.app.ui.components.ArtistNames.parts(artist).map { com.hybris.app.ui.components.ArtistNames.normalize(it.name) }.toSet()
            val extra = SongLinks.featuredNames(title).filter { com.hybris.app.ui.components.ArtistNames.normalize(it).let { n -> n.isNotEmpty() && n !in have } }
            if (extra.isEmpty() || artist.isBlank() || artist == "Artista sconosciuto") return artist
            val tail = if (extra.size == 1) extra[0] else extra.dropLast(1).joinToString(", ") + " e " + extra.last()
            return "$artist, $tail"
        }

        internal fun artistField(fields: List<String>, linked: List<String>): String =
            fields.firstOrNull { f -> linked.all { f.contains(it) } } ?: linked.joinToString(", ")
        private val durationRegex = Regex("^(\\d{1,2}:)?\\d{1,2}:\\d{2}$")
        private val sizeRegex = Regex("=w\\d+-h\\d+[^/]*$")

        internal fun countdownEnd(header: JsonObject): Long? =
            header.path("countdownTimer", "countdownTimerViewModel").str("countdownEndTimestampMs")
                .toLongOrNull()?.takeIf { it in 1_000_000_000_000L..4_102_444_799_999L }

        internal fun isGreyed(row: JsonObject): Boolean =
            row.str("musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT"

        internal fun isSingleLabel(subtitle: String): Boolean {
            val first = subtitle.substringBefore(" • ").trim().removeSuffix(" in uscita")
            return first.equals("Singolo", true) || first.equals("EP", true) || first.equals("Single", true)
        }

        private val yearRegex = Regex("^(19|20)\\d{2}$")

        /** Album (run con pagina album) e anno (run di 4 cifre) dalla riga "Artista • Album • 2016". */
        fun bylineMeta(runs: List<Pair<String, String?>>, durationSec: Long): TrackMeta {
            val album = runs.firstOrNull { it.second == PAGE_ALBUM }?.first?.trim()?.ifBlank { null }
            val year = runs.map { it.first.trim() }.lastOrNull { yearRegex.matches(it) }?.toInt()
            return TrackMeta(album, year, durationSec)
        }

        fun parseDuration(text: String?): Long? {
            val t = text?.trim().orEmpty()
            if (!durationRegex.matches(t)) return null
            return t.split(":").fold(0L) { acc, part -> acc * 60 + (part.toLongOrNull() ?: 0L) }
        }

        /** Le copertine di YouTube Music si possono chiedere alla dimensione voluta. */
        fun resizeThumb(url: String?, size: Int): String? {
            if (url.isNullOrBlank()) return null
            val resizable = url.contains("googleusercontent.com") || url.contains("ggpht.com")
            return if (resizable && sizeRegex.containsMatchIn(url)) url.replace(sizeRegex, "=w$size-h$size-l90-rj") else url
        }

        private fun pageTypeOf(nav: JsonObject?): String? {
            nav ?: return null
            nav.obj("browseEndpoint")?.let { be ->
                return be.obj("browseEndpointContextSupportedConfigs")
                    ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
            }
            return nav.obj("watchEndpoint")
                ?.obj("watchEndpointMusicSupportedConfigs")
                ?.obj("watchEndpointMusicConfig")?.str("musicVideoType")
        }

        private fun browseRef(nav: JsonObject?): BrowseRef? {
            val be = nav?.obj("browseEndpoint") ?: return null
            val id = be.str("browseId").takeIf { it.isNotBlank() } ?: return null
            return BrowseRef(id, be.str("params").takeIf { it.isNotBlank() })
        }

        /** Miniatura con larghezza più vicina a [preferWidth] (da musicThumbnailRenderer o thumbnails diretti). */
        private fun bestThumb(container: JsonObject?, preferWidth: Int): String? {
            container ?: return null
            val thumbs = (container.obj("musicThumbnailRenderer") ?: container)
                .obj("thumbnail")?.arr("thumbnails")
                ?: container.obj("croppedSquareThumbnailRenderer")?.obj("thumbnail")?.arr("thumbnails")
                ?: return null
            return thumbs.objects()
                .minByOrNull { kotlin.math.abs(it.int("width", preferWidth) - preferWidth) }
                ?.str("url")?.takeIf { it.isNotBlank() }
        }
    }
}
