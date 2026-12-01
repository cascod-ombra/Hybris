package com.hybris.app.ui.components

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hybris.app.data.lyrics.LyricsResult
import com.hybris.app.model.RepeatModeUi
import com.hybris.app.model.Track
import com.hybris.app.player.SleepTimer
import com.hybris.app.ui.LyricsUi
import com.hybris.app.ui.PlayerUiState
import com.hybris.app.ui.ShuffleMode
import com.hybris.app.ui.theme.Accent
import kotlinx.coroutines.delay
import com.hybris.app.i18n.tr

/** Testo secondario sopra lo sfondo colorato del player: bianco attenuato, leggibile su ogni tinta. */
private val OnTintMuted = Color.White.copy(alpha = 0.72f)

/** Schede sotto il player: un velo chiaro sopra il fondo, come le card di Spotify. */
private val CardVeil = Color.White.copy(alpha = 0.08f)

/**
 * Player a tutto schermo (1.19). In alto la parte "da ascolto", alla Apple Music: copertina grande,
 * titolo e cuore, barra con tempo trascorso e rimanente, comandi; sotto, scorrendo, le schede alla
 * Spotify (testo, in coda, artisti e album, tag). Quando la parte alta esce dallo schermo resta una
 * mini barra fissa con copertina, titolo e play. Il testo si apre a schermo intero.
 *
 * [tint] è il colore scuro della copertina, già animato: colora la scheda del testo.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayer(
    state: PlayerUiState,
    positionMs: Long,
    coverUrl: String?,
    isDownloading: Boolean,
    onCollapse: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    /** Brano precedente vero e proprio (lo scorrimento non riavvolge il brano in corso). */
    onPreviousTrack: () -> Unit = onPrevious,
    onSeek: (Long) -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onFavorite: (Track) -> Unit,
    onDownload: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    lyrics: LyricsUi = LyricsUi.Hidden,
    onLyricsVisible: (Boolean) -> Unit = {},
    onRetryLyrics: () -> Unit = {},
    onShiftLyrics: (Long) -> Unit = {},
    onEditTags: (Track) -> Unit = {},
    /** Apre il pannello con artisti e album del brano. */
    onShowLinks: (Track) -> Unit = {},
    /** Artisti e album già elencati nella scheda del player (1.24); null = riga che apre il pannello. */
    linksContent: (@Composable (Track) -> Unit)? = null,
    onOpenQueue: () -> Unit = {},
    upNext: List<Track> = emptyList(),
    /** Brano prima e dopo, per la copertina che entra mentre la trascini. */
    neighbors: com.hybris.app.ui.Neighbors = com.hybris.app.ui.Neighbors(),
    onPlayUpNext: (Int) -> Unit = {},
    /** Connect: passa al PC quello che suona (false se non si può). */
    onConnect: () -> Unit = {},
    tint: Color = Color(0xFF242424)
) {
    val track = state.currentTrack ?: return
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var showTimer by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    // Il testo si carica sempre col player aperto: serve anche all'anteprima nella scheda.
    DisposableEffect(Unit) {
        onLyricsVisible(true)
        onDispose { onLyricsVisible(false) }
    }

    if (showLyrics) {
        androidx.activity.compose.BackHandler { showLyrics = false }
        FullScreenLyrics(
            track = track, state = state, positionMs = positionMs, lyrics = lyrics,
            onClose = { showLyrics = false }, onPlayPause = onPlayPause, onSeek = onSeek,
            onRetry = onRetryLyrics, onShift = onShiftLyrics
        )
    } else {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val heroHeight = maxHeight
            val listState = rememberLazyListState()
            val heroPx = with(LocalDensity.current) { heroHeight.toPx() }
            val showMiniBar by remember {
                derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > heroPx * 0.55f }
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                item(key = "hero") {
                    PlayerHero(
                        neighbors = neighbors,
                        track = track, state = state, positionMs = positionMs, coverUrl = coverUrl,
                        isDownloading = isDownloading, height = heroHeight,
                        onCollapse = onCollapse, onPlayPause = onPlayPause, onNext = onNext,
                        onPrevious = onPrevious, onPreviousTrack = onPreviousTrack, onSeek = onSeek, onShuffle = onShuffle, onRepeat = onRepeat,
                        onFavorite = onFavorite, onDownload = onDownload, onAddToPlaylist = onAddToPlaylist,
                        onEditTags = onEditTags, onShowLinks = onShowLinks, onOpenQueue = onOpenQueue,
                        onShowLyrics = { showLyrics = true }, onShowTimer = { showTimer = true },
                        onShowConnect = onConnect, onShowSpeed = { showSpeed = true }
                    )
                }
                item(key = "lyrics") {
                    LyricsPreviewCard(lyrics, positionMs, tint, onOpen = { showLyrics = true }, onRetry = onRetryLyrics)
                }
                item(key = "queue") { UpNextCard(upNext, onPlayUpNext, onOpenQueue) }
                item(key = "links") {
                    if (linksContent != null) PlayerCard(tr("Artisti e album")) { linksContent(track) }
                    else LinksCard(track, coverUrl) { onShowLinks(track) }
                }
                item(key = "tags") { TagsCard(track) { onEditTags(track) } }
                item(key = "end") { Spacer(Modifier.height(32.dp)) }
            }
            AnimatedVisibility(
                visible = showMiniBar,
                enter = fadeIn() + slideInVertically { -it },
                exit = fadeOut() + slideOutVertically { -it },
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                StickyBar(track, state, positionMs, tint, onPlayPause, onCollapse)
            }
        }
    }

    if (showTimer) {
        ModalBottomSheet(onDismissRequest = { showTimer = false }) {
            SleepTimerSheet(onDone = { showTimer = false })
        }
    }
    if (showSpeed) {
        ModalBottomSheet(onDismissRequest = { showSpeed = false }) {
            SpeedSheet(onDone = { showSpeed = false })
        }
    }
}

