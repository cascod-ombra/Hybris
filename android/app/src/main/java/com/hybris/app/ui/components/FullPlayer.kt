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
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.data.lyrics.LyricsResult
import com.hybris.app.i18n.tr
import com.hybris.app.model.RepeatModeUi
import com.hybris.app.model.Track
import com.hybris.app.player.PlaybackSpeed
import com.hybris.app.player.SleepTimer
import com.hybris.app.ui.LyricsUi
import com.hybris.app.ui.PlayerUiState
import com.hybris.app.ui.ShuffleMode
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.CoverPalettes
import com.hybris.app.ui.theme.Danger
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Testo secondario sopra lo sfondo colorato del player: bianco attenuato, leggibile su ogni tinta. */
private val OnTintMuted = CoverPalettes.PLAYER_SECONDARY

/** Schede sotto il player: un velo chiaro sopra il fondo, come le card di Spotify. */
private val CardVeil = Color.White.copy(alpha = 0.08f)

/**
 * Player a tutto schermo (1.19). In alto la parte "da ascolto", alla Apple Music: copertina grande,
 * titolo e cuore, barra con tempo trascorso e rimanente, comandi; sotto, scorrendo, le schede alla
 * Spotify (testo, in coda, artisti e album, tag). Quando la parte alta esce dallo schermo resta una
 * mini barra fissa con copertina, titolo e play. Il testo si apre a schermo intero.
 *
 * [tint] è il colore scuro della copertina, già animato.
 */
