package com.hybris.app.ui

import com.hybris.app.ui.components.scrollIfLong
import com.hybris.app.ui.components.Button
import com.hybris.app.ui.components.TextButton
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.hybris.app.i18n.tr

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
    // Voci prima dei brani: barra in alto, intestazione, controlli fissi, (pulsanti Riproduci).
    val lead = 3 + if (showPlay) 1 else 0

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 16.dp + com.hybris.app.ui.components.LocalBarInset.current),
            modifier = if (editMode && !tracks.isNullOrEmpty()) Modifier.then(reorder.gestures) else Modifier
        ) {
            item(key = "top") {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, tr("Indietro"), tint = Color.White) }
                    Spacer(Modifier.weight(1f))
                    if (all.isNotEmpty()) {
                        IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) query = "" }) {
                            Icon(Icons.Filled.Search, tr("Cerca nella playlist"), tint = if (searchOpen) Accent else Color.White)
                        }
                    }
                    IconButton(onClick = { editMode = !editMode; selection = null }) {
                        Icon(Icons.Outlined.Edit, tr("Modifica playlist"), tint = if (editMode) Accent else Color.White)
                    }
                    if (all.isNotEmpty()) {
                        IconButton(onClick = {
                            editMode = false
                            selection = if (selection == null) emptySet() else null
                        }) {
                            Icon(Icons.Outlined.Checklist, tr("Seleziona brani"), tint = if (selection != null) Accent else Color.White)
                        }
                    }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Outlined.Delete, tr("Elimina playlist"), tint = TextSecondary) }
                }
            }
            item(key = "header") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    // Tocco sulla copertina: sceglierne un'altra; tocco sul nome: rinominare.
                    Box {
                        Box(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp)).clickable { coverMenu = true }) {
                            CoverImage(summary.coverUrl, Modifier.size(180.dp), cornerRadius = 20.dp)
                            Box(
                                Modifier.align(Alignment.BottomEnd).padding(8.dp).size(32.dp)
                                    .background(Color.Black.copy(alpha = 0.55f), androidx.compose.foundation.shape.CircleShape),
                                contentAlignment = Alignment.Center
                            ) { Icon(Icons.Outlined.Edit, tr("Cambia copertina"), tint = Color.White, modifier = Modifier.size(16.dp)) }
                        }
                        androidx.compose.material3.DropdownMenu(expanded = coverMenu, onDismissRequest = { coverMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(tr("Scegli un'immagine")) },
                                onClick = {
                                    coverMenu = false
                                    pickCover.launch(androidx.activity.result.PickVisualMediaRequest(
                                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
                                    ))
                                }
                            )
                            if (customCover) DropdownMenuItem(
                                text = { Text(tr("Usa la copertina del primo brano")) },
                                onClick = { coverMenu = false; viewModel.clearPlaylistCover(uid) }
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(
                        Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).clickable { renameOpen = true }.padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(name, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Outlined.Edit, tr("Rinomina playlist"), tint = TextSecondary, modifier = Modifier.size(18.dp))
                    }
                    Text("${sourceName(summary.playlist.source)} • ${countLabel(all.size)}", color = TextSecondary, fontSize = 13.sp)
                    skipped.Button()
                    if (selection == null) {
                        Spacer(Modifier.height(12.dp))
                        AddToThisPlaylistButton { addTracksOpen = true }
                    }
                }
            }
            stickyHeader(key = "controls") {
                Column(Modifier.background(AppBackground)) {
                    if (searchOpen) PlaylistSearchField(query) { query = it }
                    if (all.isNotEmpty()) {
                        SortRow(sort, metaProgress, if (filtered) visible.size else null, all.size) { sort = sort.tap(it) }
                        TagFilterBar(available, filter, tagFiltered.size, all.size, showCount = false) { filter = it }
                    }
                    bulk?.let { BulkDownloadBar(it, viewModel::cancelBulkDownload) }
                    undo?.let { UndoBar(it.label, viewModel::undoRemove, viewModel::forgetUndo) }
                    if (editMode) EditBar(onAdd = { addTracksOpen = true }, onDone = { editMode = false })
                    selection?.let { sel ->
                        val allFav = chosen.isNotEmpty() && chosen.all { it.isFavorite }
                        PlaylistSelectionBar(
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
                        PlayButtonsRow(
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
            count = visible.size,
            label = { i -> visible.getOrNull(i)?.let { PlaylistSort.groupLabel(it, sort.key, extras, tagMap) } },
            modifier = Modifier.align(Alignment.TopEnd)
        )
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
                }) { Text(tr("Elimina"), color = Accent) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("Annulla"), color = Color.White) } },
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
    LaunchedEffect(Unit) { focus.requestFocus() }
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        singleLine = true,
        placeholder = { Text(tr("Cerca titolo, artista o album")) },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = if (query.isNotEmpty()) {
            { IconButton(onClick = { onChange("") }) { Icon(Icons.Outlined.Close, tr("Cancella"), tint = TextSecondary) } }
        } else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        shape = RoundedCornerShape(24.dp),
        colors = textFieldColors(),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).focusRequester(focus)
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
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            Row(
                Modifier.clip(RoundedCornerShape(50)).clickable { open = true }.padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.SwapVert, null, tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(sort.key.label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(4.dp))
                Icon(
                    if (sort.descending) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward,
                    if (sort.descending) tr("Decrescente") else tr("Crescente"), tint = Accent, modifier = Modifier.size(16.dp)
                )
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(16.dp), containerColor = ElevatedSurface) {
                Text(
                    tr("Ordina per"), color = TextSecondary, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
                PlaylistSortKey.entries.forEach { k ->
                    val current = k == sort.key
                    DropdownMenuItem(
                        text = { Text(k.label, color = if (current) Accent else Color.White) },
                        trailingIcon = if (current) {
                            { Icon(if (sort.descending) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward, tr("Inverti"), tint = Accent) }
                        } else null,
                        onClick = { onPick(k); if (!current) open = false }
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        when {
            progress != null -> {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Accent)
                Spacer(Modifier.width(6.dp))
                Text(tr("Album e date {0}/{1}", progress.first, progress.second), color = TextSecondary, fontSize = 12.sp)
            }
            shown != null -> Text(tr("{0} di {1}", shown, countLabel(total)), color = TextSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
private fun UndoBar(label: String, onUndo: () -> Unit, onClose: () -> Unit) {
    Surface(
        color = ElevatedSurface, shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = onUndo) { Text(tr("Annulla"), color = Accent, fontWeight = FontWeight.Bold) }
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, tr("Chiudi"), tint = TextSecondary, modifier = Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun EditBar(onAdd: () -> Unit, onDone: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Pill(Icons.Outlined.AddCircleOutline, tr("Aggiungi brani"), primary = true, onClick = onAdd)
        Text(tr("Tocca − per togliere, trascina per spostare"), color = TextSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = onDone) { Text(tr("Fine"), color = Color.White, fontWeight = FontWeight.Bold) }
    }
}

private enum class BulkAction { PLAY, PLAY_NEXT, QUEUE, DOWNLOAD, ADD_TO, MOVE_TO, FAVORITE, TAG, REMOVE }

/** Barra della selezione: quanti brani, tutti/nessuno e tutte le azioni. */
@Composable
private fun PlaylistSelectionBar(
    selected: Int,
    total: Int,
    allFavorite: Boolean,
    onAll: () -> Unit,
    onNone: () -> Unit,
    onClose: () -> Unit,
    onAction: (BulkAction) -> Unit
) {
    Surface(
        color = ElevatedSurface, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Column(Modifier.padding(vertical = 4.dp)) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, tr("Fine selezione"), tint = Color.White) }
                Text(
                    tr("{0} di {1}", selected, countLabel(total)), color = Color.White, fontSize = 14.sp,
                    fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f)
                )
                TextButton(onClick = if (selected == total) onNone else onAll) {
                    Text(if (selected == total) tr("Nessuno") else tr("Seleziona tutti"), color = Accent)
                }
            }
            val on = selected > 0
            // Tutte le azioni in vista, su più righe: niente da scoprire scorrendo di lato.
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Pill(Icons.Filled.PlayArrow, tr("Riproduci"), on, primary = true) { onAction(BulkAction.PLAY) }
                Pill(Icons.AutoMirrored.Outlined.PlaylistPlay, tr("Riproduci dopo"), on) { onAction(BulkAction.PLAY_NEXT) }
                Pill(Icons.AutoMirrored.Outlined.QueueMusic, tr("In coda"), on) { onAction(BulkAction.QUEUE) }
                Pill(Icons.AutoMirrored.Outlined.PlaylistAdd, tr("Aggiungi a playlist"), on) { onAction(BulkAction.ADD_TO) }
                Pill(Icons.Outlined.DriveFileMove, tr("Sposta"), on) { onAction(BulkAction.MOVE_TO) }
                Pill(Icons.Outlined.Download, tr("Scarica"), on) { onAction(BulkAction.DOWNLOAD) }
                Pill(
                    if (allFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    if (allFavorite) tr("Togli dai preferiti") else tr("Preferiti"), on
                ) { onAction(BulkAction.FAVORITE) }
                Pill(Icons.AutoMirrored.Outlined.Label, tr("Tag"), on) { onAction(BulkAction.TAG) }
                Pill(Icons.Outlined.RemoveCircleOutline, tr("Rimuovi"), on, danger = true) { onAction(BulkAction.REMOVE) }
            }
        }
    }
}

