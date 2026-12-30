package com.hybris.app.ui.components

import androidx.compose.foundation.border
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import com.hybris.app.ui.theme.OnAccent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import com.hybris.app.model.Track
import com.hybris.app.ui.PlayerUiState
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.ElevatedSurface
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.Danger
import com.hybris.app.ui.theme.CoverPalettes
import com.hybris.app.ui.theme.COVER_FADE_MS
import com.hybris.app.ui.theme.AppBackground
import com.hybris.app.i18n.tr

/** Attese prima di riprovare un'immagine non arrivata, finché è a schermo. */
private val COVER_RETRY_MS = longArrayOf(2_000, 5_000, 15_000, 30_000, 60_000)

/** Cosa chiedere a Coil per una copertina e cosa fare se non arriva. */
class CoverRequest(val model: Any?, val onError: (coil.compose.AsyncImagePainter.State.Error) -> Unit)

/**
 * Un'immagine non arrivata si richiede di nuovo, finché è a schermo: una richiesta diversa (il
 * numero del tentativo) fa ripartire Coil. Se il server risponde che non c'è, non si insiste.
 */
@Composable
fun rememberCoverRequest(url: String?, full: Boolean = false): CoverRequest {
    val context = androidx.compose.ui.platform.LocalContext.current
    var attempt by androidx.compose.runtime.remember(url) { androidx.compose.runtime.mutableIntStateOf(0) }
    var failed by androidx.compose.runtime.remember(url) { androidx.compose.runtime.mutableStateOf(false) }
    if (failed && attempt < COVER_RETRY_MS.size) androidx.compose.runtime.LaunchedEffect(url, attempt) {
        (context.applicationContext as? com.hybris.app.MusicApp)?.networkMonitor?.awaitOnline()
        kotlinx.coroutines.delay(COVER_RETRY_MS[attempt])
        failed = false
        attempt++
    }
    return androidx.compose.runtime.remember(url, full, attempt) {
        // [full]: copertina del player, sempre a piena risoluzione (anche fuori dal Wi-Fi).
        val model: Any? = if (url == null || (!full && attempt == 0)) url else coil.request.ImageRequest.Builder(context).data(url)
            .apply { if (full) setParameter(com.hybris.app.data.images.CoverSizeInterceptor.FULL_COVER, true, memoryCacheKey = null) }
            .setParameter("hybris.attempt", attempt, memoryCacheKey = null)
            .build()
        CoverRequest(model) { st ->
            val code = (st.result.throwable as? coil.network.HttpException)?.response?.code
            failed = url != null && !(code != null && code in 400..499 && code != 408 && code != 429)
        }
    }
}

/** Copertina ridimensionata da Coil alla dimensione esatta del componente. */
@Composable
fun CoverImage(url: String?, modifier: Modifier = Modifier, cornerRadius: Dp = 10.dp, full: Boolean = false) {
    val shape = RoundedCornerShape(cornerRadius)
    // hqdefault/sddefault sono 4:3 con bande nere sopra e sotto il 16:9: un ingrandimento di 4/3
    // le porta fuori dal ritaglio quadrato. Si guarda l'immagine arrivata, non l'URL: per il player
    // CoverSizeInterceptor la sostituisce con maxresdefault, che è 16:9 senza bande (1.24).
    var barred by androidx.compose.runtime.remember(url) {
        androidx.compose.runtime.mutableStateOf(url != null && ("/hqdefault" in url || "/sddefault" in url))
    }
    val request = rememberCoverRequest(url, full)
    SubcomposeAsyncImage(
        model = request.model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        onError = request.onError,
        onSuccess = { st ->
            val d = st.result.drawable
            if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                barred = kotlin.math.abs(d.intrinsicWidth * 3 - d.intrinsicHeight * 4) <= d.intrinsicHeight / 20
            }
        },
        modifier = modifier.clip(shape).background(ElevatedSurface).let {
            if (barred) it.graphicsLayer { scaleX = 4f / 3f; scaleY = 4f / 3f } else it
        },
        error = { CoverPlaceholder() },
        loading = { CoverPlaceholder() }
    )
}

