package com.hybris.app.ui

import com.hybris.app.ui.components.scrollIfLong
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import com.hybris.app.ui.components.Button
import com.hybris.app.ui.components.OutlinedButton
import com.hybris.app.ui.components.TextButton
import com.hybris.app.data.search.RecentKind

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dev.chrisbanes.haze.haze
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.verticalScroll
import com.hybris.app.ui.components.appleGlass
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.toMutableStateList
import com.hybris.app.data.ytmusic.SearchFilter
import com.hybris.app.data.ytmusic.TopResult
import com.hybris.app.data.ytmusic.ArtistItem
import com.hybris.app.data.ytmusic.AlbumItem
import com.hybris.app.data.ytmusic.PlaylistItem
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.data.local.PlaylistSummary
import com.hybris.app.model.AudioQuality
import com.hybris.app.model.Track
import com.hybris.app.ui.components.CoverImage
import com.hybris.app.ui.components.FullPlayer
import com.hybris.app.ui.components.MiniPlayer
import com.hybris.app.ui.components.TrackActions
import com.hybris.app.ui.components.TrackRow
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.DarkSurface
import com.hybris.app.ui.theme.ElevatedSurface
import com.hybris.app.ui.theme.AppBackground
import com.hybris.app.ui.theme.TextSecondary
import java.util.Locale
import com.hybris.app.i18n.tr

/** Schede in basso: icona a contorno, piena quando la scheda è aperta (come Spotify). */
/** Schede in basso: icona a contorno e icona piena (scheda aperta), disegnate come quelle di Apple Music. */
private enum class Tab(
    private val labelIt: String,
    val icon: @Composable () -> androidx.compose.ui.graphics.painter.Painter,
    val selectedIcon: @Composable () -> androidx.compose.ui.graphics.painter.Painter
) {
    HOME("Home", { rememberVectorPainter(com.hybris.app.ui.components.HomeGlyph) }, { rememberVectorPainter(com.hybris.app.ui.components.HomeGlyphFilled) }),
    SEARCH("Cerca", { rememberVectorPainter(com.hybris.app.ui.components.SearchGlyph) }, { rememberVectorPainter(com.hybris.app.ui.components.SearchGlyphBold) }),
    LIBRARY("La tua libreria", { remember { com.hybris.app.ui.components.LibraryGlyphPainter(false) } }, { remember { com.hybris.app.ui.components.LibraryGlyphPainter(true) } }),
    SETTINGS("Impostazioni", { rememberVectorPainter(Icons.Outlined.Settings) }, { rememberVectorPainter(Icons.Filled.Settings) });

    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val label: String get() = tr(labelIt)
}

