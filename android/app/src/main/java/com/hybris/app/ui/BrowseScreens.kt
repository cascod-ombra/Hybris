package com.hybris.app.ui

import com.hybris.app.ui.theme.LocalHybrisPalette
import com.hybris.app.ui.theme.CoverPalettes
import com.hybris.app.ui.components.PageHeader
import com.hybris.app.ui.components.HybrisIcons
import androidx.compose.foundation.layout.fillMaxHeight
import com.hybris.app.ui.components.NowPlayingRow
import com.hybris.app.ui.components.scrollIfLong
import com.hybris.app.ui.components.TextButton
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.data.ytmusic.AlbumItem
import com.hybris.app.data.ytmusic.ArtistItem
import com.hybris.app.data.ytmusic.ArtistPage
import com.hybris.app.data.ytmusic.BrowseRef
import com.hybris.app.data.ytmusic.PlaylistItem
import com.hybris.app.data.ytmusic.TopResult
import com.hybris.app.model.Track
import com.hybris.app.ui.components.CoverImage
import com.hybris.app.ui.components.TrackActions
import com.hybris.app.ui.components.TrackRow
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.AppBackground
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.ui.theme.TextPrimary
import kotlinx.coroutines.launch
import com.hybris.app.i18n.tr

/** Pagine aperte sopra le schede, come su Spotify (indietro torna alla precedente). */
sealed interface Detail {
    data class Artist(val id: String, val name: String) : Detail
    data class Album(val id: String, val title: String) : Detail
    data class Playlist(val id: String, val title: String) : Detail
    data class Discography(val browseId: String, val params: String?, val title: String) : Detail
    data object Stats : Detail
    data object History : Detail
    data class Category(val key: String, val title: String) : Detail
    /** Programma podcast: [id] è la sua playlist di puntate. */
    data class Podcast(val id: String, val title: String, val author: String, val thumbUrl: String) : Detail

    fun encode(): String = when (this) {
        is Artist -> listOf("artist", id, name, "")
        is Album -> listOf("album", id, title, "")
        is Playlist -> listOf("playlist", id, title, "")
        is Discography -> listOf("disco", browseId, title, params.orEmpty())
        Stats -> listOf("stats", "", "", "")
        History -> listOf("history", "", "", "")
        is Category -> listOf("category", key, title, "")
        is Podcast -> listOf("podcast", id, title, author, thumbUrl)
    }.joinToString(SEP)

    companion object {
        private const val SEP = "\u0001"
        fun decode(raw: String): Detail? {
            val p = raw.split(SEP)
            if (p.size < 4) return null
            return when (p[0]) {
                "artist" -> Artist(p[1], p[2])
                "album" -> Album(p[1], p[2])
                "playlist" -> Playlist(p[1], p[2])
                "disco" -> Discography(p[1], p[3].ifEmpty { null }, p[2])
                "stats" -> Stats
                "history" -> History
                "category" -> Category(p[1], p[2])
                "podcast" -> Podcast(p[1], p[2], p[3], p.getOrElse(4) { "" })
                else -> null
            }
        }
    }
}

class BrowseNav(
    val open: (Detail) -> Unit,
    val back: () -> Unit
) {
    fun artist(item: ArtistItem) = open(Detail.Artist(item.id, item.name))
    fun album(item: AlbumItem) = open(Detail.Album(item.id, item.title))
    fun playlist(item: PlaylistItem) = open(Detail.Playlist(item.id, item.title))
}

@Composable
fun DetailScreen(
    detail: Detail,
    viewModel: MainViewModel,
    nav: BrowseNav,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions
) {
    when (detail) {
        is Detail.Artist -> ArtistScreen(detail, viewModel, nav, currentId, downloading, actions)
        is Detail.Album -> AlbumScreen(detail, viewModel, nav, currentId, downloading, actions)
        is Detail.Playlist -> YtPlaylistScreen(detail, viewModel, nav, currentId, downloading, actions)
        is Detail.Discography -> DiscographyScreen(detail, viewModel, nav)
        Detail.Stats -> StatsScreen(viewModel, nav)
        Detail.History -> HistoryScreen(viewModel, nav, currentId, downloading, actions)
        is Detail.Category -> CategoryScreen(detail, viewModel, nav)
        is Detail.Podcast -> PodcastShowScreen(detail, viewModel, nav, currentId)
    }
}