@Composable
private fun CoverPlaceholder() {
    Box(Modifier.background(ElevatedSurface), contentAlignment = Alignment.Center) {
        Icon(HybrisIcons.Note, contentDescription = null, tint = TextSecondary)
    }
}

fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Tag di ogni brano, forniti dalla schermata principale: TrackRow li mostra ovunque. */
val LocalTrackTags = androidx.compose.runtime.staticCompositionLocalOf<Map<String, Set<String>>> { emptyMap() }

/** Id dei file personali presenti su questo telefono: gli altri file personali si vedono grigi. */
val LocalPersonalHere = androidx.compose.runtime.staticCompositionLocalOf<Set<String>> { emptySet() }

data class TrackActions(
    val onToggleFavorite: (Track) -> Unit,
    val onDownload: (Track) -> Unit,
    val onDeleteDownload: (Track) -> Unit,
    val onAddToPlaylist: (Track) -> Unit,
    val onRemoveFromPlaylist: ((Track) -> Unit)? = null,
    val onEditTags: ((Track) -> Unit)? = null,
    val onPlayNext: ((Track) -> Unit)? = null,
    val onAddToQueue: ((Track) -> Unit)? = null,
    /** Apre la pagina dell'artista [name] del brano ([id] se già noto). */
    val onOpenArtist: ((track: Track, name: String, id: String?) -> Unit)? = null,
    /** Apre il pannello con artisti e album del brano: se c'è, sostituisce [onOpenArtist] nel menu. */
    val onShowLinks: ((Track) -> Unit)? = null
)