private enum class LibrarySection(private val labelIt: String) {
    PLAYLISTS("Playlist"), FAVORITES("Preferiti"), OFFLINE("Offline"), PODCAST("Podcast"), FILES("I tuoi file"), HISTORY("Cronologia");

    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val label: String get() = tr(labelIt)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: MainViewModel) {
    val tagsByTrack by viewModel.tagsByTrack.collectAsStateWithLifecycle()
    val personalHere by viewModel.personalHere.collectAsStateWithLifecycle()
    androidx.compose.runtime.CompositionLocalProvider(
        com.hybris.app.ui.components.LocalTrackTags provides tagsByTrack,
        com.hybris.app.ui.components.LocalPersonalHere provides personalHere
    ) {
        MainScreenBody(viewModel)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreenBody(viewModel: MainViewModel) {
    val player by viewModel.player.collectAsStateWithLifecycle()
    val neighbors by viewModel.neighbors.collectAsStateWithLifecycle()
    // Sincronizzazione automatica (se configurata) quando si apre e quando si lascia l'app.
    val lyrics by viewModel.lyrics.collectAsStateWithLifecycle()
    val allTags by viewModel.allTags.collectAsStateWithLifecycle()
    val tagsByTrack = com.hybris.app.ui.components.LocalTrackTags.current
    val position by viewModel.positionMs.collectAsStateWithLifecycle()
    // Tema Adattivo: l'accento di tutta l'app segue la copertina in riproduzione, con un passaggio
    // morbido a ogni cambio brano; senza brano torna il Cremisi (fino alla 1.30 il Verde). Con una copertina grigia l'accento è
    // un grigio chiaro come il mini player (dalla 1.23: mai Verde se il mini player non lo è).
    // La copertina deve essere "ferma" da 0,7 s prima che il colore cambi: dopo lo scambio
    // videoclip → brano la copertina arriva in ritardo, e senza attesa il colore cambiava due volte.
    // Attesa e passaggio sono gli stessi del mini player (1.23): fino alla 1.22 il tema aspettava
    // 0,9 s e sfumava in 1,8 s, e arrivava quasi un secondo dopo il mini player.
    val coverAccent = com.hybris.app.ui.components.rememberCoverAccent(player.currentTrack?.lowResThumbUrl, settleMs = MINI_PLAYER_SETTLE_MS)
    val adaptiveBase = com.hybris.app.ui.theme.HybrisThemeChoice.ADATTIVO.base
    val rawAccent = coverAccent?.takeIf { player.currentTrack != null }
        ?: adaptiveBase
    // L'ultimo accento resta salvato: alla riapertura l'app parte già col colore del brano nel
    // mini player (anche in pausa), senza passare dal Cremisi mentre brano e copertina si ricaricano.
    val accentContext = androidx.compose.ui.platform.LocalContext.current
    val accentPrefs = remember { accentContext.getSharedPreferences("adaptive_accent", android.content.Context.MODE_PRIVATE) }
    val savedAccent = remember { accentPrefs.getInt("last", 0).takeIf { it != 0 }?.let { androidx.compose.ui.graphics.Color(it) } }
    var accentTarget by remember { mutableStateOf(savedAccent ?: rawAccent) }
    var coverSeen by remember { mutableStateOf(false) }
    val coverKnown = coverAccent != null && player.currentTrack != null
    LaunchedEffect(rawAccent) {
        if (rawAccent == adaptiveBase) {
            // Verso il Cremisi si aspetta (1,5 s): tra un brano e l'altro il brano corrente è null per
            // un attimo. All'avvio, col colore salvato, si aspetta di più: il brano ripristinato e
            // la sua copertina arrivano dopo qualche secondo.
            kotlinx.coroutines.delay(if (savedAccent != null && !coverSeen && !coverKnown) 12_000 else 1500)
        } else {
            coverSeen = true
        }
        accentTarget = rawAccent
        accentPrefs.edit().putInt("last", if (rawAccent == adaptiveBase) 0 else rawAccent.toArgb()).apply()
    }
    // Passaggio morbido, con la stessa durata del fondo del mini player: tutta l'app scivola verso
    // il nuovo colore insieme a lui, anche verso il Cremisi quando non c'è più un brano.
    val animatedAccent = androidx.compose.animation.animateColorAsState(
        accentTarget, tween(MINI_PLAYER_TINT_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "adaptiveAccent"
    )
    val adaptive = com.hybris.app.ui.theme.HybrisThemeState.effective == com.hybris.app.ui.theme.HybrisThemeChoice.ADATTIVO
    // Ogni fotogramma dell'animazione va al tema. Fino alla 1.22 il valore si leggeva in un
    // SideEffect, che non viene seguito da Compose: il tema si aggiornava solo quando questa
    // schermata si ridisegnava per altri motivi, e spesso restava sul colore del brano prima
    // (o a metà strada) mentre il mini player era già cambiato.
    LaunchedEffect(adaptive) {
        androidx.compose.runtime.snapshotFlow { if (adaptive) animatedAccent.value else null }
            .collect { com.hybris.app.ui.theme.HybrisThemeState.coverAccent = it }
    }
    val downloading by viewModel.downloading.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()

    val launchIntent = (androidx.compose.ui.platform.LocalContext.current as? android.app.Activity)?.intent
    var tab by rememberSaveable {
        // Riaperta dopo il cambio d'icona: si torna dove l'utente era, nelle Impostazioni.
        val fromIconChange = launchIntent?.getBooleanExtra(com.hybris.app.ui.theme.Appearance.EXTRA_OPEN_SETTINGS, false) == true
        mutableStateOf(if (fromIconChange) Tab.SETTINGS else Tab.HOME)
    }
    var openPlaylistId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showFullPlayer by rememberSaveable { mutableStateOf(false) }
    var showImportDialog by rememberSaveable { mutableStateOf(false) }
    var showCreatePlaylist by rememberSaveable { mutableStateOf(false) }
    var trackForPlaylist by remember { mutableStateOf<Track?>(null) }
    var trackForTags by remember { mutableStateOf<Track?>(null) }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    var resolvingArtist by remember { mutableStateOf(false) }
    val uiScope = androidx.compose.runtime.rememberCoroutineScope()
    // Pila delle pagine artista/album/playlist aperte sopra la scheda corrente.
    val detailStack = rememberSaveable(
        saver = listSaver<SnapshotStateList<Detail>, String>(
            save = { list -> list.map { it.encode() } },
            restore = { saved -> saved.mapNotNull(Detail::decode).toMutableStateList() }
        )
    ) { mutableStateListOf<Detail>() }
    val nav = remember(detailStack) {
        BrowseNav(
            open = { d -> if (detailStack.lastOrNull() != d) detailStack.add(d) },
            back = { if (detailStack.isNotEmpty()) detailStack.removeAt(detailStack.lastIndex) }
        )
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(Unit) {
        viewModel.importSucceeded.collect { showImportDialog = false }
    }
    // Aggiornamento dell'app: si apre da solo solo per le versioni importanti (data/update).
    AppUpdateDialog()
    // Prima scelta della cartella del backup su questo telefono: proposta di ripristino (ovunque si sia).
    CloudFirstRestoreDialog()

    BackHandler(enabled = openPlaylistId != null) { openPlaylistId = null }
    BackHandler(enabled = openPlaylistId == null && tab != Tab.HOME) { tab = Tab.HOME }
    BackHandler(enabled = detailStack.isNotEmpty()) { nav.back() }

    fun goToArtist(a: com.hybris.app.data.ytmusic.ArtistItem) {
        showFullPlayer = false
        showQueue = false
        nav.open(Detail.Artist(a.id, a.name))
    }

    fun goToAlbum(a: com.hybris.app.data.ytmusic.AlbumItem) {
        showFullPlayer = false
        showQueue = false
        nav.album(a)
    }

    // Brano di cui è aperto il pannello artisti/album.
    var linksTrack by remember { mutableStateOf<Track?>(null) }

    // Tocco sul nome di un artista: si apre la pagina di quell'artista, senza scegliere da un elenco.
    fun openArtist(track: Track, name: String, id: String?) {
        if (id != null) {
            goToArtist(com.hybris.app.data.ytmusic.ArtistItem(id, name, "", null))
            return
        }
        if (resolvingArtist) return
        resolvingArtist = true
        uiScope.launch {
            try {
                val found = viewModel.artistNamed(track, name)
                if (found == null) viewModel.notify(tr("Pagina artista non trovata per {0}", name)) else goToArtist(found)
            } finally {
                resolvingArtist = false
            }
        }
    }

    val actions = TrackActions(
        onToggleFavorite = viewModel::toggleFavorite,
        onDownload = viewModel::downloadTrack,
        onDeleteDownload = viewModel::deleteDownload,
        onAddToPlaylist = { trackForPlaylist = it },
        onEditTags = { trackForTags = it },
        onPlayNext = viewModel::playNext,
        onAddToQueue = viewModel::addToQueue,
        onOpenArtist = { t, name, id -> openArtist(t, name, id) },
        onShowLinks = { linksTrack = it }
    )
    val currentId = player.currentTrack?.id

    // Le schermate scorrono sotto la barra in basso: il vetro sfoca quello che passa dietro.
    val hazeState = remember { dev.chrisbanes.haze.HazeState() }
    val density = androidx.compose.ui.platform.LocalDensity.current
    var barInset by remember { mutableStateOf(0.dp) }
    var showMiniConnect by remember { mutableStateOf(false) }
    /** Aperture delle impostazioni Connect da "Dove ascolti": riapre Impostazioni su quella pagina. */
    var connectSettings by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    Scaffold(
        containerColor = AppBackground,
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets.statusBars
    ) { padding ->
      Box(Modifier.fillMaxSize()) {
       androidx.compose.runtime.CompositionLocalProvider(com.hybris.app.ui.components.LocalBarInset provides barInset) {
        Box(
            Modifier
                .fillMaxSize()
                .haze(hazeState)
                .background(AppBackground)
                .padding(top = padding.calculateTopPadding())
        ) {
            val detail = detailStack.lastOrNull()
            if (detail != null) {
                // key: ogni pagina ha il suo stato di scorrimento, anche tornando indietro.
                androidx.compose.runtime.key(detailStack.size, detail) {
                    DetailScreen(detail, viewModel, nav, currentId, downloading, actions)
                }
            } else when (tab) {
                Tab.HOME -> HomeScreen(
                    viewModel = viewModel,
                    playlists = playlists,
                    currentId = currentId,
                    onImport = { showImportDialog = true },
                    onOpenPlaylist = { openPlaylistId = it; tab = Tab.LIBRARY },
                    onSearch = { tab = Tab.SEARCH },
                    onOpenAlbum = nav::album,
                    onOpenYtPlaylist = nav::playlist
                )
                Tab.SEARCH -> SearchScreen(viewModel, currentId, downloading, actions, nav)
                Tab.LIBRARY -> {
                    val selected = openPlaylistId?.let { id -> playlists.firstOrNull { it.playlist.id == id } }
                    if (openPlaylistId != null && selected != null) {
                        PlaylistDetailScreen(
                            viewModel = viewModel,
                            summary = selected,
                            playlists = playlists,
                            currentId = currentId,
                            downloading = downloading,
                            actions = actions,
                            onBack = { openPlaylistId = null }
                        )
                    } else {
                        LibraryScreen(
                            viewModel = viewModel,
                            playlists = playlists,
                            currentId = currentId,
                            downloading = downloading,
                            actions = actions,
                            onOpenPlaylist = { openPlaylistId = it },
                            onImport = { showImportDialog = true },
                            onCreatePlaylist = { showCreatePlaylist = true },
                            onOpenStats = { nav.open(Detail.Stats) },
                            nav = nav
                        )
                    }
                }
                Tab.SETTINGS -> androidx.compose.runtime.key(connectSettings) {
                    SettingsScreen(
                        viewModel,
                        // Riaperta dopo il cambio d'icona: si torna nella pagina Aspetto.
                        initialPage = when {
                            connectSettings > 0 -> SettingsPage.CONNECT
                            launchIntent?.getBooleanExtra(com.hybris.app.ui.theme.Appearance.EXTRA_OPEN_SETTINGS, false) == true -> SettingsPage.APPEARANCE
                            else -> null
                        }
                    )
                }
            }
        }
       }
        // Sfumatura sotto la barra: i contenuti si dissolvono nel fondo invece di restare tagliati
        // tra la barra e i tasti di sistema (il vetro sfoca solo i contenuti, non questa).
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(barInset)
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to Color.Transparent, 0.4f to AppBackground.copy(alpha = 0.85f), 1f to AppBackground))
        )
        // Mini player e schede galleggiano sopra i contenuti, a 20 dp dai bordi come Apple Music.
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { barInset = with(density) { it.height.toDp() } }
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MiniPlayer(
                state = player,
                positionMs = position,
                onOpen = { showFullPlayer = true },
                onPlayPause = viewModel::togglePlayPause,
                onNext = viewModel::skipNext,
                onPrevious = viewModel::skipToPreviousTrack,
                onConnect = { showMiniConnect = true },
                neighbors = neighbors
            )
            GlassTabBar(hazeState, tab) { t ->
                if (tab == t && t == Tab.LIBRARY) openPlaylistId = null
                detailStack.clear()
                tab = t
            }
        }
      }
    }
    if (showMiniConnect) {
        val routed by viewModel.routed.collectAsStateWithLifecycle()
        androidx.compose.material3.ModalBottomSheet(onDismissRequest = { showMiniConnect = false }) {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                DevicePicker(
                    phonePlaying = player.currentTrack?.title?.takeIf { !routed && player.isPlaying },
                    onChoose = { pc ->
                        viewModel.chooseOutput(pc)
                        showMiniConnect = false
                    },
                    onCast = { d ->
                        viewModel.chooseCast(d)
                        showMiniConnect = false
                    },
                    onSettings = {
                        showMiniConnect = false
                        showFullPlayer = false
                        connectSettings++
                        tab = Tab.SETTINGS
                    }
                )
            }
        }
    }

    // Player a tutto schermo: overlay che copre anche la barra di navigazione.
    AnimatedVisibility(
        visible = showFullPlayer && player.currentTrack != null,
        enter = slideInVertically(tween(250)) { it },
        exit = slideOutVertically(tween(200)) { it }
    ) {
        BackHandler(enabled = !showQueue) { showFullPlayer = false }
        // Sfumatura dal colore della copertina al fondo dell'app.
        val coverTint = com.hybris.app.ui.components.rememberCoverColor(player.currentTrack?.lowResThumbUrl, settleMs = 700)
        val topTint by androidx.compose.animation.animateColorAsState(coverTint ?: AppBackground, tween(1200, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "playerTint")
        // La scheda "In coda" del player legge la coda solo mentre il player è aperto.
        androidx.compose.runtime.DisposableEffect(Unit) {
            viewModel.setQueueVisible(true)
            onDispose { viewModel.setQueueVisible(false) }
        }
        val playerQueue by viewModel.queue.collectAsStateWithLifecycle()
        Box(
            Modifier
                .fillMaxSize()
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to topTint, 0.85f to androidx.compose.ui.graphics.lerp(topTint, AppBackground, 0.8f), 1f to AppBackground))
                // assorbe i tocchi, così non passano alla schermata sotto
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            FullPlayer(
                    state = player,
                    positionMs = position,
                    coverUrl = player.currentTrack?.let(viewModel::playerCoverFor),
                    isDownloading = player.currentTrack?.id in downloading,
                    onCollapse = { showFullPlayer = false },
                    onPlayPause = viewModel::togglePlayPause,
                    onNext = viewModel::skipNext,
                    onPrevious = viewModel::skipPrevious,
                    onPreviousTrack = viewModel::skipToPreviousTrack,
                    onSeek = viewModel::seekTo,
                    onShuffle = viewModel::toggleShuffle,
                    onRepeat = viewModel::cycleRepeatMode,
                    onFavorite = viewModel::toggleFavorite,
                    onDownload = viewModel::toggleDownload,
                    onAddToPlaylist = { trackForPlaylist = it },
                    lyrics = lyrics,
                    onLyricsVisible = viewModel::setLyricsVisible,
                    onRetryLyrics = viewModel::retryLyrics,
                    onShiftLyrics = viewModel::shiftLyrics,
                    onEditTags = { trackForTags = it },
                    onShowLinks = { linksTrack = it },
                    linksContent = { t ->
                        TrackLinksList(t, viewModel, onArtist = { goToArtist(it) }, onAlbum = { goToAlbum(it) }, rowPadding = 0.dp)
                    },
                    onOpenQueue = { showQueue = true },
                    upNext = playerQueue.upcoming.map { it.track },
                    neighbors = neighbors,
                    onPlayUpNext = { i -> playerQueue.upcoming.getOrNull(i)?.let(viewModel::playFromQueue) },
                    onConnect = { showMiniConnect = true },
                    tint = topTint
                )
        }
    }

    // Coda: sopra il player, si apre dal suo pulsante.
    AnimatedVisibility(
        visible = showQueue && player.currentTrack != null,
        enter = slideInVertically(tween(250)) { it },
        exit = slideOutVertically(tween(200)) { it }
    ) {
        BackHandler { showQueue = false }
        androidx.compose.runtime.DisposableEffect(Unit) {
            viewModel.setQueueVisible(true)
            onDispose { viewModel.setQueueVisible(false) }
        }
        val queue by viewModel.queue.collectAsStateWithLifecycle()
        Box(
            Modifier
                .fillMaxSize()
                .background(AppBackground)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            QueueScreen(
                queue = queue,
                coverFor = { it.lowResThumbUrl },
                onClose = { showQueue = false },
                onMove = viewModel::moveInQueue,
                onRemove = viewModel::removeFromQueue,
                onPlay = viewModel::playFromQueue
            )
        }
    }

    linksTrack?.let { t ->
        TrackLinksSheet(
            track = t,
            viewModel = viewModel,
            onDismiss = { linksTrack = null },
            onArtist = { goToArtist(it) },
            onAlbum = { goToAlbum(it) }
        )
    }

    val importReport by viewModel.importReport.collectAsStateWithLifecycle()
    importReport?.let { report ->
        SkippedImportsDialog(
            title = com.hybris.app.model.skippedTitle(report.skipped),
            subtitle = tr("Da \"{0}\". L'elenco resta nella playlist: lo riapri da lì.", report.playlistName),
            items = report.skipped,
            onDismiss = viewModel::dismissImportReport,
            onNeverShow = { viewModel.hideSkippedImports(report.playlistId) }
        )
    }

    // Snackbar sopra tutto (anche sopra il player a tutto schermo), al di sopra di mini player e tab.
    // Con il player aperto va in alto, così non copre i comandi.
    val playerOpen = showFullPlayer && player.currentTrack != null
    Box(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(top = if (playerOpen) 56.dp else 0.dp, bottom = if (playerOpen) 0.dp else 150.dp),
        contentAlignment = if (playerOpen) Alignment.TopCenter else Alignment.BottomCenter
    ) {
        SnackbarHost(snackbarHostState) { data ->
            Snackbar(data, containerColor = ElevatedSurface, contentColor = Color.White)
        }
    }

    if (showImportDialog || importState.isImporting) {
        ImportDialog(
            state = importState,
            onImport = viewModel::importPlaylist,
            onCancelImport = viewModel::cancelImport,
            onEdit = viewModel::clearImportError,
            onDismiss = { viewModel.clearImportError(); showImportDialog = false }
        )
    }

    if (showCreatePlaylist) {
        TextInputDialog(
            title = tr("Nuova playlist"),
            label = tr("Nome"),
            confirmLabel = tr("Crea"),
            onConfirm = { viewModel.createPlaylist(it); showCreatePlaylist = false },
            onDismiss = { showCreatePlaylist = false }
        )
    }

    trackForPlaylist?.let { track ->
        AddToPlaylistDialog(
            title = tr("Aggiungi a playlist"),
            subtitle = track.title,
            playlists = playlists,
            onPick = { summary ->
                viewModel.addToPlaylist(summary.playlist.id, summary.playlist.name, track)
                trackForPlaylist = null
            },
            onCreate = { name ->
                viewModel.createPlaylist(name, track)
                trackForPlaylist = null
            },
            onDismiss = { trackForPlaylist = null }
        )
    }

    trackForTags?.let { track ->
        TagEditorDialog(
            track = track,
            tags = tagsByTrack[track.id].orEmpty(),
            allTags = allTags,
            onAdd = { viewModel.addTags(track, it) },
            onRemove = { viewModel.removeTag(track, it) },
            onDismiss = { trackForTags = null }
        )
    }
}

