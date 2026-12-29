package com.hybris.app.ui

import androidx.compose.foundation.layout.heightIn
import com.hybris.app.ui.components.DetailHeader
import com.hybris.app.ui.components.DetailList
import com.hybris.app.ui.components.GlassIconButton
import com.hybris.app.ui.components.LocalBarInset
import com.hybris.app.ui.components.HeaderLine
import com.hybris.app.ui.components.HybrisDropdownMenu
import com.hybris.app.ui.components.HybrisMenuItem
import com.hybris.app.ui.components.SearchField
import com.hybris.app.ui.components.appleGlass
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.haze
import com.hybris.app.ui.components.HybrisIcons
import com.hybris.app.ui.theme.pageBackgroundHere
import com.hybris.app.ui.components.scrollIfLong
import com.hybris.app.ui.components.TextButton
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.border
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.data.local.PlaylistSummary
import com.hybris.app.data.playlist.PlaylistSort
import com.hybris.app.data.playlist.PlaylistSortKey
import com.hybris.app.data.playlist.PlaylistSortState
import com.hybris.app.data.playlist.TrackExtra
import com.hybris.app.model.Track
import com.hybris.app.ui.components.CoverImage
import com.hybris.app.ui.components.TrackActions
import com.hybris.app.ui.components.TrackRow
import com.hybris.app.ui.components.formatTime
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.ElevatedSurface
import com.hybris.app.ui.theme.AppBackground
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.Danger
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.hybris.app.i18n.tr

internal data class PlaylistHeaderInfo(
    val count: String,
    val duration: String?,
    val downloaded: String?,
    val source: String?
)

internal fun playlistHeaderInfo(tracks: List<Track>, source: String): PlaylistHeaderInfo {
    val seconds = tracks.sumOf { it.durationSec.coerceAtLeast(0L) }
    val duration = if (seconds <= 0) null else {
        val time = if (seconds < 60) tr("{0} s", seconds)
        else tr("{0} h {1} min", seconds / 3600, seconds / 60 % 60)
        if (tracks.any { it.durationSec <= 0 }) tr("circa {0}", time) else time
    }
    val offline = tracks.count { it.isOffline }
    return PlaylistHeaderInfo(
        countLabel(tracks.size), duration,
        when (offline) {
            0 -> null
            1 -> tr("1 scaricato")
            else -> tr("{0} scaricati", offline)
        },
        if (source == "spotify" || source == "youtube") sourceName(source) else null
    )
}

private enum class PickMode { ADD, MOVE }