@Composable
internal fun SelectTick(checked: Boolean) {
    Box(
        Modifier.size(24.dp).clip(CircleShape).then(
            if (checked) Modifier.background(Accent) else Modifier.border(2.dp, TextSecondary, CircleShape)
        ),
        contentAlignment = Alignment.Center
    ) {
        androidx.compose.animation.AnimatedVisibility(
            checked,
            enter = androidx.compose.animation.scaleIn() + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.scaleOut() + androidx.compose.animation.fadeOut()
        ) { Icon(HybrisIcons.Done, null, tint = OnAccent, modifier = Modifier.size(16.dp)) }
    }
    Spacer(Modifier.width(14.dp))
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    track: Track,
    isCurrent: Boolean,
    isDownloading: Boolean,
    actions: TrackActions,
    number: Int? = null,
    showCover: Boolean = true,
    subtitle: String? = null,
    /** Non null = modalità selezione: casella a sinistra, niente cuore e menu. */
    selected: Boolean? = null,
    /** Non null = modalità modifica: tasto meno a sinistra che toglie subito il brano. */
    onRemove: (() -> Unit)? = null,
    /** In modalità modifica: maniglia a destra per trascinare il brano (il gesto lo ascolta la lista). */
    showHandle: Boolean = false,
    upcoming: Boolean = false,
    onClick: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val plain = selected == null && onRemove == null && !upcoming
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    // File personale che c'è solo sull'altro dispositivo: in elenco ma grigio.
    val elsewhere = com.hybris.app.data.personal.PersonalFiles.isPersonal(track.id) && track.id !in LocalPersonalHere.current
    val context = androidx.compose.ui.platform.LocalContext.current
    SwipeToQueue(
        // A destra: in coda. A sinistra: subito dopo. Niente gesti in modalità selezione.
        onSwipeRight = actions.onAddToQueue?.takeIf { plain }?.let { add -> { add(track) } },
        onSwipeLeft = actions.onPlayNext?.takeIf { plain }?.let { next -> { next(track) } }
    ) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (selected == null) Modifier else Modifier.semantics { toggleableState = ToggleableState(selected) })
            // Tenendo premuto si apre lo stesso menu dei tre puntini (non in modalità selezione).
            .combinedClickable(
                role = if (selected == null) null else Role.Checkbox,
                onClick = if (elsewhere && plain) {
                    {
                        android.widget.Toast.makeText(
                            context, tr("Questo file è solo sull'altro dispositivo: aggiungilo anche qui in \"I tuoi file\""),
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                } else onClick,
                onLongClick = if (plain) {
                    {
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        menuOpen = true
                    }
                } else null,
                onLongClickLabel = if (plain) tr("Altre azioni") else null
            )
            .padding(start = if (onRemove != null) 4.dp else 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp)
            .graphicsLayer { alpha = if (elsewhere || upcoming) 0.4f else 1f },
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onRemove != null) {
            IconButton(onClick = onRemove) {
                Icon(HybrisIcons.RemoveCircleSolid, contentDescription = tr("Togli {0}", track.title), tint = Danger)
            }
        }
        if (selected != null) SelectTick(selected)
        if (number != null) {
            Text(
                "$number", color = if (isCurrent) Accent else TextSecondary, fontSize = 15.sp,
                modifier = Modifier.width(28.dp)
            )
        }
        if (showCover) {
            CoverImage(track.lowResThumbUrl, Modifier.size(if (number != null) 44.dp else 52.dp))
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            NowPlayingRow(isCurrent) {
                Text(
                    track.title,
                    color = if (isCurrent) Accent else TextPrimary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.scrollIfLong()
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (track.isOffline && !upcoming) {
                    Icon(
                        HybrisIcons.DownloadDone, contentDescription = tr("Offline"),
                        tint = Accent, modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    if (elsewhere) tr("Solo sull'altro dispositivo • {0}", track.artist)
                    else subtitle ?: if (track.durationSec > 0) "${track.artist} • ${formatTime(track.durationSec * 1000)}" else track.artist,
                    color = TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    modifier = Modifier.scrollIfLong()
                )
            }
            com.hybris.app.ui.TagLine(LocalTrackTags.current[track.id].orEmpty())
        }
        if (isDownloading) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Accent)
        }
        if (showHandle) {
            Icon(
                HybrisIcons.Drag, contentDescription = tr("Trascina per spostare"),
                tint = TextSecondary, modifier = Modifier.padding(start = 8.dp).size(28.dp)
            )
        }
        if (!plain) return@Row
        IconButton(onClick = { actions.onToggleFavorite(track) }) {
            Icon(
                if (track.isFavorite) HybrisIcons.HeartSolid else HybrisIcons.Heart,
                contentDescription = tr("Preferito"),
                tint = if (track.isFavorite) Accent else TextSecondary
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(HybrisIcons.More, contentDescription = tr("Altre azioni"), tint = TextSecondary)
            }
            HybrisDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                if (track.isOffline) {
                    HybrisMenuItem(HybrisIcons.Delete, tr("Elimina download"), danger = true) { menuOpen = false; actions.onDeleteDownload(track) }
                } else {
                    HybrisMenuItem(HybrisIcons.Download, if (isDownloading) tr("Download in corso…") else tr("Scarica offline"), enabled = !isDownloading) { menuOpen = false; actions.onDownload(track) }
                }
                actions.onPlayNext?.let { next ->
                    HybrisMenuItem(HybrisIcons.PlayNext, tr("Riproduci dopo")) { menuOpen = false; next(track) }
                }
                actions.onAddToQueue?.let { add ->
                    HybrisMenuItem(HybrisIcons.Queue, tr("Aggiungi in coda")) { menuOpen = false; add(track) }
                }
                actions.onShowLinks?.let { show ->
                    HybrisMenuItem(HybrisIcons.Person, tr("Vai all'artista o all'album")) { menuOpen = false; show(track) }
                }
                if (actions.onShowLinks == null) actions.onOpenArtist?.let { open ->
                    // Un nome: "Vai all'artista". Più nomi: una voce per ciascuno, senza altri menu.
                    val names = remember(track.artist) { ArtistNames.parts(track.artist) }
                    if (names.size <= 1) {
                        HybrisMenuItem(HybrisIcons.Person, tr("Vai all'artista")) { menuOpen = false; open(track, names.firstOrNull()?.name ?: track.artist, null) }
                    } else {
                        names.forEach { p ->
                            HybrisMenuItem(HybrisIcons.Person, tr("Vai a {0}", p.name)) { menuOpen = false; open(track, p.name, null) }
                        }
                    }
                }
                actions.onEditTags?.let { edit ->
                    HybrisMenuItem(HybrisIcons.Tag, tr("Tag…")) { menuOpen = false; edit(track) }
                }
                HybrisMenuItem(HybrisIcons.PlaylistAdd, tr("Aggiungi a playlist")) { menuOpen = false; actions.onAddToPlaylist(track) }
                actions.onRemoveFromPlaylist?.let { remove ->
                    HybrisMenuItem(HybrisIcons.RemoveCircle, tr("Rimuovi dalla playlist"), danger = true) { menuOpen = false; remove(track) }
                }
            }
        }
    }
    }
}