// ------------------------------------------------------------------ Home

@Composable
private fun HomeScreen(
    viewModel: MainViewModel,
    playlists: List<PlaylistSummary>,
    currentId: String?,
    onImport: () -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onSearch: () -> Unit,
    onOpenAlbum: (com.hybris.app.data.ytmusic.AlbumItem) -> Unit,
    onOpenYtPlaylist: (com.hybris.app.data.ytmusic.PlaylistItem) -> Unit
) {
    val followedIds by viewModel.followedIds.collectAsStateWithLifecycle()
    val releases by viewModel.newReleases.collectAsStateWithLifecycle()
    // Controllo delle uscite quando si apre la Home: parte solo per gli artisti non controllati da 6 ore.
    LaunchedEffect(followedIds.size) { if (followedIds.isNotEmpty()) viewModel.refreshReleases() }
    val recent by viewModel.recent.collectAsStateWithLifecycle()
    // Filtro in alto, come su Spotify: Tutto, solo playlist o solo brani.
    var filter by rememberSaveable { mutableStateOf(HomeFilter.ALL) }
    val showPlaylists = filter != HomeFilter.TRACKS
    val showTracks = filter != HomeFilter.PLAYLISTS
    // Scorciatoie in alto (griglia a due colonne): le prime 8 playlist.
    val shortcuts = playlists.take(8)
    val others = playlists.drop(8)

    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        item { HomeHeader(filter) { filter = it } }
        if (shortcuts.isNotEmpty() && showPlaylists) {
            item {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    shortcuts.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { summary ->
                                ShortcutCard(summary.coverUrl, summary.playlist.name, Modifier.weight(1f)) {
                                    onOpenPlaylist(summary.playlist.id)
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        if (filter == HomeFilter.ALL) item { WrappedBanners(viewModel) }
        if (recent.isNotEmpty() && showTracks) {
            item { SectionTitle(tr("Ascoltati di recente")) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(recent, key = { _, t -> t.id }) { index, track ->
                        CoverCard(
                            imageUrl = track.lowResThumbUrl,
                            title = track.title,
                            subtitle = track.artist,
                            highlighted = track.id == currentId,
                            size = 148.dp
                        ) { viewModel.playTracks(recent, index, tr("Ascoltati di recente")) }
                    }
                }
            }
        }
        if (followedIds.isNotEmpty() && showTracks) {
            item { SectionTitle(tr("Nuove uscite per te")) }
            item {
                if (releases.isEmpty()) {
                    Text(
                        tr("Nessuna uscita recente dagli artisti che segui."),
                        color = TextSecondary, fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                } else {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(releases, key = { it.kind.name + it.id }) { r ->
                            ReleaseCard(
                                r, withArtist = true, highlighted = r.track?.id == currentId,
                                onOpenAlbum = onOpenAlbum,
                                onPlay = { viewModel.playTracks(listOf(it), 0, tr("Nuove uscite")) }
                            )
                        }
                    }
                }
            }
        }
        if (showPlaylists) {
            val (country, local) = trendsCountry(com.hybris.app.i18n.I18n.trendsCountry)
            item { SectionTitle(tr(country)) }
            item { TrendRow(local, viewModel, onOpenYtPlaylist) }
            item { SectionTitle(tr("Tendenze nel mondo")) }
            item { TrendRow(TRENDS_GLOBAL, viewModel, onOpenYtPlaylist) }
        }
        if (others.isNotEmpty() && showPlaylists) {
            item { SectionTitle(tr("Le tue playlist")) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(others, key = { it.playlist.id }) { summary ->
                        CoverCard(
                            imageUrl = summary.coverUrl,
                            title = summary.playlist.name,
                            subtitle = countLabel(summary.trackCount)
                        ) { onOpenPlaylist(summary.playlist.id) }
                    }
                }
            }
        }
        if (recent.isEmpty() && playlists.isEmpty()) {
            item {
                EmptyState(
                    tr("Benvenuto in Hybris"),
                    tr("Cerca un brano o importa una playlist pubblica da YouTube o Spotify: niente account, niente pubblicità.")
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
                ) {
                    com.hybris.app.ui.components.Button(
                        onClick = onSearch,
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = Accent, contentColor = com.hybris.app.ui.theme.OnAccent
                        )
                    ) { Text(tr("Cerca un brano"), fontWeight = FontWeight.Bold) }
                    com.hybris.app.ui.components.OutlinedButton(onClick = onImport) {
                        Text(tr("Importa playlist"), color = Color.White)
                    }
                }
            }
        }
    }
}