@Composable
fun FullPlayer(
    state: PlayerUiState,
    positionMs: State<Long>,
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
    tint: Color = CardSurface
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
            val showMiniBar by remember(listState, heroPx) {
                derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > heroPx * 0.55f }
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                item(key = "hero") {
                    PlayerHero(
                        neighbors = neighbors,
                        track = track, state = state, positionMs = positionMs, coverUrl = coverUrl,
                        isDownloading = isDownloading, height = heroHeight, landscape = maxWidth > heroHeight && heroHeight < 520.dp,
                        onCollapse = onCollapse, onPlayPause = onPlayPause, onNext = onNext,
                        onPrevious = onPrevious, onPreviousTrack = onPreviousTrack, onSeek = onSeek, onShuffle = onShuffle, onRepeat = onRepeat,
                        onFavorite = onFavorite, onDownload = onDownload, onAddToPlaylist = onAddToPlaylist,
                        onEditTags = onEditTags, onShowLinks = onShowLinks, onOpenQueue = onOpenQueue,
                        onShowLyrics = { showLyrics = true }, onShowTimer = { showTimer = true },
                        onShowConnect = onConnect, onShowSpeed = { showSpeed = true }
                    )
                }
                item(key = "lyrics") {
                    LyricsPreviewCard(lyrics, positionMs, onOpen = { showLyrics = true }, onRetry = onRetryLyrics)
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

    if (showTimer) SleepTimerSheet { showTimer = false }
    if (showSpeed) SpeedSheet { showSpeed = false }
}

/** La parte alta, alta quanto lo schermo: tutto quello che serve mentre si ascolta. */
@Composable
private fun PlayerHero(
    track: Track,
    state: PlayerUiState,
    positionMs: State<Long>,
    coverUrl: String?,
    isDownloading: Boolean,
    height: Dp,
    landscape: Boolean,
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
    val compact = height < 640.dp
    // Misura prima i comandi alla loro altezza naturale. Se non bastano i dp, scorre la LazyColumn.
    Layout(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp), content = {
        Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCollapse) {
                Icon(HybrisIcons.Down, contentDescription = tr("Chiudi player"), tint = Color.White)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(tr("In riproduzione da"), color = OnTintMuted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    state.sourceLabel, color = Color.White, fontSize = 14.sp, lineHeight = 18.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            PlayerMenu(track, isDownloading, onDownload, onAddToPlaylist, onEditTags, onShowLinks, onShowSpeed)
        }
        Box(Modifier.shadow(18.dp, RoundedCornerShape(18.dp), clip = false)) {
            TrackSwipe(
                modifier = Modifier.fillMaxSize(),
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
                    Modifier.fillMaxSize(),
                    cornerRadius = 18.dp,
                    full = true
                )
            }
        }
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        track.title, color = Color.White, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, modifier = Modifier.scrollIfLong(forever = true)
                    )
                    // Tocco sugli artisti: pannello con artisti e album del brano.
                    Text(
                        track.artist, color = OnTintMuted, fontSize = 16.sp, lineHeight = 22.sp,
                        maxLines = 1,
                        modifier = Modifier.clickable { onShowLinks(track) }
                            .padding(vertical = if (compact) 2.dp else 11.dp).scrollIfLong(forever = true)
                    )
                    if (track.recommended) {
                        Text(tr("Consigliato dallo shuffle intelligente"), color = OnTintMuted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
                    }
                }
                // Aggiungi a una playlist con un tocco, come il ⊕ del player di Apple Music.
                IconButton(onClick = { onAddToPlaylist(track) }) {
                    Icon(HybrisIcons.AddCircle, contentDescription = tr("Aggiungi a una playlist"), tint = Color.White)
                }
                // Download accanto al cuore: un tocco scarica; se è già offline chiede prima di eliminarlo.
                var confirmDelete by remember { mutableStateOf(false) }
                IconButton(
                    onClick = { if (track.isOffline) confirmDelete = true else onDownload(track) },
                    enabled = !isDownloading, modifier = Modifier.playerActive(track.isOffline && !isDownloading)
                ) {
                    when {
                        isDownloading -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Accent)
                        track.isOffline -> Icon(HybrisIcons.DownloadDone, contentDescription = tr("Scaricato: elimina download"), tint = Color.White)
                        else -> Icon(HybrisIcons.Download, contentDescription = tr("Scarica offline"), tint = Color.White)
                    }
                }
                if (confirmDelete) {
                    GlassAlertDialog(
                        onDismissRequest = { confirmDelete = false },
                        title = { Text(tr("Eliminare il download?")) },
                        text = {
                            Text(tr("\"{0}\" non sarà più disponibile offline.", track.title), modifier = Modifier.verticalScroll(rememberScrollState()))
                        },
                        confirmButton = {
                            TextButton(onClick = { confirmDelete = false; onDownload(track) }) { Text(tr("Elimina"), color = Danger) }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmDelete = false }) { Text(tr("Annulla")) }
                        }
                    )
                }
                IconButton(onClick = { onFavorite(track) }) {
                    Icon(
                        if (track.isFavorite) HybrisIcons.HeartSolid else HybrisIcons.Heart,
                        contentDescription = if (track.isFavorite) tr("Togli dai preferiti") else tr("Aggiungi ai preferiti"),
                        tint = if (track.isFavorite) Accent else Color.White
                    )
                }
            }
            Column(Modifier.padding(horizontal = 12.dp)) { SeekBar(state, positionMs, onSeek) }
            if (!compact) Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onShuffle, modifier = Modifier.playerActive(state.shuffleEnabled)) {
                    Icon(
                        if (state.shuffleMode == ShuffleMode.SMART) HybrisIcons.Smart else HybrisIcons.Shuffle,
                        contentDescription = when (state.shuffleMode) {
                            ShuffleMode.OFF -> tr("Casuale disattivato")
                            ShuffleMode.ON -> tr("Casuale attivo")
                            ShuffleMode.SMART -> tr("Shuffle intelligente attivo")
                        },
                        tint = Color.White
                    )
                }
                IconButton(onClick = onPrevious, modifier = Modifier.size(60.dp)) {
                    Icon(HybrisIcons.Previous, tr("Precedente"), tint = Color.White, modifier = Modifier.size(36.dp))
                }
                ExpressivePlayButton(state, onPlayPause, size = 76.dp)
                IconButton(onClick = onNext, enabled = state.hasNext, modifier = Modifier.size(60.dp)) {
                    Icon(
                        HybrisIcons.Next, tr("Successivo"),
                        tint = if (state.hasNext) Color.White else OnTintMuted.copy(alpha = 0.4f),
                        modifier = Modifier.size(36.dp)
                    )
                }
                IconButton(onClick = onRepeat, modifier = Modifier.playerActive(state.repeatMode != RepeatModeUi.OFF)) {
                    Icon(
                        if (state.repeatMode == RepeatModeUi.ONE) HybrisIcons.RepeatOne else HybrisIcons.Repeat,
                        contentDescription = when (state.repeatMode) {
                            RepeatModeUi.OFF -> tr("Ripeti disattivato")
                            RepeatModeUi.ONE -> tr("Ripeti il brano")
                            else -> tr("Ripeti la coda")
                        },
                        tint = Color.White
                    )
                }
            }
            if (!compact) Spacer(Modifier.height(6.dp))
            BottomActions(track, onShowLyrics, onShowTimer, onShowConnect, onOpenQueue, onShowSpeed)
        }
    }) { (header, artwork, buttons), constraints ->
        val width = constraints.maxWidth
        val gap = if (landscape) 20.dp.roundToPx() else 0
        val left = if (landscape) {
            minOf(width * 45 / 100, (width - gap - 304.dp.roundToPx()).coerceAtLeast(width / 6))
        } else 0
        val headerOnLeft = left >= 224.dp.roundToPx()
        val top = header.measure(Constraints.fixedWidth(if (headerOnLeft) left else width))
        val controls = buttons.measure(Constraints.fixedWidth(width - left - gap))
        val margin = if (compact) 8.dp.roundToPx() else 20.dp.roundToPx()
        val bottom = if (compact) 0 else 10.dp.roundToPx()
        val screen = height.roundToPx()
        val room = screen - top.height - bottom - if (landscape) 0 else controls.height
        val side = minOf(
            if (landscape) left else minOf(width - 24.dp.roundToPx(), (if (width >= 600.dp.roundToPx()) 560.dp else 364.dp).roundToPx()),
            (room - margin).coerceAtLeast(112.dp.roundToPx())
        ).coerceAtLeast(1)
        val cover = artwork.measure(Constraints.fixed(side, side))
        val controlsTop = when {
            headerOnLeft -> 0
            landscape -> top.height
            else -> top.height + side + margin
        }
        val total = maxOf(screen, top.height + side + margin, controlsTop + controls.height + bottom)
        layout(width, total) {
            top.placeRelative(0, 0)
            val coverWidth = if (landscape) left else width
            val coverEnd = if (landscape) total else total - controls.height - margin - bottom
            cover.placeRelative((coverWidth - side) / 2, (top.height + coverEnd - side) / 2)
            val y = if (landscape) (controlsTop + total - controls.height) / 2 else total - controls.height - bottom
            controls.placeRelative(left + gap, y)
        }
    }
}