/**
 * Pagina di una playlist: ordina, cerca, scorrimento rapido, modifica (tasto meno e
 * "Aggiungi brani") e selezione con tutte le azioni.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlaylistDetailScreen(
    viewModel: MainViewModel,
    summary: PlaylistSummary,
    playlists: List<PlaylistSummary>,
    currentId: String?,
    downloading: Set<String>,
    actions: TrackActions,
    onBack: () -> Unit
) {
    val playlistId = summary.playlist.id
    val name = summary.playlist.name
    val tracks by remember(playlistId) { viewModel.playlistTracks(playlistId) }
        .collectAsStateWithLifecycle(initialValue = null)
    val all = tracks.orEmpty()
    val metaRows by remember(playlistId) { viewModel.playlistMeta(playlistId) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val extras = remember(metaRows) { metaRows.associate { it.trackId to TrackExtra(it.album, it.year) } }
    val metaProgress by viewModel.metaProgress.collectAsStateWithLifecycle()
    val lastRemoved by viewModel.lastRemoved.collectAsStateWithLifecycle()
    val undo = lastRemoved?.takeIf { it.playlistId == playlistId }
    val bulk by viewModel.bulkDownload.collectAsStateWithLifecycle()
    val tagMap = com.hybris.app.ui.components.LocalTrackTags.current

    // Ordinamento ricordato per ogni playlist, anche uscendo dalla schermata o chiudendo l'app.
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var sort by remember(playlistId) {
        mutableStateOf(com.hybris.app.data.playlist.PlaylistSortStore.load(appContext, playlistId))
    }
    LaunchedEffect(playlistId, sort) { com.hybris.app.data.playlist.PlaylistSortStore.save(appContext, playlistId, sort) }
    var query by rememberSaveable(playlistId) { mutableStateOf("") }
    var searchOpen by rememberSaveable(playlistId) { mutableStateOf(false) }
    var editMode by rememberSaveable(playlistId) { mutableStateOf(false) }
    var filter by rememberTagFilter("playlist_$playlistId")
    var selection by rememberSaveable(playlistId, saver = listSaver<MutableState<Set<String>?>, String>(
        save = { s -> s.value?.let { listOf("on") + it } ?: emptyList() },
        restore = { l -> mutableStateOf(if (l.isEmpty()) null else l.drop(1).toSet()) }
    )) { mutableStateOf<Set<String>?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var pickMode by remember { mutableStateOf<PickMode?>(null) }
    var bulkTags by remember { mutableStateOf(false) }
    var addTracksOpen by rememberSaveable(playlistId) { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var coverMenu by remember { mutableStateOf(false) }
    val uid = summary.playlist.uid
    val pickCover = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null && uid.isNotBlank()) viewModel.setPlaylistCover(uid, uri) }
    var menu by remember { mutableStateOf(false) }
    // I tre puntini della riga fissa: stesse voci di quelli in testata.
    var barMenu by remember { mutableStateOf(false) }
    fun closeMenus() {
        menu = false
        barMenu = false
    }
    val focusManager = LocalFocusManager.current
    fun chooseCover() {
        coverMenu = false
        closeMenus()
        pickCover.launch(androidx.activity.result.PickVisualMediaRequest(
            androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
        ))
    }
    fun resetCover() {
        coverMenu = false
        closeMenus()
        viewModel.clearPlaylistCover(uid)
    }
    val customCover = summary.coverUrl?.startsWith("file://") == true

    val tagFiltered = remember(all, tagMap, filter) { filter.apply(all) { tagMap[it.id].orEmpty() } }
    val available = remember(all, tagMap, filter) {
        com.hybris.app.data.tags.TagFilter.available(all.map { tagMap[it.id].orEmpty() }, filter)
    }
    val visible = remember(tagFiltered, query, sort, extras, tagMap) {
        PlaylistSort.sort(PlaylistSort.filter(tagFiltered, query, extras), sort, extras, tagMap)
    }
    val chosen = selection?.let { sel -> visible.filter { it.id in sel } }.orEmpty()
    val filtered = filter.isActive || query.isNotBlank()

    // Durate a 0:00 (brani aggiunti dalla ricerca "Tutto"): si correggono all'apertura.
    LaunchedEffect(playlistId, tracks != null) { if (all.isNotEmpty()) viewModel.fetchTrackMeta(all, all = false) }
    // Album e date servono solo a questi due ordinamenti: si leggono quando si sceglie uno dei due.
    LaunchedEffect(sort.key, all.size) { if (sort.key.needsMeta && all.isNotEmpty()) viewModel.fetchTrackMeta(all, all = true) }
    DisposableEffect(playlistId) { onDispose { viewModel.forgetUndo() } }
    BackHandler(enabled = selection != null || editMode || searchOpen) {
        when {
            selection != null -> selection = null
            editMode -> editMode = false
            else -> { searchOpen = false; query = "" }
        }
    }

    val skipped = rememberSkipped(viewModel, playlistId)
    val listState = rememberLazyListState()
    // Modifica: i brani si vedono nell'ordine manuale (quello salvato), senza filtri né ricerca,
    // e si trascinano. L'ordine scelto per la visione normale torna uscendo dalla modifica.
    val reorder = rememberTrackReorder(all, listState) { ids -> viewModel.reorderPlaylistTracks(playlistId, ids) }
    val showPlay = selection == null && !editMode && visible.isNotEmpty()
    // Prima dei brani: testata, comandi aggiuntivi, controlli fissi e riproduzione se visibile.
    val shortScreen = LocalConfiguration.current.screenHeightDp < SHORT_SCREEN
    val lead = 3 + (if (showPlay) 1 else 0) + if (shortScreen) 1 else 0
    val selectionGlass = remember { HazeState() }
    val inset = LocalBarInset.current
    var barHeight by remember { mutableIntStateOf(0) }
    var controlsHeight by remember { mutableIntStateOf(0) }
    val extra = if (selection != null) with(LocalDensity.current) { barHeight.toDp() } else 0.dp
    val scrollTracks = if (editMode) reorder.items else visible
    val lang = com.hybris.app.i18n.I18n.lang
    val info = remember(all, summary.playlist.source, lang) { playlistHeaderInfo(all, summary.playlist.source) }
    // I tre puntini in testata escono dallo schermo dopo circa la loro altezza di scorrimento.
    val topBarPx = with(LocalDensity.current) { 52.dp.roundToPx() }
    val headerMenuGone by remember(listState, topBarPx) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > topBarPx }
    }
    val menuItems: @Composable () -> Unit = {
        HybrisMenuItem(HybrisIcons.PlaylistAdd, tr("Aggiungi brani")) {
            closeMenus()
            addTracksOpen = true
        }
        HybrisMenuItem(HybrisIcons.Drag, tr("Modifica e riordina")) {
            closeMenus()
            editMode = !editMode
            selection = null
        }
        if (all.isNotEmpty()) HybrisMenuItem(HybrisIcons.Select, tr("Seleziona brani")) {
            closeMenus()
            editMode = false
            // La tastiera della ricerca coprirebbe la barra della selezione.
            focusManager.clearFocus()
            selection = if (selection == null) emptySet() else null
        }
        HybrisMenuItem(HybrisIcons.Edit, tr("Rinomina playlist")) {
            closeMenus()
            renameOpen = true
        }
        HybrisMenuItem(HybrisIcons.Image, tr("Cambia copertina"), onClick = ::chooseCover)
        if (customCover) HybrisMenuItem(
            HybrisIcons.Restore, tr("Usa la copertina del primo brano"), onClick = ::resetCover
        )
        if (all.any { !it.isOffline }) HybrisMenuItem(HybrisIcons.Download, tr("Scarica tutto")) {
            closeMenus()
            viewModel.downloadTracks(all)
        }
        HybrisMenuItem(HybrisIcons.Delete, tr("Elimina playlist"), danger = true) {
            closeMenus()
            confirmDelete = true
        }
    }

    Box(Modifier.fillMaxSize()) {
        DetailList(
            cover = summary.coverUrl, state = listState, headerKey = "top",
            bottom = inset + 16.dp + extra,
            listModifier = when {
                editMode && !tracks.isNullOrEmpty() -> reorder.gestures
                selection != null -> Modifier.haze(selectionGlass)
                else -> Modifier
            },
            header = { glass ->
                DetailHeader(
                    name, summary.coverUrl, glass, onBack,
                    onTitle = { renameOpen = true }, onCover = { coverMenu = true },
                    coverMenu = {
                        HybrisDropdownMenu(coverMenu, { coverMenu = false }) {
                            HybrisMenuItem(HybrisIcons.Image, tr("Scegli un'immagine"), onClick = ::chooseCover)
                            if (customCover) HybrisMenuItem(
                                HybrisIcons.Restore, tr("Usa la copertina del primo brano"), onClick = ::resetCover
                            )
                        }
                    },
                    actions = {
                        if (all.isNotEmpty()) {
                            GlassIconButton(glass, HybrisIcons.Search, tr("Cerca nella playlist"), searchOpen) {
                                searchOpen = !searchOpen
                                if (!searchOpen) query = ""
                            }
                            Spacer(Modifier.width(4.dp))
                        }
                        Box {
                            GlassIconButton(glass, HybrisIcons.More, tr("Altre azioni")) { menu = true }
                            HybrisDropdownMenu(menu, { menu = false }) {
                                menuItems()
                            }
                        }
                    }
                ) {
                    HeaderLine(HybrisIcons.Note, info.count)
                    info.duration?.let { HeaderLine(HybrisIcons.Clock, it) }
                    info.downloaded?.let { HeaderLine(HybrisIcons.DownloadDone, it) }
                    info.source?.let { HeaderLine(HybrisIcons.Link, it) }
                }
            }
        ) {
            item(key = "header") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    skipped.Button()
                    if (tracks != null && all.isEmpty()) AddToThisPlaylistButton { addTracksOpen = true }
                }
            }
            val search: @Composable () -> Unit = {
                if (searchOpen) PlaylistSearchField(query) { query = it }
            }
            // In orizzontale la ricerca aperta ruberebbe troppo spazio: lì scorre via. La riga con
            // ordine, tag e menu resta fissa insieme a download, «Annulla» e barra di modifica.
            if (shortScreen) item(key = "search") { Column { search() } }
            stickyHeader(key = "controls") {
                // pointerInput: un tocco nel vuoto non deve arrivare al brano che scorre sotto.
                Column(Modifier.onSizeChanged { controlsHeight = it.height }.pageBackgroundHere().pointerInput(Unit) {}) {
                    if (!shortScreen) search()
                    if (all.isNotEmpty()) {
                        TagFilterBar(available, filter, tagFiltered.size, all.size, showCount = false, leading = {
                            SortRow(sort, metaProgress, if (filtered) visible.size else null, all.size) { sort = sort.tap(it) }
                        }, trailing = {
                            AnimatedVisibility(headerMenuGone && selection == null && !editMode) {
                                Box {
                                    IconButton(onClick = { barMenu = true }) {
                                        Icon(HybrisIcons.More, tr("Altre azioni"), tint = TextPrimary, modifier = Modifier.size(22.dp))
                                    }
                                    HybrisDropdownMenu(barMenu, { barMenu = false }) { menuItems() }
                                }
                            }
                        }) { filter = it }
                    }
                    bulk?.let { BulkDownloadBar(it, viewModel::cancelBulkDownload) }
                    undo?.let { UndoBar(it.label, viewModel::undoRemove, viewModel::forgetUndo) }
                    if (editMode) EditBar(onAdd = { addTracksOpen = true }, onDone = { editMode = false })
                }
            }
            when {
                tracks == null -> Unit
                all.isEmpty() -> item(key = "empty") {
                    EmptyState(tr("Playlist vuota"), tr("Tocca \"Aggiungi a questa playlist\" qui sopra."))
                }
                editMode -> itemsIndexed(reorder.items, key = { _, t -> t.id }) { _, track ->
                    val dragging = track.id == reorder.draggingId
                    Box(
                        Modifier
                            .zIndex(if (dragging) 1f else 0f)
                            .graphicsLayer {
                                translationY = if (dragging) reorder.dragOffset else 0f
                                shadowElevation = if (dragging) 16f else 0f
                                scaleX = if (dragging) 1.02f else 1f
                                scaleY = if (dragging) 1.02f else 1f
                            }
                            // Trascinata passa sopra le altre: senza fondo i testi si sovrapporrebbero.
                            .then(if (dragging) Modifier.background(ElevatedSurface) else Modifier)
                            .semantics {
                                customActions = listOf(
                                    CustomAccessibilityAction(tr("Sposta su")) { reorder.move(track.id, -1); true },
                                    CustomAccessibilityAction(tr("Sposta giù")) { reorder.move(track.id, 1); true }
                                )
                            }
                    ) {
                        TrackRow(
                            track, track.id == currentId, track.id in downloading, actions,
                            onRemove = { viewModel.removeTracksFromPlaylist(playlistId, listOf(track)) },
                            showHandle = true
                        ) {}
                    }
                }
                visible.isEmpty() -> item(key = "no_match") {
                    EmptyState(tr("Nessun brano trovato"), if (query.isNotBlank()) tr("Nessun titolo, artista o album contiene \"{0}\".", query) else tr("Cambia i filtri o tocca Azzera."))
                }
                else -> {
                    val label = if (filtered) "$name · ${if (query.isNotBlank()) "\"$query\"" else filter.describe()}" else name
                    if (showPlay) item(key = "play") {
                        val player by viewModel.player.collectAsStateWithLifecycle()
                        PlaybackActions(
                            onPlay = { viewModel.playTracks(visible, 0, label, filtered = filtered) },
                            onShuffle = { viewModel.playTracks(visible, 0, label, shuffle = true, filtered = filtered) },
                            onSmartShuffle = { viewModel.playSmartShuffle(visible, label, filtered) },
                            smartActive = player.shuffleMode == ShuffleMode.SMART && player.sourceLabel == label,
                            viewModel = viewModel, sourceLabel = label
                        )
                    }
                    itemsIndexed(visible, key = { _, t -> t.id }) { index, track ->
                        val sel = selection
                        Box(Modifier.animateItem()) {
                            when {
                                sel != null -> TrackRow(track, track.id == currentId, track.id in downloading, actions, selected = track.id in sel) {
                                    selection = if (track.id in sel) sel - track.id else sel + track.id
                                }
                                editMode -> TrackRow(
                                    track, track.id == currentId, track.id in downloading, actions,
                                    onRemove = { viewModel.removeTracksFromPlaylist(playlistId, listOf(track)) }
                                ) {}
                                else -> TrackRow(track, track.id == currentId, track.id in downloading, actions) {
                                    viewModel.playTracks(visible, index, label, filtered = filtered)
                                }
                            }
                        }
                    }
                }
            }
            if (tracks != null && selection == null && !filtered) item(key = "suggested") {
                SuggestedTracks(viewModel, all) { viewModel.addTracksToPlaylist(playlistId, name, listOf(it), quiet = true) }
            }
        }
        FastScroller(
            state = listState,
            lead = lead,
            count = scrollTracks.size,
            controls = with(LocalDensity.current) { controlsHeight.toDp() },
            label = { i -> scrollTracks.getOrNull(i)?.let { PlaylistSort.groupLabel(it, sort.key, extras, tagMap) } },
            modifier = Modifier.align(Alignment.TopEnd).padding(bottom = inset + extra)
        )
        AnimatedVisibility(
            visible = selection != null,
            enter = slideInVertically(spring(stiffness = 400f)) { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = inset + 8.dp)
        ) {
            val allFav = chosen.isNotEmpty() && chosen.all { it.isFavorite }
            PlaylistSelectionBar(
                glass = selectionGlass,
                modifier = Modifier.onSizeChanged { barHeight = it.height },
                selected = chosen.size,
                total = visible.size,
                allFavorite = allFav,
                onAll = { selection = visible.map { it.id }.toSet() },
                onNone = { selection = emptySet() },
                onClose = { selection = null },
                onAction = { action ->
                    val list = chosen
                    when (action) {
                        BulkAction.PLAY -> viewModel.playTracks(list, 0, name, filtered = true)
                        BulkAction.PLAY_NEXT -> viewModel.playNextAll(list)
                        BulkAction.QUEUE -> viewModel.addAllToQueue(list)
                        BulkAction.DOWNLOAD -> viewModel.downloadTracks(list)
                        BulkAction.ADD_TO -> { pickMode = PickMode.ADD; return@PlaylistSelectionBar }
                        BulkAction.MOVE_TO -> { pickMode = PickMode.MOVE; return@PlaylistSelectionBar }
                        BulkAction.FAVORITE -> viewModel.setFavorites(list, !allFav)
                        BulkAction.TAG -> { bulkTags = true; return@PlaylistSelectionBar }
                        BulkAction.REMOVE -> viewModel.removeTracksFromPlaylist(playlistId, list)
                    }
                    selection = null
                }
            )
        }
    }

    skipped.Dialog()

    if (addTracksOpen) {
        AddTracksDialog(
            viewModel = viewModel,
            playlistName = name,
            present = remember(all) { all.map { it.id }.toHashSet() },
            tracks = all,
            onAdd = { viewModel.addTracksToPlaylist(playlistId, name, listOf(it), quiet = true) },
            onRemove = { viewModel.removeTracksFromPlaylist(playlistId, listOf(it)) },
            onDismiss = { addTracksOpen = false }
        )
    }

    pickMode?.let { mode ->
        val targets = playlists.filter { it.playlist.id != playlistId }
        AddToPlaylistDialog(
            title = if (mode == PickMode.MOVE) tr("Sposta in playlist") else tr("Aggiungi a playlist"),
            subtitle = countLabel(chosen.size),
            playlists = targets,
            createLabel = if (mode == PickMode.MOVE) tr("Crea e sposta") else tr("Crea e aggiungi"),
            onPick = { target ->
                if (mode == PickMode.MOVE) viewModel.moveTracks(playlistId, target.playlist.id, target.playlist.name, chosen)
                else viewModel.addTracksToPlaylist(target.playlist.id, target.playlist.name, chosen)
                pickMode = null
                selection = null
            },
            onCreate = { newName ->
                viewModel.createPlaylistWith(newName, chosen, moveFrom = if (mode == PickMode.MOVE) playlistId else null)
                pickMode = null
                selection = null
            },
            onDismiss = { pickMode = null }
        )
    }

    if (bulkTags) {
        TextInputDialog(
            title = tr("Tag per {0}", countLabel(chosen.size)),
            label = tr("Es. #corsa #chill"),
            confirmLabel = tr("Aggiungi"),
            onConfirm = {
                viewModel.addTagsToMany(chosen, it)
                bulkTags = false
                selection = null
            },
            onDismiss = { bulkTags = false }
        )
    }

    if (renameOpen) {
        TextInputDialog(
            title = tr("Rinomina playlist"),
            label = tr("Nome"),
            confirmLabel = tr("Rinomina"),
            initial = name,
            onConfirm = {
                viewModel.renamePlaylist(playlistId, it)
                renameOpen = false
            },
            onDismiss = { renameOpen = false }
        )
    }

    if (confirmDelete) {
        com.hybris.app.ui.components.GlassAlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(tr("Eliminare la playlist?")) },
            text = { Text(tr("\"{0}\" verrà rimossa. I brani scaricati e i preferiti restano.", name)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onBack()
                    viewModel.deletePlaylist(playlistId)
                }) { Text(tr("Elimina"), color = Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("Annulla"), color = TextPrimary) } },
        )
    }
}

/** Brani rimasti fuori dall'importazione: pulsante sotto il titolo e finestra con l'elenco. */
private class SkippedState(
    val items: List<com.hybris.app.model.SkippedImport>,
    val show: MutableState<Boolean>,
    val onHide: () -> Unit
) {
    @Composable
    fun Button() {
        if (items.isEmpty()) return
        TextButton(onClick = { show.value = true }) {
            Text(tr("{0} · Vedi quali", com.hybris.app.model.skippedTitle(items)), color = Accent, fontSize = 13.sp)
        }
    }

    @Composable
    fun Dialog() {
        if (!show.value || items.isEmpty()) return
        SkippedImportsDialog(
            title = com.hybris.app.model.skippedTitle(items),
            subtitle = tr("Rimasti fuori quando hai importato la playlist."),
            items = items,
            onDismiss = { show.value = false },
            onNeverShow = { show.value = false; onHide() }
        )
    }
}