/**
 * Playlist editoriali di YouTube Music per le Tendenze. Gli ID sono fissi, il contenuto no:
 * YouTube le aggiorna (le classifiche ogni settimana, RELEASED ogni venerdì) e la Home le legge
 * a ogni avvio dell'app. Titoli scritti qui perché YouTube li traduce ("RELEASED" → "NUOVE USCITE").
 */
private class Trend(val id: String, val title: String, private val subtitleIt: String) {
    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val subtitle: String get() = tr(subtitleIt)
}

// Solo playlist dello staff di YouTube Music (RDCLAK…) e classifiche ufficiali di YouTube (PL4fGSI1pDJn…),
// controllate il 30/11/2026. YouTube ne aggiorna il contenuto; gli ID restano.
private val TRENDS_IT = listOf(
    Trend("PL4fGSI1pDJn5JiDypHxveEplQrd7XQMlX", "Top 100 Italia", "Classifica settimanale"),
    Trend("PL4fGSI1pDJn5BPviUFX4a3IMnAgyknC68", "Top 100 video Italia", "Video più visti"),
    Trend("RDCLAK5uy_ln-TybP1LA9wDmD21Xd2wOPuVYd3kZJYA", "Pop Italiano", "YouTube Music"),
    Trend("RDCLAK5uy_nM3xMi4xm4GLY9G62gDHjx7vI_CDD9DVc", "Rap Italiano", "YouTube Music"),
    Trend("RDCLAK5uy_n3z_KOk95XGtBGDkAz6sGPEDbQ93bkjJw", "IT POP 10", "Indie e it-pop"),
    Trend("RDCLAK5uy_mKmV5gD_kmjl2lFJYp9Pnw-dKjtidPDHs", "Rock Italiano", "YouTube Music"),
    Trend("RDCLAK5uy_lnBaeHdokPIqCNCCwjLVAXqY4d33LCO0s", "Regine del pop italiano", "YouTube Music"),
    Trend("RDCLAK5uy_mazzQPp7KJMrcpdEow1RT4XCNinORA3h4", "Cantautori", "YouTube Music")
)

private val TRENDS_US = listOf(
    Trend("PL4fGSI1pDJn6O1LS0XSdF3RyO0Rq_LDeI", "Top 100 Songs United States", "Classifica settimanale"),
    Trend("PL4fGSI1pDJn69On1f-8NAvX_CYlx7QyZc", "Top 100 Music Videos United States", "Video più visti"),
    Trend("RDCLAK5uy_mvPJO7smbmUuPjfFs5gEW0e0sIAJ1ngDo", "Today's Pop", "YouTube Music"),
    Trend("RDCLAK5uy_lf4wLV2b5cb2gsfuBM42Ng8eCoXv6no5w", "Today's Country", "YouTube Music"),
    Trend("RDCLAK5uy_lJ8xZWiZj2GCw7MArjakb6b0zfvqwldps", "Country Hotlist", "YouTube Music"),
    Trend("RDCLAK5uy_k1VVBVsS6pu1pVkYZK2B0EWic3i4j_TY4", "Beast Mode Hip-Hop", "YouTube Music"),
    Trend("RDCLAK5uy_kEtrQFmd2q44rtlNH5ukTHmda2jzWkwO0", "Biggest R&B Hits", "YouTube Music"),
    Trend("RDCLAK5uy_lY6JFrs7W9yIhFjUN_yxQ_ubkjcrqQaVs", "Indie Pop", "YouTube Music")
)

private val TRENDS_FR = listOf(
    Trend("PL4fGSI1pDJn7bK3y1Hx-qpHBqfr6cesNs", "Top 100 des titres France", "Classifica settimanale"),
    Trend("PL4fGSI1pDJn50iCQRUVmgUjOrCggCQ9nR", "Top 100 des clips musicaux France", "Video più visti"),
    Trend("RDCLAK5uy_nnpdrLioWFNr-hpVdAbc4FFvtBtgapDss", "Hits Pop Française 2025", "YouTube Music"),
    Trend("RDCLAK5uy_krnaVrWMh56RcQ0Vq3LNUcC6BVZqyceLc", "Hits Rap Français 2025", "YouTube Music"),
    Trend("RDCLAK5uy_ncNOYjq7OOSZeazddJXSe-s9wXgjTG5uw", "Les hits du Rap Français", "YouTube Music"),
    Trend("RDCLAK5uy_nZ0kbzYPxk-DA9OMpfs_txVEImPAVRcIY", "Pop française en boucle", "YouTube Music"),
    Trend("RDCLAK5uy_mCvOm3kQy1RTBwDOGYkNhtHwMO89ffquk", "Crème French Pop", "YouTube Music"),
    Trend("RDCLAK5uy_mn6mX0GYERCgJxFbmlSXE8Vxqhafy1VoY", "Culture tubes", "YouTube Music")
)

private val TRENDS_ES = listOf(
    Trend("PL4fGSI1pDJn6sMPCoD7PdSlEgyUylgxuT", "Las 100 canciones más populares en España", "Classifica settimanale"),
    Trend("PL4fGSI1pDJn4jhQB4kb9M36dvVmJQPt4T", "Los 100 vídeos más populares en España", "Video più visti"),
    Trend("RDCLAK5uy_mODoXSJeiOpgt_UVHmVsURrDfXEx3Ruok", "Éxitos españoles", "YouTube Music"),
    Trend("RDCLAK5uy_la_vISXt1T4mKZhhaYKuLiig6JC21JvqY", "Pop Alegre de Hoy", "YouTube Music"),
    Trend("RDCLAK5uy_mD4McgsPlepYzK4JTRP9x0WL_kfJdCylc", "Reggaeton Hits 2025", "YouTube Music"),
    Trend("RDCLAK5uy_klkdmXJrzrkbQarGTsInTgw5gsKsvyXnM", "Rumba y flamenquito", "YouTube Music"),
    Trend("RDCLAK5uy_l6anMdHsoKwWB8tkoniMzsL7OKZ1ZqnFU", "Éxitos Indie", "YouTube Music"),
    Trend("RDCLAK5uy_mlZxK41b9W2tgD4_TnQ9yVjHp6JcQcYaQ", "Revolución Rap", "YouTube Music")
)

private val TRENDS_GLOBAL = listOf(
    Trend("RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs", "The Hit List", "Le hit del momento"),
    Trend("RDCLAK5uy_k5n4srrEB1wgvIjPNTXS9G1ufE9WQxhnA", "RELEASED", "Nuove uscite del venerdì"),
    Trend("RDCLAK5uy_nmS3YoxSwVVQk9lEQJ0UX4ZCjXsW_psU8", "Pop's Biggest Hits", "Pop nel mondo"),
    Trend("RDCLAK5uy_nkMHU4Km1JJhxB-Pn3e3ydLgW_8-djO1s", "Global Flow", "Hip-hop nel mondo"),
    Trend("RDCLAK5uy_nv-tvtQSHjI9sEnN3M6QgK3m5JeaE-6zE", "K-Pop Hits 2025", "YouTube Music"),
    Trend("RDCLAK5uy_n4zzKHbXQU-ankKNLRVD-ctQmP9YsjtxA", "Latin Hits 2025", "YouTube Music"),
    Trend("RDCLAK5uy_kmq8ZD0NbHbKkZZ6frtlEjd8khfeZrAd0", "Afrobeats Now", "YouTube Music"),
    Trend("RDCLAK5uy_mkXiaMATud8GJQ3aX7f0nCeCqvehA9wTQ", "Dance Party Hits", "YouTube Music"),
    // Le Top 100 mondiali in fondo: piene di brani indiani, poco utili qui.
    Trend("PL4fGSI1pDJn6puJdseH2Rt9sMvt9E2M4i", "Top 100 Songs Global", "Classifica settimanale"),
    Trend("PL4fGSI1pDJn5kI81J1fYWK5eZRl1zJ5kM", "Top 100 Music Videos Global", "Video più visti"),
)