// ------------------------------------------------------------------ Caricamento

@Composable
private fun <T> LoadingOr(
    key: Any,
    load: suspend () -> Result<T>,
    viewModel: MainViewModel,
    onBack: () -> Unit,
    content: @Composable (T) -> Unit
) {
    var attempt by remember(key) { mutableIntStateOf(0) }
    val result by produceState<Result<T>?>(null, key, attempt) { value = load() }
    when (val r = result) {
        null -> Column(Modifier.fillMaxSize()) {
            PageHeader(null, onBack)
            Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent)
            }
        }
        else -> r.fold(
            onSuccess = { content(it) },
            onFailure = { e ->
                Column(Modifier.fillMaxSize()) {
                    PageHeader(null, onBack)
                    EmptyState(tr("Impossibile caricare la pagina"), viewModel.error(e))
                    TextButton(onClick = { attempt++ }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        Text(tr("Riprova"), color = Accent)
                    }
                }
            }
        )
    }
}

// ------------------------------------------------------------------ Artista

@Composable
private fun ArtistScreen(
    detail: Detail.Artist,
    viewModel: MainViewModel,
    nav: BrowseNav,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions
) {
    LoadingOr(detail.id, { viewModel.loadArtist(detail.id) }, viewModel, nav.back) { page ->
        ArtistContent(page, viewModel, nav, currentId, downloading, actions)
    }
}