/** Riga in fondo alla parte alta: dispositivi, testo, timer, condividi, coda. */
@Composable
private fun BottomActions(track: Track, onShowLyrics: () -> Unit, onShowTimer: () -> Unit, onShowConnect: () -> Unit, onOpenQueue: () -> Unit, onShowSpeed: () -> Unit) {
    val context = LocalContext.current
    val speed = rememberSpeed()
    val timer by SleepTimer.state.collectAsState()
    val label = timerLabel(timer)
    val color = Color.White.copy(alpha = 0.85f)
    val connected by (LocalContext.current.applicationContext as com.hybris.app.MusicApp).connect.link.collectAsState()
    val casting = com.hybris.app.data.cast.CastHub.status.collectAsState().value is com.hybris.app.data.cast.CastStatus.On
    val connectedNow = connected is com.hybris.app.data.connect.ConnectLink.Online || casting
    val timerDescription = if (label != null) tr("Timer di spegnimento: {0}", label) else tr("Timer di spegnimento")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val timerWidth = when (timer) {
            SleepTimer.State.EndOfTrack -> 116.dp
            is SleepTimer.State.At -> 64.dp
            SleepTimer.State.Off -> 0.dp
        }
        val extra = timerWidth + if (speed != 1f) 62.dp else 0.dp
        val separate = maxWidth < 240.dp + extra * scale
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onShowConnect, modifier = Modifier.playerActive(connectedNow)) {
                    Icon(HybrisIcons.Devices, contentDescription = if (casting) tr("Suona su un altro dispositivo") else if (connectedNow) tr("Connect: collegato al PC") else tr("Connect: dispositivi"), tint = color)
                }
                IconButton(onClick = onShowLyrics) { Icon(HybrisIcons.Lyrics, contentDescription = tr("Testo a schermo intero"), tint = color) }
                Row(
                    Modifier.weight(1f, fill = false).clip(CircleShape).clickable(role = Role.Button, onClick = onShowTimer)
                        .semantics { contentDescription = timerDescription },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(48.dp).playerActive(label != null), contentAlignment = Alignment.Center) {
                        Icon(HybrisIcons.Moon, contentDescription = null, tint = color)
                    }
                    if (!separate && label != null) {
                        Text(label, color = color, fontSize = 13.sp, maxLines = 1, modifier = Modifier.padding(end = 6.dp).scrollIfLong())
                    }
                }
                if (!separate && speed != 1f) SpeedLabel(speed, onShowSpeed)
                IconButton(onClick = {
                    val text = "${track.title} – ${track.artist}\nhttps://music.youtube.com/watch?v=${track.id}"
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(send, tr("Condividi brano")))
                }) { Icon(HybrisIcons.Share, contentDescription = tr("Condividi brano"), tint = color) }
                IconButton(onClick = onOpenQueue) { Icon(HybrisIcons.Queue, contentDescription = tr("Coda"), tint = color) }
            }
            if (separate && extra > 0.dp) {
                Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    if (label != null) {
                        Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onShowTimer).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                            Text(label, color = color, fontSize = 13.sp)
                        }
                    }
                    if (speed != 1f) SpeedLabel(speed, onShowSpeed)
                }
            }
        }
    }
}