/** Tendenze del paese della lingua in uso: titolo della sezione (testo italiano) e playlist. */
private fun trendsCountry(country: String): Pair<String, List<Trend>> = when (country) {
    "US" -> "Tendenze negli Stati Uniti" to TRENDS_US
    "FR" -> "Tendenze in Francia" to TRENDS_FR
    "ES" -> "Tendenze in Spagna" to TRENDS_ES
    else -> "Tendenze in Italia" to TRENDS_IT
}

/** Fila di copertine: ciascuna si carica da YouTube Music quando compare (poi resta in cache). */
@Composable
private fun TrendRow(
    trends: List<Trend>,
    viewModel: MainViewModel,
    onOpen: (com.hybris.app.data.ytmusic.PlaylistItem) -> Unit
) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(trends, key = { it.id }) { t ->
            val cover by androidx.compose.runtime.produceState<String?>(null, t.id) {
                value = viewModel.loadPlaylist(t.id).getOrNull()?.thumbUrl
            }
            CoverCard(imageUrl = cover, title = t.title, subtitle = t.subtitle, size = 156.dp) {
                onOpen(com.hybris.app.data.ytmusic.PlaylistItem(t.id, t.title, t.subtitle, cover))
            }
        }
    }
}

private enum class HomeFilter(private val labelIt: String) { ALL("Tutto"), PLAYLISTS("Playlist"), TRACKS("Brani");

    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val label: String get() = tr(labelIt)
}

/**
 * In alto: il logo a sinistra (cromatico nel tema Adattivo) e poi i filtri a pillola.
 * Niente saluto: tolto (1.07).
 */
@Composable
private fun HomeHeader(filter: HomeFilter, onFilter: (HomeFilter) -> Unit) {
    Box(
        Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 14.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        // Logo a sinistra, dove Spotify mette la foto profilo (1.21).
        com.hybris.app.ui.components.HybrisLogo(30.dp, Modifier.padding(start = 16.dp))
        // "Playlist" esattamente al centro dello schermo, Tutto e Brani ai lati (1.23).
        CenteredRow(gap = 8.dp, minStart = 58.dp, modifier = Modifier.fillMaxWidth()) {
            HomeFilter.entries.forEach { f -> PillChip(f.label, filter == f) { onFilter(if (filter == f && f != HomeFilter.ALL) HomeFilter.ALL else f) } }
        }
    }
}

/**
 * Fila con l'elemento di mezzo esattamente al centro della larghezza, gli altri ai lati a
 * distanza [gap]. Se a sinistra non c'è posto (schermi stretti), la fila si sposta a destra
 * quanto basta per non scendere sotto [minStart], dove finisce il logo.
 */
@Composable
private fun CenteredRow(gap: androidx.compose.ui.unit.Dp, minStart: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content, modifier) { measurables, constraints ->
        val items = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val width = constraints.maxWidth
        val height = items.maxOfOrNull { it.height } ?: 0
        if (items.isEmpty()) return@Layout layout(width, 0) {}
        val g = gap.roundToPx()
        val mid = items.size / 2
        val leftSpan = (0 until mid).sumOf { items[it].width + g }
        val midX = maxOf(width / 2 - items[mid].width / 2, minStart.roundToPx() + leftSpan)
        layout(width, height) {
            var x = midX
            for (i in mid - 1 downTo 0) {
                x -= g + items[i].width
                items[i].placeRelative(x, (height - items[i].height) / 2)
            }
            items[mid].placeRelative(midX, (height - items[mid].height) / 2)
            x = midX + items[mid].width
            for (i in mid + 1 until items.size) {
                x += g
                items[i].placeRelative(x, (height - items[i].height) / 2)
                x += items[i].width
            }
        }
    }
}

/** Pillola di filtro: piena col colore del tema quando attiva, grigia altrimenti. */
@Composable
internal fun PillChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg by androidx.compose.animation.animateColorAsState(if (selected) Accent else Color.White.copy(alpha = 0.10f), label = "pill")
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(
            label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            color = if (selected) com.hybris.app.ui.theme.OnAccent else Color.White
        )
    }
}

/** Card scorciatoia a due colonne: copertina a sinistra, titolo in grassetto. */
@Composable
private fun ShortcutCard(coverUrl: String?, title: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .height(56.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = 0.09f))
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverImage(coverUrl, Modifier.size(56.dp), cornerRadius = 0.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 16.sp,
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
    }
}

@Composable
internal fun CoverCard(
    imageUrl: String?,
    title: String,
    subtitle: String,
    highlighted: Boolean = false,
    size: androidx.compose.ui.unit.Dp = 140.dp,
    onClick: () -> Unit
) {
    Column(Modifier.width(size).clickable(onClick = onClick)) {
        CoverImage(imageUrl, Modifier.size(size), cornerRadius = 12.dp)
        Spacer(Modifier.height(8.dp))
        Text(
            title, color = if (highlighted) Accent else Color.White, fontSize = 14.sp,
            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        Text(subtitle, color = TextSecondary, fontSize = 12.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
    }
}

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.4).sp,
        modifier = Modifier.padding(start = 16.dp, top = 26.dp, bottom = 12.dp)
    )
}

@Composable
internal fun EmptyState(title: String, body: String) {
    Column(
        Modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(body, color = TextSecondary, fontSize = 14.sp)
    }
}

// ------------------------------------------------------------------ Cerca