@Composable
private fun rememberSkipped(viewModel: MainViewModel, playlistId: Long): SkippedState {
    val saved by androidx.compose.runtime.produceState(emptyList<com.hybris.app.model.SkippedImport>(), playlistId) {
        value = viewModel.skippedImportsFor(playlistId)
    }
    var hidden by rememberSaveable(playlistId) { mutableStateOf(false) }
    val show = rememberSaveable(playlistId) { mutableStateOf(false) }
    return SkippedState(if (hidden) emptyList() else saved, show) {
        hidden = true
        viewModel.hideSkippedImports(playlistId)
    }
}

@Composable
private fun PlaylistSearchField(query: String, onChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    // Solo all'apertura: ruotando il telefono la tastiera non deve tornare da sola.
    var focused by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!focused) { focus.requestFocus(); focused = true } }
    SearchField(
        query, onChange, tr("Cerca titolo, artista o album"), onSearch = { focusManager.clearFocus() },
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).focusRequester(focus)
    )
}

@Composable
private fun SortRow(
    sort: PlaylistSortState,
    progress: Pair<Int, Int>?,
    shown: Int?,
    total: Int,
    onPick: (PlaylistSortKey) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1.5f)) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).clickable { open = true }.padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(HybrisIcons.Sort, null, tint = TextPrimary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    sort.key.label, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f, fill = false), maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    if (sort.descending) HybrisIcons.ArrowDown else HybrisIcons.ArrowUp,
                    if (sort.descending) tr("Decrescente") else tr("Crescente"), tint = Accent, modifier = Modifier.size(16.dp)
                )
            }
            HybrisDropdownMenu(open, { open = false }) {
                Text(
                    tr("Ordina per"), color = TextSecondary, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
                PlaylistSortKey.entries.forEach { k ->
                    val current = k == sort.key
                    val icon = when (k) {
                        PlaylistSortKey.ADDED -> HybrisIcons.History
                        PlaylistSortKey.TITLE -> HybrisIcons.Note
                        PlaylistSortKey.ARTIST -> HybrisIcons.Person
                        PlaylistSortKey.ALBUM -> HybrisIcons.Disc
                        PlaylistSortKey.RELEASE -> HybrisIcons.Clock
                        PlaylistSortKey.TAG -> HybrisIcons.Tag
                    }
                    HybrisMenuItem(
                        icon, k.label,
                        trailingIcon = if (current) {
                            { Icon(if (sort.descending) HybrisIcons.ArrowDown else HybrisIcons.ArrowUp, tr("Inverti"), tint = Accent) }
                        } else null,
                        onClick = { onPick(k); if (!current) open = false }
                    )
                }
            }
        }
        if (progress != null) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Accent)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            when {
                progress != null -> tr("Album e date {0}/{1}", progress.first, progress.second)
                shown != null -> tr("{0} di {1}", shown, countLabel(total))
                else -> countLabel(total)
            },
            color = TextSecondary, fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun UndoBar(label: String, onUndo: () -> Unit, onClose: () -> Unit) {
    Surface(
        color = CardSurface, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = TextPrimary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = onUndo) { Text(tr("Annulla"), color = Accent, fontWeight = FontWeight.Bold) }
            IconButton(onClick = onClose) { Icon(HybrisIcons.Close, tr("Chiudi"), tint = TextSecondary, modifier = Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun EditBar(onAdd: () -> Unit, onDone: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(20.dp)).background(CardSurface).padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable(role = Role.Button, onClick = onAdd).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(HybrisIcons.AddCircle, null, tint = Accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("Aggiungi brani"), color = Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = onDone) { Text(tr("Fine"), color = TextPrimary, fontWeight = FontWeight.Bold) }
        }
        Text(tr("Tocca − per togliere, trascina per spostare"), color = TextSecondary, fontSize = 12.sp)
    }
}