/** La parte alta, alta quanto lo schermo: tutto quello che serve mentre si ascolta. */
@Composable
private fun PlayerHero(
    track: Track,
    state: PlayerUiState,
    positionMs: Long,
    coverUrl: String?,
    isDownloading: Boolean,
    height: Dp,
    onCollapse: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    /** Brano precedente vero e proprio (lo scorrimento non riavvolge il brano in corso). */
    onPreviousTrack: () -> Unit = onPrevious,
    onSeek: (Long) -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onFavorite: (Track) -> Unit,
    onDownload: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onEditTags: (Track) -> Unit,
    onShowLinks: (Track) -> Unit,
    onOpenQueue: () -> Unit,
    onShowLyrics: () -> Unit,
    onShowTimer: () -> Unit,
    onShowConnect: () -> Unit,
    neighbors: com.hybris.app.ui.Neighbors = com.hybris.app.ui.Neighbors(),
    onShowSpeed: () -> Unit = {}
) {
    val type = MaterialTheme.typography
    Column(
        Modifier
            .fillMaxWidth()
            .height(height)
            .padding(horizontal = 24.dp)
            .padding(bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCollapse) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = tr("Chiudi player"), tint = Color.White)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(tr("In riproduzione da"), color = OnTintMuted, style = type.labelSmall)
                Text(
                    state.sourceLabel, color = Color.White, style = type.labelLarge,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            PlayerMenu(track, isDownloading, onDownload, onAddToPlaylist, onEditTags, onShowLinks, onShowSpeed)
        }
        Spacer(Modifier.height(16.dp))
        // La copertina prende lo spazio che resta: in orizzontale si rimpicciolisce invece di spingere fuori i comandi.
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            // Scorrere la copertina cambia brano: a sinistra il successivo, a destra il precedente.
            TrackSwipe(
                currentKey = state.currentTrack?.id,
                hasPrevious = neighbors.previous != null,
                hasNext = state.hasNext,
                onPrevious = onPreviousTrack,
                onNext = onNext,
                commitFraction = 0.25f,
                pageKey = { page -> swipeCover(page, coverUrl, neighbors) }
            ) { page ->
                val url = swipeCover(page, coverUrl, neighbors)
                CoverImage(
                    url,
                    Modifier.fillMaxWidth().aspectRatio(1f, matchHeightConstraintsFirst = true),
                    cornerRadius = 18.dp,
                    full = true
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    track.title, color = Color.White, style = type.headlineSmall,
                    maxLines = 1, modifier = Modifier.scrollIfLong(forever = true)
                )
                // Tocco sugli artisti: pannello con artisti e album del brano.
                Text(
                    track.artist, color = OnTintMuted, style = type.titleMedium,
                    maxLines = 1,
                    modifier = Modifier.clickable { onShowLinks(track) }.padding(vertical = 2.dp).scrollIfLong(forever = true)
                )
                if (track.recommended) {
                    Text(tr("Consigliato dallo shuffle intelligente"), color = Accent, style = type.labelMedium, maxLines = 1)
                }
            }
            // Aggiungi a una playlist con un tocco, come il ⊕ del player di Apple Music.
            IconButton(onClick = { onAddToPlaylist(track) }) {
                Icon(AddCircleGlyph, contentDescription = tr("Aggiungi a una playlist"), tint = Color.White)
            }
            // Download accanto al cuore: un tocco scarica; se è già offline chiede prima di eliminarlo.
            var confirmDelete by remember { mutableStateOf(false) }
            IconButton(
                onClick = { if (track.isOffline) confirmDelete = true else onDownload(track) },
                enabled = !isDownloading
            ) {
                when {
                    isDownloading -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Accent)
                    track.isOffline -> Icon(Icons.Rounded.DownloadDone, contentDescription = tr("Scaricato: elimina download"), tint = Accent)
                    else -> Icon(Icons.Rounded.Download, contentDescription = tr("Scarica offline"), tint = Color.White)
                }
            }
            if (confirmDelete) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { confirmDelete = false },
                    title = { Text(tr("Eliminare il download?")) },
                    text = { Text(tr("\"{0}\" non sarà più disponibile offline.", track.title)) },
                    confirmButton = {
                        com.hybris.app.ui.components.TextButton(onClick = { confirmDelete = false; onDownload(track) }) { Text(tr("Elimina")) }
                    },
                    dismissButton = {
                        com.hybris.app.ui.components.TextButton(onClick = { confirmDelete = false }) { Text(tr("Annulla")) }
                    }
                )
            }
            IconButton(onClick = { onFavorite(track) }) {
                Icon(
                    if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = if (track.isFavorite) tr("Togli dai preferiti") else tr("Aggiungi ai preferiti"),
                    tint = if (track.isFavorite) Accent else Color.White
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        SeekBar(state, positionMs, onSeek)
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onShuffle) {
                Icon(
                    if (state.shuffleMode == ShuffleMode.SMART) Icons.Rounded.AutoAwesome else ShuffleGlyph,
                    contentDescription = when (state.shuffleMode) {
                        ShuffleMode.OFF -> tr("Casuale disattivato")
                        ShuffleMode.ON -> tr("Casuale attivo")
                        ShuffleMode.SMART -> tr("Shuffle intelligente attivo")
                    },
                    tint = if (state.shuffleEnabled) Accent else Color.White
                )
            }
            IconButton(onClick = onPrevious, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Rounded.SkipPrevious, tr("Precedente"), tint = Color.White, modifier = Modifier.size(40.dp))
            }
            ExpressivePlayButton(state, onPlayPause, size = 72.dp)
            IconButton(onClick = onNext, enabled = state.hasNext, modifier = Modifier.size(56.dp)) {
                Icon(
                    Icons.Rounded.SkipNext, tr("Successivo"),
                    tint = if (state.hasNext) Color.White else OnTintMuted.copy(alpha = 0.4f),
                    modifier = Modifier.size(40.dp)
                )
            }
            IconButton(onClick = onRepeat) {
                Icon(
                    if (state.repeatMode == RepeatModeUi.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    contentDescription = when (state.repeatMode) {
                        RepeatModeUi.OFF -> tr("Ripeti disattivato")
                        RepeatModeUi.ONE -> tr("Ripeti il brano")
                        else -> tr("Ripeti la coda")
                    },
                    tint = if (state.repeatMode == RepeatModeUi.OFF) Color.White else Accent
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        BottomActions(track, onShowLyrics, onShowTimer, onShowConnect, onOpenQueue, onShowSpeed)
    }
}

/** Riga in fondo alla parte alta: testo, timer, condividi, coda. */
@Composable
private fun BottomActions(track: Track, onShowLyrics: () -> Unit, onShowTimer: () -> Unit, onShowConnect: () -> Unit, onOpenQueue: () -> Unit, onShowSpeed: () -> Unit) {
    val context = LocalContext.current
    val speed = rememberSpeed()
    val timer by SleepTimer.state.collectAsState()
    // Il conto alla rovescia si aggiorna una volta al secondo, solo mentre il timer è attivo.
    var now by remember { mutableLongStateOf(SleepTimer.nowMs()) }
    LaunchedEffect(timer) {
        while (timer is SleepTimer.State.At) {
            now = SleepTimer.nowMs()
            delay(1000)
        }
    }
    val connected by (LocalContext.current.applicationContext as com.hybris.app.MusicApp).connect.link.collectAsState()
    val casting = com.hybris.app.data.cast.CastHub.status.collectAsState().value is com.hybris.app.data.cast.CastStatus.On
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onShowConnect) {
            val on = connected is com.hybris.app.data.connect.ConnectLink.Online || casting
            Icon(Icons.Rounded.Devices, contentDescription = if (casting) tr("Suona su un altro dispositivo") else if (on) tr("Connect: collegato al PC") else tr("Connect: dispositivi"), tint = if (on) Accent else OnTintMuted)
        }
        IconButton(onClick = onShowLyrics) { Icon(Icons.Rounded.Lyrics, contentDescription = tr("Testo a schermo intero"), tint = OnTintMuted) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val active = timer !is SleepTimer.State.Off
            val label = when (val t = timer) {
                is SleepTimer.State.At -> SleepTimer.label(SleepTimer.remainingMs(t, now) ?: 0L)
                SleepTimer.State.EndOfTrack -> tr("Fine brano")
                SleepTimer.State.Off -> null
            }
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onShowTimer)
                    .semantics { contentDescription = if (label != null) tr("Timer di spegnimento: {0}", label) else tr("Timer di spegnimento") }
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = if (active) Accent else OnTintMuted)
                if (label != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(label, color = Accent, style = MaterialTheme.typography.labelLarge)
                }
            }
            // Velocità diversa da 1×: si vede sempre, così non resta accesa per sbaglio.
            if (speed != 1f) {
                Text(
                    com.hybris.app.player.PlaybackSpeed.label(speed), color = Accent, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onShowSpeed)
                        .semantics { contentDescription = tr("Velocità di riproduzione: {0}", com.hybris.app.player.PlaybackSpeed.label(speed)) }
                        .padding(horizontal = 8.dp, vertical = 12.dp)
                )
            }
        }
        IconButton(onClick = {
            val text = "${track.title} – ${track.artist}\nhttps://music.youtube.com/watch?v=${track.id}"
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            context.startActivity(Intent.createChooser(send, tr("Condividi brano")))
        }) { Icon(Icons.Rounded.Share, contentDescription = tr("Condividi brano"), tint = OnTintMuted) }
        IconButton(onClick = onOpenQueue) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = tr("Coda"), tint = OnTintMuted) }
    }
}