@Composable
private fun SpeedLabel(speed: Float, onClick: () -> Unit) {
    val label = PlaybackSpeed.label(speed)
    val description = tr("Velocità di riproduzione: {0}", label)
    Box(
        Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Color.White, fontSize = 13.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
    }
}

@Composable
private fun timerLabel(timer: SleepTimer.State): String? {
    // Il conto alla rovescia si aggiorna una volta al secondo, solo mentre il timer è attivo.
    var now by remember(timer) { mutableLongStateOf(SleepTimer.nowMs()) }
    LaunchedEffect(timer) {
        while (timer is SleepTimer.State.At) {
            now = SleepTimer.nowMs()
            delay(1000)
        }
    }
    return when (timer) {
        is SleepTimer.State.At -> SleepTimer.label(SleepTimer.remainingMs(timer, now) ?: 0L)
        SleepTimer.State.EndOfTrack -> tr("Fine brano")
        SleepTimer.State.Off -> null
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
        IconButton(onClick = { open = true }) { Icon(HybrisIcons.More, contentDescription = tr("Altre azioni"), tint = Color.White) }
        HybrisDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            HybrisMenuItem(
                icon = if (track.isOffline) HybrisIcons.Delete else HybrisIcons.Download,
                label = when {
                    isDownloading -> tr("Download in corso…")
                    track.isOffline -> tr("Elimina download")
                    else -> tr("Scarica offline")
                },
                danger = track.isOffline && !isDownloading, enabled = !isDownloading, busy = isDownloading
            ) { open = false; onDownload(track) }
            HybrisMenuItem(HybrisIcons.PlaylistAdd, tr("Aggiungi a playlist")) { open = false; onAddToPlaylist(track) }
            HybrisMenuItem(HybrisIcons.Tag, tr("Modifica tag")) { open = false; onEditTags(track) }
            HybrisMenuItem(HybrisIcons.Disc, tr("Vai all'artista o all'album")) { open = false; onShowLinks(track) }
            HybrisMenuItem(HybrisIcons.Speed, tr("Velocità: {0}", PlaybackSpeed.label(speed))) { open = false; onShowSpeed() }
        }
    }
}