@Composable
private fun SearchScreen(
    viewModel: MainViewModel,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions,
    nav: BrowseNav
) {
    val state by viewModel.search.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val sourceLabel = "Ricerca: ${state.query.trim()}"
    val suggest by viewModel.suggest.collectAsStateWithLifecycle()
    val recents by viewModel.recentSearches.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.loadRecentSearches() }
    val typed = state.query.trim()
    fun keep(item: Any) { recentOf(item)?.let(viewModel::rememberSearch) }
    fun closeKeyboard() { keyboard?.hide(); focusManager.clearFocus() }
    fun playOne(track: Track) = viewModel.playTracks(listOf(track), 0, "Ricerca: ${track.title}")

    var focused by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        com.hybris.app.ui.components.ScreenHeader(tr("Cerca"))
        // Campo bianco a pillola con testo nero, come su Spotify.
        androidx.compose.material3.TextField(
            value = state.query,
            onValueChange = viewModel::onQueryChange,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                .onFocusChanged { focused = it.isFocused },
            placeholder = { Text(tr("Cosa vuoi ascoltare?"), color = Color(0xFF535353), fontWeight = FontWeight.Medium) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = Color(0xFF121212)) },
            trailingIcon = {
                if (state.query.isNotEmpty()) {
                    IconButton(onClick = { viewModel.onQueryChange("") }) {
                        Icon(Icons.Outlined.Clear, contentDescription = tr("Cancella"), tint = Color(0xFF121212))
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(8.dp),
            textStyle = androidx.compose.ui.text.TextStyle(color = Color(0xFF121212), fontSize = 16.sp, fontWeight = FontWeight.Medium),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                keyboard?.hide()
                focusManager.clearFocus()
                viewModel.search()
            }),
            colors = androidx.compose.material3.TextFieldDefaults.colors(
                focusedContainerColor = Color.White, unfocusedContainerColor = Color.White,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                cursorColor = Color(0xFF121212), focusedTextColor = Color(0xFF121212), unfocusedTextColor = Color(0xFF121212)
            )
        )
        if (typed.isNotEmpty()) LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Musica o Podcast: due ricerche separate, mai mescolate.
            items(SearchMode.entries) { m -> PillChip(m.label, state.mode == m) { viewModel.setSearchMode(m) } }
            if (state.mode == SearchMode.MUSIC) {
                item { Box(Modifier.padding(horizontal = 2.dp).size(width = 1.dp, height = 20.dp).background(Color.White.copy(alpha = 0.2f))) }
                items(SearchFilter.entries) { f -> PillChip(f.label, state.filter == f) { viewModel.setSearchFilter(f) } }
            }
        } else Spacer(Modifier.height(10.dp))
        when {
            state.isLoading -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent)
            }
            state.error != null -> EmptyState(tr("Ricerca non riuscita"), state.error ?: "")
            // Campo vuoto: le ricerche recenti, con l'immagine di quanto cercato.
            // Campo vuoto e non toccato: "Sfoglia tutto", i riquadri di generi e momenti.
            typed.isEmpty() -> if (recents.isEmpty() || !focused) {
                BrowseAllGrid(savedCoverOf = viewModel::savedBrowseCover, coverOf = viewModel::browseCover) { key, title -> closeKeyboard(); nav.open(Detail.Category(key, title)) }
            } else {
                RecentSearchesList(
                    list = recents,
                    onOpen = { r ->
                        closeKeyboard()
                        when (r.kind) {
                            RecentKind.QUERY -> viewModel.searchFor(r.id)
                            RecentKind.SONG -> { viewModel.rememberSearch(r); playOne(trackOf(r.id, r.title, r.artist, r.thumb, r.durationSec)) }
                            RecentKind.ARTIST -> { viewModel.rememberSearch(r); nav.artist(ArtistItem(r.id, r.title, r.subtitle, r.thumb)) }
                            RecentKind.ALBUM -> { viewModel.rememberSearch(r); nav.album(AlbumItem(r.id, r.title, r.subtitle, r.thumb, false)) }
                            RecentKind.PLAYLIST -> { viewModel.rememberSearch(r); nav.playlist(PlaylistItem(r.id, r.title, r.subtitle, r.thumb)) }
                        }
                    },
                    onRemove = viewModel::forgetSearch,
                    onClear = viewModel::clearRecentSearches
                )
            }
            // Mentre si scrive (testo diverso da quello dei risultati): i suggerimenti.
            !state.hasSearched || typed != state.searchedQuery -> if (suggest.isEmpty) {
                Box(Modifier.fillMaxSize())
            } else {
                SearchSuggestionsList(
                    state = suggest,
                    onLocal = { s ->
                        closeKeyboard()
                        when (s.kind) {
                            RecentKind.SONG -> {
                                val t = trackOf(s.id, s.title, s.artist, s.thumb)
                                keep(t); playOne(t)
                            }
                            else -> viewModel.searchFor(s.title)
                        }
                    },
                    onItem = { item ->
                        closeKeyboard()
                        keep(item)
                        when (item) {
                            is Track -> playOne(item)
                            is ArtistItem -> nav.artist(item)
                            is AlbumItem -> nav.album(item)
                            is PlaylistItem -> nav.playlist(item)
                        }
                    },
                    onText = { closeKeyboard(); viewModel.searchFor(it) }
                )
            }
            state.isEmpty -> EmptyState(tr("Nessun risultato"), tr("Prova con altre parole."))
            state.mode == SearchMode.PODCAST -> PodcastSearchResults(state.shows, state.episodes, viewModel, nav, currentId, sourceLabel)
            state.filter == SearchFilter.ALL -> LazyColumn(contentPadding = PaddingValues(bottom = 16.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
                state.top?.let { top ->
                    item { SectionTitle(tr("Risultato principale")) }
                    item {
                        TopResultCard(
                            top = top,
                            isCurrent = (top as? TopResult.Song)?.track?.id == currentId,
                            onOpen = {
                                when (top) {
                                    is TopResult.Artist -> { keep(top.item); nav.artist(top.item) }
                                    is TopResult.Album -> { keep(top.item); nav.album(top.item) }
                                    is TopResult.Playlist -> { keep(top.item); nav.playlist(top.item) }
                                    is TopResult.Song -> { keep(top.track); viewModel.playTopResult(top, state.results, sourceLabel) }
                                }
                            },
                            onPlay = { (top as? TopResult.Song)?.let { keep(it.track) }; viewModel.playTopResult(top, state.results, sourceLabel) }
                        )
                    }
                }
                if (state.results.isNotEmpty()) {
                    item { SectionTitle(if (state.isFallback) tr("Video") else tr("Brani")) }
                    val songs = if (state.isFallback) state.results else state.results.take(4)
                    itemsIndexed(songs, key = { _, t -> "s-" + t.id }) { index, track ->
                        TrackRow(track, track.id == currentId, track.id in downloading, actions) {
                            keep(track); viewModel.playTracks(state.results, index, sourceLabel)
                        }
                    }
                }
                if (state.artists.isNotEmpty()) {
                    item { SectionTitle(tr("Artisti")) }
                    item {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(state.artists, key = { it.id }) { artist -> ArtistCircle(artist) { keep(artist); nav.artist(artist) } }
                        }
                    }
                }
                if (state.albums.isNotEmpty()) {
                    item { SectionTitle(tr("Album")) }
                    item {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(state.albums, key = { it.id }) { album ->
                                CoverCard(album.thumbUrl, album.title, album.subtitle) { keep(album); nav.album(album) }
                            }
                        }
                    }
                }
                if (state.playlists.isNotEmpty()) {
                    item { SectionTitle(tr("Playlist")) }
                    item {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(state.playlists, key = { it.id }) { pl ->
                                CoverCard(pl.thumbUrl, pl.title, pl.subtitle) { keep(pl); nav.playlist(pl) }
                            }
                        }
                    }
                }
            }
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 16.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
                itemsIndexed(state.results, key = { _, t -> "s-" + t.id }) { index, track ->
                    TrackRow(track, track.id == currentId, track.id in downloading, actions) {
                        keep(track); viewModel.playTracks(state.results, index, sourceLabel)
                    }
                }
                items(state.artists, key = { "a-" + it.id }) { artist ->
                    BrowseRow(artist.thumbUrl, artist.name, artist.subtitle.ifBlank { tr("Artista") }, round = true) { keep(artist); nav.artist(artist) }
                }
                items(state.albums, key = { "b-" + it.id }) { album ->
                    BrowseRow(album.thumbUrl, album.title, album.subtitle, round = false) { keep(album); nav.album(album) }
                }
                items(state.playlists, key = { "p-" + it.id }) { pl ->
                    BrowseRow(pl.thumbUrl, pl.title, pl.subtitle, round = false) { keep(pl); nav.playlist(pl) }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Libreria

@Composable
private fun LibraryScreen(
    viewModel: MainViewModel,
    playlists: List<PlaylistSummary>,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions,
    onOpenPlaylist: (Long) -> Unit,
    onImport: () -> Unit,
    onCreatePlaylist: () -> Unit,
    onOpenStats: () -> Unit,
    nav: BrowseNav
) {
    var section by rememberSaveable { mutableStateOf(LibrarySection.PLAYLISTS) }
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val offline by viewModel.offline.collectAsStateWithLifecycle()
    val recent by viewModel.recent.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize()) {
        com.hybris.app.ui.components.ScreenHeader(tr("La tua libreria")) {
            IconButton(onClick = onOpenStats) { Icon(Icons.Outlined.BarChart, contentDescription = tr("Statistiche"), tint = Color.White) }
            IconButton(onClick = onImport) { Icon(Icons.Outlined.Link, contentDescription = tr("Importa playlist"), tint = Color.White) }
            IconButton(onClick = onCreatePlaylist) { Icon(Icons.Outlined.Add, contentDescription = tr("Nuova playlist"), tint = Color.White) }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(LibrarySection.entries) { s ->
                PillChip(s.label, section == s) {
                    section = if (section == s && s != LibrarySection.PLAYLISTS) LibrarySection.PLAYLISTS else s
                }
            }
        }
        when (section) {
            LibrarySection.PLAYLISTS -> {
                if (playlists.isEmpty() && favorites.isEmpty() && offline.isEmpty()) {
                    EmptyState(tr("Nessuna playlist"), tr("Crea una playlist con + oppure importala da un link YouTube o Spotify."))
                } else {
                    ReorderablePlaylists(playlists, onOpen = onOpenPlaylist, onReorder = viewModel::reorderPlaylists) {
                        // Righe fisse in cima, come "Brani che ti piacciono" e "Download" su Spotify.
                        item(key = "pinned_favorites") {
                            PinnedLibraryRow(
                                icon = Icons.Filled.Favorite,
                                colors = listOf(Color(0xFF4F2BD9), Color(0xFF9BB8F0)),
                                title = tr("Brani preferiti"),
                                subtitle = tr("Playlist • {0}", countLabel(favorites.size))
                            ) { section = LibrarySection.FAVORITES }
                        }
                        item(key = "pinned_offline") {
                            PinnedLibraryRow(
                                icon = Icons.Filled.DownloadDone,
                                colors = listOf(Color(0xFF0B6B45), Color(0xFF1DB954)),
                                title = tr("Download"),
                                subtitle = tr("Offline • {0}", countLabel(offline.size))
                            ) { section = LibrarySection.OFFLINE }
                        }
                    }
                }
            }
            LibrarySection.FAVORITES -> TrackList(
                favorites, tr("Preferiti"), tr("Nessun preferito"), tr("Tocca il cuore su un brano per salvarlo qui."),
                viewModel, currentId, downloading, actions
            )
            LibrarySection.OFFLINE -> {
                // Esporta: la cartella si sceglie col selettore di sistema, poi si copiano i brani mostrati.
                var pending by remember { mutableStateOf<List<Track>>(emptyList()) }
                val pickFolder = androidx.activity.compose.rememberLauncherForActivityResult(
                    androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
                ) { uri -> if (uri != null) viewModel.exportOffline(pending, uri) }
                TrackList(
                    offline, tr("Brani offline"), tr("Nessun brano offline"), tr("Scarica un brano dal menu ⋮ per ascoltarlo senza rete."),
                    viewModel, currentId, downloading, actions,
                    onExport = { list -> pending = list; runCatching { pickFolder.launch(null) } }
                )
            }
            LibrarySection.PODCAST -> PodcastLibrarySection(viewModel, nav, currentId)
            LibrarySection.FILES -> PersonalFilesSection(viewModel, currentId, downloading, actions)
            LibrarySection.HISTORY -> TrackList(
                recent, tr("Cronologia"), tr("Cronologia vuota"), tr("I brani che ascolti compariranno qui."),
                viewModel, currentId, downloading, actions
            )
        }
    }
}