/** Menu ⋮: le azioni meno frequenti, tolte dalla parte alta per lasciare respiro. */
@Composable
private fun PlayerMenu(
    track: Track,
    isDownloading: Boolean,
    onDownload: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onEditTags: (Track) -> Unit,
    onShowLinks: (Track) -> Unit,
    onShowSpeed: () -> Unit
) {
    var open by remember { mutableStateOf(false) }
    val speed = rememberSpeed()
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = tr("Altre azioni"), tint = Color.White) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = {
                    Text(
                        when {
                            isDownloading -> tr("Download in corso…")
                            track.isOffline -> tr("Elimina download")
                            else -> tr("Scarica offline")
                        }
                    )
                },
                leadingIcon = {
                    when {
                        isDownloading -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Accent)
                        track.isOffline -> Icon(Icons.Rounded.Delete, null)
                        else -> Icon(Icons.Rounded.Download, null)
                    }
                },
                enabled = !isDownloading,
                onClick = { open = false; onDownload(track) }
            )
            DropdownMenuItem(
                text = { Text(tr("Aggiungi a playlist")) },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null) },
                onClick = { open = false; onAddToPlaylist(track) }
            )
            DropdownMenuItem(
                text = { Text(tr("Modifica tag")) },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Label, null) },
                onClick = { open = false; onEditTags(track) }
            )
            DropdownMenuItem(
                text = { Text(tr("Vai all'artista o all'album")) },
                leadingIcon = { Icon(Icons.Rounded.Album, null) },
                onClick = { open = false; onShowLinks(track) }
            )
            DropdownMenuItem(
                text = { Text(tr("Velocità: {0}", com.hybris.app.player.PlaybackSpeed.label(speed))) },
                leadingIcon = { Icon(Icons.Rounded.Speed, null) },
                onClick = { open = false; onShowSpeed() }
            )
        }
    }
}