private enum class BulkAction { PLAY, PLAY_NEXT, QUEUE, DOWNLOAD, ADD_TO, MOVE_TO, FAVORITE, TAG, REMOVE }

/** Barra della selezione: quanti brani, tutti/nessuno e tutte le azioni. */
@Composable
private fun PlaylistSelectionBar(
    glass: HazeState,
    modifier: Modifier,
    selected: Int,
    total: Int,
    allFavorite: Boolean,
    onAll: () -> Unit,
    onNone: () -> Unit,
    onClose: () -> Unit,
    onAction: (BulkAction) -> Unit
) {
    val config = LocalConfiguration.current
    val enabled = selected > 0
    val actions = listOf(
        ListAction(HybrisIcons.Play, tr("Riproduci")) { onAction(BulkAction.PLAY) },
        ListAction(HybrisIcons.PlayNext, tr("Riproduci dopo")) { onAction(BulkAction.PLAY_NEXT) },
        ListAction(HybrisIcons.Queue, tr("In coda")) { onAction(BulkAction.QUEUE) },
        ListAction(HybrisIcons.PlaylistAdd, tr("Aggiungi a playlist")) { onAction(BulkAction.ADD_TO) },
        ListAction(HybrisIcons.MoveTo, tr("Sposta")) { onAction(BulkAction.MOVE_TO) },
        ListAction(HybrisIcons.Download, tr("Scarica")) { onAction(BulkAction.DOWNLOAD) },
        ListAction(
            if (allFavorite) HybrisIcons.HeartSolid else HybrisIcons.Heart,
            if (allFavorite) tr("Togli dai preferiti") else tr("Preferiti")
        ) { onAction(BulkAction.FAVORITE) },
        ListAction(HybrisIcons.Tag, tr("Tag")) { onAction(BulkAction.TAG) },
        ListAction(HybrisIcons.RemoveCircle, tr("Rimuovi"), danger = true) { onAction(BulkAction.REMOVE) }
    )
    @Composable fun Action(action: ListAction, icon: Boolean, modifier: Modifier) {
        val tint = when {
            !enabled -> TextSecondary.copy(alpha = 0.5f)
            action.danger -> Danger
            else -> TextPrimary
        }
        Column(
            modifier.clip(RoundedCornerShape(14.dp))
                .clickable(enabled = enabled, role = Role.Button, onClick = action.onClick)
                .padding(vertical = if (icon) 12.dp else 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(action.icon, if (icon) action.label else null, tint = tint, modifier = Modifier.size(24.dp))
            if (icon) return@Column
            Spacer(Modifier.height(4.dp))
            Text(
                action.label, color = tint, fontSize = 12.sp, lineHeight = 15.sp, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
    }
    @Composable fun Count(modifier: Modifier, size: Int, lines: Int) = Text(
        tr("{0} di {1}", selected, countLabel(total)), color = TextPrimary, fontSize = size.sp,
        fontWeight = FontWeight.Bold, modifier = modifier, maxLines = lines, overflow = TextOverflow.Ellipsis
    )
    @Composable fun ToggleAll(modifier: Modifier) = TextButton(onClick = if (selected == total) onNone else onAll, modifier = modifier) {
        Text(if (selected == total) tr("Nessuno") else tr("Seleziona tutti"), color = Accent, fontWeight = FontWeight.Bold)
    }
    if (config.screenHeightDp < SHORT_SCREEN && config.screenWidthDp >= 600) {
        // Telefono in orizzontale: una riga di sole icone, o dell'elenco non resterebbe niente.
        Row(
            modifier.fillMaxWidth().padding(horizontal = 12.dp).appleGlass(glass, RoundedCornerShape(24.dp))
                .pointerInput(Unit) {}.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) { Icon(HybrisIcons.Close, tr("Fine selezione"), tint = TextPrimary) }
            Count(Modifier.widthIn(max = 130.dp), 14, 1)
            Spacer(Modifier.width(8.dp))
            BoxWithConstraints(Modifier.weight(1f)) {
                // Mai più stretti di 48 dp: se non ci stanno, la fila scorre.
                val each = maxOf(48.dp, maxWidth / actions.size)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    actions.forEach { Action(it, icon = true, Modifier.width(each)) }
                }
            }
            ToggleAll(Modifier.widthIn(max = 150.dp))
        }
        return
    }
    val perRow = when {
        // Con il carattere grande le parole lunghe si spezzerebbero.
        LocalDensity.current.fontScale > 1.3f -> if (config.screenWidthDp >= 600) 5 else 3
        config.screenWidthDp >= 600 -> actions.size
        else -> 5
    }
    Column(
        modifier.fillMaxWidth().padding(horizontal = 12.dp)
            .heightIn(max = ((config.screenHeightDp.dp - LocalBarInset.current) * 0.5f).coerceAtLeast(64.dp))
            .appleGlass(glass, RoundedCornerShape(24.dp))
            .verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(HybrisIcons.Close, tr("Fine selezione"), tint = TextPrimary) }
            Count(Modifier.weight(1f), 16, 2)
            ToggleAll(Modifier.widthIn(max = config.screenWidthDp.dp * 0.48f))
        }
        actions.chunked(perRow).forEach { group ->
            Row(Modifier.fillMaxWidth()) { group.forEach { Action(it, icon = false, Modifier.weight(1f)) } }
        }
    }
}