@Composable
private fun ArtistContent(
    page: ArtistPage,
    viewModel: MainViewModel,
    nav: BrowseNav,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions
) {
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable(page.id) { mutableStateOf(false) }
    var popular by remember(page.id) { mutableStateOf(page.topSongs) }
    var loadingMore by remember { mutableStateOf(false) }
    val shownSource = if (expanded) popular.take(TOP_SONGS_ALL) else popular.take(5)
    val shown by remember(shownSource) { viewModel.decorate(shownSource) }.collectAsStateWithLifecycle(shownSource)
    var discographyTab by rememberSaveable(page.id) { mutableIntStateOf(if (page.albums.isNotEmpty()) 0 else 1) }
    val followedIds by viewModel.followedIds.collectAsStateWithLifecycle()
    val following = page.id in followedIds
    // Si ricalcola anche quando inizi a seguire e quando finisce il controllo: arrivano i featuring.
    val storedCount = viewModel.releaseCounts.collectAsStateWithLifecycle().value[page.id] ?: 0
    val latest by produceState(emptyList<com.hybris.app.data.releases.Release>(), page.id, following, storedCount) {
        value = runCatching { viewModel.artistReleases(page) }.getOrDefault(emptyList())
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        // Testata a tutta larghezza con nome sovrapposto, come Spotify.
        item {
            Box(Modifier.fillMaxWidth().height(300.dp)) {
                CoverImage(page.imageUrl, Modifier.fillMaxSize(), cornerRadius = 0.dp)
                Box(
                    // Tre colori al massimo per sfumatura: con quattro il rendering software dell'emulatore si chiude.
                    Modifier.fillMaxWidth().fillMaxHeight(0.65f).align(Alignment.BottomCenter).background(
                        Brush.verticalGradient(0f to AppBackground.copy(alpha = 0f), 0.51f to AppBackground.copy(alpha = 0.85f), 1f to AppBackground)
                    )
                )
                IconButton(
                    onClick = nav.back,
                    modifier = Modifier.statusBarsPadding().padding(4.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.45f))
                ) { Icon(HybrisIcons.Back, tr("Indietro"), tint = Color.White) }
                Text(
                    page.name, color = TextPrimary, fontSize = 40.sp, fontWeight = FontWeight.Black,
                    lineHeight = 44.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    if (!page.monthlyListeners.isNullOrBlank()) {
                        Text(page.monthlyListeners, color = TextSecondary, fontSize = 13.sp)
                        Spacer(Modifier.height(6.dp))
                    }
                    com.hybris.app.ui.components.OutlinedButton(
                        onClick = { viewModel.toggleFollow(page) },
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        modifier = Modifier.height(32.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, if (following) Accent else TextSecondary)
                    ) {
                        Text(
                            if (following) tr("Segui già") else tr("Segui"),
                            color = if (following) Accent else TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold
                        )
                    }
                }
                val listState = rememberListPlayback(viewModel, page.name)
                ListShuffleButton(viewModel, listState) { viewModel.playArtist(page, shuffle = true) }
                Spacer(Modifier.width(8.dp))
                ListPlayButton(viewModel, listState, tr("Riproduci {0}", page.name)) { viewModel.playArtist(page, shuffle = false) }
            }
        }
        if (shown.isNotEmpty()) {
            item { SectionTitle(tr("Popolari")) }
            itemsIndexed(shown, key = { _, t -> "pop-" + t.id }) { index, track ->
                TrackRow(
                    track = track,
                    isCurrent = track.id == currentId,
                    isDownloading = track.id in downloading,
                    actions = actions,
                    number = index + 1,
                    subtitle = track.plays ?: track.artist
                ) { viewModel.playTracks(shown, index, page.name) }
            }
            item {
                // "Mostra tutto" carica la playlist dei brani dell'artista (in ordine di ascolti) e ne mostra fino a 50.
                val canExpand = popular.size > 5 || (page.allSongs != null && !expanded)
                if (canExpand || expanded) {
                    TextButton(
                        enabled = !loadingMore,
                        onClick = {
                            if (expanded) {
                                expanded = false
                            } else if (popular.size > 5 && (page.allSongs == null || popular.size >= TOP_SONGS_ALL)) {
                                expanded = true
                            } else {
                                val ref = page.allSongs ?: return@TextButton
                                loadingMore = true
                                scope.launch {
                                    viewModel.loadPlaylist(ref.browseId, ref.params).onSuccess { pl ->
                                        if (pl.tracks.isNotEmpty()) popular = pl.tracks
                                    }
                                    loadingMore = false
                                    expanded = true
                                }
                            }
                        },
                        modifier = Modifier.padding(start = 8.dp)
                    ) {
                        Text(
                            if (loadingMore) tr("Caricamento…") else if (expanded) tr("Mostra meno") else tr("Mostra tutto"),
                            color = TextSecondary, fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        if (latest.isNotEmpty()) {
            item { SectionTitle(tr("Ultime uscite")) }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(latest, key = { it.kind.name + it.id }) { r ->
                        ReleaseCard(
                            r, withArtist = false, highlighted = r.track?.id == currentId,
                            onOpenAlbum = nav::album,
                            onPlay = { viewModel.playTracks(listOf(it), 0, page.name) }
                        )
                    }
                }
            }
        }

        if (page.albums.isNotEmpty() || page.singles.isNotEmpty()) {
            item { SectionTitle(tr("Discografia")) }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (page.albums.isNotEmpty()) item {
                        FilterChip(selected = discographyTab == 0, onClick = { discographyTab = 0 }, label = { Text(tr("Album")) }, colors = chipColors())
                    }
                    if (page.singles.isNotEmpty()) item {
                        FilterChip(selected = discographyTab == 1, onClick = { discographyTab = 1 }, label = { Text(tr("Singoli ed EP")) }, colors = chipColors())
                    }
                }
            }
            item {
                val list = if (discographyTab == 0) page.albums else page.singles
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(list, key = { it.id }) { album ->
                        CoverCard(album.thumbUrl, album.title, album.subtitle) { nav.album(album) }
                    }
                }
            }
            item {
                val more: BrowseRef? = if (discographyTab == 0) page.albumsMore else page.singlesMore
                if (more != null) {
                    TextButton(
                        onClick = {
                            val label = if (discographyTab == 0) tr("Album") else tr("Singoli ed EP")
                            nav.open(Detail.Discography(more.browseId, more.params, "${page.name} • $label"))
                        },
                        modifier = Modifier.padding(start = 8.dp)
                    ) { Text(tr("Mostra tutta la discografia"), color = TextSecondary, fontWeight = FontWeight.Bold) }
                }
            }
        }

        if (page.playlists.isNotEmpty()) {
            item { SectionTitle(tr("Con {0}", page.name)) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(page.playlists, key = { it.id }) { pl ->
                        CoverCard(pl.thumbUrl, pl.title, pl.subtitle) { nav.playlist(pl) }
                    }
                }
            }
        }

        if (page.related.isNotEmpty()) {
            item { SectionTitle(tr("Ai fan potrebbe piacere anche")) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(page.related, key = { it.id }) { artist -> ArtistCircle(artist) { nav.artist(artist) } }
                }
            }
        }

        page.description?.let { description ->
            item { SectionTitle(tr("Informazioni")) }
            item { AboutCard(page, description) }
        }
    }
}

