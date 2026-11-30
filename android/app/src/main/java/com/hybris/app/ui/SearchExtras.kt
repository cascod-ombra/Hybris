package com.hybris.app.ui

import com.hybris.app.ui.components.scrollIfLong
import com.hybris.app.ui.components.TextButton
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material.icons.outlined.Nightlife
import androidx.compose.material.icons.outlined.Piano
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.data.search.LocalSuggestion
import com.hybris.app.data.search.RecentKind
import com.hybris.app.data.search.RecentSearch
import com.hybris.app.data.ytmusic.AlbumItem
import com.hybris.app.data.ytmusic.ArtistItem
import com.hybris.app.data.ytmusic.PlaylistItem
import com.hybris.app.model.Track
import com.hybris.app.ui.components.CoverImage
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.i18n.tr

/** Voce aperta dai risultati o dai suggerimenti, da salvare tra le ricerche recenti. */
fun recentOf(item: Any): RecentSearch? = when (item) {
    is Track -> RecentSearch(RecentKind.SONG, item.id, item.title, tr("Brano • {0}", item.artist), item.lowResThumbUrl.ifBlank { null }, item.artist, item.durationSec)
    is ArtistItem -> RecentSearch(RecentKind.ARTIST, item.id, item.name, tr("Artista"), item.thumbUrl)
    is AlbumItem -> RecentSearch(RecentKind.ALBUM, item.id, item.title, item.subtitle.ifBlank { tr("Album") }, item.thumbUrl)
    is PlaylistItem -> RecentSearch(RecentKind.PLAYLIST, item.id, item.title, item.subtitle.ifBlank { tr("Playlist") }, item.thumbUrl)
    else -> null
}

/** Brano ricostruito da una ricerca recente o da un suggerimento personale. */
fun trackOf(id: String, title: String, artist: String, thumb: String?, durationSec: Long = 0L) =
    Track(id, title, artist, durationSec, thumb.orEmpty(), thumb.orEmpty())

/**
 * Riga con immagine (o icona se manca), titolo e sottotitolo; [trailing] a destra.
 * Le immagini degli artisti sono tonde, come nei risultati.
 */
@Composable
private fun SearchRow(
    thumb: String?,
    fallback: ImageVector,
    round: Boolean,
    title: String,
    subtitle: String,
    highlight: Boolean = false,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit = {}
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val corner = if (round) 24.dp else 8.dp
        if (thumb.isNullOrBlank()) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(corner)).background(CardSurface),
                contentAlignment = Alignment.Center
            ) { Icon(fallback, null, tint = TextSecondary, modifier = Modifier.size(22.dp)) }
        } else {
            CoverImage(thumb, Modifier.size(48.dp), cornerRadius = corner)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title, color = if (highlight) Accent else Color.White, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(subtitle, color = TextSecondary, fontSize = 13.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
        }
        trailing()
    }
}

/** Le ricerche recenti, come su Spotify: immagine, testo e la crocetta per toglierle. */
@Composable
fun RecentSearchesList(
    list: List<RecentSearch>,
    onOpen: (RecentSearch) -> Unit,
    onRemove: (RecentSearch) -> Unit,
    onClear: () -> Unit
) {
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Ricerche recenti"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onClear) { Text(tr("Cancella"), color = TextSecondary) }
            }
        }
        items(list, key = { it.kind.name + it.id }) { r ->
            SearchRow(
                thumb = r.thumb,
                fallback = if (r.kind == RecentKind.QUERY) Icons.Outlined.History else Icons.Filled.Search,
                round = r.kind == RecentKind.ARTIST,
                title = r.title,
                subtitle = r.subtitle,
                onClick = { onOpen(r) }
            ) {
                IconButton(onClick = { onRemove(r) }) {
                    Icon(Icons.Outlined.Close, contentDescription = tr("Togli {0}", r.title), tint = TextSecondary)
                }
            }
        }
    }
}

/**
 * Suggerimenti mentre si scrive: prima quelli dalle statistiche (evidenziati), poi artisti e
 * brani di YouTube Music con immagine, poi le frasi da cercare.
 */
@Composable
fun SearchSuggestionsList(
    state: SuggestUiState,
    onLocal: (LocalSuggestion) -> Unit,
    onItem: (Any) -> Unit,
    onText: (String) -> Unit
) {
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        items(state.local, key = { "l-" + it.kind.name + it.id }) { s ->
            SearchRow(
                thumb = s.thumb,
                fallback = Icons.Filled.Search,
                round = s.kind == RecentKind.ARTIST,
                title = s.title,
                subtitle = s.subtitle,
                highlight = true,
                onClick = { onLocal(s) }
            )
        }
        items(state.items, key = { "i-" + (recentOf(it)?.let { r -> r.kind.name + r.id } ?: it.hashCode().toString()) }) { item ->
            val r = recentOf(item) ?: return@items
            SearchRow(
                thumb = r.thumb,
                fallback = Icons.Filled.Search,
                round = r.kind == RecentKind.ARTIST,
                title = r.title,
                subtitle = r.subtitle,
                onClick = { onItem(item) }
            )
        }
        items(state.texts, key = { "t-$it" }) { text ->
            Row(
                Modifier.fillMaxWidth().clickable { onText(text) }.padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Search, null, tint = TextSecondary, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Text(text, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(vertical = 14.dp))
            }
        }
    }
}