/** Riga fissa della libreria: riquadro a gradiente con l'icona, titolo e conteggio. */
@Composable
private fun PinnedLibraryRow(icon: ImageVector, colors: List<Color>, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(4.dp))
                .background(androidx.compose.ui.graphics.Brush.linearGradient(colors)),
            contentAlignment = Alignment.Center
        ) { Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(subtitle, color = TextSecondary, fontSize = 13.sp, maxLines = 1)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TrackList(
    tracks: List<Track>,
    sourceLabel: String,
    emptyTitle: String,
    emptyBody: String,
    viewModel: MainViewModel,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions,
    onExport: ((List<Track>) -> Unit)? = null
) {
    if (tracks.isEmpty()) {
        EmptyState(emptyTitle, emptyBody)
        return
    }
    val tagMap = com.hybris.app.ui.components.LocalTrackTags.current
    var filter by rememberTagFilter(sourceLabel)
    val visible = remember(tracks, tagMap, filter) { filter.apply(tracks) { tagMap[it.id].orEmpty() } }
    val available = remember(tracks, tagMap, filter) {
        com.hybris.app.data.tags.TagFilter.available(tracks.map { tagMap[it.id].orEmpty() }, filter)
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        stickyHeader(key = "tag_filter") {
            TagFilterBar(available, filter, visible.size, tracks.size) { filter = it }
        }
        filteredTracks(visible, sourceLabel, filter, viewModel, currentId, downloading, actions, onExport = onExport)
    }
}

/**
 * I tuoi file: cartelle seguite e file singoli dal telefono. Le cartelle si rileggono a ogni
 * avvio (file nuovi dentro, spariti fuori); i file restano finché non li togli.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PersonalFilesSection(
    viewModel: MainViewModel,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions
) {
    val tracks by viewModel.personalTracks.collectAsStateWithLifecycle()
    val index by viewModel.personalIndex.collectAsStateWithLifecycle()
    val scanning by viewModel.personalScanning.collectAsStateWithLifecycle()
    val pickFolder = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri -> if (uri != null) viewModel.addPersonalFolder(uri) }
    val pickFiles = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) viewModel.addPersonalFiles(uris) }
    var removing by remember { mutableStateOf<com.hybris.app.data.personal.PersonalFiles.Source?>(null) }
    val tagMap = com.hybris.app.ui.components.LocalTrackTags.current
    var filter by rememberTagFilter("personal_files")
    val visible = remember(tracks, tagMap, filter) { filter.apply(tracks) { tagMap[it.id].orEmpty() } }

    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        item(key = "personal_add") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.OutlinedButton(onClick = { pickFolder.launch(null) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Cartella"), color = Color.White)
                }
                androidx.compose.material3.OutlinedButton(onClick = { pickFiles.launch(arrayOf("audio/*")) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("File"), color = Color.White)
                }
                IconButton(onClick = viewModel::rescanPersonal, enabled = !scanning && index.sources.isNotEmpty()) {
                    if (scanning) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Accent)
                    else Icon(Icons.Outlined.Refresh, contentDescription = tr("Rileggi le cartelle"), tint = Color.White)
                }
            }
        }
        items(index.sources, key = { "src-" + it.uri }) { src ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (src.folder) Icons.Outlined.Folder else Icons.Outlined.AudioFile,
                    contentDescription = null, tint = TextSecondary, modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                val count = index.entries.count { it.source == src.uri }
                Text(
                    if (src.folder) "${src.name} • ${countLabel(count)}" else src.name,
                    color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { removing = src }) {
                    Icon(Icons.Outlined.Close, contentDescription = tr("Togli {0}", src.name), tint = TextSecondary)
                }
            }
        }
        if (tracks.isEmpty()) {
            item(key = "personal_empty") {
                EmptyState(
                    if (scanning) tr("Lettura dei file…") else tr("Nessun file"),
                    tr("Aggiungi una cartella di musica o dei file audio dal telefono (MP3, FLAC, M4A, OGG, WAV…). Puoi metterli nelle playlist e nei preferiti come gli altri brani.")
                )
            }
        } else {
            stickyHeader(key = "tag_filter") {
                val available = remember(tracks, tagMap, filter) {
                    com.hybris.app.data.tags.TagFilter.available(tracks.map { tagMap[it.id].orEmpty() }, filter)
                }
                TagFilterBar(available, filter, visible.size, tracks.size) { filter = it }
            }
            filteredTracks(visible, tr("I tuoi file"), filter, viewModel, currentId, downloading, actions)
        }
    }

    removing?.let { src ->
        com.hybris.app.ui.components.GlassAlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(tr("Togliere \"{0}\"?", src.name)) },
            text = { Text(tr("I file sul telefono non vengono cancellati. Nelle playlist restano grigi finché non li aggiungi di nuovo.")) },
            confirmButton = {
                TextButton(onClick = { viewModel.removePersonalSource(src); removing = null }) { Text(tr("Togli"), color = Accent) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(tr("Annulla"), color = Color.White) } }
        )
    }
}

/**
 * Pulsanti e righe della lista già filtrata: Riproduci, Casuale e il tocco su un brano
 * mettono in coda solo i brani visibili.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun androidx.compose.foundation.lazy.LazyListScope.filteredTracks(
    visible: List<Track>,
    sourceLabel: String,
    filter: com.hybris.app.data.tags.TagFilter,
    viewModel: MainViewModel,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions,
    selection: Set<String>? = null,
    onToggleSelect: (Track) -> Unit = {},
    onExport: ((List<Track>) -> Unit)? = null
) {
    if (visible.isEmpty()) {
        item(key = "no_match") { EmptyState(tr("Nessun brano con questi tag"), tr("Cambia i filtri o tocca Azzera.")) }
        return
    }
    if (selection != null) {
        itemsIndexed(visible, key = { _, t -> t.id }) { _, track ->
            TrackRow(track, track.id == currentId, track.id in downloading, actions, selected = track.id in selection) {
                onToggleSelect(track)
            }
        }
        return
    }
    val filtered = filter.isActive
    val label = if (filtered) "$sourceLabel · ${filter.describe()}" else sourceLabel
    item(key = "play_buttons") {
        val player by viewModel.player.collectAsStateWithLifecycle()
        PlayButtonsRow(
            onPlay = { viewModel.playTracks(visible, 0, label, filtered = filtered) },
            onShuffle = { viewModel.playTracks(visible, 0, label, shuffle = true, filtered = filtered) },
            onSmartShuffle = { viewModel.playSmartShuffle(visible, label, filtered) },
            // Verde solo se lo shuffle intelligente sta suonando proprio questa lista.
            smartActive = player.shuffleMode == ShuffleMode.SMART && player.sourceLabel == label,
            viewModel = viewModel, sourceLabel = label,
            onExport = onExport?.let { e -> { e(visible) } }
        )
    }
    itemsIndexed(visible, key = { _, t -> t.id }) { index, track ->
        TrackRow(track, track.id == currentId, track.id in downloading, actions) {
            viewModel.playTracks(visible, index, label, filtered = filtered)
        }
    }
}

@Composable
internal fun PlayButtonsRow(
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onSmartShuffle: (() -> Unit)? = null,
    smartActive: Boolean = false,
    /** Con questi due i pulsanti mostrano se la lista sta suonando (Pausa) o è in casuale. */
    viewModel: MainViewModel? = null,
    sourceLabel: String? = null,
    /** Libreria › Offline: esporta i brani scaricati in una cartella. */
    onExport: (() -> Unit)? = null
) {
    val state = if (viewModel != null && sourceLabel != null) rememberListPlayback(viewModel, sourceLabel) else ListPlayback(false, false, false)
    val shuffleColor by androidx.compose.animation.animateColorAsState(
        if (state.shuffled && !smartActive) Accent else Color.White, androidx.compose.animation.core.tween(200), label = "shuffle-color"
    )
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Button(
            onClick = { if (state.mine && viewModel != null) viewModel.togglePlayPause() else onPlay() },
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = com.hybris.app.ui.theme.OnAccent)
        ) {
            androidx.compose.animation.AnimatedContent(state.playing, label = "list-play") { playing ->
                androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (playing) tr("Pausa") else tr("Riproduci"), fontWeight = FontWeight.Bold)
                }
            }
        }
        OutlinedButton(
            onClick = { if (state.mine && viewModel != null && !smartActive) viewModel.setNormalShuffle(!state.shuffled) else onShuffle() },
            border = androidx.compose.foundation.BorderStroke(1.dp, if (state.shuffled && !smartActive) Accent else TextSecondary)
        ) {
            Icon(com.hybris.app.ui.components.ShuffleGlyph, null, tint = shuffleColor)
            Spacer(Modifier.width(6.dp))
            Text(tr("Casuale"), color = shuffleColor)
        }
        if (onSmartShuffle != null) {
            IconButton(onClick = onSmartShuffle) {
                Icon(
                    Icons.Filled.AutoAwesome,
                    contentDescription = if (smartActive) tr("Shuffle intelligente attivo") else tr("Shuffle intelligente"),
                    tint = if (smartActive) Accent else TextSecondary
                )
            }
        }
        if (onExport != null) {
            IconButton(onClick = onExport) {
                Icon(Icons.Outlined.FileUpload, contentDescription = tr("Esporta i brani scaricati"), tint = TextSecondary)
            }
        }
    }
}