/**
 * Play/pausa alla Material 3 Expressive: bianco pieno, cerchio in pausa e quadrato arrotondato
 * mentre suona; il passaggio tra le due forme è animato.
 */
@Composable
private fun ExpressivePlayButton(state: PlayerUiState, onClick: () -> Unit, size: Dp) {
    val corner by animateDpAsState(if (state.isPlaying) size * (24f / 76f) else size / 2, label = "playShape")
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
                if (state.isPlaying) HybrisIcons.Pause else HybrisIcons.Play,
                contentDescription = if (state.isPlaying) tr("Pausa") else tr("Riproduci"),
                tint = Color.Black,
                modifier = Modifier.size(size / 2)
            )
        }
    }
}

/** Barra del tempo: sottile, bianca; a sinistra il trascorso, a destra quanto manca. */
@Composable
private fun SeekBar(state: PlayerUiState, positionMs: State<Long>, onSeek: (Long) -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val duration = state.durationMs.coerceAtLeast(1L)
    val shown = if (dragging) (dragValue * duration).toLong() else positionMs.value
    val fraction = (shown.toFloat() / duration).coerceIn(0f, 1f)
    fun finishSeek() {
        onSeek((dragValue * duration).toLong())
        dragging = false
    }
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    HybrisSlider(
        value = fraction,
        // Conserva anche la navigazione da tastiera dello slider Material.
        modifier = Modifier.onKeyEvent { event ->
            val target = when (event.key) {
                Key.DirectionLeft -> fraction - direction * 0.01f
                Key.DirectionRight -> fraction + direction * 0.01f
                Key.DirectionDown -> fraction - 0.01f
                Key.DirectionUp -> fraction + 0.01f
                Key.MoveHome -> 0f
                Key.MoveEnd -> 1f
                Key.PageUp -> fraction - 0.1f
                Key.PageDown -> fraction + 0.1f
                else -> return@onKeyEvent false
            }
            if (event.type == KeyEventType.KeyDown) {
                dragging = true
                dragValue = target.coerceIn(0f, 1f)
            } else if (event.type == KeyEventType.KeyUp && dragging) {
                finishSeek()
            }
            true
        }.focusable(),
        onValueChange = { dragging = true; dragValue = it },
        // Lambda e non ::finishSeek: due riferimenti risultano uguali anche con durate diverse, e dopo
        // un cambio di brano resterebbe quella vecchia.
        onValueChangeFinished = { finishSeek() },
        accent = Color.White, track = Color.White.copy(alpha = 0.25f),
        onValueChangeCancelled = { dragging = false }
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatTime(shown), color = OnTintMuted, fontSize = 12.sp, lineHeight = 16.sp)
        val remaining = (state.durationMs - shown).coerceAtLeast(0L)
        Text(if (state.durationMs > 0) "-" + formatTime(remaining) else "--:--", color = OnTintMuted, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

/** Mini barra fissa in alto quando la parte alta è uscita dallo schermo. */
@Composable
private fun StickyBar(track: Track, state: PlayerUiState, positionMs: State<Long>, tint: Color, onPlayPause: () -> Unit, onCollapse: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(lerp(tint, Color.Black, 0.35f))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCollapse) { Icon(HybrisIcons.Down, contentDescription = tr("Chiudi player"), tint = Color.White) }
            CoverImage(track.lowResThumbUrl, Modifier.size(44.dp), cornerRadius = 10.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, color = Color.White, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.scrollIfLong(forever = true))
                Text(track.artist, color = OnTintMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.scrollIfLong(forever = true))
            }
            IconButton(onClick = onPlayPause) {
                Icon(
                    if (state.isPlaying) HybrisIcons.Pause else HybrisIcons.Play,
                    contentDescription = if (state.isPlaying) tr("Pausa") else tr("Riproduci"), tint = Color.White
                )
            }
        }
        val fraction = if (state.durationMs > 0) (positionMs.value.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f
        Box(Modifier.fillMaxWidth().height(2.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f))) {
            Box(Modifier.fillMaxWidth(fraction).height(2.dp).clip(CircleShape).background(Color.White))
        }
    }
}