/**
 * Play/pausa alla Material 3 Expressive: bianco pieno, cerchio in pausa e quadrato arrotondato
 * mentre suona; il passaggio tra le due forme è animato.
 */
@Composable
private fun ExpressivePlayButton(state: PlayerUiState, onClick: () -> Unit, size: Dp) {
    val corner by animateDpAsState(if (state.isPlaying) size * 0.3f else size / 2, label = "playShape")
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(corner))
            .background(Color.White)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (state.isBuffering && !state.isPlaying) {
            CircularProgressIndicator(Modifier.size(size * 0.45f), strokeWidth = 3.dp, color = Color.Black)
        } else {
            Icon(
                if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (state.isPlaying) tr("Pausa") else tr("Riproduci"),
                tint = Color.Black,
                // Un po' più grande (1.22): le icone Material hanno margine interno e a 0.5 sembravano piccole.
                modifier = Modifier.size(size * 0.6f)
            )
        }
    }
}

/** Barra del tempo: sottile, bianca; a sinistra il trascorso, a destra quanto manca. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(state: PlayerUiState, positionMs: Long, onSeek: (Long) -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val duration = state.durationMs.coerceAtLeast(1L)
    val shown = if (dragging) (dragValue * duration).toLong() else positionMs
    val fraction = (shown.toFloat() / duration).coerceIn(0f, 1f)
    Slider(
        value = fraction,
        onValueChange = { dragging = true; dragValue = it },
        onValueChangeFinished = {
            onSeek((dragValue * duration).toLong())
            dragging = false
        },
        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White),
        thumb = { Box(Modifier.size(if (dragging) 16.dp else 12.dp).background(Color.White, CircleShape)) },
        track = {
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.25f))) {
                Box(Modifier.fillMaxWidth(fraction).height(4.dp).background(Color.White))
            }
        }
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatTime(shown), color = OnTintMuted, style = MaterialTheme.typography.labelSmall)
        val remaining = (state.durationMs - shown).coerceAtLeast(0L)
        Text(if (state.durationMs > 0) "-" + formatTime(remaining) else "--:--", color = OnTintMuted, style = MaterialTheme.typography.labelSmall)
    }
}

/** Mini barra fissa in alto quando la parte alta è uscita dallo schermo. */
@Composable
private fun StickyBar(track: Track, state: PlayerUiState, positionMs: Long, tint: Color, onPlayPause: () -> Unit, onCollapse: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(lerp(tint, Color.Black, 0.35f))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCollapse) { Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = tr("Chiudi player"), tint = Color.White) }
            CoverImage(track.lowResThumbUrl, Modifier.size(40.dp), cornerRadius = 8.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, color = Color.White, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.scrollIfLong(forever = true))
                Text(track.artist, color = OnTintMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.scrollIfLong(forever = true))
            }
            IconButton(onClick = onPlayPause) {
                Icon(
                    if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (state.isPlaying) tr("Pausa") else tr("Riproduci"), tint = Color.White
                )
            }
        }
        val fraction = if (state.durationMs > 0) (positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f
        Box(Modifier.fillMaxWidth().height(2.dp).background(Color.White.copy(alpha = 0.2f))) {
            Box(Modifier.fillMaxWidth(fraction).height(2.dp).background(Color.White))
        }
    }
}