internal fun sourceName(source: String) = when (source) {
    "spotify" -> tr("Da Spotify")
    "youtube" -> tr("Da YouTube")
    else -> tr("Playlist")
}

/** Elenco dei brani rimasti fuori da un'importazione, con il motivo. */
@Composable
internal fun SkippedImportsDialog(
    title: String,
    subtitle: String,
    items: List<com.hybris.app.model.SkippedImport>,
    onDismiss: () -> Unit,
    /** Nasconde per sempre l'elenco di questa playlist (il pulsante sotto il titolo sparisce). */
    onNeverShow: (() -> Unit)? = null
) {
    com.hybris.app.ui.components.GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = Color.White) },
        text = {
            Column {
                Text(subtitle, color = TextSecondary, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    itemsIndexed(items) { _, s ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(s.label, color = Color.White, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(s.reason, color = TextSecondary, fontSize = 12.sp)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK", color = Accent) } },
        dismissButton = onNeverShow?.let { hide ->
            { TextButton(onClick = hide) { Text(tr("Non mostrare più"), color = TextSecondary) } }
        }
    )
}

/** Avanzamento del download di più brani, con annulla. */
@Composable
internal fun BulkDownloadBar(state: BulkDownloadUi, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(AppBackground).padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                tr("Download {0} di {1}", state.done, state.total) + if (state.failed > 0) tr(" · {0} non riusciti", state.failed) else "",
                color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onCancel) { Text(tr("Annulla"), color = Color.White, fontSize = 13.sp) }
        }
        androidx.compose.material3.LinearProgressIndicator(
            progress = { if (state.total == 0) 0f else state.done.toFloat() / state.total },
            color = Accent,
            trackColor = CardSurface,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

// ------------------------------------------------------------------ Impostazioni

// ------------------------------------------------------------------ Dialoghi

@Composable
private fun ImportDialog(
    state: ImportUiState,
    onImport: (String) -> Unit,
    onCancelImport: () -> Unit,
    onEdit: () -> Unit,
    onDismiss: () -> Unit
) {
    var url by rememberSaveable { mutableStateOf("") }
    com.hybris.app.ui.components.GlassAlertDialog(
        onDismissRequest = { if (!state.isImporting) onDismiss() },
        title = { Text(tr("Importa playlist")) },
        text = {
            Column {
                if (!state.isImporting) {
                    Text(tr("Incolla il link di una playlist pubblica YouTube o Spotify."), color = TextSecondary, fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it; onEdit() },
                        singleLine = true,
                        isError = state.error != null,
                        placeholder = { Text("https://…") },
                        leadingIcon = { Icon(Icons.Outlined.Link, null) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (url.isNotBlank()) onImport(url) }),
                        colors = textFieldColors()
                    )
                    state.error?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = Color(0xFFFF8A80), fontSize = 13.sp)
                    }
                } else {
                    val p = state.progress
                    Text(p?.playlistTitle ?: tr("Avvio…"), color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2)
                    Spacer(Modifier.height(10.dp))
                    if (p != null && p.total > 0) {
                        LinearProgressIndicator(
                            progress = { p.processed.toFloat() / p.total },
                            modifier = Modifier.fillMaxWidth(),
                            color = Accent,
                            trackColor = DarkSurface,
                            drawStopIndicator = {}
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(tr("{0}/{1} • trovati {2}", p.processed, p.total, p.matched), color = TextSecondary, fontSize = 13.sp)
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = DarkSurface)
                    }
                    p?.currentTrackLabel?.takeIf { it.isNotBlank() }?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(it, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = {
            if (!state.isImporting) {
                TextButton(onClick = { onImport(url) }, enabled = url.isNotBlank()) {
                    Text(tr("Importa"), color = if (url.isNotBlank()) Accent else TextSecondary)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (state.isImporting) onCancelImport()
                url = ""
                onDismiss()
            }) { Text(if (state.isImporting) tr("Annulla importazione") else tr("Chiudi"), color = Color.White) }
        }
    )
}

@Composable
internal fun TextInputDialog(
    title: String,
    label: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    initial: String = ""
) {
    // Nome già scritto (rinomina): cursore in fondo, non all'inizio.
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(initial.length))) }
    val text = field.text
    com.hybris.app.ui.components.GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = field,
                onValueChange = { field = it },
                singleLine = true,
                label = { Text(label) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onConfirm(text) }),
                colors = textFieldColors()
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) {
                Text(confirmLabel, color = if (text.isNotBlank()) Accent else TextSecondary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Annulla"), color = Color.White) } }
    )
}

@Composable
internal fun AddToPlaylistDialog(
    title: String,
    subtitle: String,
    playlists: List<PlaylistSummary>,
    onPick: (PlaylistSummary) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
    createLabel: String = tr("Crea e aggiungi")
) {
    var newName by rememberSaveable { mutableStateOf("") }
    com.hybris.app.ui.components.GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 1) },
        text = {
            Column {
                Text(subtitle, color = TextSecondary, fontSize = 13.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.height(if (playlists.isEmpty()) 0.dp else 220.dp)) {
                    items(playlists, key = { it.playlist.id }) { summary ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(summary) }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CoverImage(summary.coverUrl, Modifier.size(40.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(summary.playlist.name, color = Color.White, maxLines = 1, modifier = Modifier.scrollIfLong())
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    label = { Text(tr("Nuova playlist")) },
                    colors = textFieldColors()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onCreate(newName) }, enabled = newName.isNotBlank()) {
                Text(createLabel, color = if (newName.isNotBlank()) Accent else TextSecondary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Annulla"), color = Color.White) } }
    )
}

@Composable
internal fun textFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Color.White,
    unfocusedBorderColor = TextSecondary,
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    cursorColor = Accent,
    focusedLabelColor = Color.White,
    unfocusedLabelColor = TextSecondary,
    focusedLeadingIconColor = Color.White,
    unfocusedLeadingIconColor = TextSecondary,
    focusedPlaceholderColor = TextSecondary,
    unfocusedPlaceholderColor = TextSecondary,
    focusedContainerColor = CardSurface,
    unfocusedContainerColor = CardSurface
)

@Composable
internal fun chipColors() = FilterChipDefaults.filterChipColors(
    containerColor = CardSurface,
    labelColor = Color.White,
    selectedContainerColor = Accent,
    selectedLabelColor = com.hybris.app.ui.theme.OnAccent
)

internal fun countLabel(n: Int) = if (n == 1) tr("1 brano") else tr("{0} brani", n)


/**
 * Barra delle schede: capsula di vetro come Apple Music (misure, curvatura e trasparenza),
 * icone e dimensioni come Spotify: a contorno, piene e bianche sulla scheda aperta.
 */
@Composable
private fun GlassTabBar(hazeState: dev.chrisbanes.haze.HazeState, selected: Tab, onSelect: (Tab) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(60.dp)
            .appleGlass(hazeState)
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Tab.entries.forEach { t ->
            val isSel = t == selected
            val color by androidx.compose.animation.animateColorAsState(if (isSel) Accent else Color.White, label = "tabColor")
            // Pillola piu' scura dietro la scheda aperta, come nella barra di Apple Music.
            val pill by androidx.compose.animation.animateColorAsState(if (isSel) Color.Black.copy(alpha = 0.38f) else Color.Transparent, label = "tabPill")
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale by androidx.compose.animation.core.animateFloatAsState(if (pressed) 0.88f else 1f, label = "tabPress")
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(50))
                    .background(pill)
                    .clickable(interactionSource = interaction, indication = null) { onSelect(t) }
                    .graphicsLayer { scaleX = scale; scaleY = scale },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(if (isSel) t.selectedIcon() else t.icon(), contentDescription = t.label, tint = color, modifier = Modifier.size(25.dp))
                Spacer(Modifier.height(2.dp))
                Text(
                    t.label, color = color, fontSize = 10.sp, maxLines = 1,
                    fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium
                )
            }
        }
    }
}

/**
 * Tempi del colore della copertina, condivisi da mini player e tema Adattivo così cambiano
 * insieme: attesa che la copertina sia "ferma" e durata del passaggio di colore.
 */
internal const val MINI_PLAYER_SETTLE_MS = 700L
internal const val MINI_PLAYER_TINT_MS = 1200