/**
 * Barra di scorrimento rapido come su Spotify: compare mentre si scorre (e per poco dopo),
 * si trascina per saltare in un punto della lista e mostra il gruppo (lettera, album, anno…).
 * Solo il cursore riceve i tocchi: i pulsanti delle righe sotto restano usabili.
 */
@Composable
private fun FastScroller(
    state: LazyListState,
    lead: Int,
    count: Int,
    controls: Dp,
    label: (Int) -> String?,
    modifier: Modifier = Modifier
) {
    if (count < FAST_SCROLL_MIN) return
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableFloatStateOf(0f) }
    var recentlyScrolled by remember { mutableStateOf(false) }
    LaunchedEffect(state.isScrollInProgress, dragging) {
        if (state.isScrollInProgress || dragging) recentlyScrolled = true
        else { delay(1_500); recentlyScrolled = false }
    }
    // Si mostra solo quando la lista dei brani è arrivata in cima allo schermo.
    val inTracks by remember(lead) { derivedStateOf { state.firstVisibleItemIndex >= lead - 1 } }
    val shown = (recentlyScrolled && inTracks) || dragging
    val alpha by animateFloatAsState(if (shown) 1f else 0f, label = "fastScrollAlpha")
    val width by animateDpAsState(if (dragging) 8.dp else 5.dp, label = "fastScrollWidth")
    val listFrac by remember(lead, count) {
        derivedStateOf {
            val i = (state.firstVisibleItemIndex - lead).coerceIn(0, count - 1)
            i.toFloat() / (count - 1).coerceAtLeast(1)
        }
    }
    val frac = if (dragging) dragFrac else listFrac

    // Area larga quanto la lista ma senza tocchi propri: li riceve solo il cursore.
    // In orizzontale l'altezza è poca: meno margini e cursore più corto, o non avrebbe corsa.
    val short = LocalConfiguration.current.screenHeightDp < SHORT_SCREEN
    // Il cursore parte sempre sotto i controlli fissi: non deve coprire il tasto dei tag.
    val under = controls + 8.dp
    BoxWithConstraints(modifier.fillMaxSize().padding(top = if (short) under else maxOf(140.dp, under), bottom = if (short) 8.dp else 24.dp)) {
        val trackPx = constraints.maxHeight.toFloat()
        val thumbH = if (short) 36.dp else 56.dp
        // Senza corsa ogni tocco salterebbe da un capo all'altro della lista.
        if (maxHeight < thumbH * 2) return@BoxWithConstraints
        val thumbPx = with(density) { thumbH.toPx() }
        val range = (trackPx - thumbPx).coerceAtLeast(1f)
        val top = (frac * range).roundToInt()
        // Posizioni sullo schermo, lette durante il trascinamento (non stato: niente ricomposizioni).
        val coords = remember { CoordsHolder() }
        Box(Modifier.fillMaxSize().onGloballyPositioned { coords.track = it })
        if (dragging) {
            label((dragFrac * (count - 1)).roundToInt())?.let { text ->
                Surface(
                    color = ElevatedSurface, shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.align(Alignment.TopEnd).offset { IntOffset(-with(density) { 40.dp.roundToPx() }, top) }
                ) {
                    Text(
                        text, color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 260.dp).padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }
        if (alpha > 0.01f) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(0, top) }
                    .size(32.dp, thumbH)
                    .graphicsLayer { this.alpha = alpha }
                    .onGloballyPositioned { coords.thumb = it }
                    .pointerInput(count, lead, range) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            val grab = down.position.y
                            dragging = true
                            fun jump(rootY: Float) {
                                val origin = coords.track?.localToRoot(androidx.compose.ui.geometry.Offset.Zero)?.y ?: return
                                dragFrac = ((rootY - origin - grab) / range).coerceIn(0f, 1f)
                                val target = lead + (dragFrac * (count - 1)).roundToInt()
                                scope.launch { state.scrollToItem(target) }
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    change.consume()
                                    jump(coords.thumb?.localToRoot(change.position)?.y ?: break)
                                }
                            } finally {
                                dragging = false
                            }
                        }
                    },
                contentAlignment = Alignment.CenterEnd
            ) {
                Box(
                    Modifier
                        .padding(end = 4.dp)
                        .size(width, thumbH)
                        .clip(RoundedCornerShape(50))
                        .background(if (dragging) Accent else TextPrimary.copy(alpha = 0.55f))
                )
            }
        }
    }
}