@Composable
private fun PlayerCard(title: String, background: Color = CardVeil, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(background)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(16.dp)
    ) {
        Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        content()
    }
}

/** Anteprima del testo: la riga in corso e le prossime, tocco per il testo a schermo intero. */
@Composable
private fun LyricsPreviewCard(lyrics: LyricsUi, positionMs: Long, tint: Color, onOpen: () -> Unit, onRetry: () -> Unit) {
    val preview = lyricsPreview(lyrics, positionMs)
    PlayerCard(
        tr("Testo"),
        background = lerp(tint, Color.White, 0.06f),
        onClick = when (lyrics) {
            is LyricsUi.Failed -> onRetry
            is LyricsUi.Ready -> onOpen
            else -> null
        }
    ) {
        when {
            lyrics is LyricsUi.Loading || lyrics is LyricsUi.Hidden ->
                Text(tr("Cerco il testo…"), color = OnTintMuted, style = MaterialTheme.typography.bodyLarge)
            lyrics is LyricsUi.Failed -> Text(tr("Testo non caricato. Tocca per riprovare."), color = OnTintMuted, style = MaterialTheme.typography.bodyLarge)
            preview.isEmpty() -> Text(
                if ((lyrics as? LyricsUi.Ready)?.result == LyricsResult.Instrumental) tr("Brano strumentale") else tr("Testo non disponibile per questo brano"),
                color = OnTintMuted, style = MaterialTheme.typography.bodyLarge
            )
            else -> {
                preview.forEachIndexed { i, line ->
                    Text(
                        line, color = if (i == 0) Color.White else OnTintMuted,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(vertical = 3.dp)
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    tr("Testo a schermo intero"), color = Color.Black, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White).padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }
    }
}

/** Fino a 4 righe da mostrare: per i testi sincronizzati dalla riga in corso, altrimenti dall'inizio. */
internal fun lyricsPreview(lyrics: LyricsUi, positionMs: Long): List<String> {
    val r = (lyrics as? LyricsUi.Ready)?.result ?: return emptyList()
    return when (r) {
        is LyricsResult.Synced -> {
            val lines = r.lines.filter { it.text.isNotBlank() }
            if (lines.isEmpty()) return emptyList()
            val t = positionMs + r.offsetMs
            val current = lines.indexOfLast { it.timeMs <= t }.coerceAtLeast(0)
            lines.drop(current).take(4).map { it.text.trim() }
        }
        is LyricsResult.Plain -> r.text.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(4)
        else -> emptyList()
    }
}

@Composable
private fun UpNextCard(upNext: List<Track>, onPlay: (Int) -> Unit, onOpenQueue: () -> Unit) {
    PlayerCard(tr("In coda"), onClick = onOpenQueue) {
        if (upNext.isEmpty()) {
            Text(tr("Nessun brano dopo questo"), color = OnTintMuted, style = MaterialTheme.typography.bodyMedium)
        } else {
            upNext.take(3).forEachIndexed { i, t ->
                Row(
                    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { onPlay(i) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CoverImage(t.lowResThumbUrl, Modifier.size(44.dp), cornerRadius = 8.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.title, color = Color.White, style = MaterialTheme.typography.bodyLarge, maxLines = 1, modifier = Modifier.scrollIfLong())
                        Text(t.artist, color = OnTintMuted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = Modifier.scrollIfLong())
                    }
                }
            }
            if (upNext.size > 3) {
                Text(tr("Mostra tutta la coda ({0})", upNext.size), color = Accent, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

/** Copertina di una pagina del carosello (la stessa formula del player, così le pagine si riconoscono). */
private fun swipeCover(page: SwipePage, coverUrl: String?, neighbors: com.hybris.app.ui.Neighbors): String? = when (page) {
    SwipePage.CURRENT -> coverUrl
    SwipePage.NEXT -> neighbors.next?.highResThumbUrl?.ifBlank { null } ?: neighbors.next?.lowResThumbUrl
    SwipePage.PREVIOUS -> neighbors.previous?.highResThumbUrl?.ifBlank { null } ?: neighbors.previous?.lowResThumbUrl
}

@Composable
private fun LinksCard(track: Track, coverUrl: String?, onClick: () -> Unit) {
    PlayerCard(tr("Artisti e album"), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CoverImage(coverUrl ?: track.lowResThumbUrl, Modifier.size(56.dp), cornerRadius = 10.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(track.artist, color = Color.White, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(tr("Apri la pagina dell'artista o dell'album"), color = OnTintMuted, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun TagsCard(track: Track, onEdit: () -> Unit) {
    val tags = LocalTrackTags.current[track.id].orEmpty()
    PlayerCard(tr("Tag"), onClick = onEdit) {
        if (tags.isEmpty()) Text(tr("+ Aggiungi tag"), color = OnTintMuted, style = MaterialTheme.typography.bodyMedium)
        else com.hybris.app.ui.TagLine(tags, fontSize = 14)
    }
}

/** Scelta del timer: durate fisse, fine del brano, disattiva. */
@Composable
private fun SleepTimerSheet(onDone: () -> Unit) {
    val timer by SleepTimer.state.collectAsState()
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        Text(tr("Timer di spegnimento"), style = MaterialTheme.typography.titleLarge, color = Color.White)
        Spacer(Modifier.height(4.dp))
        Text(tr("La musica va in pausa allo scadere, anche con l'app chiusa."), style = MaterialTheme.typography.bodyMedium, color = OnTintMuted)
        Spacer(Modifier.height(12.dp))
        SleepTimer.PRESETS.forEach { m ->
            TimerOption(SleepTimer.presetLabel(m)) { SleepTimer.startMinutes(m); onDone() }
        }
        TimerOption(tr("Fine del brano")) { SleepTimer.endOfTrack(); onDone() }
        if (timer !is SleepTimer.State.Off) {
            TimerOption(tr("Disattiva timer"), color = Accent) { SleepTimer.cancel(); onDone() }
        }
    }
}

/** Velocità salvata nelle impostazioni (la applica il servizio del player). */
@Composable
private fun rememberSpeed(): Float {
    val app = LocalContext.current.applicationContext as com.hybris.app.MusicApp
    val s by app.prefsRepository.settingsFlow.collectAsState(initial = null)
    return s?.speed ?: 1f
}

/** Scelta della velocità: da 0,5× a 2×, il tono resta quello. */
@Composable
private fun SpeedSheet(onDone: () -> Unit) {
    val app = LocalContext.current.applicationContext as com.hybris.app.MusicApp

    val speed = rememberSpeed()
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        Text(tr("Velocità di riproduzione"), style = MaterialTheme.typography.titleLarge, color = Color.White)
        Spacer(Modifier.height(4.dp))
        Text(tr("Vale per tutto quello che ascolti finché non la cambi; il tono della voce resta lo stesso."), style = MaterialTheme.typography.bodyMedium, color = OnTintMuted)
        Spacer(Modifier.height(12.dp))
        com.hybris.app.player.PlaybackSpeed.STEPS.forEach { s ->
            TimerOption(
                com.hybris.app.player.PlaybackSpeed.label(s) + if (s == 1f) " (" + tr("normale") + ")" else "",
                color = if (s == speed) Accent else Color.White
            ) {
                kotlinx.coroutines.MainScope().launch { app.prefsRepository.setSpeed(s) }
                onDone()
            }
        }
    }
}

@Composable
private fun TimerOption(label: String, color: Color = Color.White, onClick: () -> Unit) {
    Text(
        label, color = color, style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).clickable(onClick = onClick).padding(vertical = 14.dp, horizontal = 4.dp)
    )
}

/** Testo a schermo intero, alla Apple Music: righe grandi, comandi essenziali in fondo. */
@Composable
private fun FullScreenLyrics(
    track: Track,
    state: PlayerUiState,
    positionMs: Long,
    lyrics: LyricsUi,
    onClose: () -> Unit,
    onPlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onRetry: () -> Unit,
    onShift: (Long) -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = tr("Chiudi testo"), tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(track.title, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.scrollIfLong(forever = true))
                Text(track.artist, color = OnTintMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.scrollIfLong(forever = true))
            }
        }
        Spacer(Modifier.height(12.dp))
        LyricsPanel(
            state = lyrics, positionMs = positionMs, isPlaying = state.isPlaying,
            onSeek = onSeek, onRetry = onRetry, modifier = Modifier.weight(1f).fillMaxWidth(), onShift = onShift
        )
        Spacer(Modifier.height(8.dp))
        SeekBar(state, positionMs, onSeek)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ExpressivePlayButton(state, onPlayPause, size = 56.dp)
        }
    }
}

