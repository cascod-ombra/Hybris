package com.hybris.app.ui

import com.hybris.app.ui.components.scrollIfLong
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.data.ytmusic.AlbumItem
import com.hybris.app.data.ytmusic.ArtistItem
import com.hybris.app.data.ytmusic.ArtistPage
import com.hybris.app.data.ytmusic.SongLinks
import com.hybris.app.model.Track
import com.hybris.app.ui.components.BlurBehindWindow
import com.hybris.app.ui.components.CoverImage
import com.hybris.app.ui.components.Glass
import com.hybris.app.ui.components.glassColor
import com.hybris.app.ui.components.rememberBlurAvailable
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextSecondary
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.hybris.app.i18n.tr

/**
 * Pannello che si apre toccando gli artisti di un brano: un riquadro di vetro sospeso con gli
 * artisti (avatar, "Segui") e l'album (⊕ per salvarlo in libreria). Toccando una riga si apre
 * la sua pagina. Si chiude toccando fuori, con Indietro o trascinandolo in basso.
 */
@Composable
fun TrackLinksSheet(
    track: Track,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onArtist: (ArtistItem) -> Unit,
    onAlbum: (AlbumItem) -> Unit
) {
    val visible = remember { MutableTransitionState(false).apply { targetState = true } }
    // Chiusura animata: prima scivola giù, poi il Dialog sparisce.
    LaunchedEffect(visible.isIdle, visible.currentState) {
        if (visible.isIdle && !visible.currentState && !visible.targetState) onDismiss()
    }
    fun close() { visible.targetState = false }
    // Il sistema mette la finestra del Dialog tra barra di stato e barra di navigazione, ma Compose
    // la dimensiona quanto tutto lo schermo: il fondo del pannello finirebbe sotto la barra.
    // L'altezza giusta si calcola qui, dalla schermata, che conosce le barre.
    val density = LocalDensity.current
    val rootHeight = androidx.compose.ui.platform.LocalView.current.rootView.height
    val bars = WindowInsets.systemBars
        .union(WindowInsets.displayCutout)
    val sheetHeight = with(density) {
        (rootHeight - bars.getTop(density) - bars.getBottom(density)).coerceAtLeast(1).toDp()
    }

    Dialog(
        onDismissRequest = { close() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BlurBehindWindow()
        Box(
            Modifier
                .fillMaxWidth()
                .height(sheetHeight)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { close() },
            contentAlignment = Alignment.BottomCenter
        ) {
            AnimatedVisibility(
                visibleState = visible,
                enter = slideInVertically(tween(260)) { it } + fadeIn(tween(180)),
                exit = slideOutVertically(tween(200)) { it } + fadeOut(tween(200))
            ) {
                SheetBody(track, viewModel, onClose = { close() }, onArtist = { close(); onArtist(it) }, onAlbum = { close(); onAlbum(it) })
            }
        }
    }
}

@Composable
private fun SheetBody(
    track: Track,
    viewModel: MainViewModel,
    onClose: () -> Unit,
    onArtist: (ArtistItem) -> Unit,
    onAlbum: (AlbumItem) -> Unit
) {
    val blur = rememberBlurAvailable()
    val shape = RoundedCornerShape(30.dp)
    val scope = rememberCoroutineScope()
    val drag = remember { Animatable(0f) }
    val closeAfterPx = with(LocalDensity.current) { 60.dp.toPx() }

    Column(
        Modifier
            .padding(horizontal = 10.dp, vertical = 10.dp)
            .offset { IntOffset(0, drag.value.roundToInt()) }
            .fillMaxWidth()
            .clip(shape)
            .background(glassColor(blur))
            .border(1.dp, Glass.edge, shape)
            // Tocchi dentro il pannello: non lo chiudono.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { d -> scope.launch { drag.snapTo((drag.value + d).coerceAtLeast(0f)) } },
                onDragStopped = { v ->
                    if (drag.value > closeAfterPx || v > 900f) onClose() else drag.animateTo(0f)
                }
            )
            .padding(bottom = 14.dp)
    ) {
        Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(width = 38.dp, height = 4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.35f)))
        }
        TrackLinksList(track, viewModel, onArtist, onAlbum)
    }
}

/**
 * Artisti (con "Segui") e album (con ⊕) di un brano. Usato dal pannello che si apre dagli
 * artisti e, già aperto, dalla scheda "Artisti e album" del player (1.24).
 */
@Composable
fun TrackLinksList(
    track: Track,
    viewModel: MainViewModel,
    onArtist: (ArtistItem) -> Unit,
    onAlbum: (AlbumItem) -> Unit,
    rowPadding: androidx.compose.ui.unit.Dp = 16.dp
) {
    val links by produceState<SongLinks?>(null, track.id) { value = viewModel.songLinks(track) }
    val pages = remember { mutableStateMapOf<String, ArtistPage>() }
    LaunchedEffect(links) {
        links?.artists?.forEach { a ->
            launch { viewModel.loadArtist(a.id).onSuccess { pages[a.id] = it } }
        }
    }
    val followed by viewModel.followedIds.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    Column {
        val l = links
        when {
            l == null -> Row(
                Modifier.fillMaxWidth().padding(20.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Accent)
                Spacer(Modifier.width(12.dp))
                Text(tr("Cerco artisti e album…"), color = TextSecondary, fontSize = 14.sp)
            }
            l.artists.isEmpty() && l.album == null -> Text(
                tr("Nessun artista o album trovato per questo brano."),
                color = TextSecondary, fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp)
            )
            else -> {
                l.artists.forEach { a ->
                    val page = pages[a.id]
                    LinkRow(
                        imageUrl = page?.imageUrl ?: a.thumbUrl,
                        round = true,
                        title = a.name,
                        subtitle = tr("Artista"),
                        onClick = { onArtist(a) },
                        padding = rowPadding
                    ) {
                        FollowPill(
                            following = a.id in followed,
                            enabled = page != null,
                            onClick = { page?.let(viewModel::toggleFollow) }
                        )
                    }
                }
                l.album?.let { album ->
                    val saved = playlists.any { it.playlist.name == album.title }
                    LinkRow(
                        imageUrl = album.thumbUrl ?: track.lowResThumbUrl,
                        round = false,
                        title = album.title,
                        subtitle = tr("Album"),
                        onClick = { onAlbum(album) },
                        padding = rowPadding
                    ) {
                        IconButton(onClick = { if (!saved) viewModel.saveAlbum(album) }) {
                            Icon(
                                if (saved) Icons.Filled.CheckCircle else Icons.Outlined.AddCircleOutline,
                                contentDescription = if (saved) tr("Album già in libreria") else tr("Salva l'album in libreria"),
                                tint = if (saved) Accent else Color.White,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LinkRow(
    imageUrl: String?,
    round: Boolean,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    padding: androidx.compose.ui.unit.Dp = 16.dp,
    trailing: @Composable () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = padding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverImage(imageUrl, Modifier.size(56.dp), cornerRadius = if (round) 28.dp else 10.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.scrollIfLong())
            Text(subtitle, color = TextSecondary, fontSize = 13.sp, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}

@Composable
private fun FollowPill(following: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val color = when {
        !enabled -> Color.White.copy(alpha = 0.35f)
        following -> Accent
        else -> Color.White
    }
    Box(
        Modifier
            .clip(CircleShape)
            .border(1.dp, color.copy(alpha = if (following) 1f else 0.6f), CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 7.dp)
    ) {
        Text(if (following) tr("Segui già") else tr("Segui"), color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}