/**
 * Scorrimento orizzontale su una riga, come su Spotify: oltre la soglia si sente una vibrazione,
 * al rilascio parte l'azione e la riga torna al suo posto. Lo scorrimento verticale della lista
 * non viene toccato: il gesto si prende solo i movimenti orizzontali.
 */
@Composable
fun SwipeToQueue(
    onSwipeRight: (() -> Unit)?,
    onSwipeLeft: (() -> Unit)?,
    content: @Composable () -> Unit
) {
    if (onSwipeRight == null && onSwipeLeft == null) {
        content()
        return
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val threshold = with(density) { 88.dp.toPx() }
    val maxShift = with(density) { 140.dp.toPx() }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val offset = remember { androidx.compose.animation.core.Animatable(0f) }
    val right by androidx.compose.runtime.rememberUpdatedState(onSwipeRight)
    val left by androidx.compose.runtime.rememberUpdatedState(onSwipeLeft)
    var armed by remember { mutableStateOf(false) }

    Box(
        Modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                var pos = 0f
                detectHorizontalDragGestures(
                    onDragStart = { pos = offset.value },
                    onDragEnd = {
                        armed = false
                        if (pos >= threshold) right?.invoke() else if (pos <= -threshold) left?.invoke()
                        pos = 0f
                        scope.launch { offset.animateTo(0f) }
                    },
                    onDragCancel = {
                        armed = false
                        pos = 0f
                        scope.launch { offset.animateTo(0f) }
                    },
                    onHorizontalDrag = { change, delta ->
                        change.consume()
                        val min = if (left != null) -maxShift else 0f
                        val max = if (right != null) maxShift else 0f
                        pos = (pos + delta).coerceIn(min, max)
                        val target = pos
                        scope.launch { offset.snapTo(target) }
                        val nowArmed = kotlin.math.abs(pos) >= threshold
                        if (nowArmed && !armed) {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        }
                        armed = nowArmed
                    }
                )
            }
    ) {
        val v = offset.value
        if (v != 0f) {
            val isRight = v > 0
            val reached = kotlin.math.abs(v) >= threshold
            Row(
                Modifier
                    .matchParentSize()
                    .background(if (reached) Accent.copy(alpha = 0.9f) else ElevatedSurface)
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (isRight) Arrangement.Start else Arrangement.End
            ) {
                val tint = if (reached) com.hybris.app.ui.theme.OnAccent else TextPrimary
                Icon(
                    if (isRight) HybrisIcons.Queue else HybrisIcons.PlayNext,
                    contentDescription = null, tint = tint
                )
                Spacer(Modifier.width(8.dp))
                Text(if (isRight) tr("In coda") else tr("Riproduci dopo"), color = tint, fontWeight = FontWeight.Medium)
            }
        }
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(offset.value.roundToInt(), 0) }
            .then(if (v != 0f) Modifier.background(AppBackground) else Modifier)) {
            content()
        }
    }
}