@Composable
private fun PlayerCard(title: String, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(CardVeil)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(16.dp)
    ) {
        Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

/** Anteprima del testo: la riga in corso e le prossime, tocco per il testo a schermo intero. */
@Composable
private fun LyricsPreviewCard(lyrics: LyricsUi, positionMs: State<Long>, onOpen: () -> Unit, onRetry: () -> Unit) {
    val preview by remember(lyrics, positionMs) { derivedStateOf { lyricsPreview(lyrics, positionMs.value) } }
    PlayerCard(
        tr("Testo"),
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
                        fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(vertical = 3.dp)
                    )
                }
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.clip(CircleShape).background(Color.White).clickable(role = Role.Button, onClick = onOpen)
                        .heightIn(min = 44.dp).padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(tr("Testo a schermo intero"), color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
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
                    CoverImage(t.lowResThumbUrl, Modifier.size(48.dp), cornerRadius = 10.dp)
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
    val timed = timer as? SleepTimer.State.At
    GlassSheet(onDone) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(tr("Timer di spegnimento"), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TextPrimary, modifier = Modifier.padding(horizontal = 24.dp))
            Text(
                tr("La musica va in pausa allo scadere, anche con l'app chiusa.") +
                    if (timed != null) " · " + timerLabel(timed) else "",
                fontSize = 14.sp, color = TextSecondary, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp)
            )
            Spacer(Modifier.height(10.dp))
            Column(Modifier.selectableGroup()) {
                SleepTimer.PRESETS.forEach { m ->
                    OptionRow(SleepTimer.presetLabel(m), timed?.totalMs == m * 60_000L) { SleepTimer.startMinutes(m); onDone() }
                }
                OptionRow(tr("Fine del brano"), timer is SleepTimer.State.EndOfTrack) { SleepTimer.endOfTrack(); onDone() }
                OptionRow(tr("Spento"), timer is SleepTimer.State.Off) { SleepTimer.cancel(); onDone() }
            }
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

    OptionSheet(
        title = tr("Velocità di riproduzione"),
        hint = tr("Vale per tutto quello che ascolti finché non la cambi; il tono della voce resta lo stesso."),
        options = PlaybackSpeed.STEPS,
        selected = rememberSpeed(),
        label = { s -> PlaybackSpeed.label(s) + if (s == 1f) " (" + tr("normale") + ")" else "" },
        onDismiss = onDone
    ) { s ->
        kotlinx.coroutines.MainScope().launch { app.prefsRepository.setSpeed(s) }
        onDone()
    }
}

/** Testo a schermo intero, alla Apple Music: righe grandi, comandi essenziali in fondo. */
@Composable
private fun FullScreenLyrics(
    track: Track,
    state: PlayerUiState,
    positionMs: State<Long>,
    lyrics: LyricsUi,
    onClose: () -> Unit,
    onPlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onRetry: () -> Unit,
    onShift: (Long) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 520.dp
        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp).padding(bottom = if (compact) 4.dp else 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(HybrisIcons.Down, contentDescription = tr("Chiudi testo"), tint = Color.White) }
                CoverImage(track.lowResThumbUrl, Modifier.size(44.dp), cornerRadius = 10.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(track.title, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.scrollIfLong(forever = true))
                    Text(track.artist, color = OnTintMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.scrollIfLong(forever = true))
                }
            }
            if (!compact) Spacer(Modifier.height(12.dp))
            LyricsPanel(
                state = lyrics, positionMs = positionMs, isPlaying = state.isPlaying,
                onSeek = onSeek, onRetry = onRetry, modifier = Modifier.weight(1f).fillMaxWidth(), onShift = onShift
            )
            if (compact) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { SeekBar(state, positionMs, onSeek) }
                    Spacer(Modifier.width(16.dp))
                    ExpressivePlayButton(state, onPlayPause, size = 56.dp)
                }
            } else {
                Spacer(Modifier.height(8.dp))
                SeekBar(state, positionMs, onSeek)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ExpressivePlayButton(state, onPlayPause, size = 56.dp)
                }
            }
        }
    }
}