/**
 * Copertina di un'uscita. Album e singoli aprono la loro pagina, un featuring parte subito.
 * [withArtist] = in Home, dove si mescolano più artisti: il sottotitolo dice di chi è.
 */
@Composable
internal fun ReleaseCard(
    r: com.hybris.app.data.releases.Release,
    withArtist: Boolean,
    highlighted: Boolean,
    onOpenAlbum: (AlbumItem) -> Unit,
    onPlay: (Track) -> Unit
) {
    val kindLabel = when (r.kind) {
        com.hybris.app.data.releases.ReleaseKind.ALBUM -> tr("Album")
        com.hybris.app.data.releases.ReleaseKind.SINGLE -> r.subtitle.substringBefore(" • ").ifBlank { tr("Singolo") }
        // Un featuring non ha etichetta: sotto il titolo vanno solo gli artisti.
        com.hybris.app.data.releases.ReleaseKind.FEATURE -> ""
    }
    val detail = when {
        r.kind == com.hybris.app.data.releases.ReleaseKind.FEATURE -> r.track?.artist ?: r.subtitle
        withArtist -> r.artistName
        else -> r.year?.toString().orEmpty()
    }
    CoverCard(
        imageUrl = r.thumbUrl,
        title = r.title,
        subtitle = listOf(kindLabel, detail).filter { it.isNotBlank() }.joinToString(" • "),
        highlighted = highlighted
    ) {
        val track = r.track
        if (track != null) onPlay(track)
        else onOpenAlbum(AlbumItem(r.id, r.title, r.subtitle, r.thumbUrl, r.kind == com.hybris.app.data.releases.ReleaseKind.SINGLE))
    }
}