private class CoordsHolder {
    var track: LayoutCoordinates? = null
    var thumb: LayoutCoordinates? = null
}

private const val FAST_SCROLL_MIN = 25

/** Sotto questa altezza (dp) lo schermo è un telefono in orizzontale. */
private const val SHORT_SCREEN = 480

/**
 * Aggiunta rapida: si cerca e ogni risultato ha un "+" che aggiunge con un tocco
 * (diventa una spunta; ritoccandola il brano si toglie). Si resta qui per aggiungerne altri.
 */
@Composable
private fun AddTracksDialog(
    viewModel: MainViewModel,
    playlistName: String,
    present: Set<String>,
    tracks: List<Track>,
    onAdd: (Track) -> Unit,
    onRemove: (Track) -> Unit,
    onDismiss: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // Prima di scrivere: brani consigliati in base alla playlist, come su Spotify.
    var suggestions by remember { mutableStateOf<List<Track>>(emptyList()) }
    LaunchedEffect(Unit) { suggestions = runCatching { viewModel.playlistSuggestions(tracks) }.getOrDefault(emptyList()) }
    LaunchedEffect(query) {
        val q = query.trim()
        if (q.length < 2) { results = emptyList(); error = null; return@LaunchedEffect }
        delay(400) // si cerca quando si smette di scrivere
        loading = true
        error = null
        runCatching { viewModel.searchSongs(q) }
            .onSuccess { results = it }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; error = tr("Ricerca non riuscita: controlla la connessione") }
        loading = false
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = AppBackground, modifier = Modifier.fillMaxSize()) {
            Column {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(HybrisIcons.Close, tr("Chiudi"), tint = TextPrimary) }
                    Text(
                        tr("Aggiungi a \"{0}\"", playlistName), color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss) { Text(tr("Fine"), color = Accent, fontWeight = FontWeight.Bold) }
                }
                PlaylistSearchField(query) { query = it }
                when {
                    loading && results.isEmpty() -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Accent)
                    }
                    error != null -> Text(error.orEmpty(), color = Danger, modifier = Modifier.padding(16.dp))
                    query.trim().length < 2 && suggestions.isEmpty() -> Text(
                        tr("Cerca un brano e tocca + per aggiungerlo."), color = TextSecondary, fontSize = 14.sp,
                        modifier = Modifier.padding(16.dp)
                    )
                    query.trim().length < 2 -> Text(
                        tr("Consigliati"), color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)
                    )
                    results.isEmpty() && !loading -> Text(tr("Nessun brano trovato."), color = TextSecondary, modifier = Modifier.padding(16.dp))
                }
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    itemsIndexed(if (query.trim().length < 2) suggestions else results, key = { _, t -> t.id }) { _, t ->
                        val added = t.id in present
                        Row(
                            Modifier.fillMaxWidth().clickable { if (added) onRemove(t) else onAdd(t) }
                                .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CoverImage(t.lowResThumbUrl, Modifier.size(52.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.title, color = TextPrimary, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.scrollIfLong())
                                Text(
                                    if (t.durationSec > 0) "${t.artist} • ${formatTime(t.durationSec * 1000)}" else t.artist,
                                    color = TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { if (added) onRemove(t) else onAdd(t) }) {
                                Icon(
                                    if (added) HybrisIcons.CheckCircleSolid else HybrisIcons.AddCircle,
                                    if (added) tr("Togli {0}", t.title) else tr("Aggiungi {0}", t.title),
                                    tint = if (added) Accent else TextPrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Pulsante sotto il titolo, come "Aggiungi a questa playlist" di Spotify. */
@Composable
private fun AddToThisPlaylistButton(onClick: () -> Unit) {
    Row(
        Modifier
            .clip(androidx.compose.foundation.shape.CircleShape)
            .border(1.dp, TextPrimary.copy(alpha = 0.45f), androidx.compose.foundation.shape.CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(HybrisIcons.AddCircle, null, tint = TextPrimary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(tr("Aggiungi a questa playlist"), color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/**
 * In fondo alla playlist: brani consigliati con un "+" ciascuno (aggiunti, spariscono
 * dall'elenco); "Aggiorna" ne propone altri. Come "Brani consigliati" di Spotify.
 */
@Composable
private fun SuggestedTracks(viewModel: MainViewModel, tracks: List<Track>, onAdd: (Track) -> Unit) {
    var round by remember { mutableIntStateOf(0) }
    var list by remember { mutableStateOf<List<Track>?>(null) }
    // La radio si chiede all'apertura e con "Aggiorna", non a ogni brano aggiunto.
    LaunchedEffect(round, tracks.isEmpty()) {
        if (tracks.isEmpty()) { list = emptyList(); return@LaunchedEffect }
        list = null
        list = runCatching { viewModel.playlistSuggestions(tracks, round) }.getOrDefault(emptyList())
    }
    val present = remember(tracks) { tracks.map { it.id }.toHashSet() }
    val loaded = list
    val shown = loaded?.filter { it.id !in present }?.take(10)
    if (tracks.isEmpty() || (loaded != null && loaded.isEmpty())) return
    Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Brani consigliati"), color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(tr("In base a questa playlist"), color = TextSecondary, fontSize = 13.sp)
            }
            TextButton(onClick = { round++ }) { Text(tr("Aggiorna"), color = Accent, fontWeight = FontWeight.Bold) }
        }
        if (shown == null) {
            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        } else shown.forEach { t ->
            Row(
                Modifier.fillMaxWidth().clickable { onAdd(t) }
                    .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CoverImage(t.lowResThumbUrl, Modifier.size(52.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.title, color = TextPrimary, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.scrollIfLong())
                    Text(t.artist, color = TextSecondary, fontSize = 13.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
                }
                IconButton(onClick = { onAdd(t) }) {
                    Icon(HybrisIcons.AddCircle, tr("Aggiungi {0}", t.title), tint = TextPrimary)
                }
            }
        }
    }
}