@Composable
fun MiniPlayer(
    state: PlayerUiState,
    hazeState: dev.chrisbanes.haze.HazeState,
    positionMs: Long,
    onOpen: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onConnect: () -> Unit = {},
    neighbors: com.hybris.app.ui.Neighbors = com.hybris.app.ui.Neighbors()
) {
    val track = state.currentTrack ?: return
    val connected = (androidx.compose.ui.platform.LocalContext.current.applicationContext as com.hybris.app.MusicApp)
        .connect.link.collectAsState().value is com.hybris.app.data.connect.ConnectLink.Online ||
        com.hybris.app.data.cast.CastHub.status.collectAsState().value is com.hybris.app.data.cast.CastStatus.On
    val shape = RoundedCornerShape(20.dp)
    Box {
    MiniGlass(track.lowResThumbUrl, hazeState, shape, Modifier.matchParentSize())
    Column(
        Modifier
            .clip(shape)
            .clickable(onClick = onOpen)
    ) {
        Row(
            Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CoverImage(track.lowResThumbUrl, Modifier.size(44.dp), cornerRadius = 12.dp)
            Spacer(Modifier.width(10.dp))
            // Come su Spotify: titolo e artista scorrono col dito ed entra il brano accanto.
            TrackSwipe(
                currentKey = track.id,
                hasPrevious = neighbors.previous != null,
                hasNext = state.hasNext,
                onPrevious = onPrevious,
                onNext = onNext,
                modifier = Modifier.weight(1f),
                commitFraction = 0.3f,
                gap = 24.dp
            ) { page ->
                val t = when (page) {
                    SwipePage.CURRENT -> track
                    SwipePage.NEXT -> neighbors.next
                    SwipePage.PREVIOUS -> neighbors.previous
                }
                Column(Modifier.fillMaxWidth()) {
                    Text(t?.title.orEmpty(), color = Color.White, maxLines = 1, modifier = if (page == SwipePage.CURRENT) Modifier.scrollIfLong(forever = true) else Modifier, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(t?.artist.orEmpty(), color = CoverPalettes.MINI_SECONDARY, maxLines = 1, modifier = if (page == SwipePage.CURRENT) Modifier.scrollIfLong(forever = true) else Modifier, fontSize = 12.sp)
                }
            }
            // Connect come in Spotify: apre i dispositivi; col colore del tema quando collegato al PC.
            IconButton(onClick = onConnect, modifier = Modifier.playerActive(connected)) {
                Icon(HybrisIcons.Devices, contentDescription = "Connect", tint = if (connected) Accent else Color.White)
            }
            PlayPauseIcon(state, onPlayPause, size = 40.dp, filled = false)
            IconButton(onClick = onNext, enabled = state.hasNext) {
                Icon(HybrisIcons.Next, contentDescription = tr("Successivo"), tint = Color.White)
            }
        }
        val progress = if (state.durationMs > 0) (positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 3.dp).height(2.dp).clip(CircleShape),
            color = Color.White,
            trackColor = Color.White.copy(alpha = 0.22f),
            drawStopIndicator = {}
        )
    }
    }
}

/**
 * Vetro del mini player: come la barra delle schede, ma tinto dalla copertina; grigio finché il colore
 * non è pronto. Sta da solo perché mentre il colore si dissolve si ridisegni questo e non tutto il mini player.
 */
@Composable
private fun MiniGlass(coverUrl: String?, hazeState: dev.chrisbanes.haze.HazeState, shape: RoundedCornerShape, modifier: Modifier) {
    val tint = rememberCoverColor(coverUrl, settleMs = com.hybris.app.ui.MINI_PLAYER_SETTLE_MS)
    val color by androidx.compose.animation.animateColorAsState(tint ?: CardSurface, androidx.compose.animation.core.tween(COVER_FADE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "miniTint")
    Box(modifier.appleGlass(hazeState, shape, CoverPalettes.miniTone(color).copy(alpha = CoverPalettes.MINI_VEIL)))
}

@Composable
private fun PlayPauseIcon(state: PlayerUiState, onClick: () -> Unit, size: Dp, filled: Boolean) {
    if (state.isBuffering && !state.isPlaying) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(size * 0.6f), strokeWidth = 2.dp, color = Accent)
        }
        return
    }
    val icon = if (state.isPlaying) HybrisIcons.Pause else HybrisIcons.Play
    val label = if (state.isPlaying) tr("Pausa") else tr("Riproduci")
    if (filled) {
        Box(
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(Accent)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = com.hybris.app.ui.theme.OnAccent, modifier = Modifier.size(size * 0.5f))
        }
    } else {
        IconButton(onClick = onClick, modifier = Modifier.size(size)) {
            Icon(icon, contentDescription = label, tint = Color.White)
        }
    }
}