@Composable
private fun AboutCard(page: ArtistPage, description: String) {
    var open by rememberSaveable(page.id) { mutableStateOf(false) }
    Column(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth()
            .clip(RoundedCornerShape(16.dp)).background(CardSurface)
            .clickable { open = !open }
    ) {
        CoverImage(page.imageUrl, Modifier.fillMaxWidth().aspectRatio(16f / 9f), cornerRadius = 0.dp)
        Column(Modifier.padding(16.dp)) {
            page.monthlyListeners?.let {
                Text(it, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
            }
            Text(
                description, color = TextSecondary, fontSize = 14.sp,
                maxLines = if (open) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ------------------------------------------------------------------ Album

@Composable
private fun AlbumScreen(
    detail: Detail.Album,
    viewModel: MainViewModel,
    nav: BrowseNav,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions
) {
    val scope = rememberCoroutineScope()
    LoadingOr(detail.id, { viewModel.loadAlbum(detail.id) }, viewModel, nav.back) { album ->
        val tracks by remember(album.id) { viewModel.decorate(album.tracks) }.collectAsStateWithLifecycle(album.tracks)
        CollectionContent(
            coverUrl = album.thumbUrl,
            title = album.title,
            ownerLabel = album.artist,
            onOwnerClick = album.artistId?.let { id -> { nav.open(Detail.Artist(id, album.artist)) } },
            ownerArtists = album.artists.map { it.id to it.name },
            onOwnerArtist = { name, id ->
                if (id != null) nav.open(Detail.Artist(id, name))
                else scope.launch {
                    // Prima gli artisti collegati ai brani dell'album: un omonimo cercato per nome
                    // potrebbe essere un altro canale.
                    val a = album.tracks.take(3).firstNotNullOfOrNull { viewModel.artistLinkedTo(it, name) }
                        ?: viewModel.artistByName(name)
                    if (a == null) viewModel.notify(tr("Pagina artista non trovata per {0}", name)) else nav.open(Detail.Artist(a.id, a.name))
                }
            },
            meta = listOf(album.typeAndYear, album.info).filter { it.isNotBlank() }.joinToString(" • "),
            tracks = tracks,
            numbered = true,
            sourceLabel = album.title,
            viewModel = viewModel,
            nav = nav,
            currentId = currentId,
            downloading = downloading,
            actions = actions
        )
    }
}

@Composable
private fun YtPlaylistScreen(
    detail: Detail.Playlist,
    viewModel: MainViewModel,
    nav: BrowseNav,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions
) {
    LoadingOr(detail.id, { viewModel.loadPlaylist(detail.id) }, viewModel, nav.back) { pl ->
        val tracks by remember(pl.id) { viewModel.decorate(pl.tracks) }.collectAsStateWithLifecycle(pl.tracks)
        CollectionContent(
            coverUrl = pl.thumbUrl,
            title = pl.title,
            ownerLabel = pl.subtitle,
            onOwnerClick = null,
            meta = countLabel(pl.tracks.size),
            tracks = tracks,
            numbered = false,
            sourceLabel = pl.title,
            viewModel = viewModel,
            nav = nav,
            currentId = currentId,
            downloading = downloading,
            actions = actions
        )
    }
}

/** Album e playlist hanno la stessa pagina: copertina, titolo, autore, Play/Casuale, brani. */
@Composable
private fun CollectionContent(
    coverUrl: String?,
    title: String,
    ownerLabel: String,
    onOwnerClick: (() -> Unit)?,
    meta: String,
    tracks: List<Track>,
    numbered: Boolean,
    sourceLabel: String,
    viewModel: MainViewModel,
    nav: BrowseNav,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions,
    ownerArtists: List<Pair<String, String>> = emptyList(),
    onOwnerArtist: ((name: String, id: String?) -> Unit)? = null
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        item { PageHeader(null, nav.back) }
        item {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                CoverImage(coverUrl, Modifier.size(240.dp), cornerRadius = 22.dp)
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(title, color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (ownerLabel.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    if (onOwnerArtist != null && ownerArtists.size > 1) {
                        // Album di più artisti: ogni nome apre la sua pagina.
                        com.hybris.app.ui.components.ArtistLinks(
                            text = ownerLabel, known = ownerArtists, onArtist = onOwnerArtist,
                            color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold
                        )
                    } else {
                        Text(
                            ownerLabel, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = if (onOwnerClick != null) Modifier.clickable(onClick = onOwnerClick) else Modifier
                        )
                    }
                }
                if (meta.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(meta, color = TextSecondary, fontSize = 13.sp)
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val libraryLists by viewModel.playlists.collectAsStateWithLifecycle()
                val saved = libraryLists.any { it.playlist.name == title }
                ListSaveButton(saved, enabled = tracks.isNotEmpty()) { viewModel.saveToLibrary(title, tracks) }
                Spacer(Modifier.weight(1f))
                val listState = rememberListPlayback(viewModel, sourceLabel)
                ListShuffleButton(viewModel, listState, enabled = tracks.isNotEmpty()) { viewModel.playTracks(tracks, 0, sourceLabel, shuffle = true) }
                Spacer(Modifier.width(8.dp))
                ListPlayButton(viewModel, listState, tr("Riproduci {0}", title)) { if (tracks.isNotEmpty()) viewModel.playTracks(tracks, 0, sourceLabel) }
                Spacer(Modifier.width(8.dp))
            }
        }
        if (tracks.isEmpty()) {
            item { EmptyState(tr("Nessun brano"), tr("Questa raccolta non contiene brani riproducibili.")) }
        }
        itemsIndexed(tracks, key = { i, t -> "$i-${t.id}" }) { index, track ->
            TrackRow(
                track = track,
                isCurrent = track.id == currentId,
                isDownloading = track.id in downloading,
                actions = actions,
                number = if (numbered) index + 1 else null,
                showCover = !numbered
            ) { viewModel.playTracks(tracks, index, sourceLabel) }
        }
    }
}

// ------------------------------------------------------------------ Discografia

@Composable
private fun DiscographyScreen(detail: Detail.Discography, viewModel: MainViewModel, nav: BrowseNav) {
    LoadingOr(detail, { viewModel.loadDiscography(BrowseRef(detail.browseId, detail.params)) }, viewModel, nav.back) { albums ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(150.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp + com.hybris.app.ui.components.LocalBarInset.current),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) { PageHeader(detail.title, nav.back, inset = 16.dp) }
            items(albums, key = { it.id }) { album ->
                Column(Modifier.clickable { nav.album(album) }) {
                    CoverImage(album.thumbUrl, Modifier.fillMaxWidth().aspectRatio(1f), cornerRadius = 16.dp)
                    Spacer(Modifier.height(6.dp))
                    Text(album.title, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(album.subtitle, color = TextSecondary, fontSize = 12.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Elementi comuni

@Composable
fun GreenPlayButton(description: String, size: Dp = 56.dp, onClick: () -> Unit) {
    Box(
        Modifier.size(size).clip(CircleShape).background(Accent).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(HybrisIcons.Play, description, tint = com.hybris.app.ui.theme.OnAccent, modifier = Modifier.size(size * 0.55f))
    }
}

@Composable
fun ArtistCircle(artist: ArtistItem, onClick: () -> Unit) {
    Column(
        Modifier.width(130.dp).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CoverImage(artist.thumbUrl, Modifier.size(130.dp), cornerRadius = 65.dp)
        Spacer(Modifier.height(6.dp))
        Text(artist.name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.scrollIfLong())
        Text(tr("Artista"), color = TextSecondary, fontSize = 12.sp)
    }
}

/** Riga di risultato (artista, album o playlist) per i filtri della ricerca. */
@Composable
fun BrowseRow(thumbUrl: String?, title: String, subtitle: String, round: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverImage(thumbUrl, Modifier.size(56.dp), cornerRadius = if (round) 28.dp else 10.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.scrollIfLong())
            Text(subtitle, color = TextSecondary, fontSize = 13.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
        }
    }
}

/** "Risultato principale" della ricerca Tutto, come la scheda grande di Spotify. */
@Composable
fun TopResultCard(top: TopResult, isCurrent: Boolean, onOpen: () -> Unit, onPlay: () -> Unit) {
    val (thumb, title, subtitle, round) = when (top) {
        is TopResult.Artist -> Quad(top.item.thumbUrl, top.item.name, top.item.subtitle.ifBlank { tr("Artista") }, true)
        is TopResult.Album -> Quad(top.item.thumbUrl, top.item.title, top.item.subtitle, false)
        is TopResult.Playlist -> Quad(top.item.thumbUrl, top.item.title, top.item.subtitle, false)
        is TopResult.Song -> Quad(top.track.highResThumbUrl, top.track.title, tr("Brano • {0}", top.track.artist), false)
    }
    // La card prende un velo del colore della copertina, che sfuma verso destra.
    val palette = LocalHybrisPalette.current
    val cover = com.hybris.app.ui.components.rememberCoverColor(thumb)
    val start by androidx.compose.animation.animateColorAsState(cover?.let { CoverPalettes.cardTint(palette, it) } ?: palette.cardSurface, label = "topTint")
    Row(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(start, palette.cardSurface)))
            .clickable(onClick = onOpen)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverImage(thumb, Modifier.size(92.dp), cornerRadius = if (round) 46.dp else 12.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            NowPlayingRow(isCurrent) {
                Text(title, color = TextPrimary, fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(4.dp))
            Text(subtitle, color = TextPrimary.copy(alpha = CoverPalettes.CARD_SECONDARY), fontSize = 14.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
        }
        Spacer(Modifier.width(12.dp))
        GreenPlayButton(tr("Riproduci {0}", title), 48.dp, onPlay)
    }
}

private data class Quad(val a: String?, val b: String, val c: String, val d: Boolean)

/** Brani popolari mostrati con "Mostra tutto" nella pagina artista. */
private const val TOP_SONGS_ALL = 50
