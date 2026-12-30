package com.hybris.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.data.ytmusic.AlbumItem
import com.hybris.app.data.ytmusic.ArtistItem
import com.hybris.app.data.ytmusic.ArtistPage
import com.hybris.app.data.ytmusic.SongLinks
import com.hybris.app.i18n.tr
import com.hybris.app.model.Track
import com.hybris.app.ui.components.CoverImage
import com.hybris.app.ui.components.GlassSheet
import com.hybris.app.ui.components.HybrisIcons
import com.hybris.app.ui.components.scrollIfLong
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.TextSecondary
import kotlinx.coroutines.launch

/**
 * Pannello che si apre toccando gli artisti di un brano: un foglio in vetro con gli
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
    GlassSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            TrackLinksList(
                track, viewModel,
                onArtist = { onDismiss(); onArtist(it) },
                onAlbum = { onDismiss(); onAlbum(it) },
                rowPadding = 24.dp
            )
        }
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
                        val following = a.id in followed
                        PillChip(
                            label = if (following) tr("Segui già") else tr("Segui"),
                            selected = following,
                            role = Role.Button,
                            enabled = page != null,
                            glass = false,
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
                                if (saved) HybrisIcons.CheckCircleSolid else HybrisIcons.AddCircle,
                                contentDescription = if (saved) tr("Album già in libreria") else tr("Salva l'album in libreria"),
                                tint = if (saved) Accent else TextPrimary,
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
            Text(title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.scrollIfLong())
            Text(subtitle, color = TextSecondary, fontSize = 13.sp, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}