/** Pulsante a pillola: icona e testo, arrotondato. */
@Composable
private fun Pill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    primary: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val bg = if (primary) Accent else CardSurface
    val fg = when {
        primary -> com.hybris.app.ui.theme.OnAccent
        danger -> ExcludeRed
        else -> Color.White
    }
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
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
    BoxWithConstraints(modifier.fillMaxSize().padding(top = 140.dp, bottom = 24.dp)) {
        val trackPx = constraints.maxHeight.toFloat()
        val thumbH = 56.dp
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
                        text, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1,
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
                        .background(if (dragging) Accent else Color.White.copy(alpha = 0.55f))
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
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, tr("Chiudi"), tint = Color.White) }
                    Text(
                        tr("Aggiungi a \"{0}\"", playlistName), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss) { Text(tr("Fine"), color = Accent, fontWeight = FontWeight.Bold) }
                }
                PlaylistSearchField(query) { query = it }
                when {
                    loading && results.isEmpty() -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Accent)
                    }
                    error != null -> Text(error.orEmpty(), color = TextSecondary, modifier = Modifier.padding(16.dp))
                    query.trim().length < 2 && suggestions.isEmpty() -> Text(
                        tr("Cerca un brano e tocca + per aggiungerlo."), color = TextSecondary, fontSize = 14.sp,
                        modifier = Modifier.padding(16.dp)
                    )
                    query.trim().length < 2 -> Text(
                        tr("Consigliati"), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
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
                            CoverImage(t.lowResThumbUrl, Modifier.size(48.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.title, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.scrollIfLong())
                                Text(
                                    if (t.durationSec > 0) "${t.artist} • ${formatTime(t.durationSec * 1000)}" else t.artist,
                                    color = TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { if (added) onRemove(t) else onAdd(t) }) {
                                Icon(
                                    if (added) Icons.Filled.CheckCircle else Icons.Outlined.AddCircleOutline,
                                    if (added) tr("Togli {0}", t.title) else tr("Aggiungi {0}", t.title),
                                    tint = if (added) Accent else Color.White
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
            .border(1.dp, Color.White.copy(alpha = 0.45f), androidx.compose.foundation.shape.CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.AddCircleOutline, null, tint = Color.White, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(tr("Aggiungi a questa playlist"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
                Text(tr("Brani consigliati"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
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
                CoverImage(t.lowResThumbUrl, Modifier.size(48.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.title, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.scrollIfLong())
                    Text(t.artist, color = TextSecondary, fontSize = 13.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
                }
                IconButton(onClick = { onAdd(t) }) {
                    Icon(Icons.Outlined.AddCircleOutline, tr("Aggiungi {0}", t.title), tint = Color.White)
                }
            }
        }
    }
}
